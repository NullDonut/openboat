package com.openboat.app.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchTemplateTest {

    /**
     * Builds a minimal but structurally correct `.watch` file:
     * `head | 148-byte info | config | image 0 | image 1`.
     */
    private fun buildTemplate(
        type: Int = 1,
        style: Int = 1,
        maxSizeKb: Int = 320,
        pictureCount: Int = 2,
        screenWidth: Int = 8,
        screenHeight: Int = 10,
        mainWidth: Int = 4,
        mainHeight: Int = 4,
        previewWidth: Int = 2,
        previewHeight: Int = 2,
        configLength: Int = 128,
    ): ByteArray {
        val head = byteArrayOf(0x3F, 0x0A, 0x00, 0x00)
        val e1 = ByteArray(148)

        val first = type or (style shl 3) or (maxSizeKb shl 7) or (pictureCount shl 28)
        TouchGuiProtocol.writeLe32(e1, 0, first)

        // i[0] points four bytes past the start of image 0, i.e. to its pixels.
        TouchGuiProtocol.writeLe32(e1, 8, 152 + configLength + 4)

        val mainEntry = 4 + mainWidth * mainHeight * 2
        val previewEntry = 4 + previewWidth * previewHeight * 2
        TouchGuiProtocol.writeLe32(e1, 8 + 64, mainEntry)
        if (pictureCount > 1) {
            TouchGuiProtocol.writeLe32(e1, 8 + 64 + 4, previewEntry)
        }

        writeLe16(e1, 136, screenWidth)
        writeLe16(e1, 138, screenHeight)
        writeLe16(e1, 140, previewWidth)
        writeLe16(e1, 142, previewHeight)

        fun imageHead(width: Int, height: Int): ByteArray =
            TouchGuiProtocol.le32(4 or (width shl 10) or (height shl 21))

        val out = java.io.ByteArrayOutputStream()
        out.write(head)
        out.write(e1)
        out.write(ByteArray(configLength) { 0xAA.toByte() })
        out.write(imageHead(mainWidth, mainHeight))
        out.write(ByteArray(mainWidth * mainHeight * 2) { 0x01 })
        if (pictureCount > 1) {
            out.write(imageHead(previewWidth, previewHeight))
            out.write(ByteArray(previewWidth * previewHeight * 2) { 0x02 })
        }
        return out.toByteArray()
    }

    private fun writeLe16(data: ByteArray, offset: Int, value: Int) {
        data[offset] = (value and 0xFF).toByte()
        data[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    @Test
    fun `parses header, info block and images`() {
        val bytes = buildTemplate()
        val template = WatchTemplate.parse(bytes)

        assertEquals(1, template.type)
        assertEquals(1, template.style)
        assertEquals(320, template.maxSizeKb)
        assertEquals(2, template.pictureCount)
        assertEquals(8, template.screenWidth)
        assertEquals(10, template.screenHeight)

        assertEquals(2, template.images.size)
        assertEquals(4, template.mainImage.width)
        assertEquals(4, template.mainImage.height)
        assertEquals(4, template.mainImage.format)
        assertEquals(4 * 4 * 2, template.mainImage.dataLength)

        assertEquals(2, template.previewImage!!.width)
        assertEquals(2, template.previewImage!!.height)
        assertEquals(2 * 2 * 2, template.previewImage!!.dataLength)
    }

    @Test
    fun `patch replaces both images and keeps the file size`() {
        val bytes = buildTemplate()
        val template = WatchTemplate.parse(bytes)
        val main = ByteArray(template.mainImage.dataLength) { 0x11 }
        val preview = ByteArray(template.previewImage!!.dataLength) { 0x22 }

        val patched = template.patch(main, preview)

        assertEquals(bytes.size, patched.size)
        assertArrayEquals(
            main,
            patched.copyOfRange(
                template.mainImage.dataOffset,
                template.mainImage.dataOffset + main.size,
            ),
        )
        assertArrayEquals(
            preview,
            patched.copyOfRange(
                template.previewImage!!.dataOffset,
                template.previewImage!!.dataOffset + preview.size,
            ),
        )
    }

    @Test
    fun `patch updates style and colour without touching the type`() {
        val template = WatchTemplate.parse(buildTemplate(type = 1, style = 1))
        val patched = template.patch(
            main = ByteArray(template.mainImage.dataLength),
            preview = ByteArray(template.previewImage!!.dataLength),
            style = 7,
            color = 0x00AABBCC,
        )

        val first = TouchGuiProtocol.readLe32(patched, 4)
        assertEquals(1, first and 0x07)
        assertEquals(7, (first ushr 3) and 0x0F)
        assertEquals(320, (first ushr 7) and 0x1FFFFF)

        // E1 starts at file offset 4; bytes 4..7 inside it are ARGB.
        assertEquals(0x00, patched[8].toInt() and 0xFF)
        assertEquals(0xAA, patched[9].toInt() and 0xFF)
        assertEquals(0xBB, patched[10].toInt() and 0xFF)
        assertEquals(0xCC, patched[11].toInt() and 0xFF)

        // The time and date records inside the config blob carry their own
        // colours, stored as 00 RR GG BB relative to configOffset (152).
        for (label in intArrayOf(36, 104)) {
            val o = 152 + label
            assertEquals(0x00, patched[o].toInt() and 0xFF)
            assertEquals(0xAA, patched[o + 1].toInt() and 0xFF)
            assertEquals(0xBB, patched[o + 2].toInt() and 0xFF)
            assertEquals(0xCC, patched[o + 3].toInt() and 0xFF)
        }
    }

    @Test
    fun `patch shifts the time and date label positions`() {
        val template = WatchTemplate.parse(buildTemplate())
        val patched = template.patch(
            main = ByteArray(template.mainImage.dataLength),
            preview = ByteArray(template.previewImage!!.dataLength),
            clockOffsetX = 10,
            clockOffsetY = -20,
        )

        // The builder fills the config with 0xAA, so each 8.8 fixed-point
        // coordinate starts at 0xAAAA / 256 = 170.664 px.
        val original = 0xAAAA
        val expectedY = original - 20 * 256
        val expectedX = original + 10 * 256
        for (record in intArrayOf(16, 84)) {
            val base = 152 + record
            assertEquals(expectedY, TouchGuiProtocol.readLe16(patched, base + 24))
            assertEquals(expectedX, TouchGuiProtocol.readLe16(patched, base + 26))
        }
    }

    @Test
    fun `patch refreshes the image end offset`() {
        val template = WatchTemplate.parse(buildTemplate())
        val patched = template.patch(
            main = ByteArray(template.mainImage.dataLength),
            preview = ByteArray(template.previewImage!!.dataLength),
        )
        val imagesEnd = 152 + template.configLength + template.images.sumOf { it.entrySize }
        assertEquals(patched.size, imagesEnd)
        assertEquals(imagesEnd, TouchGuiProtocol.readLe32(patched, 4 + 68))
    }

    @Test
    fun `single image template needs no preview`() {
        val template = WatchTemplate.parse(buildTemplate(pictureCount = 1))
        assertEquals(1, template.images.size)
        val patched = template.patch(ByteArray(template.mainImage.dataLength) { 0x7F })
        assertEquals(template.mainImage.dataLength, patched.size - template.mainImage.dataOffset)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `wrong sized image is rejected`() {
        val template = WatchTemplate.parse(buildTemplate())
        template.patch(ByteArray(3))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `truncated template is rejected`() {
        WatchTemplate.parse(ByteArray(20))
    }

    @Test
    fun `rgb565 encoding is little endian`() {
        val red = Rgb565.encode(intArrayOf(0xFFFF0000.toInt()), 1, 1)
        assertArrayEquals(byteArrayOf(0x00, 0xF8.toByte()), red)

        val green = Rgb565.encode(intArrayOf(0xFF00FF00.toInt()), 1, 1)
        assertArrayEquals(byteArrayOf(0xE0.toByte(), 0x07), green)

        val blue = Rgb565.encode(intArrayOf(0xFF0000FF.toInt()), 1, 1)
        assertArrayEquals(byteArrayOf(0x1F, 0x00), blue)
    }

    @Test
    fun `rgb565 decode round trips primary colours`() {
        val colours = intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt())
        val encoded = Rgb565.encode(colours, 3, 1)
        val decoded = Rgb565.decode(encoded, 0, 3)
        assertArrayEquals(colours, decoded)
        assertTrue((decoded[0] ushr 16 and 0xFF) > 240)
    }
}