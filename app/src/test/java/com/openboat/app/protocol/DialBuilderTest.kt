package com.openboat.app.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class DialBuilderTest {

    private fun u16(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun u32(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xFF) or
            ((b[o + 1].toLong() and 0xFF) shl 8) or
            ((b[o + 2].toLong() and 0xFF) shl 16) or
            ((b[o + 3].toLong() and 0xFF) shl 24)

    @Test
    fun `point dial header and descriptor layout for pixelType 0`() {
        val bg = ArgbImage.filled(4, 4, 0xFF112233.toInt())
        val preview = ArgbImage.filled(2, 2, 0xFF445566.toInt())
        val hand = ArgbImage.filled(2, 2, 0xFFAABBCC.toInt())

        val face = DialBuilder.build(
            screenWidth = 8,
            screenHeight = 8,
            background = bg,
            preview = preview,
            hour = hand,
            minute = hand,
            second = hand,
            pixelType = 0,
            timestampMillis = 123,
        )

        // 184 header + 8192 descriptor + 12 preview + 52 background + 3 * 16 hands
        assertEquals(8488, face.size)

        // Resource header for pixelType 0/2.
        assertEquals(0x00, face[0].toInt() and 0xFF)
        assertEquals(0x00, face[1].toInt() and 0xFF)
        assertEquals(0xA0, face[2].toInt() and 0xFF)
        assertEquals(0x06, face[3].toInt() and 0xFF)

        // Build timestamp and point-dial face type.
        assertEquals("123", String(face, 108, 3, Charsets.UTF_8))
        assertEquals(1, face[144].toInt())
        assertEquals(2, face[145].toInt())
        assertEquals(2, face[146].toInt())
        assertEquals(2, face[147].toInt())

        val d = 184
        // Background record at 0.
        assertEquals(1, face[d].toInt())
        assertEquals(2, u16(face, d + 2))      // x = (8 - 4) / 2
        assertEquals(2, u16(face, d + 4))      // y = (8 - 4) / 2
        assertEquals(12L, u32(face, d + 8))    // offset = preview length

        // Hour record at 12.
        val hour = d + 12
        assertEquals(2, face[hour].toInt())
        assertEquals(1, face[hour + 1].toInt())
        assertEquals(3, u16(face, hour + 2))   // x = (8 - 2) / 2
        assertEquals(2, u16(face, hour + 4))   // top = 8/2 - 2
        assertEquals(64L, u32(face, hour + 8)) // offset = preview + background
        assertEquals(2, face[hour + 12].toInt()) // height
        assertEquals(0, face[hour + 13].toInt())
        assertEquals(2, face[hour + 14].toInt()) // width
        assertEquals(104, face[hour + 18].toInt())
        assertEquals(1, face[hour + 19].toInt())
        assertEquals(1, u16(face, hour + 20))  // centerX = width / 2
        assertEquals(2, u16(face, hour + 22))  // centerY = screenH/2 - top

        // Minute and second descriptors point at their own blob offsets.
        assertEquals(2, face[d + 36 + 1].toInt())
        assertEquals(80L, u32(face, d + 36 + 8))
        assertEquals(3, face[d + 60 + 1].toInt())
        assertEquals(96L, u32(face, d + 60 + 8))

        // First image header (preview, pixelType 0, rgb565).
        val previewHeader = u32(face, DialBuilder.BLOB_OFFSET)
        assertEquals((((2 shl 10) or (2 shl 21)) or 4).toLong(), previewHeader)
    }

    @Test
    fun `pixelType 1 uses magic header and 20 byte image headers`() {
        val bg = ArgbImage.filled(5, 5, 0xFF000000.toInt()) // cropped to 4x4
        val preview = ArgbImage.filled(2, 2, 0xFFFFFFFF.toInt())
        val hand = ArgbImage.filled(3, 3, 0x80FF0000.toInt()) // cropped to 2x2

        val face = DialBuilder.build(
            screenWidth = 6,
            screenHeight = 6,
            background = bg,
            preview = preview,
            hour = hand,
            minute = hand,
            second = hand,
            pixelType = 1,
            timestampMillis = 0,
        )

        // Resource header is zero for pixelType 1.
        assertEquals(0, face[0].toInt())
        assertEquals(0, face[3].toInt())
        assertEquals("5526", String(face, 18, 4, Charsets.UTF_8))

        // Background/descriptor uses the aligned 4x4 image on a 6x6 screen.
        val d = 184
        assertEquals(1, u16(face, d + 2))
        assertEquals(1, u16(face, d + 4))
        assertEquals(28L, u32(face, d + 8))

        // Hour uses the aligned 2x2 image; top = 6/2 - 2 = 1.
        val hour = d + 12
        assertEquals(2, u16(face, hour + 2))
        assertEquals(1, u16(face, hour + 4))
        assertEquals(112L, u32(face, hour + 8))

        // Preview: 20-byte header, header = (h<<21)|(w<<10)|21.
        val p = DialBuilder.BLOB_OFFSET
        assertEquals(((2 shl 21) or (2 shl 10) or 21).toLong(), u32(face, p))
        assertEquals(8L, u32(face, p + 4))   // payload size = w*h*2
        assertEquals(20L, u32(face, p + 8))  // data offset = blobOffset + 20

        // Background: RGBA header, data offset = 28 + 20.
        val b = p + 28
        assertEquals(((4 shl 21) or (4 shl 10) or 4).toLong(), u32(face, b))
        assertEquals(64L, u32(face, b + 4))
        assertEquals(48L, u32(face, b + 8))
    }

    @Test
    fun `alignment matches the SDK crop rules`() {
        val image = ArgbImage.filled(6, 5, 0)
        val p0 = image.aligned(0)
        val p1 = image.aligned(1)
        val p2 = image.aligned(2)
        assertEquals(6, p0.width)
        assertEquals(5, p0.height)
        assertEquals(6, p1.width)
        assertEquals(4, p1.height)
        assertEquals(4, p2.width)
        assertEquals(4, p2.height)
    }

    @Test
    fun `image encoders keep RGB565 channel order`() {
        // Pure red -> RGB565 0xF800.
        val red = ArgbImage(1, 1, intArrayOf(0xFFFF0000.toInt()))
        val type1 = DialImage.encode(red, rgba = false, pixelType = 1, blobOffset = 0)
        // payload starts after the 20-byte header, little-endian RGB565.
        assertEquals(0x00, type1[20].toInt() and 0xFF)
        assertEquals(0xF8, type1[21].toInt() and 0xFF)

        val type0 = DialImage.encode(red, rgba = false, pixelType = 0, blobOffset = 0)
        // payload starts after the 4-byte header, big-endian RGB565.
        assertEquals(0xF8, type0[4].toInt() and 0xFF)
        assertEquals(0x00, type0[5].toInt() and 0xFF)

        val rgba0 = DialImage.encode(red, rgba = true, pixelType = 0, blobOffset = 0)
        // hi, lo, alpha
        assertEquals(0xF8, rgba0[4].toInt() and 0xFF)
        assertEquals(0x00, rgba0[5].toInt() and 0xFF)
        assertEquals(0xFF, rgba0[6].toInt() and 0xFF)

        val rgba2 = DialImage.encode(red, rgba = true, pixelType = 2, blobOffset = 0)
        // alpha, hi, lo
        assertEquals(0xFF, rgba2[4].toInt() and 0xFF)
        assertEquals(0xF8, rgba2[5].toInt() and 0xFF)
        assertEquals(0x00, rgba2[6].toInt() and 0xFF)
    }
}