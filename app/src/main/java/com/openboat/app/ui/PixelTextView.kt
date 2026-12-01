package com.openboat.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.View
import java.util.Calendar
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Draws text with the square [PixelFont]. Used for the large clock on the home
 * screen (two stacked lines, updated every second) and for big statistics such
 * as the step count on the health screen. Text scales to fill the view.
 */
class PixelTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    enum class Align { LEFT, CENTER, RIGHT }

    var text: String = ""
        set(value) {
            field = value
            invalidate()
        }

    var color: Int = Color.WHITE
        set(value) {
            field = value
            invalidate()
        }

    /** When true the view draws the current hour and minute on two lines. */
    var stackedClock: Boolean = false
        set(value) {
            field = value
            if (value && live) startTicking() else stopTicking()
            invalidate()
        }

    var live: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (value) startTicking() else stopTicking()
            invalidate()
        }

    var cellFraction: Float = 0.84f
    var gapRows: Int = 2
    var align: Align = Align.LEFT
        set(value) {
            field = value
            invalidate()
        }

    private var fixedMinuteOfDay: Int = 9 * 60 + 41

    fun setFixedTime(hour: Int, minute: Int) {
        fixedMinuteOfDay = (hour * 60 + minute).coerceIn(0, 24 * 60 - 1)
        invalidate()
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            invalidate()
            handler.postDelayed(this, 1_000L)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (live && stackedClock) startTicking()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopTicking()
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

        val fallbackWidth = (200f * resources.displayMetrics.density).roundToInt()
        val width = if (widthMode == MeasureSpec.EXACTLY) widthSize else {
            if (widthMode == MeasureSpec.AT_MOST) min(widthSize, fallbackWidth) else fallbackWidth
        }
        val height = if (heightMode == MeasureSpec.EXACTLY) heightSize else {
            if (heightMode == MeasureSpec.AT_MOST) min(heightSize, (100f * resources.displayMetrics.density).roundToInt())
            else (100f * resources.displayMetrics.density).roundToInt()
        }
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val content = if (stackedClock) {
            val now = Calendar.getInstance()
            val hour = if (live) now.get(Calendar.HOUR_OF_DAY) else fixedMinuteOfDay / 60
            val minute = if (live) now.get(Calendar.MINUTE) else fixedMinuteOfDay % 60
            String.format(Locale.US, "%02d\n%02d", hour, minute)
        } else {
            text
        }
        if (content.isEmpty()) return

        val lines = content.split('\n')
        val maxColumns = lines.maxOf { PixelFont.columns(it) }.coerceAtLeast(1)
        val contentRows = 7 * lines.size + (lines.size - 1) * gapRows

        val availableWidth = (width - paddingLeft - paddingRight).toFloat()
        val availableHeight = (height - paddingTop - paddingBottom).toFloat()
        if (availableWidth <= 0f || availableHeight <= 0f) return

        val pitch = min(availableWidth / maxColumns, availableHeight / contentRows)
        val contentHeight = contentRows * pitch
        var top = paddingTop + (availableHeight - contentHeight) / 2f

        for (line in lines) {
            val lineWidth = PixelFont.columns(line) * pitch
            val left = paddingLeft + when (align) {
                Align.LEFT -> 0f
                Align.CENTER -> (availableWidth - lineWidth) / 2f
                Align.RIGHT -> availableWidth - lineWidth
            }
            PixelFont.draw(canvas, line, left, top, pitch, color, paint, cellFraction)
            top += (7 + gapRows) * pitch
        }
    }
}
