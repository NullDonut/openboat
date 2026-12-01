package com.openboat.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.View
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Renders a live watch-face preview on an Android [Canvas]. The view draws the
 * selected photo cover-cropped into the watch panel aspect ratio, then overlays
 * a clock in one of several styles. It is used both for the large hero preview
 * and for the small thumbnails in the style library.
 *
 * The clock face is drawn entirely in code (a 5x7 dot-matrix for [Style.DOTS],
 * vector hands for [Style.ANALOG], and system typefaces for the rest), so the
 * app ships no fonts or vendor artwork.
 */
class WatchPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    /** Time rendering style. Mirrors the template's style field where relevant. */
    enum class Style { DIGITAL, ANALOG, DOTS, MINIMAL, BOLD }

    var photo: Bitmap? = null
        set(value) {
            field = value
            invalidate()
        }

    var style: Style = Style.DOTS
        set(value) {
            field = value
            invalidate()
        }

    var accent: Int = Color.WHITE
        set(value) {
            field = value
            invalidate()
        }

    /** Panel aspect ratio as width / height. */
    var panelAspect: Float = 240f / 282f
        set(value) {
            if (value > 0f) {
                field = value
                requestLayout()
                invalidate()
            }
        }

    /** When true the view ticks once a second using the device clock. */
    var live: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (value) startTicking() else stopTicking()
            invalidate()
        }

    var showDate: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    private var fixedMinuteOfDay: Int = 9 * 60 + 41

    /** Sets a static demo time for non-live previews. */
    fun setFixedTime(hour: Int, minute: Int) {
        fixedMinuteOfDay = (hour * 60 + minute).coerceIn(0, 24 * 60 - 1)
        invalidate()
    }

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            invalidate()
            handler.postDelayed(this, 1_000L)
        }
    }

    private val filterPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rectF = RectF()
    private val path = Path()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (live) startTicking()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopTicking()
    }

    override fun setSelected(selected: Boolean) {
        super.setSelected(selected)
        invalidate()
    }

    private fun startTicking() {
        handler.removeCallbacks(ticker)
        handler.postDelayed(ticker, 1_000L)
    }

    private fun stopTicking() {
        handler.removeCallbacks(ticker)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val heightMode = MeasureSpec.getMode(heightMeasureSpec)
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val heightSize = MeasureSpec.getSize(heightMeasureSpec)

        val fallbackWidth = (196f * resources.displayMetrics.density).roundToInt()
        val availableWidth = if (widthMode == MeasureSpec.UNSPECIFIED) fallbackWidth else widthSize
        var width = availableWidth
        var height = (width / panelAspect).roundToInt()

        if (heightMode == MeasureSpec.EXACTLY) {
            height = heightSize
            if (widthMode != MeasureSpec.EXACTLY) {
                width = (height * panelAspect).roundToInt()
            }
        } else if (heightMode == MeasureSpec.AT_MOST && height > heightSize) {
            height = heightSize
            width = (height * panelAspect).roundToInt()
        }

        setMeasuredDimension(
            if (widthMode == MeasureSpec.EXACTLY) widthSize else width,
            if (heightMode == MeasureSpec.EXACTLY) heightSize else height,
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val availableWidth = width - paddingLeft - paddingRight
        val availableHeight = height - paddingTop - paddingBottom
        if (availableWidth <= 0 || availableHeight <= 0) return

        var panelWidth = availableWidth.toFloat()
        var panelHeight = panelWidth / panelAspect
        if (panelHeight > availableHeight) {
            panelHeight = availableHeight.toFloat()
            panelWidth = panelHeight * panelAspect
        }
        val left = paddingLeft + (availableWidth - panelWidth) / 2f
        val top = paddingTop + (availableHeight - panelHeight) / 2f
        rectF.set(left, top, left + panelWidth, top + panelHeight)

        val radius = min(panelWidth, panelHeight) * 0.16f
        path.reset()
        path.addRoundRect(rectF, radius, radius, Path.Direction.CW)

        val save = canvas.save()
        canvas.clipPath(path)
        drawBackground(canvas, rectF)
        drawClock(canvas, rectF)
        canvas.restoreToCount(save)

        drawBorder(canvas, radius)
    }

    // ------------------------------------------------------------- background

    private fun drawBackground(canvas: Canvas, rect: RectF) {
        val bitmap = photo
        if (bitmap != null && !bitmap.isRecycled) {
            val scale = max(rect.width() / bitmap.width, rect.height() / bitmap.height)
            val drawWidth = bitmap.width * scale
            val drawHeight = bitmap.height * scale
            val offsetX = rect.centerX() - drawWidth / 2f
            val offsetY = rect.centerY() - drawHeight / 2f
            canvas.drawBitmap(
                bitmap,
                null,
                RectF(offsetX, offsetY, offsetX + drawWidth, offsetY + drawHeight),
                filterPaint,
            )
        } else {
            fillPaint.shader = LinearGradient(
                rect.left,
                rect.top,
                rect.left,
                rect.bottom,
                intArrayOf(0xFF243044.toInt(), 0xFF10151E.toInt()),
                null,
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(rect, fillPaint)
            fillPaint.shader = null
        }

        // Gentle scrim so time text stays legible over busy photos.
        fillPaint.shader = LinearGradient(
            rect.left,
            rect.top,
            rect.left,
            rect.bottom,
            intArrayOf(0x40000000, 0x26000000, 0x8A000000.toInt()),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(rect, fillPaint)
        fillPaint.shader = null
    }

    // ------------------------------------------------------------------ clock

    private fun drawClock(canvas: Canvas, rect: RectF) {
        val calendar = Calendar.getInstance()
        val hour: Int
        val minute: Int
        val second: Int
        if (live) {
            hour = calendar.get(Calendar.HOUR_OF_DAY)
            minute = calendar.get(Calendar.MINUTE)
            second = calendar.get(Calendar.SECOND)
        } else {
            hour = fixedMinuteOfDay / 60
            minute = fixedMinuteOfDay % 60
            second = 0
        }

        when (style) {
            Style.DOTS -> drawDotsClock(canvas, rect, hour, minute, calendar)
            Style.DIGITAL -> drawTextClock(canvas, rect, hour, minute, calendar, bold = false)
            Style.BOLD -> drawTextClock(canvas, rect, hour, minute, calendar, bold = true)
            Style.MINIMAL -> drawMinimalClock(canvas, rect, hour, minute, calendar)
            Style.ANALOG -> drawAnalogClock(canvas, rect, hour, minute, second, calendar)
        }
    }

    private fun timeText(hour: Int, minute: Int): String =
        String.format(Locale.US, "%02d:%02d", hour, minute)

    private fun dateText(): String =
        SimpleDateFormat("EEE dd MMM", Locale.US).format(Calendar.getInstance().time)
            .uppercase(Locale.US)

    private fun drawDotsClock(canvas: Canvas, rect: RectF, hour: Int, minute: Int, calendar: Calendar) {
        val text = timeText(hour, minute)
        val columns = dotColumns(text)
        val pitch = min(rect.width() * 0.72f / max(1, columns), rect.height() * 0.06f)
        val timeCenterY = rect.centerY() - if (showDate) rect.height() * 0.03f else 0f
        drawDotText(canvas, text, rect.centerX(), timeCenterY, pitch, accent)

        if (showDate) {
            val dateOffset = 3.5f * pitch + min(rect.width(), rect.height()) * 0.075f
            drawDate(canvas, rect.centerX(), timeCenterY + dateOffset, min(rect.width(), rect.height()))
        }
    }

    private fun drawTextClock(
        canvas: Canvas,
        rect: RectF,
        hour: Int,
        minute: Int,
        calendar: Calendar,
        bold: Boolean,
    ) {
        textPaint.typeface = Typeface.create(
            if (bold) "sans-serif-black" else "sans-serif-light",
            Typeface.NORMAL,
        )
        textPaint.color = accent
        textPaint.letterSpacing = 0.02f
        textPaint.textSize = min(rect.width(), rect.height()) * (if (bold) 0.34f else 0.30f)
        textPaint.setShadowLayer(rect.width() * 0.02f, 0f, rect.width() * 0.006f, 0x99000000.toInt())
        val text = timeText(hour, minute)
        val centerY = rect.centerY() - if (showDate) rect.height() * 0.05f else 0f
        drawCenteredText(canvas, text, rect.centerX(), centerY, textPaint)

        if (showDate) {
            drawDate(canvas, rect.centerX(), centerY + textPaint.textSize * 0.78f, min(rect.width(), rect.height()))
        }
        textPaint.clearShadowLayer()
    }

    private fun drawMinimalClock(canvas: Canvas, rect: RectF, hour: Int, minute: Int, calendar: Calendar) {
        // A thin accent bar above a compact time, low on the face.
        textPaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textPaint.color = accent
        textPaint.letterSpacing = 0.18f
        textPaint.textSize = min(rect.width(), rect.height()) * 0.17f
        textPaint.setShadowLayer(rect.width() * 0.02f, 0f, rect.width() * 0.005f, 0x99000000.toInt())
        val text = timeText(hour, minute)
        val baselineCenter = rect.centerY() + rect.height() * 0.18f
        drawCenteredText(canvas, text, rect.centerX(), baselineCenter, textPaint)
        textPaint.clearShadowLayer()

        val barWidth = rect.width() * 0.22f
        val barHeight = max(2f, rect.height() * 0.008f)
        fillPaint.color = accent
        fillPaint.shader = null
        val barRect = RectF(
            rect.centerX() - barWidth / 2f,
            baselineCenter - textPaint.textSize * 0.72f - barHeight,
            rect.centerX() + barWidth / 2f,
            baselineCenter - textPaint.textSize * 0.72f,
        )
        canvas.drawRoundRect(barRect, barHeight / 2f, barHeight / 2f, fillPaint)

        if (showDate) {
            drawDate(canvas, rect.centerX(), baselineCenter + textPaint.textSize * 0.86f, min(rect.width(), rect.height()))
        }
    }

    private fun drawAnalogClock(
        canvas: Canvas,
        rect: RectF,
        hour: Int,
        minute: Int,
        second: Int,
        calendar: Calendar,
    ) {
        fillPaint.shader = null
        val centerX = rect.centerX()
        val centerY = rect.centerY()
        val radius = min(rect.width(), rect.height()) * (if (showDate) 0.34f else 0.40f)

        strokePaint.color = 0x59FFFFFF
        strokePaint.strokeWidth = max(1.5f, radius * 0.02f)
        canvas.drawCircle(centerX, centerY, radius, strokePaint)

        // Hour ticks.
        for (tick in 0 until 12) {
            val angle = Math.toRadians((tick * 30 - 90).toDouble())
            val outer = radius * 0.94f
            val inner = if (tick % 3 == 0) radius * 0.80f else radius * 0.87f
            strokePaint.color = 0x8CFFFFFF.toInt()
            strokePaint.strokeWidth = if (tick % 3 == 0) radius * 0.035f else radius * 0.018f
            canvas.drawLine(
                centerX + (cos(angle) * inner).toFloat(),
                centerY + (sin(angle) * inner).toFloat(),
                centerX + (cos(angle) * outer).toFloat(),
                centerY + (sin(angle) * outer).toFloat(),
                strokePaint,
            )
        }

        val hourAngle = ((hour % 12) + minute / 60f) * 30f - 90f
        val minuteAngle = minute * 6f - 90f
        val secondAngle = second * 6f - 90f

        drawHand(canvas, centerX, centerY, hourAngle, radius * 0.50f, radius * 0.055f, Color.WHITE)
        drawHand(canvas, centerX, centerY, minuteAngle, radius * 0.72f, radius * 0.040f, Color.WHITE)
        drawHand(canvas, centerX, centerY, secondAngle, radius * 0.82f, radius * 0.014f, accent)

        fillPaint.color = accent
        canvas.drawCircle(centerX, centerY, radius * 0.045f, fillPaint)

        if (showDate) {
            drawDate(canvas, centerX, centerY + radius * 1.30f, min(rect.width(), rect.height()))
        }
    }

    private fun drawHand(
        canvas: Canvas,
        centerX: Float,
        centerY: Float,
        degrees: Float,
        length: Float,
        width: Float,
        color: Int,
    ) {
        val angle = Math.toRadians(degrees.toDouble())
        strokePaint.color = color
        strokePaint.strokeWidth = width
        strokePaint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(
            centerX,
            centerY,
            centerX + (cos(angle) * length).toFloat(),
            centerY + (sin(angle) * length).toFloat(),
            strokePaint,
        )
        strokePaint.strokeCap = Paint.Cap.BUTT
    }

    private fun drawDate(canvas: Canvas, centerX: Float, centerY: Float, shortSide: Float) {
        textPaint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textPaint.color = 0xE6FFFFFF.toInt()
        textPaint.letterSpacing = 0.25f
        textPaint.textSize = shortSide * 0.055f
        textPaint.clearShadowLayer()
        textPaint.setShadowLayer(shortSide * 0.02f, 0f, shortSide * 0.006f, 0x99000000.toInt())
        drawCenteredText(canvas, dateText(), centerX, centerY, textPaint)
        textPaint.clearShadowLayer()
    }

    private fun drawCenteredText(canvas: Canvas, text: String, centerX: Float, centerY: Float, paint: Paint) {
        val textWidth = paint.measureText(text)
        val metrics = paint.fontMetrics
        val baseline = centerY - (metrics.ascent + metrics.descent) / 2f
        canvas.drawText(text, centerX - textWidth / 2f, baseline, paint)
    }

    // ------------------------------------------------------- dot-matrix digits

    private class Glyph(val columns: Int, val rows: IntArray)

    private fun dotColumns(text: String): Int {
        var columns = 0
        for (ch in text) columns += (glyphs[ch]?.columns ?: 3) + 1
        return max(1, columns - 1)
    }

    private fun drawDotText(canvas: Canvas, text: String, centerX: Float, centerY: Float, pitch: Float, color: Int) {
        val rows = 7
        val dotRadius = pitch * 0.40f
        val width = dotColumns(text) * pitch
        val height = rows * pitch
        var x = centerX - width / 2f
        val top = centerY - height / 2f
        fillPaint.shader = null
        fillPaint.color = color
        for (ch in text) {
            val glyph = glyphs[ch]
            if (glyph == null) {
                x += 4 * pitch
                continue
            }
            for (row in 0 until rows) {
                val bits = glyph.rows[row]
                for (column in 0 until glyph.columns) {
                    if (((bits shr (glyph.columns - 1 - column)) and 1) == 1) {
                        canvas.drawCircle(
                            x + column * pitch + pitch / 2f,
                            top + row * pitch + pitch / 2f,
                            dotRadius,
                            fillPaint,
                        )
                    }
                }
            }
            x += (glyph.columns + 1) * pitch
        }
    }

    // ----------------------------------------------------------------- border

    private fun drawBorder(canvas: Canvas, radius: Float) {
        strokePaint.color = 0x33FFFFFF
        strokePaint.strokeWidth = max(1f, resources.displayMetrics.density)
        canvas.drawRoundRect(rectF, radius, radius, strokePaint)

        if (isSelected) {
            strokePaint.color = accent
            strokePaint.strokeWidth = max(2f, resources.displayMetrics.density * 2.5f)
            val inset = strokePaint.strokeWidth / 2f
            val selectedRect = RectF(rectF.left + inset, rectF.top + inset, rectF.right - inset, rectF.bottom - inset)
            canvas.drawRoundRect(selectedRect, radius, radius, strokePaint)
        }
    }

    private companion object {
        /** 5x7 (7 rows, variable columns) dot-matrix glyphs for digits and ':'. */
        val glyphs: Map<Char, Glyph> = mapOf(
            '0' to Glyph(5, intArrayOf(0b01110, 0b10001, 0b10011, 0b10101, 0b11001, 0b10001, 0b01110)),
            '1' to Glyph(5, intArrayOf(0b00100, 0b01100, 0b00100, 0b00100, 0b00100, 0b00100, 0b01110)),
            '2' to Glyph(5, intArrayOf(0b01110, 0b10001, 0b00001, 0b00010, 0b00100, 0b01000, 0b11111)),
            '3' to Glyph(5, intArrayOf(0b11111, 0b00010, 0b00100, 0b00010, 0b00001, 0b10001, 0b01110)),
            '4' to Glyph(5, intArrayOf(0b00010, 0b00110, 0b01010, 0b10010, 0b11111, 0b00010, 0b00010)),
            '5' to Glyph(5, intArrayOf(0b11111, 0b10000, 0b11110, 0b00001, 0b00001, 0b10001, 0b01110)),
            '6' to Glyph(5, intArrayOf(0b00110, 0b01000, 0b10000, 0b11110, 0b10001, 0b10001, 0b01110)),
            '7' to Glyph(5, intArrayOf(0b11111, 0b00001, 0b00010, 0b00100, 0b01000, 0b01000, 0b01000)),
            '8' to Glyph(5, intArrayOf(0b01110, 0b10001, 0b10001, 0b01110, 0b10001, 0b10001, 0b01110)),
            '9' to Glyph(5, intArrayOf(0b01110, 0b10001, 0b10001, 0b01111, 0b00001, 0b00010, 0b01100)),
            ':' to Glyph(1, intArrayOf(0, 0, 0b1, 0, 0b1, 0, 0)),
        )
    }
}
