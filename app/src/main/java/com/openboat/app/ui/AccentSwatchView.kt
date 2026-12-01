package com.openboat.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * A round colour swatch used by the accent picker. Draws a filled circle with a
 * light rim so white stays visible, plus an outer selection ring.
 */
class AccentSwatchView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var color: Int = Color.WHITE
        set(value) {
            field = value
            invalidate()
        }

    var swatchSelected: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        val centerX = width / 2f
        val centerY = height / 2f
        val ringWidth = density * 2.5f
        val radius = min(width, height) / 2f - ringWidth - density

        paint.color = color
        paint.style = Paint.Style.FILL
        canvas.drawCircle(centerX, centerY, radius, paint)

        // Rim keeps light swatches readable on the dark surface.
        ringPaint.color = 0x33FFFFFF
        ringPaint.strokeWidth = density
        canvas.drawCircle(centerX, centerY, radius, ringPaint)

        if (swatchSelected) {
            ringPaint.color = Color.WHITE
            ringPaint.strokeWidth = ringWidth
            canvas.drawCircle(centerX, centerY, radius + ringWidth, ringPaint)
        }
    }
}
