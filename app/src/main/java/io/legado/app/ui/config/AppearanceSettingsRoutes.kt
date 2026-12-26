package io.legado.app.ui.config

import androidx.annotation.StringRes
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.lib.theme.UiDesignPreferences

/** Stable route keys; redesigning the page does not rename any stored preferences or packages. */
internal object AppearanceSettingsRoutes {
    const val OVERVIEW_KEY = "theme_setting"
    const val KIT_MANAGE = "appearanceKit"
    const val COLOR_EDITOR = "appearance_color_editor"
    const val FONT_EDITOR = "appearance_font_editor"
    const val BACKGROUND_EDITOR = "appearance_background_editor"
    const val SURFACE_EDITOR = "appearance_surface_editor"
    const val EDITOR_GROUP_EXTRA = "appearanceEditorGroup"
    const val SECTION_EXTRA = "appearanceSection"
    const val LEGACY_CAPSULE_KEY = "read_aloud_capsule_manage"

    val movedFromOther = setOf(PreferKey.defaultHomePage, PreferKey.highBrush, PreferKey.antiAlias)
    val quickKeys = setOf(UiDesignPreferences.ENGINE, PreferKey.themeMode, UiDesignPreferences.COLOR_MODE)

    /** One canonical route for each old field, including independently stored night variants. */
    val aliases = linkedMapOf(
        PreferKey.themeMode to listOf("appearance_eink_toggle"),
        COLOR_EDITOR to listOf(PreferKey.cPrimary, PreferKey.cNPrimary, PreferKey.cAccent, PreferKey.cNAccent,
            PreferKey.cBackground, PreferKey.cNBackground, PreferKey.cBBackground, PreferKey.cNBBackground,
            PreferKey.tNavBar, PreferKey.tNavBarN),
        FONT_EDITOR to listOf(PreferKey.fontScale, PreferKey.fontScaleN, PreferKey.uiFontPath, PreferKey.uiFontPathN,
            PreferKey.titleFontPath, PreferKey.titleFontPathN, PreferKey.uiFontColor, PreferKey.uiFontColorN,
            PreferKey.titleFontColor, PreferKey.titleFontColorN),
        BACKGROUND_EDITOR to listOf(PreferKey.bgImage, PreferKey.bgImageN, PreferKey.bgImageBlurring,
            PreferKey.bgImageNBlurring, PreferKey.bgImageCrop, PreferKey.bgImageNCrop, PreferKey.bookInfoBgImage,
            PreferKey.bookInfoBgImageN, PreferKey.panelBgImage, PreferKey.panelBgImageN,
            PreferKey.panelBgScaleType, PreferKey.panelBgScaleTypeN),
        SURFACE_EDITOR to listOf(PreferKey.uiCornerEffectLevel, PreferKey.uiCornerScale, PreferKey.uiCornerScaleN,
            PreferKey.uiLayoutAlpha, PreferKey.uiLayoutAlphaN, PreferKey.dialogAlpha, PreferKey.dialogAlphaN,
            PreferKey.panelBorderColor, PreferKey.panelBorderColorN, PreferKey.panelBorderAlpha, PreferKey.panelBorderAlphaN,
            PreferKey.themeCardColor, PreferKey.themeCardColorN, PreferKey.themeMutedColor, PreferKey.themeMutedColorN,
            PreferKey.themeSearchFieldBackgroundColor, PreferKey.themeSearchFieldBackgroundColorN,
            PreferKey.themeTabBackgroundColor, PreferKey.themeTabBackgroundColorN, PreferKey.themeShelfColor,
            PreferKey.themeShelfColorN, PreferKey.themeCardShadow, PreferKey.themeCardShadowN,
            PreferKey.themeCardBackgroundBlur, PreferKey.themeCardBackgroundBlurN, PreferKey.uiCornerSearchFollow,
            PreferKey.uiCornerSearchFollowN, PreferKey.uiCornerReplyFollow, PreferKey.uiCornerReplyFollowN),
        "navigation_bar_manage" to listOf(PreferKey.bottomBarLayoutMode, PreferKey.bottomBarEffectMode,
            PreferKey.mainLayoutPreset, PreferKey.bottomBarSidebarGravity, PreferKey.liquidGlassLevel,
            PreferKey.frostedGlassLevel, PreferKey.navigationBarPackageDay, PreferKey.navigationBarPackageNight)
    )

    fun canonicalKey(key: String): String = aliases.entries.firstOrNull { key in it.value }?.key ?: key
    fun searchAliases(key: String): List<String> = aliases[key].orEmpty()

    fun resolveConfigTag(tag: String?, targetKey: String?): String? =
        if (tag == ConfigTag.OTHER_CONFIG && targetKey?.trim() in movedFromOther) ConfigTag.THEME_CONFIG
        else tag

    fun isLegacyCapsuleTarget(tag: String?, targetKey: String?): Boolean =
        tag == ConfigTag.THEME_CONFIG && targetKey?.trim() == LEGACY_CAPSULE_KEY

    private val keys = linkedMapOf(
        AppearanceSection.THEMES to (quickKeys + setOf(KIT_MANAGE, "theme_manage", COLOR_EDITOR,
            UiDesignPreferences.SEED_ARGB, UiDesignPreferences.PALETTE_STYLE, PreferKey.launcherIcon)),
        AppearanceSection.FONTS to setOf(UiDesignPreferences.FONT_SCALE, FONT_EDITOR),
        AppearanceSection.HOME to setOf(PreferKey.defaultHomePage, PreferKey.mainDoubleBackExit, "navigation_bar_manage", "top_bar_manage",
            "discoverySubscriptionSettings", PreferKey.mainTransparentStatusBar, PreferKey.immersiveManageBar,
            ConfigTag.WELCOME_CONFIG),
        AppearanceSection.READER to setOf("bubble_manage", "epub_loading_templates", "share_note_template_manage"),
        AppearanceSection.SURFACES to setOf(BACKGROUND_EDITOR, SURFACE_EDITOR, "book_info_manage", ConfigTag.COVER_CONFIG),
        AppearanceSection.EFFECTS to setOf(UiDesignPreferences.GLASS, UiDesignPreferences.GLASS_BLUR,
            UiDesignPreferences.READER_GLASS_OPACITY, PreferKey.highBrush, PreferKey.antiAlias) + UiDesignPreferences.glassSurfaceKeys
    )

    fun groupFor(key: String): AppearanceSection? = keys.entries.firstOrNull { canonicalKey(key) in it.value }?.key

    /** Quick controls live only at the overview. Search resolves the exact old field to
     * its category; explicit group navigation never performs a setting action by itself. */
    fun sectionForTarget(targetKey: String?): AppearanceSection? {
        val canonical = targetKey?.trim()?.let(::canonicalKey) ?: return null
        if (canonical in quickKeys) return null
        return AppearanceSection.entries.firstOrNull { it.routeKey == canonical } ?: groupFor(canonical)
    }
}

internal enum class AppearanceSection(@param:StringRes val titleRes: Int, @param:StringRes val summaryRes: Int) {
    THEMES(R.string.appearance_group_themes, R.string.appearance_group_themes_summary),
    FONTS(R.string.appearance_group_fonts, R.string.appearance_group_fonts_summary),
    HOME(R.string.appearance_group_home, R.string.appearance_group_home_summary),
    READER(R.string.appearance_group_reader, R.string.appearance_group_reader_summary),
    SURFACES(R.string.appearance_group_surfaces, R.string.appearance_group_surfaces_summary),
    EFFECTS(R.string.appearance_group_effects, R.string.appearance_group_effects_summary);

    val routeKey get() = "appearance_group_" + name.lowercase()

    companion object {
        fun fromName(name: String?): AppearanceSection? = entries.firstOrNull { it.name == name }
    }
}

internal enum class AppearanceThemeEditorGroup(val tabIndex: Int) {
    COLOR(0), IMAGE(1), INTERFACE(2), FONT(3)
}
