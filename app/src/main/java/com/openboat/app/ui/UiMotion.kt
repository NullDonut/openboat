package com.openboat.app.ui

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.TextView

/**
 * Small motion helpers shared by the screens. The timing curve is the same
 * ease-out used by iOS-style interfaces, and every animation checks the
 * system animator scale so "remove animations" is respected.
 */
object UiMotion {

    val EASE = PathInterpolator(0.32f, 0f, 0.16f, 1f)

    private const val PRESSED_SCALE = 0.96f

    /** Adds a short scale-down press effect without stealing the click. */
    fun press(view: View) {
        view.setOnTouchListener { target, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> target.animate()
                    .scaleX(PRESSED_SCALE)
                    .scaleY(PRESSED_SCALE)
                    .setDuration(120L)
                    .setInterpolator(EASE)
                    .start()

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> target.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(200L)
                    .setInterpolator(EASE)
                    .start()
            }
            false
        }
    }

    fun pressAll(vararg views: View) {
        views.forEach { press(it) }
    }

    /** Cross-fades a screen in with a small upward drift. */
    fun enter(view: View) {
        view.animate().cancel()
        view.visibility = View.VISIBLE
        if (!ValueAnimator.areAnimatorsEnabled()) {
            view.alpha = 1f
            view.translationY = 0f
            return
        }
        view.alpha = 0f
        view.translationY = 14f * view.resources.displayMetrics.density
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(260L)
            .setInterpolator(EASE)
            .start()
    }

    /** Fades a screen out and hides it, resetting its properties afterwards. */
    fun exit(view: View) {
        view.animate().cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            view.visibility = View.GONE
            view.alpha = 1f
            view.translationY = 0f
            return
        }
        view.animate()
            .alpha(0f)
            .translationY(-10f * view.resources.displayMetrics.density)
            .setDuration(150L)
            .setInterpolator(EASE)
            .withEndAction {
                view.visibility = View.GONE
                view.alpha = 1f
                view.translationY = 0f
            }
            .start()
    }

    /** Animates a text colour change instead of snapping it. */
    fun animateTextColor(view: TextView, color: Int) {
        val from = view.currentTextColor
        if (from == color || !ValueAnimator.areAnimatorsEnabled()) {
            view.setTextColor(color)
            return
        }
        ValueAnimator.ofObject(ArgbEvaluator(), from, color).apply {
            duration = 220L
            interpolator = EASE
            addUpdateListener { view.setTextColor(it.animatedValue as Int) }
            start()
        }
    }
}
