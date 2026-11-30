package com.openboat.app.face

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.openboat.app.protocol.ArgbImage
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The five images that make up one custom watch face. */
data class FaceLayers(
    val preview: ArgbImage,
    val background: ArgbImage,
    val hour: ArgbImage,
    val minute: ArgbImage,
    val second: ArgbImage,
)

/**
 * Turns a user photo into the background and hand layers expected by
 * [com.openboat.app.protocol.DialBuilder].
 *
 * The hands are drawn pointing up with their pivot at the bottom-centre of the
 * image, because the watch rotates each hand around the screen centre.
 */
object FaceComposer {

    private const val PREVIEW_MAX_SIDE = 160
    private const val HOUR_COLOR = 0xFFFFFFFF.toInt()
    private const val MINUTE_COLOR = 0xFFFFFFFF.toInt()
    private const val SECOND_COLOR = 0xFFFF5A5F.toInt()
    private const val OUTLINE_COLOR = 0x66000000
    private const val SHADOW_COLOR = 0x33000000

    fun compose(
        source: Bitmap,
        screenWidth: Int,
        screenHeight: Int,
        pixelType: Int,
    ): FaceLayers {
        require(screenWidth in 32..1023 && screenHeight in 32..1023) {
            "screen size out of range"
        }
        require(pixelType in 0..2) { "unsupported pixelType $pixelType" }

        val (bgWidth, bgHeight) = align(screenWidth, screenHeight, pixelType)
        val background = coverCrop(source, bgWidth, bgHeight)

        val hour = makeHand(0.26, 0.050, 0.018, HOUR_COLOR, bgWidth, bgHeight, pixelType)
        val minute = makeHand(0.36, 0.034, 0.011, MINUTE_COLOR, bgWidth, bgHeight, pixelType)
        val second = makeHand(0.41, 0.010, 0.006, SECOND_COLOR, bgWidth, bgHeight, pixelType)

        val preview = makePreview(background, pixelType)

        val layers = FaceLayers(
            preview = preview,
            background = background.toArgbImage(),
            hour = hour.toArgbImage(),
            minute = minute.toArgbImage(),
            second = second.toArgbImage(),
        )
        background.recycle()
        hour.recycle()
        minute.recycle()
        second.recycle()
        return layers
    }

    /** Rounds a dimension the same way [ArgbImage.aligned] does. */
    fun align(width: Int, height: Int, pixelType: Int): Pair<Int, Int> {
        val w = when (pixelType) {
            1 -> width and 1.inv()
            2 -> width and 3.inv()
            else -> width
        }
        val h = when (pixelType) {
            1, 2 -> height and 1.inv()
            else -> height
        }
        val minW = if (pixelType == 2) 4 else 1
        return max(minW, w) to max(1, h)
    }

    private fun coverCrop(source: Bitmap, width: Int, height: Int): Bitmap {
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val scale = max(width.toFloat() / source.width, height.toFloat() / source.height)
        val drawWidth = source.width * scale
        val drawHeight = source.height * scale
        val left = (width - drawWidth) / 2f
        val top = (height - drawHeight) / 2f
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        canvas.drawBitmap(
            source,
            null,
            RectF(left, top, left + drawWidth, top + drawHeight),
            paint,
        )
        return out
    }

    /**
     * Builds a hand bitmap pointing up, pivot at the bottom-centre.
     *
     * @param lengthFraction hand length as a fraction of the screen height
     * @param baseFraction widest point as a fraction of the screen width
     * @param tipFraction tip width as a fraction of the screen width
     */
    private fun makeHand(
        lengthFraction: Double,
        baseFraction: Double,
        tipFraction: Double,
        color: Int,
        screenWidth: Int,
        screenHeight: Int,
        pixelType: Int,
    ): Bitmap {
        val length = (screenHeight * lengthFraction).roundToInt().coerceAtLeast(6)
        val base = (screenWidth * baseFraction).roundToInt().coerceAtLeast(3)
        val tip = (screenWidth * tipFraction).roundToInt().coerceAtLeast(2)

        val (width, height) = align(base + 4, length, pixelType)
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        drawHand(
            canvas = canvas,
            centerX = width / 2f,
            pivotY = height.toFloat(),
            length = height.toFloat(),
            baseWidth = min(base.toFloat(), width - 2f).coerceAtLeast(2f),
            tipWidth = min(tip.toFloat(), width - 2f).coerceAtLeast(1f),
            color = color,
            outline = true,
        )
        return out
    }

    private fun drawHand(
        canvas: Canvas,
        centerX: Float,
        pivotY: Float,
        length: Float,
        baseWidth: Float,
        tipWidth: Float,
        color: Int,
        outline: Boolean,
    ) {
        val path = Path().apply {
            moveTo(centerX - baseWidth / 2f, pivotY)
            lineTo(centerX - tipWidth / 2f, pivotY - length)
            lineTo(centerX + tipWidth / 2f, pivotY - length)
            lineTo(centerX + baseWidth / 2f, pivotY)
            close()
        }
        if (outline) {
            val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f
                this.color = OUTLINE_COLOR
            }
            canvas.drawPath(path, stroke)
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            this.color = color
        }
        canvas.drawPath(path, fill)
    }

    private fun makePreview(background: Bitmap, pixelType: Int): ArgbImage {
        val scale = min(
            PREVIEW_MAX_SIDE.toFloat() / background.width,
            PREVIEW_MAX_SIDE.toFloat() / background.height,
        )
        val (width, height) = align(
            max(16, (background.width * scale).roundToInt()),
            max(16, (background.height * scale).roundToInt()),
            pixelType,
        )

        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        canvas.drawBitmap(
            background,
            null,
            RectF(0f, 0f, width.toFloat(), height.toFloat()),
            paint,
        )

        // A pleasant 10:10:30 pose, like a shop-window watch.
        val centerX = width / 2f
        val centerY = height / 2f
        val shortSide = min(width, height).toFloat()
        drawRotatedHand(canvas, centerX, centerY, 305f, shortSide * 0.26f,
            shortSide * 0.050f, shortSide * 0.018f, HOUR_COLOR)
        drawRotatedHand(canvas, centerX, centerY, 60f, shortSide * 0.36f,
            shortSide * 0.034f, shortSide * 0.011f, MINUTE_COLOR)
        drawRotatedHand(canvas, centerX, centerY, 180f, shortSide * 0.41f,
            shortSide * 0.010f, shortSide * 0.006f, SECOND_COLOR)

        val image = out.toArgbImage()
        out.recycle()
        return image
    }

    private fun drawRotatedHand(
        canvas: Canvas,
        centerX: Float,
        centerY: Float,
        degrees: Float,
        length: Float,
        baseWidth: Float,
        tipWidth: Float,
        color: Int,
    ) {
        val save = canvas.save()
        canvas.rotate(degrees, centerX, centerY)
        // Soft shadow for readability on busy photos.
        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = SHADOW_COLOR
            style = Paint.Style.FILL
            setShadowLayer(3f, 0f, 1f, Color.BLACK)
        }
        canvas.drawPath(handPath(centerX, centerY, length, baseWidth, tipWidth), shadow)
        canvas.drawPath(
            handPath(centerX, centerY, length, baseWidth, tipWidth),
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.FILL
            },
        )
        canvas.restoreToCount(save)
    }

    private fun handPath(
        centerX: Float,
        pivotY: Float,
        length: Float,
        baseWidth: Float,
        tipWidth: Float,
    ): Path = Path().apply {
        moveTo(centerX - baseWidth / 2f, pivotY)
        lineTo(centerX - tipWidth / 2f, pivotY - length)
        lineTo(centerX + tipWidth / 2f, pivotY - length)
        lineTo(centerX + baseWidth / 2f, pivotY)
        close()
    }

    private fun Bitmap.toArgbImage(): ArgbImage {
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, 0, 0, width, height)
        return ArgbImage(width, height, pixels)
    }
}