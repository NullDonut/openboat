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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Renders the watch face for a TouchGUI dial on an Android [Canvas].
 *
 * The five time layouts are the ones the watch firmware actually exposes
 * (`TimePosition` 1, 3, 4, 5 and 7). Their geometry was measured from the
 * vendor's own style previews so the app shows the same arrangement the watch
 * will render: top-left, centred, lower, top-right, and stacked thin digits.
 * Everything is drawn in code - no vendor artwork or fonts are bundled.
 *
 * The photo is cover-cropped into the panel aspect ratio. The time is white and
 * the date uses the accent colour, matching the app's accent picker.
 */
class WatchPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var photo: Bitmap? = null
        set(value) {
            field = value
            invalidate()
        }

    /** TouchGUI `TimePosition` (1, 3, 4, 5, 7) or a custom preview style (9-11). */
    var timePosition: Int = 7
        set(value) {
            field = if (value in TIME_POSITIONS || value in CUSTOM_STYLE_POSITIONS) value else 7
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

    private var fixedMinuteOfDay: Int = 12 * 60 + 30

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
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        isSubpixelText = true
    }
    private val rectF = RectF()
    private val path = Path()

    private val timeTypeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    private val stackedTypeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
    private val dateTypeface = Typeface.create("sans-serif-light", Typeface.NORMAL)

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

        val radius = min(panelWidth, panelHeight) * 0.12f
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
                intArrayOf(0xFF0B0B0B.toInt(), 0xFF000000.toInt()),
                null,
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(rect, fillPaint)
            fillPaint.shader = null
        }
    }

    // ------------------------------------------------------------------ clock

    private fun drawClock(canvas: Canvas, rect: RectF) {
        val now = Calendar.getInstance()
        val hour: Int
        val minute: Int
        if (live) {
            hour = now.get(Calendar.HOUR_OF_DAY)
            minute = now.get(Calendar.MINUTE)
        } else {
            hour = fixedMinuteOfDay / 60
            minute = fixedMinuteOfDay % 60
        }

        // Geometry is expressed in the watch panel's own 240x282 space, then
        // scaled to the measured rect.
        val sx = rect.width() / PANEL_WIDTH
        val sy = rect.height() / PANEL_HEIGHT
        val time = String.format(Locale.US, "%02d:%02d", hour, minute)
        val hourText = String.format(Locale.US, "%02d", hour)
        val minuteText = String.format(Locale.US, "%02d", minute)
        val date = dateText()

        when (timePosition) {
            1 -> {
                drawText(canvas, time, rect.left + 40f * sx, rect.top + 73f * sy, 112.6f * sx, timeTypeface, Paint.Align.LEFT)
                drawDate(canvas, date, rect.left + 39.1f * sx, rect.top + 111.5f * sy, 79.1f * sx, Paint.Align.LEFT)
            }
            3 -> {
                drawText(canvas, time, rect.left + 119.8f * sx, rect.top + 73f * sy, 112.6f * sx, timeTypeface, Paint.Align.CENTER)
                drawDate(canvas, date, rect.left + 120.4f * sx, rect.top + 111.5f * sy, 79.1f * sx, Paint.Align.CENTER)
            }
            4 -> {
                drawDate(canvas, date, rect.left + 120.4f * sx, rect.top + 175.9f * sy, 79.1f * sx, Paint.Align.CENTER)
                drawText(canvas, time, rect.left + 122.4f * sx, rect.top + 234.1f * sy, 112.6f * sx, timeTypeface, Paint.Align.CENTER)
            }
            5 -> {
                drawText(canvas, time, rect.left + 200.9f * sx, rect.top + 73f * sy, 112.6f * sx, timeTypeface, Paint.Align.RIGHT)
                drawDate(canvas, date, rect.left + 203f * sx, rect.top + 111.5f * sy, 79.1f * sx, Paint.Align.RIGHT)
            }
            in CUSTOM_STYLE_POSITIONS -> {
                drawCustomStyle(
                    canvas, rect, sx, sy, timePosition, time, hour, minute, date,
                )
            }
            else -> {
                // Position 7: thin stacked hour and minute, date below.
                drawText(canvas, hourText, rect.left + 122f * sx, rect.top + 113.7f * sy, 103f * sx, stackedTypeface, Paint.Align.CENTER)
                drawText(canvas, minuteText, rect.left + 120.2f * sx, rect.top + 209f * sy, 101.3f * sx, stackedTypeface, Paint.Align.CENTER)
                drawDate(canvas, date, rect.left + 119.6f * sx, rect.top + 252.5f * sy, 73f * sx, Paint.Align.CENTER)
            }
        }
    }

    private fun drawText(
        canvas: Canvas,
        text: String,
        x: Float,
        baseline: Float,
        targetWidth: Float,
        typeface: Typeface,
        align: Paint.Align,
    ) {
        textPaint.typeface = typeface
        textPaint.color = TIME_COLOR
        textPaint.letterSpacing = 0f
        textPaint.textAlign = align
        textPaint.textSize = fittedSize(text, targetWidth)
        canvas.drawText(text, x, baseline, textPaint)
    }

    private fun drawDate(
        canvas: Canvas,
        text: String,
        x: Float,
        baseline: Float,
        targetWidth: Float,
        align: Paint.Align,
    ) {
        textPaint.typeface = dateTypeface
        textPaint.color = accent
        textPaint.letterSpacing = 0.02f
        textPaint.textAlign = align
        // Size the date from a fixed sample so shorter dates do not grow.
        textPaint.textSize = fittedSize("MON 04", targetWidth)
        canvas.drawText(text, x, baseline, textPaint)
    }

    /** Picks the text size that makes [sample] measure [targetWidth] wide. */
    private fun fittedSize(sample: String, targetWidth: Float): Float {
        textPaint.textSize = 100f
        val measured = textPaint.measureText(sample)
        return if (measured > 0f) 100f * targetWidth / measured else 100f
    }

    private fun dateText(): String =
        SimpleDateFormat("EEE dd", Locale.US).format(Calendar.getInstance().time)
            .uppercase(Locale.US)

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

    /**
     * Draws the three custom preview styles that only exist in OpenBoat:
     * 9 = minimal centred time, 10 = digital time over an accent pill,
     * 11 = a simple analogue dial. They are preview-only and never change the
     * TouchGUI style bits written into the uploaded template.
     */
    private fun drawCustomStyle(
        canvas: Canvas,
        rect: RectF,
        sx: Float,
        sy: Float,
        position: Int,
        time: String,
        hour: Int,
        minute: Int,
        date: String,
    ) {
        when (position) {
            9 -> {
                // Nothing style: one line of time, no date.
                drawText(
                    canvas,
                    time,
                    rect.left + 120f * sx,
                    rect.top + 160f * sy,
                    120f * sx,
                    timeTypeface,
                    Paint.Align.CENTER,
                )
            }
            10 -> {
                // Digital style: time over a translucent accent panel.
                fillPaint.color = accent
                fillPaint.alpha = 40
                val bgRect = RectF(
                    rect.left + 40f * sx,
                    rect.top + 130f * sy,
                    rect.right - 40f * sx,
                    rect.top + 230f * sy,
                )
                canvas.drawRoundRect(bgRect, 15f * sx, 15f * sy, fillPaint)
                fillPaint.alpha = 255
                drawText(
                    canvas,
                    time,
                    rect.left + 120f * sx,
                    rect.top + 190f * sy,
                    120f * sx,
                    timeTypeface,
                    Paint.Align.CENTER,
                )
            }
            11 -> {
                // Analog style: hour and minute hands with the date below.
                val centerX = rect.left + 120f * sx
                val centerY = rect.top + 150f * sy
                val radius = 58f * sx

                val hourAngle = (hour % 12) * 30f + minute * 0.5f - 90f
                val hourX = centerX + Math.cos(Math.toRadians(hourAngle.toDouble())) * radius * 0.5f
                val hourY = centerY + Math.sin(Math.toRadians(hourAngle.toDouble())) * radius * 0.5f
                strokePaint.color = TIME_COLOR
                strokePaint.strokeWidth = 4f * sx
                canvas.drawLine(centerX, centerY, hourX.toFloat(), hourY.toFloat(), strokePaint)

                val minuteAngle = minute * 6f - 90f
                val minuteX = centerX + Math.cos(Math.toRadians(minuteAngle.toDouble())) * radius * 0.72f
                val minuteY = centerY + Math.sin(Math.toRadians(minuteAngle.toDouble())) * radius * 0.72f
                strokePaint.strokeWidth = 2f * sx
                canvas.drawLine(centerX, centerY, minuteX.toFloat(), minuteY.toFloat(), strokePaint)

                fillPaint.color = accent
                fillPaint.alpha = 255
                canvas.drawCircle(centerX, centerY, 4f * sx, fillPaint)

                drawDate(
                    canvas,
                    date,
                    centerX,
                    rect.top + 252.5f * sy,
                    73f * sx,
                    Paint.Align.CENTER,
                )
            }
        }
    }

    private companion object {
        const val TIME_COLOR = 0xFFF4F4F4.toInt()
        const val PANEL_WIDTH = 240f
        const val PANEL_HEIGHT = 282f
        val TIME_POSITIONS = intArrayOf(1, 3, 4, 5, 7)
        val CUSTOM_STYLE_POSITIONS = intArrayOf(9, 10, 11)
    }
}
