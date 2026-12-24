package io.legado.app.ui.config

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import androidx.core.view.MenuProvider
import com.jaredrummler.android.colorpicker.ColorPickerDialog
import com.jaredrummler.android.colorpicker.ColorPickerDialogListener
import io.legado.app.R
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.help.LauncherIconHelp
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.EpubLoadingTemplateStore
import io.legado.app.help.config.ThemeConfig
import io.legado.app.lib.prefs.ColorPreference
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiDesignSettings
import io.legado.app.ui.book.read.ReadAloudCapsuleStyle
import io.legado.app.ui.config.compose.ComposeSettingFragment
import io.legado.app.ui.config.compose.SettingActionSpec
import io.legado.app.ui.config.compose.SettingChoiceOption
import io.legado.app.ui.config.compose.SettingChoiceSpec
import io.legado.app.ui.config.compose.SettingPageSpec
import io.legado.app.ui.config.compose.SettingSectionSpec
import io.legado.app.ui.config.compose.SettingSwitchSpec
import io.legado.app.utils.applyTint
import io.legado.app.utils.postEvent
import io.legado.app.utils.startActivity

class ThemeConfigFragment : ComposeSettingFragment(), MenuProvider, ColorPickerDialogListener {

    override val titleRes: Int = R.string.theme_setting

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        reattachColorPicker()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        activity?.addMenuProvider(this, viewLifecycleOwner)
        reattachColorPicker()
    }

    // Child dialog is restored by FragmentManager after rotation/process recreation.
    private fun reattachColorPicker() {
        (childFragmentManager.findFragmentByTag(SEED_COLOR_DIALOG_TAG) as? ColorPickerDialog)
            ?.setColorPickerDialogListener(this)
    }

    override fun buildPageSpec(): SettingPageSpec {
        return SettingPageSpec(
            titleRes = titleRes,
            sections = listOf(
                designSection(),
                SettingSectionSpec(
                    items = listOf(
                        SettingChoiceSpec(
                            key = PreferKey.launcherIcon,
                            title = getString(R.string.change_icon),
                            summary = getString(R.string.change_icon_summary),
                            options = iconOptions(),
                            selectedValue = stringSetting(PreferKey.launcherIcon, DEFAULT_LAUNCHER_ICON),
                            visible = Build.VERSION.SDK_INT >= 26,
                            onSelected = { updateStringSetting(PreferKey.launcherIcon, it) }
                        ),
                        SettingSwitchSpec(
                            key = PreferKey.mainTransparentStatusBar,
                            title = getString(R.string.main_immersion_status_bar),
                            summary = getString(R.string.main_status_bar_immersion),
                            checked = booleanSetting(PreferKey.mainTransparentStatusBar, false),
                            onCheckedChange = {
                                updateBooleanSetting(PreferKey.mainTransparentStatusBar, it)
                            }
                        ),
                        SettingSwitchSpec(
                            key = PreferKey.immersiveManageBar,
                            title = getString(R.string.manage_bar_immersion),
                            summary = getString(R.string.manage_bar_immersion_summary),
                            checked = booleanSetting(PreferKey.immersiveManageBar, true),
                            onCheckedChange = {
                                updateBooleanSetting(PreferKey.immersiveManageBar, it)
                            }
                        ),
                        SettingActionSpec(
                            key = KEY_THEME_MANAGE,
                            title = getString(R.string.theme_list),
                            summary = getString(R.string.theme_list_summary),
                            onClick = { startActivity<ThemeManageActivity>() }
                        ),
                        SettingActionSpec(
                            key = KEY_NAVIGATION_BAR_MANAGE,
                            title = getString(R.string.navigation_bar_manage),
                            summary = getString(R.string.navigation_bar_manage_summary),
                            onClick = { startActivity<NavigationBarManageActivity>() }
                        ),
                        SettingActionSpec(
                            key = KEY_DISCOVERY_SUBSCRIPTION_SETTINGS,
                            title = getString(R.string.discovery_subscription_settings_title),
                            summary = getString(R.string.discovery_subscription_settings_summary),
                            onClick = {
                                startActivity<ConfigActivity> {
                                    putExtra("configTag", ConfigTag.DISCOVERY_SUBSCRIPTION_CONFIG)
                                }
                            }
                        ),
                        SettingActionSpec(
                            key = KEY_TOP_BAR_MANAGE,
                            title = getString(R.string.top_bar_manage),
                            summary = getString(R.string.top_bar_manage_summary),
                            onClick = { startActivity<TopBarManageActivity>() }
                        ),
                        SettingActionSpec(
                            key = KEY_BOOK_INFO_MANAGE,
                            title = getString(R.string.book_info_manage),
                            summary = getString(R.string.book_info_manage_summary),
                            onClick = { startActivity<BookInfoManageActivity>() }
                        ),
                        SettingActionSpec(
                            key = KEY_BUBBLE_MANAGE,
                            title = getString(R.string.bubble_manage),
                            summary = getString(R.string.bubble_manage_summary),
                            onClick = { startActivity<BubbleManageActivity>() }
                        ),
                        SettingActionSpec(
                            key = KEY_READ_ALOUD_CAPSULE_MANAGE,
                            title = getString(R.string.read_aloud_capsule_manage),
                            summary = getString(
                                R.string.read_aloud_capsule_current_summary,
                                when (ReadAloudCapsuleStyle.fromPref(AppConfig.readAloudCapsuleStyle)) {
                                    ReadAloudCapsuleStyle.A_MINIMAL_3 ->
                                        getString(R.string.read_aloud_capsule_style_minimal)
                                    ReadAloudCapsuleStyle.B1_COMPACT_4 ->
                                        getString(R.string.read_aloud_capsule_style_quick)
                                }
                            ),
                            searchKeys = listOf("朗读", "悬浮窗", "悬浮小窗", "胶囊", "播控", "极简按钮", "快捷操作"),
                            onClick = { startActivity<ReadAloudCapsuleStyleActivity>() }
                        ),
                        SettingActionSpec(
                            key = KEY_EPUB_LOADING_TEMPLATES,
                            title = getString(R.string.epub_loading_templates),
                            summary = getString(R.string.epub_loading_selected,
                                EpubLoadingTemplateStore.selected(requireContext()).name),
                            searchKeys = listOf("EPUB", "正文加载", "加载模板", "加载画面"),
                            onClick = { startActivity<EpubLoadingTemplateManageActivity>() }
                        ),
                        SettingActionSpec(
                            key = KEY_SHARE_NOTE_TEMPLATE_MANAGE,
                            title = "摘录分享模板",
                            summary = "管理正文长按分享图片使用的 HTML 模板",
                            searchKeys = listOf("分享模板", "摘录模板", "笔记模板", "正文分享"),
                            onClick = { startActivity<ShareNoteTemplateManageActivity>() }
                        ),
                        SettingActionSpec(
                            key = ConfigTag.COVER_CONFIG,
                            title = getString(R.string.cover_config),
                            summary = getString(R.string.cover_config_summary),
                            onClick = {
                                startActivity<ConfigActivity> {
                                    putExtra("configTag", ConfigTag.COVER_CONFIG)
                                }
                            }
                        )
                    )
                )
            )
        )
    }

    private fun designSection(): SettingSectionSpec {
        val settings = UiDesignPreferences.read(requireContext())
        val systemAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val glassUnavailable = AppConfig.isEInkMode
        val staticOnly = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ((requireContext().getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)
                ?.isLowRamDevice ?: true)
        val colorOptions = buildList {
            add(SettingChoiceOption(UiDesignColorMode.EXISTING.name,
                getString(R.string.ui_design_color_existing),
                getString(R.string.ui_design_color_existing_summary)))
            if (systemAvailable) {
                add(SettingChoiceOption(UiDesignColorMode.SYSTEM.name,
                    getString(R.string.ui_design_color_system),
                    getString(R.string.ui_design_color_system_summary)))
            }
            add(SettingChoiceOption(UiDesignColorMode.SEED.name,
                getString(R.string.ui_design_color_seed),
                getString(R.string.ui_design_color_seed_summary)))
        }
        val seedSelected = settings.colorMode == UiDesignColorMode.SEED
        return SettingSectionSpec(
            title = getString(R.string.ui_design_section_title),
            items = listOf(
                SettingChoiceSpec(
                    key = UiDesignPreferences.ENGINE,
                    title = getString(R.string.ui_design_engine),
                    options = listOf(
                        SettingChoiceOption(UiDesignEngine.MIUIX.name, "Miuix",
                            getString(R.string.ui_design_engine_miuix_summary)),
                        SettingChoiceOption(UiDesignEngine.MATERIAL_EXPRESSIVE.name, "Material 3 Expressive",
                            getString(R.string.ui_design_engine_m3e_summary))
                    ),
                    selectedValue = settings.engine.name,
                    summary = getString(if (AppConfig.isEInkMode) R.string.ui_design_engine_eink else R.string.ui_design_engine_summary),
                    onSelected = { value -> updateDesign { it.copy(engine = UiDesignEngine.valueOf(value)) } }
                ),
                SettingChoiceSpec(
                    key = UiDesignPreferences.COLOR_MODE,
                    title = getString(R.string.ui_design_color_mode),
                    options = colorOptions,
                    selectedValue = if (settings.colorMode == UiDesignColorMode.SYSTEM && !systemAvailable)
                        UiDesignColorMode.EXISTING.name else settings.colorMode.name,
                    summary = getString(when {
                        AppConfig.isEInkMode -> R.string.ui_design_color_eink
                        systemAvailable -> R.string.ui_design_color_mode_summary
                        else -> R.string.ui_design_color_system_unavailable
                    }),
                    onSelected = { value -> updateDesign { it.copy(colorMode = UiDesignColorMode.valueOf(value)) } }
                ),
                SettingActionSpec(
                    key = UiDesignPreferences.SEED_ARGB,
                    title = getString(R.string.ui_design_seed),
                    summary = if (seedSelected) getString(R.string.ui_design_seed_summary,
                        String.format(java.util.Locale.ROOT, "#%06X", settings.seedArgb and 0xFFFFFF))
                        else getString(R.string.ui_design_seed_inactive),
                    enabled = seedSelected,
                    onClick = ::showSeedColorPicker
                ),
                SettingChoiceSpec(
                    key = UiDesignPreferences.PALETTE_STYLE,
                    title = getString(R.string.ui_design_palette),
                    options = listOf(
                        SettingChoiceOption("TONAL_SPOT", getString(R.string.ui_design_palette_tonal)),
                        SettingChoiceOption("NEUTRAL", getString(R.string.ui_design_palette_neutral)),
                        SettingChoiceOption("VIBRANT", getString(R.string.ui_design_palette_vibrant)),
                        SettingChoiceOption("EXPRESSIVE", getString(R.string.ui_design_palette_expressive))
                    ),
                    selectedValue = settings.paletteStyle,
                    summary = getString(if (seedSelected) R.string.ui_design_palette_summary
                        else R.string.ui_design_seed_inactive),
                    enabled = seedSelected,
                    onSelected = { value -> updateDesign { it.copy(paletteStyle = value) } }
                ),
                SettingSwitchSpec(
                    key = UiDesignPreferences.GLASS,
                    title = getString(R.string.ui_design_glass),
                    summary = getString(when {
                        glassUnavailable -> R.string.ui_design_glass_unavailable
                        staticOnly -> R.string.ui_design_glass_static
                        else -> R.string.ui_design_glass_summary
                    }),
                    checked = settings.glass,
                    enabled = !glassUnavailable,
                    onCheckedChange = { value -> updateDesign { it.copy(glass = value) } }
                )
            )
        )
    }

    private fun updateDesign(transform: (UiDesignSettings) -> UiDesignSettings) {
        val context = requireContext()
        val current = UiDesignPreferences.read(context)
        val updated = transform(current)
        if (updated != current) {
            UiDesignPreferences.write(context, updated)
            refreshSettings()
        }
    }

    private fun showSeedColorPicker() {
        if (childFragmentManager.isStateSaved ||
            childFragmentManager.findFragmentByTag(SEED_COLOR_DIALOG_TAG) != null) return
        val settings = UiDesignPreferences.read(requireContext())
        if (settings.colorMode != UiDesignColorMode.SEED) return
        val picker = ColorPreference.ColorPickerDialogCompat.newBuilder()
            .setDialogId(SEED_COLOR_DIALOG_ID)
            .setDialogTitle(R.string.ui_design_seed)
            .setColor(settings.seedArgb)
            .setDialogType(ColorPickerDialog.TYPE_PRESETS)
            .setAllowCustom(true)
            .setAllowPresets(true)
            .setShowAlphaSlider(false)
            .create()
        picker.setColorPickerDialogListener(this)
        picker.show(childFragmentManager, SEED_COLOR_DIALOG_TAG)
    }

    override fun onColorSelected(dialogId: Int, color: Int) {
        if (dialogId == SEED_COLOR_DIALOG_ID && isAdded) {
            updateDesign { current ->
                if (current.colorMode == UiDesignColorMode.SEED)
                    current.copy(seedArgb = color or 0xFF000000.toInt()) else current
            }
        }
    }

    override fun onDialogDismissed(dialogId: Int) = Unit

    override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
        menuInflater.inflate(R.menu.theme_config, menu)
        updateThemeModeMenu(menu)
        menu.applyTint(requireContext())
    }

    override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
        when (menuItem.itemId) {
            R.id.menu_theme_mode -> {
                AppConfig.isNightTheme = !AppConfig.isNightTheme
                menuItem.setIcon(themeModeIconRes())
                ThemeConfig.applyDayNight(requireContext())
                return true
            }
        }
        return false
    }

    override fun onSettingPreferenceChanged(key: String) {
        when (key) {
            PreferKey.launcherIcon -> LauncherIconHelp.changeIcon(
                stringSetting(PreferKey.launcherIcon, DEFAULT_LAUNCHER_ICON)
            )

            PreferKey.mainTransparentStatusBar,
            PreferKey.transparentStatusBar,
            PreferKey.immersiveManageBar,
            PreferKey.immNavigationBar -> recreateActivities()
        }
    }

    private fun updateThemeModeMenu(menu: Menu) {
        menu.findItem(R.id.menu_theme_mode)?.setIcon(themeModeIconRes())
    }

    private fun themeModeIconRes(): Int {
        return if (AppConfig.isNightTheme) {
            R.drawable.ic_daytime
        } else {
            R.drawable.ic_brightness
        }
    }

    private fun iconOptions(): List<SettingChoiceOption> {
        val entries = resources.getStringArray(R.array.icon_names)
        val values = resources.getStringArray(R.array.icons)
        return values.mapIndexed { index, value ->
            SettingChoiceOption(
                value = value,
                label = entries.getOrElse(index) { value },
                iconName = value
            )
        }
    }

    private fun recreateActivities() {
        postEvent(EventBus.RECREATE, "")
    }

    companion object {
        private const val DEFAULT_LAUNCHER_ICON = "ic_launcher"
        private const val SEED_COLOR_DIALOG_TAG = "ui_design_seed_picker"
        private const val SEED_COLOR_DIALOG_ID = 9401
        private const val KEY_THEME_MANAGE = "theme_manage"
        private const val KEY_NAVIGATION_BAR_MANAGE = "navigation_bar_manage"
        private const val KEY_DISCOVERY_SUBSCRIPTION_SETTINGS = "discoverySubscriptionSettings"
        private const val KEY_TOP_BAR_MANAGE = "top_bar_manage"
        private const val KEY_BOOK_INFO_MANAGE = "book_info_manage"
        private const val KEY_BUBBLE_MANAGE = "bubble_manage"
        private const val KEY_READ_ALOUD_CAPSULE_MANAGE = "read_aloud_capsule_manage"
        private const val KEY_SHARE_NOTE_TEMPLATE_MANAGE = "share_note_template_manage"
        private const val KEY_EPUB_LOADING_TEMPLATES = "epub_loading_templates"
    }
}
