package com.openboat.app.protocol

/** OTA command opcodes carried on the framed `0x9901` channel. */
object OtaCmd {
    /** watch -> phone: OTA status (protobuf). */
    const val STATUS = 9000

    /** phone -> watch: OTA start request (protobuf). */
    const val START = 9001
}

/** `OtaRequestType` enum (field 1 of the start request). */
enum class OtaRequestType(val id: Int) {
    APOLLO(0),
    STM32(1),
    RES(2),
    TP(3),
    HR(4),
    GPS(5),
    AGPS(6),
    USER_WF(7),
    HIS_RES_JSON(8),
    HIS_RES(9);

    companion object {
        fun fromId(id: Int): OtaRequestType? = entries.firstOrNull { it.id == id }
    }
}

/** `OtaStatus` enum (field 2 of the status message). */
enum class OtaStatus(val id: Int) {
    ACCEPT(0),
    REJECT(1),
    REJECT_VERSION_ERROR(2),
    PROCEED(3),
    CRC_ERROR(4),
    COMPLETE(5),
    HIS_JSON_REQ(6);

    companion object {
        fun fromId(id: Int): OtaStatus? = entries.firstOrNull { it.id == id }
    }
}

/**
 * OTA start request (cmd `9001`), matching `eastTry.eastChar.eastDo`.
 *
 * Only non-default fields are emitted, exactly like the generated protobuf
 * code in the vendor SDK.
 */
data class OtaStart(
    val type: OtaRequestType,
    val version: String = "",
    val totalSize: Long,
    val currentSize: Long,
    val crc: Long,
    val resAddr: Long,
    val waitBytes: Long = 2048,
    val popUpInterface: Int = 1,
    val isTestMode: Int = 1,
    val customDialStyle: Int = 0,
    val hisResId: Int = 0,
    val hisFileNum: Int = 0,
) {
    fun encode(): ByteArray = ProtoWriter()
        .enumValue(1, type.id)
        .string(2, version)
        .uint32(3, totalSize)
        .uint32(4, currentSize)
        .uint32(5, crc)
        .uint32(6, resAddr)
        .uint32(7, waitBytes)
        .uint32(8, popUpInterface)
        .uint32(9, isTestMode)
        .uint32(10, customDialStyle)
        .uint32(11, hisResId)
        .uint32(12, hisFileNum)
        .build()
}

/**
 * OTA status message (cmd `9000`), matching `eastTry.eastChar.eastIf`.
 *
 * `status` defaults to [OtaStatus.ACCEPT] when field 2 is absent, matching
 * proto3 semantics.
 */
data class OtaStatusMessage(
    val requestId: Int = 0,
    val status: OtaStatus = OtaStatus.ACCEPT,
    val receiveBytes: Int = 0,
    val hisJsonReqId: ByteArray = ByteArray(0),
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is OtaStatusMessage) return false
        return requestId == other.requestId &&
            status == other.status &&
            receiveBytes == other.receiveBytes &&
            hisJsonReqId.contentEquals(other.hisJsonReqId)
    }

    override fun hashCode(): Int {
        var result = requestId
        result = 31 * result + status.hashCode()
        result = 31 * result + receiveBytes
        result = 31 * result + hisJsonReqId.contentHashCode()
        return result
    }

    /** Encodes the message; useful for tests and watch simulators. */
    fun encode(): ByteArray = ProtoWriter()
        .uint32(1, requestId)
        .enumValue(2, status.id)
        .uint32(3, receiveBytes)
        .bytes(4, hisJsonReqId)
        .build()

    companion object {
        fun parse(payload: ByteArray): OtaStatusMessage {
            var requestId = 0
            var statusId = 0
            var receiveBytes = 0
            var hisJson = ByteArray(0)
            val reader = ProtoReader(payload)
            while (reader.hasMore()) {
                val tag = reader.readTag()
                if (tag == 0) break
                val field = tag ushr 3
                val wire = tag and 0x7
                when (field) {
                    1 -> requestId = reader.readVarint().toInt()
                    2 -> statusId = reader.readVarint().toInt()
                    3 -> receiveBytes = reader.readVarint().toInt()
                    4 -> hisJson = reader.readLengthDelimited()
                    else -> reader.skip(wire)
                }
            }
            return OtaStatusMessage(
                requestId = requestId,
                status = OtaStatus.fromId(statusId) ?: OtaStatus.ACCEPT,
                receiveBytes = receiveBytes,
                hisJsonReqId = hisJson,
            )
        }
    }
}

/** Little-endian helpers used by the OTA/dial formats. */
object Le {
    fun u32(bytes: ByteArray, offset: Int = 0): Long {
        return (bytes[offset].toLong() and 0xFF) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 24)
    }
}