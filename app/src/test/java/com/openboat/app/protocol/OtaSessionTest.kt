package com.openboat.app.protocol

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

class OtaSessionTest {

    private class SimulatedWatch(private val contentSize: Int) : OtaTransport {
        val commands = ArrayList<ByteArray>()
        val received = ByteArrayOutputStream()

        override suspend fun sendCommand(frame: ByteArray) {
            commands.add(frame)
        }

        override suspend fun sendData(bytes: ByteArray) {
            received.write(bytes)
        }

        override suspend fun receiveFrame(): ByteArray {
            val got = received.size()
            val status = if (got < contentSize) {
                OtaStatusMessage(status = OtaStatus.ACCEPT, receiveBytes = got)
            } else {
                OtaStatusMessage(status = OtaStatus.COMPLETE, receiveBytes = got)
            }
            return ApexFrame.encode(OtaCmd.STATUS, status.encode())
        }
    }

    @Test
    fun `streams every content byte and completes`() = runBlocking {
        val content = ByteArray(5000) { (it and 0xFF).toByte() }
        val face = byteArrayOf(0, 0, 0xA0.toByte(), 6) + content
        val watch = SimulatedWatch(content.size)

        val result = OtaSession(watch).upload(face)

        assertEquals(OtaResult.Success, result)
        assertArrayEquals(content, watch.received.toByteArray())
        assertEquals(1, watch.commands.size)
        assertEquals(OtaCmd.START, ApexFrame.decode(watch.commands[0])!!.cmd)
    }

    @Test
    fun `start request carries size crc and resource address`() = runBlocking {
        val content = ByteArray(3000) { ((it * 7) and 0xFF).toByte() }
        val face = byteArrayOf(0, 0, 0xA0.toByte(), 6) + content
        val watch = SimulatedWatch(content.size)

        OtaSession(watch).upload(face)

        val start = ApexFrame.decode(watch.commands[0])!!
        var type = 0L
        var total = 0L
        var current = 0L
        var crc = 0L
        var res = 0L
        val reader = ProtoReader(start.payload)
        while (reader.hasMore()) {
            val tag = reader.readTag()
            val field = tag ushr 3
            val wire = tag and 0x7
            when (field) {
                1 -> type = reader.readVarint()
                3 -> total = reader.readVarint()
                4 -> current = reader.readVarint()
                5 -> crc = reader.readVarint()
                6 -> res = reader.readVarint()
                7 -> reader.readVarint()
                8 -> reader.readVarint()
                9 -> reader.readVarint()
                else -> reader.skip(wire)
            }
        }
        assertEquals(7L, type) // user_wf
        assertEquals(content.size.toLong(), total)
        assertEquals(content.size.toLong(), current)
        assertEquals(Crc16.raw(face, face.size, skip4 = true).toLong(), crc)
        assertEquals(0x0600A000L, res)
    }

    @Test
    fun `rejection is reported`() = runBlocking {
        val transport = object : OtaTransport {
            override suspend fun sendCommand(frame: ByteArray) {}
            override suspend fun sendData(bytes: ByteArray) {}
            override suspend fun receiveFrame(): ByteArray =
                ApexFrame.encode(OtaCmd.STATUS, OtaStatusMessage(status = OtaStatus.REJECT).encode())
        }
        val face = byteArrayOf(0, 0, 0, 0) + ByteArray(16)
        val result = OtaSession(transport, roundTimeoutMs = 1000).upload(face)
        assertEquals(OtaResult.Rejected(OtaStatus.REJECT), result)
    }

    @Test
    fun `crc error is reported`() = runBlocking {
        val transport = object : OtaTransport {
            override suspend fun sendCommand(frame: ByteArray) {}
            override suspend fun sendData(bytes: ByteArray) {}
            override suspend fun receiveFrame(): ByteArray =
                ApexFrame.encode(OtaCmd.STATUS, OtaStatusMessage(status = OtaStatus.CRC_ERROR).encode())
        }
        val face = byteArrayOf(0, 0, 0, 0) + ByteArray(16)
        val result = OtaSession(transport, roundTimeoutMs = 1000).upload(face)
        assertEquals(OtaResult.Failed("watch reported a CRC error"), result)
    }
}