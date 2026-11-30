package com.openboat.app.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class OtaMessagesTest {

    @Test
    fun `start request encodes fields in order and omits defaults`() {
        val start = OtaStart(
            type = OtaRequestType.USER_WF,
            totalSize = 100,
            currentSize = 100,
            crc = 0x29B1,
            resAddr = 0x0600A000,
            waitBytes = 2048,
            popUpInterface = 1,
            isTestMode = 1,
        )
        val expected = byteArrayOf(
            0x08, 0x07,                                           // field 1: user_wf
            0x18, 0x64,                                           // field 3: total_size 100
            0x20, 0x64,                                           // field 4: current_size 100
            0x28, 0xB1.toByte(), 0x53,                            // field 5: crc 0x29B1
            0x30, 0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x30, // field 6: res_addr
            0x38, 0x80.toByte(), 0x10,                            // field 7: wait_bytes 2048
            0x40, 0x01,                                           // field 8: pop_up_interface
            0x48, 0x01,                                           // field 9: is_test_mode
        )
        assertArrayEquals(expected, start.encode())
    }

    @Test
    fun `status parse defaults to accept with zero bytes`() {
        val message = OtaStatusMessage.parse(ByteArray(0))
        assertEquals(OtaStatus.ACCEPT, message.status)
        assertEquals(0, message.receiveBytes)
        assertEquals(0, message.requestId)
    }

    @Test
    fun `status parse reads receive bytes`() {
        val message = OtaStatusMessage.parse(byteArrayOf(0x18, 0x80.toByte(), 0x10))
        assertEquals(OtaStatus.ACCEPT, message.status)
        assertEquals(2048, message.receiveBytes)
    }

    @Test
    fun `status round trips all fields`() {
        val original = OtaStatusMessage(
            requestId = 5,
            status = OtaStatus.PROCEED,
            receiveBytes = 4096,
            hisJsonReqId = byteArrayOf(1, 0, 2, 0),
        )
        val parsed = OtaStatusMessage.parse(original.encode())
        assertEquals(original, parsed)
        assertArrayEquals(byteArrayOf(1, 0, 2, 0), parsed.hisJsonReqId)
    }
}