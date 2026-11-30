package com.openboat.app.protocol

import java.io.ByteArrayOutputStream

/**
 * Builds a custom watch-face `user_wf` binary in the format produced by
 * `com.example.custom_dial.NewRGBApointUtils` (point-dial variant).
 *
 * Layout:
 * ```
 * 0      4     resource header (little-endian uint32)
 * 4      8     zero
 * 12     6     zero
 * 18     90    type/name block ("5526" when pixelType == 1)
 * 108    32    build timestamp (ASCII epoch millis, zero padded)
 * 140    4     zero
 * 144    40    face type descriptor
 * 184    8192  element descriptor table
 * 8376   N     concatenated image blob
 * ```
 *
 * The first four bytes are a resource header that is excluded from the OTA
 * size/CRC and from the streamed content (the watch reads it from `res_addr`).
 */
object DialBuilder {
    const val HEADER_SIZE = 184
    const val DESCRIPTOR_SIZE = 8192
    const val BLOB_OFFSET = HEADER_SIZE + DESCRIPTOR_SIZE

    private const val MARKER = 104 // com.crrepa.e.a.e1

    /**
     * @param screenWidth true panel width (not the aligned image width)
     * @param screenHeight true panel height
     * @param background full-screen layer
     * @param preview thumbnail for the watch-face list (opaque)
     * @param hour hour hand, drawn pointing up with its pivot at the bottom
     * @param minute minute hand
     * @param second second hand
     * @param pixelType panel pixel format (0, 1 or 2)
     * @param timestampMillis build time written to the header
     */
    fun build(
        screenWidth: Int,
        screenHeight: Int,
        background: ArgbImage,
        preview: ArgbImage,
        hour: ArgbImage,
        minute: ArgbImage,
        second: ArgbImage,
        pixelType: Int,
        timestampMillis: Long,
    ): ByteArray {
        require(screenWidth in 1..0xFFFF && screenHeight in 1..0xFFFF) { "bad screen size" }
        require(pixelType in 0..2) { "unsupported pixelType $pixelType" }

        val bg = background.aligned(pixelType)
        val pv = preview.aligned(pixelType)
        val hh = hour.aligned(pixelType)
        val mm = minute.aligned(pixelType)
        val ss = second.aligned(pixelType)

        val blob = ByteArrayOutputStream()
        fun append(image: ArgbImage, rgba: Boolean): Int {
            val offset = blob.size()
            blob.write(DialImage.encode(image, rgba, pixelType, offset))
            return offset
        }

        // Image blob order: preview (no alpha), then background and hands (alpha).
        append(pv, rgba = false)
        val backgroundOffset = append(bg, rgba = true)
        val hourOffset = append(hh, rgba = true)
        val minuteOffset = append(mm, rgba = true)
        val secondOffset = append(ss, rgba = true)

        val descriptor = ByteArray(DESCRIPTOR_SIZE)
        writeBackground(descriptor, base = 0, image = bg, offset = backgroundOffset,
            screenWidth = screenWidth, screenHeight = screenHeight)
        writeElement(descriptor, base = 12, id = 1, image = hh, offset = hourOffset,
            screenWidth = screenWidth, screenHeight = screenHeight)
        writeElement(descriptor, base = 36, id = 2, image = mm, offset = minuteOffset,
            screenWidth = screenWidth, screenHeight = screenHeight)
        writeElement(descriptor, base = 60, id = 3, image = ss, offset = secondOffset,
            screenWidth = screenWidth, screenHeight = screenHeight)

        val header = buildHeader(pixelType, timestampMillis)
        val out = ByteArrayOutputStream(HEADER_SIZE + DESCRIPTOR_SIZE + blob.size())
        out.write(header)
        out.write(descriptor)
        blob.writeTo(out)
        return out.toByteArray()
    }

    private fun buildHeader(pixelType: Int, timestampMillis: Long): ByteArray {
        val header = ByteArray(HEADER_SIZE)

        // [0..3] resource header
        if (pixelType == 0 || pixelType == 2) {
            header[2] = 0xA0.toByte()
            header[3] = 0x06
        }

        // [18..21] "5526" for the 20-byte-header panel type
        if (pixelType == 1) {
            header[18] = '5'.code.toByte()
            header[19] = '5'.code.toByte()
            header[20] = '2'.code.toByte()
            header[21] = '6'.code.toByte()
        }

        // [108..139] ASCII epoch millis, zero padded
        val epoch = timestampMillis.toString().toByteArray(Charsets.UTF_8)
        System.arraycopy(epoch, 0, header, 108, minOf(epoch.size, 32))

        // [144..183] face type descriptor (point dial)
        header[144] = 1
        header[145] = 2
        header[146] = 2
        header[147] = 2

        return header
    }

    private fun writeBackground(
        descriptor: ByteArray,
        base: Int,
        image: ArgbImage,
        offset: Int,
        screenWidth: Int,
        screenHeight: Int,
    ) {
        descriptor[base] = 1
        DialImage.putLe16(descriptor, base + 2, (screenWidth - image.width) / 2)
        DialImage.putLe16(descriptor, base + 4, (screenHeight - image.height) / 2)
        DialImage.putLe32(descriptor, base + 8, offset)
    }

    private fun writeElement(
        descriptor: ByteArray,
        base: Int,
        id: Int,
        image: ArgbImage,
        offset: Int,
        screenWidth: Int,
        screenHeight: Int,
    ) {
        // Pivot at the bottom-centre of the hand: the watch rotates around the
        // screen centre, which must coincide with the image's bottom centre.
        val top = screenHeight / 2 - image.height
        val x = (screenWidth - image.width) / 2
        val centerX = image.width / 2
        val centerY = screenHeight / 2 - top // == image.height

        descriptor[base] = 2
        descriptor[base + 1] = id.toByte()
        DialImage.putLe16(descriptor, base + 2, x)
        DialImage.putLe16(descriptor, base + 4, top)
        // [6..7] = 0
        DialImage.putLe32(descriptor, base + 8, offset)
        // Note: [12] receives the image height and [14] the width, matching the
        // exact assignment order in NewRGBApointUtils.p/q/r.
        descriptor[base + 12] = (image.height and 0xFF).toByte()
        descriptor[base + 13] = 0
        descriptor[base + 14] = (image.width and 0xFF).toByte()
        descriptor[base + 15] = 0
        descriptor[base + 16] = 0
        descriptor[base + 17] = 0
        descriptor[base + 18] = MARKER.toByte()
        descriptor[base + 19] = 1
        DialImage.putLe16(descriptor, base + 20, centerX)
        DialImage.putLe16(descriptor, base + 22, centerY)
    }
}