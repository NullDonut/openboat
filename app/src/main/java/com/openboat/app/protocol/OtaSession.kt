package com.openboat.app.protocol

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

/**
 * Byte-level transport used by [OtaSession]. Implemented on Android by
 * `ApexBleTransport`, and by a fake in unit tests.
 */
interface OtaTransport {
    /** Sends an already-framed command on the OTA command channel (`0x9901`). */
    suspend fun sendCommand(frame: ByteArray)

    /** Sends raw watch-face bytes on the OTA data channel (`0x9902`). */
    suspend fun sendData(bytes: ByteArray)

    /** Suspends until the next complete frame arrives on `0x9901`. */
    suspend fun receiveFrame(): ByteArray
}

sealed interface OtaResult {
    /** The watch reported `complete`. */
    data object Success : OtaResult()

    /** The watch actively refused the transfer. */
    data class Rejected(val status: OtaStatus) : OtaResult()

    /** The transfer failed for another reason (CRC, timeout, protocol). */
    data class Failed(val message: String) : OtaResult()
}

/**
 * Drives the `user_wf` OTA upload described in `docs/PROTOCOL-APEX.md` §4.
 *
 * The phone sends the framed start request, then repeatedly answers each
 * `9000` status message by streaming the next window of content (raw, on the
 * data channel) until the watch reports `complete`.
 */
class OtaSession(
    private val transport: OtaTransport,
    private val roundTimeoutMs: Long = 15_000,
    private val windowSize: Int = 2048,
) {

    suspend fun upload(face: ByteArray, onProgress: (Int) -> Unit = {}): OtaResult {
        if (face.size <= 4) return OtaResult.Failed("watch-face file is too small")

        val content = face.copyOfRange(4, face.size)
        val total = content.size
        val crc = Crc16.raw(face, face.size, skip4 = true).toLong()
        val resAddr = Le.u32(face, 0)

        val start = OtaStart(
            type = OtaRequestType.USER_WF,
            totalSize = total.toLong(),
            currentSize = total.toLong(),
            crc = crc,
            resAddr = resAddr,
            waitBytes = windowSize.toLong(),
            popUpInterface = 1,
            isTestMode = 1,
        )
        transport.sendCommand(ApexFrame.encode(OtaCmd.START, start.encode()))
        onProgress(0)

        var rounds = 0
        while (true) {
            if (++rounds > MAX_ROUNDS) {
                return OtaResult.Failed("too many status messages")
            }

            val raw = try {
                withTimeout(roundTimeoutMs) { transport.receiveFrame() }
            } catch (e: TimeoutCancellationException) {
                return OtaResult.Failed("timed out waiting for the watch")
            }

            val frame = ApexFrame.decode(raw) ?: continue
            if (frame.cmd != OtaCmd.STATUS) continue
            val status = OtaStatusMessage.parse(frame.payload)
            val offset = status.receiveBytes.coerceIn(0, total)

            when (status.status) {
                OtaStatus.ACCEPT, OtaStatus.PROCEED -> {
                    reportProgress(offset, total, onProgress)
                    if (offset < total) {
                        val end = minOf(offset + windowSize, total)
                        transport.sendData(content.copyOfRange(offset, end))
                    }
                }

                OtaStatus.COMPLETE -> {
                    onProgress(100)
                    return OtaResult.Success
                }

                OtaStatus.CRC_ERROR -> return OtaResult.Failed("watch reported a CRC error")
                OtaStatus.REJECT -> return OtaResult.Rejected(status.status)
                OtaStatus.REJECT_VERSION_ERROR -> return OtaResult.Rejected(status.status)
                OtaStatus.HIS_JSON_REQ -> return OtaResult.Failed("unexpected JSON metadata request")
            }
        }
    }

    private fun reportProgress(offset: Int, total: Int, onProgress: (Int) -> Unit) {
        val percent = if (total <= 0) 100 else (offset.toLong() * 100 / total).toInt()
        onProgress(percent.coerceIn(0, 100))
    }

    private companion object {
        const val MAX_ROUNDS = 100_000
    }
}