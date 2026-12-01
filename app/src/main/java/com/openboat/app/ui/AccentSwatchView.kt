package com.openboat.app.ui

import android.animation.ValueAnimator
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

    /** 0 = unselected, 1 = fully selected. Animated so the ring grows in. */
    var selectionProgress: Float = 0f
        private set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    private var selectionAnimator: ValueAnimator? = null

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

        if (selectionProgress > 0f) {
            ringPaint.color = Color.WHITE
            ringPaint.alpha = (255 * selectionProgress).toInt()
            ringPaint.strokeWidth = ringWidth * (0.5f + 0.5f * selectionProgress)
            canvas.drawCircle(centerX, centerY, radius + ringWidth, ringPaint)
        }
    }

    /** Grows or shrinks the selection ring, respecting the system animation scale. */
    fun setSelectedAnimated(selected: Boolean, animate: Boolean = true) {
        val target = if (selected) 1f else 0f
        selectionAnimator?.cancel()
        if (!animate || selectionProgress == target || !ValueAnimator.areAnimatorsEnabled()) {
            selectionProgress = target
            return
        }
        selectionAnimator = ValueAnimator.ofFloat(selectionProgress, target).apply {
            duration = 220L
            interpolator = UiMotion.EASE
            addUpdateListener { selectionProgress = it.animatedValue as Float }
            start()
        }
    }
}
