package io.legado.app.ui.main

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import kotlin.math.min

/**
 * The entire actual floating bar (native backdrop, rim, indicator and row)
 * expands as one drawing. No View scale/translation or layout change: pointer
 * coordinates, Compose slot geometry, accessibility and source rect remain fixed.
 */
class MainNavigationPressLayout @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {
    internal var pressMotionEnabled: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (!value) resetPress()
        }
    internal var visualPressScale: Float = 1f
        private set
    private var motion: ValueAnimator? = null
    private var activePointer = -1

    private fun targetScale(): Float {
        val group = parent as? ViewGroup ?: return 1f
        if (width <= 0 || height <= 0) return 1f
        // Keep the expanded rim within horizontal parent bounds and clear the
        // independent search button or other visible sibling. Retain 1 px gap.
        var room = min(left, group.width - right).coerceAtLeast(0)
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child === this || child.visibility != View.VISIBLE ||
                child.bottom <= top || child.top >= bottom) continue
            if (child.left >= right) room = min(room, child.left - right)
            if (child.right <= left) room = min(room, left - child.right)
        }
        return 1f + min(.05f, (room - 1).coerceAtLeast(0) * 2f / width)
    }

    private fun animatePress(pressed: Boolean) {
        motion?.cancel()
        if (!pressMotionEnabled) { resetPress(); return }
        val target = if (pressed) targetScale() else 1f
        motion = ValueAnimator.ofFloat(visualPressScale, target).apply {
            duration = if (pressed) 110L else 260L
            interpolator = if (pressed) DecelerateInterpolator() else OvershootInterpolator(.65f)
            addUpdateListener {
                visualPressScale = (it.animatedValue as Float).coerceIn(.985f, targetScale())
                invalidate()
            }
            start()
        }
    }

    private fun resetPress() {
        activePointer = -1
        motion?.cancel()
        motion = null
        visualPressScale = 1f
        invalidate()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // Observe events but do not consume, intercept, or synthesize them.
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointer = event.getPointerId(0)
                if (pressMotionEnabled) animatePress(true)
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                activePointer = -1
                if (visualPressScale != 1f || motion?.isRunning == true) animatePress(false)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) == activePointer) {
                    activePointer = -1
                    animatePress(false)
                }
            }
        }
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN && !handled) resetPress()
        return handled
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (visualPressScale == 1f) { super.dispatchDraw(canvas); return }
        val save = canvas.save()
        canvas.scale(visualPressScale, visualPressScale, width / 2f, height / 2f)
        try { super.dispatchDraw(canvas) } finally { canvas.restoreToCount(save) }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) resetPress()
    }

    override fun onDetachedFromWindow() {
        resetPress()
        super.onDetachedFromWindow()
    }
}
