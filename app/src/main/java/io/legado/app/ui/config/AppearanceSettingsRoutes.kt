package io.legado.app.ui.config

import io.legado.app.constant.PreferKey

/** One top-level entry; legacy preference targets remain addressable after moving pages. */
internal object AppearanceSettingsRoutes {
    const val OVERVIEW_KEY = "theme_setting"
    const val KIT_MANAGE = "appearanceKit"
    const val FONT_EDITOR = "appearance_font_editor"
    const val BACKGROUND_EDITOR = "appearance_background_editor"
    const val SURFACE_EDITOR = "appearance_surface_editor"
    const val EDITOR_GROUP_EXTRA = "appearanceEditorGroup"
    const val LEGACY_CAPSULE_KEY = "read_aloud_capsule_manage"

    val movedFromOther = setOf(PreferKey.defaultHomePage, PreferKey.highBrush, PreferKey.antiAlias)

    fun resolveConfigTag(tag: String?, targetKey: String?): String? =
        if (tag == ConfigTag.OTHER_CONFIG && targetKey?.trim() in movedFromOther) ConfigTag.THEME_CONFIG
        else tag

    fun isLegacyCapsuleTarget(tag: String?, targetKey: String?): Boolean =
        tag == ConfigTag.THEME_CONFIG && targetKey?.trim() == LEGACY_CAPSULE_KEY
}

internal enum class AppearanceThemeEditorGroup(val tabIndex: Int) {
    IMAGE(1), INTERFACE(2), FONT(3)
}
