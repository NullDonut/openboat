package com.openboat.app.protocol

import kotlin.math.roundToInt

/**
 * Encodes ARGB pixels as little-endian RGB565, the format stored in TouchGUI
 * `.watch` image blocks (format nibble 4).
 */
object Rgb565 {

    /**
     * @param argb pixels in `0xAARRGGBB` order, row-major, [width] * [height].
     */
    fun encode(argb: IntArray, width: Int, height: Int): ByteArray {
        require(width > 0 && height > 0) { "image size must be positive" }
        require(argb.size >= width * height) { "pixel buffer is too small" }
        val out = ByteArray(width * height * 2)
        var o = 0
        for (i in 0 until width * height) {
            val color = argb[i]
            val r = (color ushr 16) and 0xFF
            val g = (color ushr 8) and 0xFF
            val b = color and 0xFF
            // rrrrrggg gggbbbbb
            val packed = ((r and 0xF8) shl 8) or ((g and 0xFC) shl 3) or (b ushr 3)
            out[o++] = (packed and 0xFF).toByte()
            out[o++] = ((packed ushr 8) and 0xFF).toByte()
        }
        return out
    }

    fun decode(pixels: ByteArray, offset: Int, pixelCount: Int): IntArray {
        val out = IntArray(pixelCount)
        for (i in 0 until pixelCount) {
            val lo = pixels[offset + i * 2].toInt() and 0xFF
            val hi = pixels[offset + i * 2 + 1].toInt() and 0xFF
            val packed = (hi shl 8) or lo
            val r = (packed ushr 11) and 0x1F
            val g = (packed ushr 5) and 0x3F
            val b = packed and 0x1F
            out[i] = (0xFF shl 24) or
                (((r shl 3) or (r ushr 2)) shl 16) or
                (((g shl 2) or (g ushr 4)) shl 8) or
                ((b shl 3) or (b ushr 2))
        }
        return out
    }
}

/**
 * Independent parser and patcher for TouchGUI `.watch` dial files.
 *
 * Layout (all integers little-endian):
 * ```
 * u32 head
 * 148-byte info block (E1)
 * config blob
 * image 0: u32 head + raw pixels
 * image 1: u32 head + raw pixels
 * ...
 * optional trailing blobs
 * ```
 *
 * The info block stores the dial type/style, the pixel colour for the time
 * text, the screen and thumbnail sizes, an offset table (`i[]`) and an image
 * size table (`j[]`). Only image 0 (main background) and image 1 (preview) are
 * replaced here - the exact behaviour of the vendor photo-dial packer.
 */
class WatchTemplate private constructor(
    private val bytes: ByteArray,
    val head: Int,
    val type: Int,
    val style: Int,
    val maxSizeKb: Int,
    val pictureCount: Int,
    val screenWidth: Int,
    val screenHeight: Int,
    val thumbnailWidth: Int,
    val thumbnailHeight: Int,
    val configOffset: Int,
    val configLength: Int,
    val images: List<Image>,
) {

    data class Image(
        val index: Int,
        val headOffset: Int,
        val head: Int,
        val format: Int,
        val width: Int,
        val height: Int,
        val dataOffset: Int,
        val dataLength: Int,
        val entrySize: Int,
    ) {
        val expectedRgb565Size: Int get() = width * height * 2

        fun isRgb565(): Boolean = format == FORMAT_RGB565 && dataLength >= expectedRgb565Size
    }

    val mainImage: Image get() = images.first()

    val previewImage: Image? get() = images.getOrNull(1)

    /**
     * Returns a patched copy of the template.
     *
     * @param main RGB565 pixels matching [Image.width] x [Image.height] of
     *   [mainImage].
     * @param preview optional RGB565 pixels for the second image (the small
     *   preview shown in the watch's dial list). When `null` the template's
     *   existing preview is kept.
     * @param style optional time style value (0..15), such as 1/3/4/5/7.
     * @param color optional time-text colour in `0xAARRGGBB` form.
     */
    fun patch(
        main: ByteArray,
        preview: ByteArray? = null,
        style: Int? = null,
        color: Int? = null,
        clockOffsetX: Int = 0,
        clockOffsetY: Int = 0,
    ): ByteArray {
        val mainImage = mainImage
        require(mainImage.isRgb565()) {
            "image 0 is not RGB565 (format=${mainImage.format})"
        }
        require(main.size == mainImage.dataLength) {
            "main image must be ${mainImage.dataLength} bytes, got ${main.size}"
        }

        val out = bytes.copyOf()
        main.copyInto(out, mainImage.dataOffset)

        val previewImage = previewImage
        if (preview != null && previewImage != null) {
            require(previewImage.isRgb565()) {
                "image 1 is not RGB565 (format=${previewImage.format})"
            }
            require(preview.size == previewImage.dataLength) {
                "preview image must be ${previewImage.dataLength} bytes, got ${preview.size}"
            }
            preview.copyInto(out, previewImage.dataOffset)
        }

        // Update the style bits (bits 3..6) of the first info word, keeping the
        // dial type, size limit and picture count untouched.
        if (style != null) {
            val offset = E1_OFFSET
            val first = TouchGuiProtocol.readLe32(out, offset)
            val updated = (first and 0x78.inv()) or ((style and 0x0F) shl 3)
            TouchGuiProtocol.writeLe32(out, offset, updated)
        }

        // Colour bytes are stored as alpha, red, green, blue.
        if (color != null) {
            val offset = E1_OFFSET + 4
            out[offset] = ((color ushr 24) and 0xFF).toByte()
            out[offset + 1] = ((color ushr 16) and 0xFF).toByte()
            out[offset + 2] = ((color ushr 8) and 0xFF).toByte()
            out[offset + 3] = (color and 0xFF).toByte()

            // The binary config blob carries a second, per-label colour for the
            // time (%02d:%02d) and date (%s %02d) records. The vendor SDK
            // receives the accent colour separately from the E1 header, so keep
            // both in sync; the shipped template stores them as 00 RR GG BB.
            for (labelOffset in LABEL_COLOR_OFFSETS) {
                val label = configOffset + labelOffset
                if (label + 3 < configOffset + configLength) {
                    out[label] = 0
                    out[label + 1] = ((color ushr 16) and 0xFF).toByte()
                    out[label + 2] = ((color ushr 8) and 0xFF).toByte()
                    out[label + 3] = (color and 0xFF).toByte()
                }
            }
        }

        // Shift the time and date labels. The config stores their positions as
        // 8.8 fixed-point y/x pairs, +24 and +26 bytes into each label record.
        if (clockOffsetX != 0 || clockOffsetY != 0) {
            for (record in LABEL_RECORD_OFFSETS) {
                shiftLabel(out, record, clockOffsetX, clockOffsetY)
            }
        }

        // The vendor packer refreshes i[15] with the total file length (which also
        // covers any trailing blobs after the images).
        TouchGuiProtocol.writeLe32(out, E1_OFFSET + 8 + 15 * 4, out.size)

        return out
    }

    private fun shiftLabel(out: ByteArray, recordOffset: Int, dx: Int, dy: Int) {
        val base = configOffset + recordOffset
        if (base + 28 > configOffset + configLength) return
        val yOffset = base + 24
        val xOffset = base + 26
        val y = TouchGuiProtocol.readLe16(out, yOffset) / 256.0 + dy
        val x = TouchGuiProtocol.readLe16(out, xOffset) / 256.0 + dx
        TouchGuiProtocol.writeLe16(out, yOffset, (y * 256).roundToInt().coerceIn(0, 0xFFFF))
        TouchGuiProtocol.writeLe16(out, xOffset, (x * 256).roundToInt().coerceIn(0, 0xFFFF))
    }

    companion object {
        const val FORMAT_RGB565 = 4
        private const val HEADER_SIZE = 4
        private const val E1_SIZE = 148
        private const val E1_OFFSET = HEADER_SIZE

        /**
         * Per-label colour fields in the binary config blob, relative to
         * [WatchTemplate.configOffset]: one for the time record and one for the
         * date record. Each is four bytes, `00 RR GG BB`.
         */
        private val LABEL_COLOR_OFFSETS = intArrayOf(36, 104)

        /**
         * Start of the time and date label records in the binary config blob,
         * relative to [WatchTemplate.configOffset]. Each record stores its
         * position as an 8.8 fixed-point `(y, x)` pair at +24 and +26.
         */
        private val LABEL_RECORD_OFFSETS = intArrayOf(16, 84)

        fun parse(bytes: ByteArray): WatchTemplate {
            require(bytes.size >= HEADER_SIZE + E1_SIZE) { "file is too small to be a .watch dial" }

            val head = TouchGuiProtocol.readLe32(bytes, 0)
            val first = TouchGuiProtocol.readLe32(bytes, E1_OFFSET)
            val type = first and 0x07
            val style = (first ushr 3) and 0x0F
            val maxSizeKb = (first ushr 7) and 0x1FFFFF
            val pictureCount = (first ushr 28) and 0x0F

            val i0 = TouchGuiProtocol.readLe32(bytes, E1_OFFSET + 8)
            val configOffset = HEADER_SIZE + E1_SIZE
            val configLength = i0 - (HEADER_SIZE + E1_SIZE + 4)
            require(configLength > 0) {
                "unsupported dial layout (info offset table starts at $i0)"
            }
            require(configOffset + configLength <= bytes.size) { "config blob is truncated" }

            val screenWidth = TouchGuiProtocol.readLe16(bytes, E1_OFFSET + 136)
            val screenHeight = TouchGuiProtocol.readLe16(bytes, E1_OFFSET + 138)
            val thumbnailWidth = TouchGuiProtocol.readLe16(bytes, E1_OFFSET + 140)
            val thumbnailHeight = TouchGuiProtocol.readLe16(bytes, E1_OFFSET + 142)

            val images = ArrayList<Image>()
            var offset = configOffset + configLength
            for (index in 0 until minOf(pictureCount, 16)) {
                val entrySize = TouchGuiProtocol.readLe32(bytes, E1_OFFSET + 8 + 64 + index * 4)
                if (entrySize <= 4) continue
                require(offset + entrySize <= bytes.size) { "image $index is truncated" }

                val imageHead = TouchGuiProtocol.readLe32(bytes, offset)
                val format = imageHead and 0x1F
                val width = (imageHead ushr 10) and 0x7FF
                val height = (imageHead ushr 21) and 0x7FF
                images.add(
                    Image(
                        index = index,
                        headOffset = offset,
                        head = imageHead,
                        format = format,
                        width = width,
                        height = height,
                        dataOffset = offset + 4,
                        dataLength = entrySize - 4,
                        entrySize = entrySize,
                    ),
                )
                offset += entrySize
            }

            require(images.isNotEmpty()) { "dial has no images" }

            return WatchTemplate(
                bytes = bytes.copyOf(),
                head = head,
                type = type,
                style = style,
                maxSizeKb = maxSizeKb,
                pictureCount = pictureCount,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                thumbnailWidth = thumbnailWidth,
                thumbnailHeight = thumbnailHeight,
                configOffset = configOffset,
                configLength = configLength,
                images = images,
            )
        }
    }
}