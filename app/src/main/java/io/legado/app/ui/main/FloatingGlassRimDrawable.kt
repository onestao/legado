package io.legado.app.ui.main

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable

/** Interactive reflection on top of the existing real native backdrop renderer.
 * This is a rim only, never used to simulate missing blur. No bitmap, capture or own frame loop. */
internal class FloatingGlassRimDrawable(
    private val material: GradientDrawable,
    private val cornerRadius: Float,
    private val oval: Boolean,
    private val rimWidth: Float
) : Drawable() {
    private val rect = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = rimWidth }
    private var pointerX = 0f
    private var pointerY = 0f
    private var highlight = 0f
    private var release: ValueAnimator? = null
    private var visibleAlpha = 255

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        material.bounds = bounds
        rect.set(bounds)
        rect.inset(rimWidth / 2f, rimWidth / 2f)
    }

    /** Observe actual motion without owning/consuming any clickable or drag gestures. */
    fun moveLight(x: Float, y: Float, active: Boolean, motionEnabled: Boolean) {
        if (active && motionEnabled) {
            release?.cancel(); release = null
            pointerX = x.coerceIn(rect.left, rect.right.coerceAtLeast(rect.left))
            pointerY = y.coerceIn(rect.top, rect.bottom.coerceAtLeast(rect.top))
            highlight = 1f
            invalidateSelf()
        } else if (!motionEnabled) {
            release?.cancel(); release = null
            if (highlight != 0f) { highlight = 0f; invalidateSelf() }
        } else if (highlight > 0f && release == null) {
            release = ValueAnimator.ofFloat(highlight, 0f).apply {
                duration = 180
                addUpdateListener { highlight = it.animatedValue as Float; invalidateSelf() }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        release = null
                    }
                })
                start()
            }
        }
    }

    override fun draw(canvas: Canvas) {
        material.draw(canvas)
        if (highlight <= 0f || rect.isEmpty) return
        val alpha = (visibleAlpha * .9f * highlight).toInt().coerceIn(0, 255)
        paint.shader = RadialGradient(pointerX, pointerY, (rect.height() * 1.2f).coerceAtLeast(1f),
            intArrayOf(Color.argb(alpha, 255, 255, 255), Color.TRANSPARENT),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
        if (oval) canvas.drawOval(rect, paint)
        else canvas.drawRoundRect(rect, cornerRadius, cornerRadius, paint)
        paint.shader = null
    }

    override fun setAlpha(alpha: Int) { visibleAlpha = alpha; material.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { material.colorFilter = colorFilter; paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Android") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
