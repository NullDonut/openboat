package com.openboat.app.protocol

/**
 * CRC used by the Apex OTA start request.
 *
 * The vendor SDK implements CRC-16/CCITT-FALSE (poly 0x1021, init 0xFFFF) but
 * returns an un-masked intermediate int. Only the low 16 bits are the real
 * CRC. We replicate the exact integer sequence for byte-for-byte compatibility.
 *
 * Recovered from `com.apex.bluetooth.core_utils.eastDo.eastDo`.
 */
object Crc16 {

    /** Exact SDK behaviour. */
    fun raw(data: ByteArray, length: Int = data.size, skip4: Boolean = false): Int {
        var crc = 0xFFFF
        var i = if (skip4) 4 else 0
        while (i < length) {
            val c = crc and 0xFFFF
            var t = (((c shl 8) or (c ushr 8)) xor (data[i].toInt() and 0xFF))
            t = t xor ((t and 0xFF) ushr 4)
            t = t xor ((t and 0xFFFF) shl 12)
            t = t xor ((t and 0xFF) shl 5)
            crc = t
            i++
        }
        return crc
    }

    /** Low 16 bits: the canonical CRC-16/CCITT-FALSE value. */
    fun value(data: ByteArray, length: Int = data.size, skip4: Boolean = false): Int =
        raw(data, length, skip4) and 0xFFFF
}