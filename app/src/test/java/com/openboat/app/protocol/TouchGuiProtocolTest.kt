package com.openboat.app.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchGuiProtocolTest {

    private fun le16(value: Int) = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
    )

    private fun le32(value: Int) = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 24) and 0xFF).toByte(),
    )

    @Test
    fun `device info request is two bytes`() {
        assertArrayEquals(
            byteArrayOf(0x02, 0x01),
            TouchGuiProtocol.buildDeviceInfoRequest(),
        )
    }

    @Test
    fun `device info response is parsed`() {
        val packet = byteArrayOf(0x02, 0x01) +
            le16(612) +
            byteArrayOf(
                7,      // versionCode
                1,      // runMode
                2,      // batteryStatus
                88,     // energy
                1,      // pairFlag
                0,      // rebootFlag
                1,      // hasDetailVersion
                0,      // bindConfirm
                60,     // platform
                0,      // resFlag
            ) +
            le16(806) +
            byteArrayOf(
                0,      // btStatus
                0,      // shape
            ) +
            le16(240) +
            le16(282) +
            byteArrayOf(0)

        val info = TouchGuiProtocol.parseDeviceInfo(packet)
        assertNotNull(info)
        info!!
        assertEquals(612, info.id)
        assertEquals(60, info.platform)
        assertEquals(806, info.protocolVersion)
        assertEquals(88, info.energy)
        assertEquals(1, info.pairFlag)
        assertEquals(240, info.screenWidth)
        assertEquals(282, info.screenHeight)
    }

    @Test
    fun `init command depends on protocol version`() {
        assertArrayEquals(byteArrayOf(0x02, 0x02), TouchGuiProtocol.buildInit(776))
        assertArrayEquals(byteArrayOf(0x02, 0x09), TouchGuiProtocol.buildInit(777))
    }

    @Test
    fun `dial list decodes the legacy flag bitfield`() {
        val packet = byteArrayOf(0x0E, 0x02, 2) +
            le32(0x11223344) + byteArrayOf(0x0D) +
            le32(0x00000001) + byteArrayOf(0x08)

        val dials = TouchGuiProtocol.parseDialList(packet, protocolVersion = 800)
        assertEquals(2, dials.size)
        assertEquals(0x11223344, dials[0].id)
        assertEquals(0x09, dials[0].flag) // mode 3 => | 8
        assertEquals(0x04, dials[1].flag) // mode 2 => | 4
    }

    @Test
    fun `dial list keeps raw flags on newer firmware`() {
        val packet = byteArrayOf(0x0E, 0x02, 1) +
            le32(0x55) + byteArrayOf(0x0D)

        val dials = TouchGuiProtocol.parseDialList(packet, protocolVersion = 801)
        assertEquals(1, dials.size)
        assertEquals(0x0D, dials[0].flag)
    }

    @Test
    fun `install command carries the photo metadata block`() {
        val frame = TouchGuiProtocol.buildInstallDial(
            mode = TouchGuiProtocol.INSTALL_START,
            dialId = 0,
            dialType = TouchGuiProtocol.DIAL_TYPE_PHOTO,
            fileLength = 217315,
            protocolVersion = 800,
        )
        assertArrayEquals(
            byteArrayOf(
                0x03, 0xE4.toByte(),
                0x01,                         // mode
                0, 0, 0, 0,                   // dial id
                0x03,                         // type byte (legacy photo)
            ) + le32(217315) + le32(0),
            frame,
        )

        val modern = TouchGuiProtocol.buildInstallDial(
            mode = TouchGuiProtocol.INSTALL_START,
            dialId = 0,
            dialType = TouchGuiProtocol.DIAL_TYPE_PHOTO,
            fileLength = 100,
            protocolVersion = 801,
        )
        assertEquals(0x02, modern[7].toInt() and 0xFF)
    }

    @Test
    fun `delete command omits the metadata block`() {
        val frame = TouchGuiProtocol.buildInstallDial(
            mode = TouchGuiProtocol.INSTALL_DELETE,
            dialId = 9,
        )
        assertArrayEquals(
            byteArrayOf(0x03, 0xE4.toByte(), 0x02) + le32(9),
            frame,
        )
    }

    @Test
    fun `file start packet matches the SDK layout`() {
        val frame = TouchGuiProtocol.buildFileStart(19, 0x1234, "cfg_res.watch")
        assertArrayEquals(
            byteArrayOf(0xD1.toByte(), 0x01, 19) +
                le32(0x1234) +
                byteArrayOf(0) +
                "cfg_res.watch".toByteArray(),
            frame,
        )
    }

    @Test
    fun `file data packet prefixes three bytes`() {
        assertArrayEquals(
            byteArrayOf(0xD1.toByte(), 0x02, 0x00, 0x11, 0x22),
            TouchGuiProtocol.buildFileData(byteArrayOf(0x11, 0x22)),
        )
    }

    @Test
    fun `file resume carries checksum and offset`() {
        assertArrayEquals(
            byteArrayOf(0xD1.toByte(), 0x04) +
                le32(0x01020304) + le32(0x00001234),
            TouchGuiProtocol.buildFileResume(0x01020304, 0x1234),
        )
    }

    @Test
    fun `file end packet uses checksum and lower-case md5`() {
        val frame = TouchGuiProtocol.buildFileEnd(
            checksum = 0x01020304,
            md5Hex = "900150983CD24FB0D6963F7D28E17F72",
        )
        assertArrayEquals(
            byteArrayOf(0xD1.toByte(), 0x03) +
                le32(0x01020304) +
                "900150983cd24fb0d6963f7d28e17f72".toByteArray(),
            frame,
        )
    }

    @Test
    fun `md5 and additive checksum`() {
        assertEquals(
            "900150983cd24fb0d6963f7d28e17f72",
            TouchGuiProtocol.md5Hex("abc".toByteArray()),
        )
        assertEquals(0x1FE, TouchGuiProtocol.checksum(byteArrayOf(0xFF.toByte(), 0xFF.toByte())))
    }

    @Test
    fun `file response is parsed`() {
        val packet = byteArrayOf(0xD1.toByte(), 0x02, 0x00) +
            le32(0x01020304) + le32(0x00001234)
        val response = TouchGuiProtocol.parseFileResponse(packet)
        assertNotNull(response)
        response!!
        assertEquals(0, response.status)
        assertEquals(0x01020304, response.checksum)
        assertEquals(0x1234, response.offset)
    }

    @Test
    fun `resume response reports offset`() {
        val packet = byteArrayOf(0xD1.toByte(), 0x02, 0x7F) +
            le32(123) + le32(456)
        val response = TouchGuiProtocol.parseFileResponse(packet)
        response!!
        assertEquals(127, response.status)
        assertEquals(456, response.offset)
    }

    @Test
    fun `set dials encodes count and entries`() {
        val frame = TouchGuiProtocol.buildSetDials(
            listOf(
                TouchGuiProtocol.DialEntry(0x01020304, 1),
                TouchGuiProtocol.DialEntry(5, 2),
            ),
        )
        assertArrayEquals(
            byteArrayOf(0x0E, 0x01, 0x02) +
                le32(0x01020304) + byteArrayOf(0x01) +
                le32(5) + byteArrayOf(0x02),
            frame,
        )
    }

    @Test
    fun `malformed packets are rejected`() {
        assertNull(TouchGuiProtocol.parseDeviceInfo(byteArrayOf(0x02, 0x01, 0x00)))
        assertNull(TouchGuiProtocol.parseFileResponse(byteArrayOf(0xD1.toByte(), 0x02)))
        assertTrue(TouchGuiProtocol.parseDialList(byteArrayOf(0x0E, 0x01), 800).isEmpty())
    }
}