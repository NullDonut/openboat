package com.openboat.app.protocol

/** A decoded Apex command frame (`cmd` + protobuf/binary payload). */
data class ApexFrame(val cmd: Int, val payload: ByteArray) {
    // data class with ByteArray needs manual equals/hashCode for correctness.
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ApexFrame) return false
        return cmd == other.cmd && payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int = 31 * cmd + payload.contentHashCode()
}

/**
 * Codec for the length-prefixed frames used on the framed Apex channels
 * (`8801`, `8802`, `8803`, `9901`).
 *
 * Layout:
 * ```
 * +------+---------+---------+---------+---------+--------+-----+
 * | 0xEA | len LE  | len LE  | cmd LE  | cmd LE  | data.. | 0xEF|
 * +------+---------+---------+---------+---------+--------+-----+
 * ```
 * `len = 2 + data.size` (command bytes + payload), so a complete frame is
 * `4 + len` bytes. Recovered from `eastInt.eastFor.eastDo` and validated by
 * `com.apex.bluetooth.core_utils.eastIf.eastIf` (`len == frame.length - 4`).
 */
object ApexCodec {
    const val START = 0xEA
    const val END = 0xEF

    /** start(1) + len(2) + cmd(2) + end(1) */
    const val OVERHEAD = 6

    fun encode(cmd: Int, payload: ByteArray): ByteArray {
        val len = 2 + payload.size
        val frame = ByteArray(OVERHEAD + payload.size)
        frame[0] = START.toByte()
        frame[1] = (len and 0xFF).toByte()
        frame[2] = ((len ushr 8) and 0xFF).toByte()
        frame[3] = (cmd and 0xFF).toByte()
        frame[4] = ((cmd ushr 8) and 0xFF).toByte()
        System.arraycopy(payload, 0, frame, 5, payload.size)
        frame[frame.size - 1] = END.toByte()
        return frame
    }

    /** True when [data] is a single, complete, well-formed frame. */
    fun isComplete(data: ByteArray): Boolean {
        if (data.size < OVERHEAD) return false
        if (data[0].toInt() and 0xFF != START) return false
        if (data[data.size - 1].toInt() and 0xFF != END) return false
        val len = (data[1].toInt() and 0xFF) or ((data[2].toInt() and 0xFF) shl 8)
        return len == data.size - 4
    }

    /** Decodes a single complete frame, or null when malformed. */
    fun decode(data: ByteArray): ApexFrame? {
        if (!isComplete(data)) return null
        val cmd = (data[3].toInt() and 0xFF) or ((data[4].toInt() and 0xFF) shl 8)
        val payload = data.copyOfRange(5, data.size - 1)
        return ApexFrame(cmd, payload)
    }

    fun decodeCmd(payload: ByteArray): Int =
        (payload[0].toInt() and 0xFF) or ((payload[1].toInt() and 0xFF) shl 8)
}

/**
 * Reassembles frames that may be split across, or concatenated within, BLE
 * notifications. Bytes that do not belong to a valid frame are discarded
 * (matching the tolerant behaviour of the vendor SDK).
 */
class FrameReassembler {
    private val buffer = ArrayList<Byte>(512)

    /** Feeds raw notification bytes and returns every complete frame found. */
    fun feed(data: ByteArray): List<ByteArray> {
        for (b in data) buffer.add(b)
        val frames = ArrayList<ByteArray>()

        while (true) {
            // Drop leading bytes until a plausible start-of-frame.
            while (buffer.isNotEmpty() && (buffer[0].toInt() and 0xFF) != ApexCodec.START) {
                buffer.removeAt(0)
            }
            if (buffer.size < 4) break
            val len = (buffer[1].toInt() and 0xFF) or ((buffer[2].toInt() and 0xFF) shl 8)
            val total = 4 + len
            if (total < ApexCodec.OVERHEAD) {
                // Invalid length; resynchronise by dropping this start byte.
                buffer.removeAt(0)
                continue
            }
            if (buffer.size < total) break
            if ((buffer[total - 1].toInt() and 0xFF) != ApexCodec.END) {
                // Not a real frame boundary; resynchronise.
                buffer.removeAt(0)
                continue
            }
            val frame = ByteArray(total)
            for (i in 0 until total) frame[i] = buffer[i]
            repeat(total) { buffer.removeAt(0) }
            frames.add(frame)
        }
        return frames
    }

    fun reset() = buffer.clear()
}