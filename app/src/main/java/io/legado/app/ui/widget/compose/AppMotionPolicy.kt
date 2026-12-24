package io.legado.app.ui.widget.compose

/** Presentation decisions only. Never owns navigation state or dispatches a business action. */
internal object AppMotionPolicy {
    fun reduced(eInk: Boolean, systemAnimatorScale: Float): Boolean =
        eInk || !systemAnimatorScale.isFinite() || systemAnimatorScale <= 0f

    /** Logical push/pop becomes physical slide direction in RTL. */
    fun direction(forward: Boolean, rtl: Boolean): Int =
        (if (forward) 1 else -1) * (if (rtl) -1 else 1)
}

internal data class ChromeActionRole(val primary: Boolean, val danger: Boolean, val menu: Boolean)
internal data class ChromeActionPlan(val direct: List<Int>, val overflow: List<Int>)

/** Stable menu indices ensure labels/callbacks do not become associated with a different action. */
internal object AppChromeActionPolicy {
    fun topSlots(widthDp: Float, fontScale: Float, hasBack: Boolean): Int {
        val titleReserve = 132f * fontScale.coerceIn(1f, 2f)
        val backReserve = if (hasBack) 48f else 8f
        return ((widthDp - titleReserve - backReserve - 16f) / 48f).toInt().coerceIn(1, 3)
    }

    fun topPlan(actions: List<ChromeActionRole>, slots: Int): ChromeActionPlan {
        if (actions.size <= slots.coerceAtLeast(1)) return ChromeActionPlan(actions.indices.toList(), emptyList())
        // An existing menu is always discoverable, and a declared primary action takes precedence.
        val order = actions.indices.filter { actions[it].primary && !actions[it].menu } +
            actions.indices.reversed().filter { !actions[it].primary && !actions[it].menu && !actions[it].danger }
        val direct = order.distinct().take((slots - 1).coerceAtLeast(0)).sorted()
        return ChromeActionPlan(direct, actions.indices.filterNot { it in direct })
    }

    /** Never make deletion the prominent default batch action. It remains in the menu. */
    fun batchPrimary(actions: List<ChromeActionRole>): Int? =
        actions.indices.firstOrNull { actions[it].primary && !actions[it].danger && !actions[it].menu }
            ?: actions.indices.lastOrNull { !actions[it].danger && !actions[it].menu }
}
