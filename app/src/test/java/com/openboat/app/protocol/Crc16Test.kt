package com.openboat.app.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

class Crc16Test {

    @Test
    fun `matches CCITT-FALSE reference vector`() {
        val data = "123456789".toByteArray(Charsets.US_ASCII)
        // Canonical CRC-16/CCITT-FALSE check value.
        assertEquals(0x29B1, Crc16.value(data))
        // The SDK returns the unmasked intermediate; low 16 bits are the CRC.
        assertEquals(0x021829B1, Crc16.raw(data))
        assertEquals(0x29B1, Crc16.raw(data) and 0xFFFF)
    }

    @Test
    fun `empty input returns init value`() {
        assertEquals(0xFFFF, Crc16.value(ByteArray(0)))
        assertEquals(0xFFFF, Crc16.raw(ByteArray(0)))
    }

    @Test
    fun `skip4 ignores the four byte resource header`() {
        val file = byteArrayOf(0, 0, 0xA0.toByte(), 6) + "123456789".toByteArray(Charsets.US_ASCII)
        assertEquals(0x29B1, Crc16.value(file, file.size, skip4 = true))
    }
}