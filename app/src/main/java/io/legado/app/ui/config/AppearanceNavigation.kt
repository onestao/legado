package io.legado.app.ui.config

import androidx.navigation3.runtime.NavKey

internal enum class AppearanceNavRoute(val section: AppearanceSection?) : NavKey {
    OVERVIEW(null),
    THEMES(AppearanceSection.THEMES), FONTS(AppearanceSection.FONTS),
    HOME(AppearanceSection.HOME), READER(AppearanceSection.READER),
    SURFACES(AppearanceSection.SURFACES), EFFECTS(AppearanceSection.EFFECTS);

    companion object {
        fun forSection(section: AppearanceSection?) = entries.first { it.section == section }
    }
}

/** One real stack; direct search starts at its own root and returns to the caller. */
internal object AppearanceNavigation {
    fun initial(section: AppearanceSection?) = listOf(AppearanceNavRoute.forSection(section))
    fun isDestinationTarget(route: AppearanceNavRoute, rawTarget: String?): Boolean {
        val key = rawTarget?.trim()?.let(AppearanceSettingsRoutes::canonicalKey) ?: return false
        return key == (route.section?.routeKey ?: AppearanceSettingsRoutes.OVERVIEW_KEY)
    }
    fun restore(names: List<String>?, initial: List<AppearanceNavRoute>): List<AppearanceNavRoute> {
        if (names == null) return initial
        val stack = names.map { name -> AppearanceNavRoute.entries.firstOrNull { it.name == name } ?: return initial }
        return stack.takeIf { it.size == 1 || (it.size == 2 && it.first() == AppearanceNavRoute.OVERVIEW &&
            it.last() != AppearanceNavRoute.OVERVIEW) } ?: initial
    }
    fun push(stack: List<AppearanceNavRoute>, section: AppearanceSection): List<AppearanceNavRoute> =
        if (stack == listOf(AppearanceNavRoute.OVERVIEW)) stack + AppearanceNavRoute.forSection(section) else stack
    fun pop(stack: List<AppearanceNavRoute>): List<AppearanceNavRoute> =
        if (stack.size > 1) stack.dropLast(1) else stack
}
