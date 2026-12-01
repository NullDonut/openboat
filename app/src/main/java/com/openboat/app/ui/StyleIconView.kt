package com.openboat.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * A compact icon for one entry of the style library: a digital time, an analog
 * clock, a bold time, or a 3x3 dot grid. Purely decorative; selection is drawn
 * by the tile that hosts it.
 */
class StyleIconView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var style: WatchPreviewView.Style = WatchPreviewView.Style.DOTS
        set(value) {
            field = value
            invalidate()
        }

    var iconColor: Int = 0xFFF4F4F4.toInt()
    var accent: Int = Color.RED

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val shortSide = min(width, height).toFloat()
        if (shortSide <= 0f) return
        val centerX = width / 2f
        val centerY = height / 2f

        when (style) {
            WatchPreviewView.Style.ANALOG -> drawAnalog(canvas, centerX, centerY, shortSide)
            WatchPreviewView.Style.DOTS -> drawDots(canvas, centerX, centerY, shortSide)
            WatchPreviewView.Style.BOLD -> drawDigital(canvas, centerX, centerY, shortSide, true)
            else -> drawDigital(canvas, centerX, centerY, shortSide, false)
        }
    }

    private fun drawDigital(canvas: Canvas, centerX: Float, centerY: Float, shortSide: Float, bold: Boolean) {
        text.typeface = Typeface.create(
            if (bold) "sans-serif-black" else "monospace",
            if (bold) Typeface.BOLD else Typeface.NORMAL,
        )
        text.color = iconColor
        text.letterSpacing = 0.02f
        text.textSize = shortSide * if (bold) 0.24f else 0.20f
        val value = "09:41"
        val width = text.measureText(value)
        val metrics = text.fontMetrics
        val baseline = centerY - (metrics.ascent + metrics.descent) / 2f
        canvas.drawText(value, centerX - width / 2f, baseline, text)
    }

    private fun drawAnalog(canvas: Canvas, centerX: Float, centerY: Float, shortSide: Float) {
        val radius = shortSide * 0.28f
        stroke.color = iconColor
        stroke.strokeWidth = shortSide * 0.028f
        canvas.drawCircle(centerX, centerY, radius, stroke)

        stroke.strokeWidth = shortSide * 0.032f
        canvas.drawLine(centerX, centerY, centerX + radius * 0.42f, centerY - radius * 0.42f, stroke)
        canvas.drawLine(centerX, centerY, centerX - radius * 0.10f, centerY - radius * 0.62f, stroke)

        fill.color = iconColor
        canvas.drawCircle(centerX, centerY, shortSide * 0.026f, fill)
    }

    private fun drawDots(canvas: Canvas, centerX: Float, centerY: Float, shortSide: Float) {
        fill.color = iconColor
        val step = shortSide * 0.235f
        val radius = shortSide * 0.085f
        for (row in -1..1) {
            for (column in -1..1) {
                canvas.drawCircle(
                    centerX + column * step,
                    centerY + row * step,
                    radius,
                    fill,
                )
            }
        }
    }
}
