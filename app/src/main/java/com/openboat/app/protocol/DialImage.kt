package com.openboat.app.protocol

/**
 * A simple, platform-independent ARGB image (0xAARRGGBB per pixel).
 *
 * Keeping the dial builder free of `android.graphics` makes the format fully
 * unit-testable on the JVM.
 */
class ArgbImage(val width: Int, val height: Int, val pixels: IntArray) {
    init {
        require(width > 0 && height > 0) { "image dimensions must be positive" }
        require(pixels.size == width * height) {
            "pixel array size ${pixels.size} != ${width * height}"
        }
    }

    /**
     * Crops the image to the dimension alignment the SDK enforces in
     * `NewRGBApointUtils.n` / `ImageTransformUtils`:
     *  - pixelType 1: width and height rounded down to even
     *  - pixelType 2: width rounded down to a multiple of 4, height to even
     *  - pixelType 0: unchanged
     */
    fun aligned(pixelType: Int): ArgbImage {
        val targetWidth = when (pixelType) {
            1 -> width and 1.inv()
            2 -> width and 3.inv()
            else -> width
        }
        val targetHeight = when (pixelType) {
            1, 2 -> height and 1.inv()
            else -> height
        }
        if (targetWidth == width && targetHeight == height) return this
        if (targetWidth <= 0 || targetHeight <= 0) return this
        val out = IntArray(targetWidth * targetHeight)
        for (y in 0 until targetHeight) {
            System.arraycopy(pixels, y * width, out, y * targetWidth, targetWidth)
        }
        return ArgbImage(targetWidth, targetHeight, out)
    }

    companion object {
        fun filled(width: Int, height: Int, color: Int): ArgbImage =
            ArgbImage(width, height, IntArray(width * height) { color })
    }
}

/**
 * Encoder for a single dial image, reproducing
 * `com.example.custom_dial.ImageTransformUtils.imageConvertRgb565`.
 *
 * The byte layout depends on the watch panel's `pixelType`:
 *
 *  - `pixelType == 1`: 20-byte header, then either RGBA (`rgba = true`) or
 *    little-endian RGB565.
 *  - `pixelType == 0`: 4-byte header, then big-endian RGB565; when `rgba` an
 *    extra alpha byte follows (RGB565 hi, lo, alpha).
 *  - `pixelType == 2`: 4-byte header, then big-endian RGB565; when `rgba` the
 *    alpha byte comes first (alpha, RGB565 hi, lo).
 *
 * @param blobOffset offset of this image inside the overall image blob. For
 *   `pixelType == 1` the header stores `blobOffset + 20` as the data offset.
 */
object DialImage {

    fun encode(image: ArgbImage, rgba: Boolean, pixelType: Int, blobOffset: Int): ByteArray =
        if (pixelType == 1) encodeType1(image, rgba, blobOffset)
        else encodeType02(image, rgba, pixelType)

    fun rgb565(color: Int): Int {
        val r = (color ushr 16) and 0xFF
        val g = (color ushr 8) and 0xFF
        val b = color and 0xFF
        return ((r shr 3) shl 11) or ((g shr 2) shl 5) or (b shr 3)
    }

    private fun encodeType1(image: ArgbImage, rgba: Boolean, blobOffset: Int): ByteArray {
        val w = image.width
        val h = image.height
        val header = (h shl 21) or (w shl 10) or (if (rgba) 4 else 21)
        val payloadSize = w * h * (if (rgba) 4 else 2)
        val out = ByteArray(20 + payloadSize)
        putLe32(out, 0, header)
        putLe32(out, 4, payloadSize)
        putLe32(out, 8, blobOffset + 20)

        var p = 20
        if (rgba) {
            for (i in 0 until w * h) {
                val c = image.pixels[i]
                out[p++] = ((c ushr 16) and 0xFF).toByte() // R
                out[p++] = ((c ushr 8) and 0xFF).toByte()  // G
                out[p++] = (c and 0xFF).toByte()           // B
                out[p++] = ((c ushr 24) and 0xFF).toByte() // A
            }
        } else {
            for (i in 0 until w * h) {
                val v = rgb565(image.pixels[i])
                out[p++] = (v and 0xFF).toByte()          // little-endian low
                out[p++] = ((v ushr 8) and 0xFF).toByte() // high
            }
        }
        return out
    }

    private fun encodeType02(image: ArgbImage, rgba: Boolean, pixelType: Int): ByteArray {
        val w = image.width
        val h = image.height
        val header = (((w shl 10) or (h shl 21)) and 0xFFFFFF00.toInt()) or (if (rgba) 5 else 4)
        val bytesPerPixel = if (rgba) 3 else 2
        val out = ByteArray(4 + w * h * bytesPerPixel)
        putLe32(out, 0, header)

        var p = 4
        for (i in 0 until w * h) {
            val c = image.pixels[i]
            val v = rgb565(c)
            val hi = (v ushr 8) and 0xFF
            val lo = v and 0xFF
            if (pixelType == 0) {
                out[p++] = hi.toByte()
                out[p++] = lo.toByte()
                if (rgba) out[p++] = ((c ushr 24) and 0xFF).toByte()
            } else {
                if (rgba) {
                    out[p++] = ((c ushr 24) and 0xFF).toByte()
                    out[p++] = hi.toByte()
                    out[p++] = lo.toByte()
                } else {
                    out[p++] = hi.toByte()
                    out[p++] = lo.toByte()
                }
            }
        }
        return out
    }

    internal fun putLe32(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value and 0xFF).toByte()
        out[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        out[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        out[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    internal fun putLe16(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value and 0xFF).toByte()
        out[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }
}