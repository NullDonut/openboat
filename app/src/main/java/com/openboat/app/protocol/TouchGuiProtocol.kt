package com.openboat.app.protocol

import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/**
 * Wire format for the TouchGUI SDK family (`com.touchgui.sdk`), used by the
 * boAt Wave Magma and several other TouchElx models.
 *
 * Every packet is `[command, subCommand, ...payload]`. Multi-byte integers are
 * little-endian. Commands use channel 2 (`0x27f1`) and file transfer uses
 * channel 1 (`0x27f6`); the transport handles the GATT details.
 *
 * This object is pure JVM so the builders and parsers can be unit tested.
 */
object TouchGuiProtocol {

    const val CMD_DEVICE_INFO = 0x02
    const val CMD_FILE = 0xD1
    const val CMD_DIAL = 0x03
    const val CMD_DIAL_LIST = 0x0E

    const val SUB_DEVICE_INFO = 0x01
    const val SUB_INIT_LEGACY = 0x02
    const val SUB_INIT_MODERN = 0x09
    const val SUB_DIAL_INSTALL = 0xE4
    const val SUB_DIAL_APPLY = 0xE6
    const val SUB_DIAL_LIST = 0x02
    const val SUB_DIAL_SET = 0x01

    const val SUB_FILE_START = 0x01
    const val SUB_FILE_DATA = 0x02
    const val SUB_FILE_END = 0x03
    const val SUB_FILE_RESUME = 0x04
    const val SUB_FILE_BATCH = 0x05
    const val SUB_FILE_TOTAL = 0x07

    /** File type assigned by the SDK to `cfg_res.watch`. */
    const val FILE_TYPE_DIAL = 19

    const val INSTALL_START = 1
    const val INSTALL_DELETE = 2
    const val INSTALL_FINISH = 3
    const val INSTALL_REPLACE = 4

    /** Dial type used by the photo-dial builder (`TGDialOptions.photoDial()`). */
    const val DIAL_TYPE_PHOTO = 1

    /** Dial type used by the cloud/scene builder (`cloudDial()`, `new C0338n1(0)`). */
    const val DIAL_TYPE_CLOUD = 0

    /** Device info block returned by `0x02/0x01`. */
    data class DeviceInfo(
        val id: Int,
        val versionCode: Int,
        val runMode: Int,
        val batteryStatus: Int,
        val energy: Int,
        val pairFlag: Int,
        val rebootFlag: Int,
        val hasDetailVersion: Boolean,
        val bindConfirm: Int,
        val platform: Int,
        val resFlag: Int,
        val protocolVersion: Int,
        val btStatus: Int,
        val shape: Int,
        val screenWidth: Int,
        val screenHeight: Int,
        val cornerRadius: Int,
    )

    data class DialEntry(val id: Int, val flag: Int, val name: String? = null)

    /** Response to a file-transfer data packet. */
    data class FileResponse(val status: Int, val checksum: Int, val offset: Int)

    // ------------------------------------------------------------- builders

    fun frame(command: Int, subCommand: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val out = ByteArray(payload.size + 2)
        out[0] = command.toByte()
        out[1] = subCommand.toByte()
        payload.copyInto(out, 2)
        return out
    }

    fun buildDeviceInfoRequest(): ByteArray = byteArrayOf(CMD_DEVICE_INFO.toByte(), SUB_DEVICE_INFO.toByte())

    /**
     * Starts the session handshake. Watches reporting protocol version 777 or
     * newer use the extended `0x02/0x09` variant.
     */
    fun buildInit(protocolVersion: Int): ByteArray {
        val sub = if (protocolVersion >= 777) SUB_INIT_MODERN else SUB_INIT_LEGACY
        return frame(CMD_DEVICE_INFO, sub)
    }

    /** Pairing/bind acknowledgement, sent only when the watch is already paired. */
    fun buildBind(): ByteArray = byteArrayOf(0x04, 0x01, 0xF3.toByte(), 0x00, 0x00, 0x00)

    fun buildDialListRequest(): ByteArray = frame(CMD_DIAL_LIST, SUB_DIAL_LIST)

    fun buildApplyDial(dialId: Int): ByteArray = frame(CMD_DIAL, SUB_DIAL_APPLY, le32(dialId))

    fun buildSetDials(dials: List<DialEntry>): ByteArray {
        val payload = ByteArrayOutputStream()
        payload.write(dials.size and 0xFF)
        for (dial in dials) {
            payload.write(le32(dial.id))
            payload.write(dial.flag and 0xFF)
        }
        return frame(CMD_DIAL_LIST, SUB_DIAL_SET, payload.toByteArray())
    }

    /**
     * Builds `0x03/0xE4`, which begins, replaces, deletes or finalises a dial.
     *
     * When [dialType] is non-null and [protocolVersion] is known the SDK appends
     * the dial metadata block (type byte, file size, replaced id, optional
     * name). Photo dials use [DIAL_TYPE_PHOTO].
     */
    fun buildInstallDial(
        mode: Int,
        dialId: Int,
        dialType: Int? = null,
        fileLength: Int = 0,
        replacedDialId: Int = 0,
        name: String? = null,
        protocolVersion: Int = 0,
    ): ByteArray {
        val payload = ByteArrayOutputStream()
        payload.write(mode and 0xFF)
        payload.write(le32(dialId))
        if (dialType != null && protocolVersion > 0) {
            payload.write(dialTypeByte(dialType, protocolVersion))
            payload.write(le32(fileLength))
            payload.write(le32(replacedDialId))
            val bytes = name?.toByteArray(Charsets.UTF_8)
            if (bytes != null && bytes.isNotEmpty()) {
                val clipped = if (bytes.size > 24) bytes.copyOf(24) else bytes
                payload.write(clipped.size)
                payload.write(clipped)
            }
        }
        return frame(CMD_DIAL, SUB_DIAL_INSTALL, payload.toByteArray())
    }

    fun buildFileStart(type: Int, size: Long, name: String): ByteArray {
        val payload = ByteArrayOutputStream()
        payload.write(type and 0xFF)
        payload.write(le32(size.toInt()))
        payload.write(0x00)
        payload.write(name.toByteArray(Charsets.UTF_8))
        return frame(CMD_FILE, SUB_FILE_START, payload.toByteArray())
    }

    fun buildFileBatchRequest(batch: Int = 10): ByteArray =
        frame(CMD_FILE, SUB_FILE_BATCH, byteArrayOf(batch.coerceIn(1, 255).toByte()))

    /** `0xD1/0x04`: asks the watch to resume at [offset] after a broken transfer. */
    fun buildFileResume(checksum: Int, offset: Int): ByteArray {
        val payload = ByteArray(8)
        le32(checksum).copyInto(payload, 0)
        le32(offset).copyInto(payload, 4)
        return frame(CMD_FILE, SUB_FILE_RESUME, payload)
    }

    fun buildFileData(chunk: ByteArray): ByteArray {
        val out = ByteArray(chunk.size + 3)
        out[0] = CMD_FILE.toByte()
        out[1] = SUB_FILE_DATA.toByte()
        out[2] = 0
        chunk.copyInto(out, 3)
        return out
    }

    /** `0xD1/0x03`: cumulative additive checksum plus the lower-case MD5 hex. */
    fun buildFileEnd(checksum: Int, md5Hex: String): ByteArray {
        val digest = md5Hex.lowercase().toByteArray(Charsets.US_ASCII)
        val payload = ByteArray(4 + digest.size)
        le32(checksum).copyInto(payload, 0)
        digest.copyInto(payload, 4)
        return frame(CMD_FILE, SUB_FILE_END, payload)
    }

    // -------------------------------------------------------------- helpers

    /** Additive checksum over unsigned bytes, as used by TouchGUI. */
    fun checksum(data: ByteArray, from: Int = 0, to: Int = data.size): Int {
        var sum = 0
        for (i in from until to) sum += data[i].toInt() and 0xFF
        return sum
    }

    fun md5Hex(data: ByteArray): String {
        val digest = MessageDigest.getInstance("MD5").digest(data)
        val out = StringBuilder(digest.size * 2)
        for (b in digest) out.append("%02x".format(b.toInt() and 0xFF))
        return out.toString()
    }

    fun matches(packet: ByteArray, command: Int, subCommand: Int): Boolean =
        packet.size >= 2 &&
            (packet[0].toInt() and 0xFF) == command &&
            (packet[1].toInt() and 0xFF) == subCommand

    fun le32(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 24) and 0xFF).toByte(),
    )

    fun readLe16(data: ByteArray, offset: Int): Int =
        if (offset + 1 >= data.size) 0
        else (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)

    fun writeLe16(data: ByteArray, offset: Int, value: Int) {
        if (offset + 1 >= data.size) return
        data[offset] = (value and 0xFF).toByte()
        data[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    fun readLe32(data: ByteArray, offset: Int): Int {
        if (offset + 3 >= data.size) return 0
        return (data[offset].toInt() and 0xFF) or
            ((data[offset + 1].toInt() and 0xFF) shl 8) or
            ((data[offset + 2].toInt() and 0xFF) shl 16) or
            ((data[offset + 3].toInt() and 0xFF) shl 24)
    }

    fun writeLe32(data: ByteArray, offset: Int, value: Int) {
        if (offset + 3 >= data.size) return
        data[offset] = (value and 0xFF).toByte()
        data[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        data[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        data[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun dialTypeByte(dialType: Int, protocolVersion: Int): Int =
        if (protocolVersion > 800) {
            (dialType shl 1) and 0xFF
        } else if (dialType != 0) {
            3
        } else {
            1
        }

    // -------------------------------------------------------------- parsers

    fun parseDeviceInfo(packet: ByteArray): DeviceInfo? {
        if (packet.size < 16 || !matches(packet, CMD_DEVICE_INFO, SUB_DEVICE_INFO)) return null
        var p = 2
        val id = readLe16(packet, p); p += 2
        val versionCode = packet[p++].toInt() and 0xFF
        val runMode = packet[p++].toInt() and 0xFF
        val batteryStatus = packet[p++].toInt() and 0xFF
        val energy = packet[p++].toInt() and 0xFF
        val pairFlag = packet[p++].toInt() and 0xFF
        val rebootFlag = packet[p++].toInt() and 0xFF
        val hasDetail = (packet[p++].toInt() and 0xFF) == 1
        val bindConfirm = packet[p++].toInt() and 0xFF
        val platform = packet[p++].toInt() and 0xFF
        val resFlag = packet[p++].toInt() and 0xFF
        val protocolVersion = readLe16(packet, p); p += 2
        val btStatus = if (p < packet.size) packet[p++].toInt() and 0xFF else 0
        val shape = if (p < packet.size) packet[p++].toInt() and 0xFF else 0
        val screenWidth = readLe16(packet, p); p += 2
        val screenHeight = readLe16(packet, p); p += 2
        val cornerRadius = if (p < packet.size) packet[p].toInt() and 0xFF else 0
        return DeviceInfo(
            id = id,
            versionCode = versionCode,
            runMode = runMode,
            batteryStatus = batteryStatus,
            energy = energy,
            pairFlag = pairFlag,
            rebootFlag = rebootFlag,
            hasDetailVersion = hasDetail,
            bindConfirm = bindConfirm,
            platform = platform,
            resFlag = resFlag,
            protocolVersion = protocolVersion,
            btStatus = btStatus,
            shape = shape,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            cornerRadius = cornerRadius,
        )
    }

    /**
     * Parses the dial list. The flag byte encoding changes with protocol
     * version 800: older firmware packs two sub-fields into the byte, newer
     * firmware returns the flag directly.
     */
    fun parseDialList(packet: ByteArray, protocolVersion: Int): List<DialEntry> {
        if (packet.size < 3 || !matches(packet, CMD_DIAL_LIST, SUB_DIAL_LIST)) return emptyList()
        val count = packet[2].toInt() and 0xFF
        val entries = ArrayList<DialEntry>(count)
        for (i in 0 until count) {
            val base = 3 + i * 5
            if (base + 4 >= packet.size) break
            val id = readLe32(packet, base)
            val raw = packet[base + 4].toInt() and 0xFF
            val flag = if (protocolVersion <= 800) {
                val mode = (raw and 0x0C) ushr 2
                var value = raw and 0x03
                if (mode == 3) value = value or 0x08 else if (mode == 2) value = value or 0x04
                value
            } else {
                raw
            }
            entries.add(DialEntry(id, flag))
        }
        return entries
    }

    fun parseFileResponse(packet: ByteArray): FileResponse? {
        if (packet.size < 11 || !matches(packet, CMD_FILE, SUB_FILE_DATA)) return null
        return FileResponse(
            status = packet[2].toInt() and 0xFF,
            checksum = readLe32(packet, 3),
            offset = readLe32(packet, 7),
        )
    }
}