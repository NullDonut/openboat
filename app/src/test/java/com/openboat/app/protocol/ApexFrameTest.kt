package com.openboat.app.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ApexFrameTest {

    @Test
    fun `encodes the exact wire layout`() {
        val payload = byteArrayOf(0x10, 0x20, 0x30)
        val frame = ApexCodec.encode(9000, payload)

        assertEquals(9, frame.size) // 6 overhead + 3 payload
        assertEquals(0xEA, frame[0].toInt() and 0xFF)
        val len = (frame[1].toInt() and 0xFF) or ((frame[2].toInt() and 0xFF) shl 8)
        assertEquals(2 + payload.size, len)
        assertEquals(9000, (frame[3].toInt() and 0xFF) or ((frame[4].toInt() and 0xFF) shl 8))
        assertEquals(0xEF, frame[frame.size - 1].toInt() and 0xFF)
        assertArrayEquals(payload, frame.copyOfRange(5, frame.size - 1))
        assertTrue(ApexCodec.isComplete(frame))
    }

    @Test
    fun `round trips command and payload`() {
        val frame = ApexCodec.encode(9001, byteArrayOf(1, 2, 3, 4))
        val decoded = ApexCodec.decode(frame)!!
        assertEquals(9001, decoded.cmd)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), decoded.payload)
    }

    @Test
    fun `reassembler handles split and batched frames`() {
        val a = ApexCodec.encode(9000, byteArrayOf(1))
        val b = ApexCodec.encode(9001, byteArrayOf(2, 3))
        val all = a + b
        val reassembler = FrameReassembler()

        assertTrue(reassembler.feed(all.copyOfRange(0, 3)).isEmpty())
        val rest = reassembler.feed(all.copyOfRange(3, all.size))
        assertEquals(2, rest.size)
        assertEquals(9000, ApexCodec.decode(rest[0])!!.cmd)
        assertEquals(9001, ApexCodec.decode(rest[1])!!.cmd)
    }

    @Test
    fun `reassembler resynchronises past garbage`() {
        val reassembler = FrameReassembler()
        val frame = ApexCodec.encode(9000, byteArrayOf(7))
        val got = reassembler.feed(byteArrayOf(0, 1, 2) + frame)
        assertEquals(1, got.size)
        assertEquals(9000, ApexCodec.decode(got[0])!!.cmd)
    }
}