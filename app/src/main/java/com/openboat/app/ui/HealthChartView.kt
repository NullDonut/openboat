package com.openboat.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * The dot-bar chart on the health screen: one column of dots per weekday. The
 * highlighted column (today) is drawn in the accent colour.
 */
class HealthChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var values: IntArray = intArrayOf(3, 6, 4, 7, 5, 4, 8)
        set(value) {
            field = value
            invalidate()
        }

    var labels: Array<String> = arrayOf("M", "T", "W", "T", "F", "S", "S")
        set(value) {
            field = value
            invalidate()
        }

    var highlightIndex: Int = 6
        set(value) {
            field = value
            invalidate()
        }

    var dotColor: Int = 0xFFF4F4F4.toInt()
    var highlightColor: Int = 0xFFE5484D.toInt()
    var labelColor: Int = 0xFF7C7C7C.toInt()

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        textAlign = Paint.Align.CENTER
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (values.isEmpty()) return

        val density = resources.displayMetrics.density
        val labelSize = 11f * resources.displayMetrics.scaledDensity
        labelPaint.textSize = labelSize
        labelPaint.color = labelColor

        val labelBaseline = height - 2f * density
        val dotsBottom = height - labelSize - 12f * density
        val topPadding = 6f * density
        val maxValue = values.max().coerceAtLeast(1)
        val columnWidth = width.toFloat() / values.size
        val step = (dotsBottom - topPadding) / maxValue
        val radius = min(columnWidth * 0.20f, step * 0.32f).coerceAtLeast(1f)

        for (index in values.indices) {
            val centerX = columnWidth * index + columnWidth / 2f
            dotPaint.color = if (index == highlightIndex) highlightColor else dotColor
            for (dot in 0 until values[index]) {
                val centerY = dotsBottom - dot * step - radius
                canvas.drawCircle(centerX, centerY, radius, dotPaint)
            }
            val label = labels.getOrElse(index) { "" }
            canvas.drawText(label, centerX, labelBaseline, labelPaint)
        }
    }
}
