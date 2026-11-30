package com.openboat.app.protocol

import java.io.ByteArrayOutputStream

/**
 * Minimal protobuf v3 encoder.
 *
 * Mirrors the behaviour of generated Java messages used by the Apex SDK:
 * scalar fields with their default value (0) and empty strings/bytes are
 * omitted from the wire format.
 */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun uint32(field: Int, value: Long): ProtoWriter {
        if (value != 0L) {
            writeTag(field, WIRE_VARINT)
            writeVarint(value)
        }
        return this
    }

    fun uint32(field: Int, value: Int): ProtoWriter = uint32(field, value.toLong())

    /** enum fields are encoded exactly like uint32 and omitted when 0. */
    fun enumValue(field: Int, value: Int): ProtoWriter = uint32(field, value)

    fun string(field: Int, value: String): ProtoWriter {
        if (value.isNotEmpty()) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            writeTag(field, WIRE_LEN)
            writeVarint(bytes.size.toLong())
            out.write(bytes, 0, bytes.size)
        }
        return this
    }

    fun bytes(field: Int, value: ByteArray): ProtoWriter {
        if (value.isNotEmpty()) {
            writeTag(field, WIRE_LEN)
            writeVarint(value.size.toLong())
            out.write(value, 0, value.size)
        }
        return this
    }

    fun build(): ByteArray = out.toByteArray()

    private fun writeTag(field: Int, wire: Int) {
        writeVarint(((field shl 3) or wire).toLong())
    }

    private fun writeVarint(value0: Long) {
        var value = value0
        while (value and 0x7FL.inv() != 0L) {
            out.write(((value and 0x7F) or 0x80).toInt() and 0xFF)
            value = value ushr 7
        }
        out.write((value and 0x7F).toInt() and 0xFF)
    }

    companion object {
        const val WIRE_VARINT = 0
        const val WIRE_LEN = 2
    }
}

/** Minimal protobuf reader for the small messages exchanged during OTA. */
class ProtoReader(private val data: ByteArray) {
    private var pos = 0

    fun hasMore(): Boolean = pos < data.size

    /** Reads the next tag, or returns 0 at end-of-message. */
    fun readTag(): Int = if (pos >= data.size) 0 else readVarint().toInt()

    fun readVarint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            if (pos >= data.size) throw IllegalArgumentException("truncated varint")
            val b = data[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) break
            shift += 7
            if (shift > 63) throw IllegalArgumentException("varint too long")
        }
        return result
    }

    fun readLengthDelimited(): ByteArray {
        val len = readVarint().toInt()
        if (len < 0 || pos + len > data.size) throw IllegalArgumentException("truncated field")
        val result = data.copyOfRange(pos, pos + len)
        pos += len
        return result
    }

    fun skip(wireType: Int) {
        when (wireType) {
            WIRE_VARINT -> readVarint()
            WIRE_LEN -> readLengthDelimited()
            WIRE_FIXED64 -> pos += 8
            WIRE_FIXED32 -> pos += 4
            else -> throw IllegalArgumentException("unsupported wire type $wireType")
        }
    }

    companion object {
        const val WIRE_VARINT = 0
        const val WIRE_FIXED64 = 1
        const val WIRE_LEN = 2
        const val WIRE_FIXED32 = 5
    }
}