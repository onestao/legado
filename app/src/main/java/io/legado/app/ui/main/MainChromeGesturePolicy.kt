package io.legado.app.ui.main

import kotlin.math.abs

/** Actual physical slots, not enum indices; accommodates RTL and dynamic menu. */
internal object MainChromeGesturePolicy {
    data class Slot(val menuId: Int, val left: Float, val top: Float,
        val right: Float, val bottom: Float, val enabled: Boolean) {
        val center: Float get() = (left + right) / 2f
        val width: Float get() = right - left
        fun valid() = left.isFinite() && right.isFinite() && top.isFinite() &&
            bottom.isFinite() && right > left && bottom > top
        fun contains(x: Float, y: Float) = valid() &&
            x >= left && x < right && y >= top && y < bottom
    }

    enum class Motion { Pending, Horizontal, Rejected }
    fun classify(dx: Float, dy: Float, slop: Float): Motion {
        if (!dx.isFinite() || !dy.isFinite() || !slop.isFinite() || slop <= 0) return Motion.Rejected
        if (abs(dx) <= slop && abs(dy) <= slop) return Motion.Pending
        return if (abs(dx) > abs(dy) && abs(dx) > slop) Motion.Horizontal else Motion.Rejected
    }

    fun target(slots: Collection<Slot>, x: Float, y: Float): Slot? =
        slots.singleOrNull { it.enabled && it.contains(x, y) }

    fun commitTarget(slots: Collection<Slot>, x: Float, y: Float, selected: Int,
        claimed: Boolean, cancelled: Boolean): Int? =
        if (claimed && !cancelled) target(slots, x, y)?.menuId?.takeIf { it != selected } else null
}
