package io.legado.app.ui.config

import android.animation.ValueAnimator
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.ui.NavDisplay
import io.legado.app.ui.widget.compose.AppMotionPolicy
import io.legado.app.ui.widget.compose.rememberAppSettingPalette
import io.legado.app.ui.config.compose.SettingItemSpec
import com.jaredrummler.android.colorpicker.ColorPickerDialog
import com.jaredrummler.android.colorpicker.ColorPickerDialogListener
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.help.LauncherIconHelp
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.TopBarConfig
import io.legado.app.help.config.EpubLoadingTemplateStore
import io.legado.app.lib.prefs.ColorPreference
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.ReaderDirectionalPreview
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.lib.theme.UiGlassSurface
import io.legado.app.lib.theme.UiDesignSettings
import io.legado.app.lib.theme.ThemeRuntimeKeys
import io.legado.app.ui.config.compose.ComposeSettingFragment
import io.legado.app.ui.config.compose.SettingActionSpec
import io.legado.app.ui.config.compose.SettingChoiceOption
import io.legado.app.ui.config.compose.SettingChoiceSpec
import io.legado.app.ui.config.compose.SettingPageSpec
import io.legado.app.ui.config.compose.SettingSectionSpec
import io.legado.app.ui.config.compose.SettingSwitchSpec
import io.legado.app.utils.postEvent
import io.legado.app.utils.startActivity
import io.legado.app.ui.widget.number.NumberPickerDialog
import io.legado.app.ui.book.read.config.AudioResourceManagementActivity

class ThemeConfigFragment : ComposeSettingFragment() {

    private var navigationStack by mutableStateOf(listOf(AppearanceNavRoute.OVERVIEW))
    private var navigationGeneration by mutableIntStateOf(0)
    private var currentEntryPermit: (() -> Boolean)? = null
    // Registered before the NavDisplay composition. Its real handler has later priority.
    // This only covers the push-before-first-composition / popped-entry-disposal gap.
    private var fallbackGestureGeneration by mutableStateOf<Int?>(null)
    private val pendingNavigationBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackStarted(backEvent: BackEventCompat) {
            fallbackGestureGeneration = navigationGeneration
        }
        override fun handleOnBackCancelled() {
            fallbackGestureGeneration = null
        }
        override fun handleOnBackPressed() {
            val startedGeneration = fallbackGestureGeneration
            fallbackGestureGeneration = null
            // A hardware/ordinary Back has no gesture generation. A started
            // gesture may only pop the entry that was present at its beginning.
            if (startedGeneration == null || startedGeneration == navigationGeneration) {
                popAppearanceSection()
            }
        }
    }
    private var seedToken: String? = null
    private var seedPicker: ColorPickerDialog? = null
    private val selectedSection: AppearanceSection?
        get() = navigationStack.last().section

    override val persistSearchTargetConsumption: Boolean = true

    override val titleRes: Int
        get() = selectedSection?.titleRes ?: R.string.appearance_settings

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initial = AppearanceNavigation.initial(
            AppearanceSection.fromName(activity?.intent?.getStringExtra(AppearanceSettingsRoutes.SECTION_EXTRA)))
        navigationStack = AppearanceNavigation.restore(savedInstanceState?.getStringArrayList(STACK_STATE), initial)
        // A search link to a category or the overview is fulfilled by opening the
        // actual destination itself. It is not a row in that category.
        if (AppearanceNavigation.isDestinationTarget(
                navigationStack.last(), activity?.intent?.getStringExtra("targetKey"))) {
            discardPendingSettingTarget()
        }
        seedToken = savedInstanceState?.getString(SEED_TOKEN_STATE)?.takeIf { selectedSection == AppearanceSection.THEMES }
        pendingNavigationBack.isEnabled = navigationStack.size > 1
        requireActivity().onBackPressedDispatcher.addCallback(this, pendingNavigationBack)
        reattachColorPicker()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        reattachColorPicker()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putStringArrayList(STACK_STATE, ArrayList(navigationStack.map { it.name }))
        seedToken?.let { outState.putString(SEED_TOKEN_STATE, it) }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroyView() {
        currentEntryPermit = null
        fallbackGestureGeneration = null
        seedToken = null
        seedPicker = null
        navigationGeneration++
        super.onDestroyView()
    }

    @Composable
    override fun RenderSettingsContent() {
        val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
        val motion = !AppMotionPolicy.reduced(AppConfig.isEInkMode, animatorScale())
        NavDisplay(
            modifier = Modifier.fillMaxSize(),
            backStack = navigationStack,
            entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator<AppearanceNavRoute>()),
            transitionSpec = {
                if (motion) slideInHorizontally(tween(220)) { direction * it } togetherWith ExitTransition.None
                else EnterTransition.None togetherWith ExitTransition.None
            },
            popTransitionSpec = {
                if (motion) EnterTransition.None togetherWith slideOutHorizontally(tween(220)) { direction * it }
                else EnterTransition.None togetherWith ExitTransition.None
            },
            predictivePopTransitionSpec = {
                if (motion) EnterTransition.None togetherWith slideOutHorizontally(tween(220)) { direction * it }
                else EnterTransition.None togetherWith ExitTransition.None
            },
            // Nav3 invokes onBack only on an actual committed pop; cancel never changes the stack.
            onBack = { popAppearanceSection() },
            entryProvider = { route -> NavEntry(route) { AppearanceDestination(route) } }
        )
    }

    @Composable
    private fun AppearanceDestination(route: AppearanceNavRoute) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val state by lifecycle.currentStateAsState()
        val transition = LocalNavAnimatedContentScope.current.transition
        val generation = navigationGeneration
        // Check live route/lifecycle/transition at callback execution, not merely at render.
        val permit = {
            isResumed && view != null && fallbackGestureGeneration == null &&
                navigationGeneration == generation &&
                navigationStack.lastOrNull() == route &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                !transition.isRunning && transition.currentState == transition.targetState
        }
        val interactive = state.isAtLeast(Lifecycle.State.RESUMED) && permit()
        SideEffect {
            if (navigationStack.lastOrNull() == route) {
                currentEntryPermit = permit
                if (interactive) pendingNavigationBack.isEnabled = navigationStack.size > 1
            }
        }
        // Nav3 entries are independently skippable; observe the actual Fragment
        // preference refresh in this page's composition before projecting its items.
        observeSettingsRevision()
        val page = destinationPageSpec(route.section)
        val headerKeys = headerKeysFor(route.section, page)
        val palette = rememberAppSettingPalette()
        val inactive = if (interactive) Modifier else Modifier
            .clearAndSetSemantics { }
            .pointerInput(route) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }
        Column(Modifier.fillMaxSize().background(palette.page.copy(alpha = 1f)).then(inactive)) {
            ConfigTopBar(title = getString(route.section?.titleRes ?: R.string.appearance_settings),
                menuWidthDp = 0, appearance = route == AppearanceNavRoute.OVERVIEW,
                onBack = {
                    if (permit()) {
                        if (!popAppearanceSection()) (activity as? ConfigActivity)?.supportFinishAfterTransition()
                    }
                })
            Box(Modifier.weight(1f)) {
                RenderSettingPage(page, headerKeys, targetActive = interactive, actionPermit = permit)
            }
        }
    }

    private fun animatorScale(): Float {
        if (Build.VERSION.SDK_INT >= 26) return if (ValueAnimator.areAnimatorsEnabled()) 1f else 0f
        val resolver = context?.contentResolver ?: return 0f
        return runCatching {
            android.provider.Settings.Global.getFloat(resolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
    }

    private fun commitAppearanceStack(next: List<AppearanceNavRoute>): Boolean {
        if (next == navigationStack) return false
        // Do not allow an old popup/posted search action to target a reopened route.
        // Synchronously guard root before NavDisplay has mounted the child handler;
        // keep guarded through the committed exit until the actual root settles.
        pendingNavigationBack.isEnabled = true
        discardPendingSettingTarget()
        navigationGeneration++
        currentEntryPermit = null
        seedToken = null
        seedPicker = null
        navigationStack = next
        activity?.setTitle(titleRes)
        return true
    }

    private fun popAppearanceSection(): Boolean =
        commitAppearanceStack(AppearanceNavigation.pop(navigationStack))

    // Child dialog is restored by FragmentManager after rotation/process recreation.
    private fun reattachColorPicker() {
        val picker = childFragmentManager.findFragmentByTag(SEED_COLOR_DIALOG_TAG) as? ColorPickerDialog ?: return
        val token = seedToken
        if (token != null && picker.arguments?.getString(SEED_TOKEN_STATE) == token &&
            selectedSection == AppearanceSection.THEMES) {
            bindSeedPicker(picker, token)
        } else {
            // Old versions (or interrupted/restored entries) may have a picker
            // without an opening token. Its library requires a listener on
            // selection; fail closed rather than crash or bind to a new route.
            picker.setColorPickerDialogListener(object : ColorPickerDialogListener {
                override fun onColorSelected(dialogId: Int, color: Int) = Unit
                override fun onDialogDismissed(dialogId: Int) = Unit
            })
            if (view != null && !childFragmentManager.isStateSaved) picker.dismiss()
        }
    }

    private fun bindSeedPicker(picker: ColorPickerDialog, token: String) {
        seedPicker = picker
        val generation = navigationGeneration
        fun ownsResult() = seedPicker === picker && seedToken == token && generation == navigationGeneration &&
            selectedSection == AppearanceSection.THEMES
        picker.setColorPickerDialogListener(object : ColorPickerDialogListener {
            override fun onColorSelected(dialogId: Int, color: Int) {
                if (dialogId != SEED_COLOR_DIALOG_ID || !ownsResult() || currentEntryPermit?.invoke() != true) return
                // One result for this exact restored or newly opened dialog owner.
                seedToken = null
                seedPicker = null
                updateDesign { current ->
                    if (current.colorMode == UiDesignColorMode.SEED)
                        current.copy(seedArgb = color or 0xFF000000.toInt()) else current
                }
            }
            override fun onDialogDismissed(dialogId: Int) {
                if (dialogId == SEED_COLOR_DIALOG_ID && ownsResult()) {
                    seedToken = null
                    seedPicker = null
                }
            }
        })
    }

    override fun buildPageSpec(): SettingPageSpec = destinationPageSpec(selectedSection)

    override fun normalizeTargetKey(rawKey: String): String = AppearanceSettingsRoutes.canonicalKey(rawKey)

    override val reportMissingSearchTarget: Boolean = true

    override fun onSearchTargetUnavailable() {
        // The resolved appearance category stays open. No settings action, focus
        // transfer, or secondary dialog is triggered by a missing search result.
        val owner = context ?: return
        if (!isResumed || view == null) return
        Toast.makeText(owner, getString(R.string.appearance_search_target_unavailable, getString(titleRes)),
            Toast.LENGTH_LONG).show()
    }

    /** Canonical catalog remains complete. Root and child pages are projections of the
     * same callbacks, not cloned settings or a second preference store. */
    internal fun destinationPageSpec(section: AppearanceSection?): SettingPageSpec {
        val all = appearancePageSpec().sections.flatMap { it.items }
        if (section == null) {
            val quick = all.filter { it.key in AppearanceSettingsRoutes.quickKeys }
            return SettingPageSpec(R.string.appearance_settings, listOf(
                SettingSectionSpec(items = quick),
                SettingSectionSpec(getString(R.string.appearance_group_browse), AppearanceSection.entries.map { destination ->
                    SettingActionSpec(destination.routeKey, getString(destination.titleRes),
                        onClick = { openAppearanceSection(destination) },
                        summary = getString(destination.summaryRes))
                })
            ))
        }
        val items = all.filter { AppearanceSettingsRoutes.groupFor(it.key) == section &&
            it.key !in AppearanceSettingsRoutes.quickKeys }
        val advanced = when (section) {
            AppearanceSection.THEMES -> setOf(UiDesignPreferences.SEED_ARGB, UiDesignPreferences.PALETTE_STYLE, PreferKey.launcherIcon)
            AppearanceSection.HOME -> setOf(PreferKey.mainTransparentStatusBar, PreferKey.immersiveManageBar, ConfigTag.WELCOME_CONFIG)
            AppearanceSection.EFFECTS -> setOf(PreferKey.highBrush, PreferKey.antiAlias)
            else -> emptySet()
        }
        val primary = items.filterNot { it.key in advanced }
        val extra = items.filter { it.key in advanced }
        val sections = buildList {
            if (primary.isNotEmpty()) add(SettingSectionSpec(items = primary))
            // Cross-link only: no duplicate capsule preference or second storage path.
            if (section == AppearanceSection.READER) add(SettingSectionSpec(items = listOf(
                SettingActionSpec("appearance_reader_audio_link", getString(R.string.appearance_reader_audio_link),
                    onClick = { AudioResourceManagementActivity.start(requireContext(), AudioResourceManagementActivity.Section.CAPSULE) },
                    summary = getString(R.string.appearance_reader_audio_link_summary))
            )))
            if (extra.isNotEmpty()) add(SettingSectionSpec(getString(R.string.appearance_group_advanced), extra))
            // A session-only, explicitly enabled test APK preview. Do not add
            // this to the canonical preference catalog, backups or theme kits.
            if (section == AppearanceSection.EFFECTS &&
                ReaderDirectionalPreview.isAvailable(requireContext())) {
                add(SettingSectionSpec(items = listOf(
                    SettingSwitchSpec(
                        key = "debug_reader_directional_preview_session",
                        title = getString(R.string.appearance_reader_directional_preview_title),
                        summary = getString(R.string.appearance_reader_directional_preview_summary),
                        checked = ReaderDirectionalPreview.isEnabled(requireContext()),
                        onCheckedChange = { selected ->
                            ReaderDirectionalPreview.setEnabled(requireContext(), selected)
                            refreshSettings()
                        }
                    )
                )))
            }
        }
        return SettingPageSpec(section.titleRes, sections)
    }

    private fun openAppearanceSection(section: AppearanceSection) {
        if (currentEntryPermit?.invoke() == true) {
            commitAppearanceStack(AppearanceNavigation.push(navigationStack, section))
        }
    }

    private fun headerKeysFor(section: AppearanceSection?, page: SettingPageSpec): Set<String> =
        if (section == null)
            appearanceHeaderKeys(page, UiDesignPreferences.read(requireContext()).engine, AppConfig.isEInkMode)
        else emptySet()

    override fun pageHeaderKeys(page: SettingPageSpec): Set<String> = headerKeysFor(selectedSection, page)

    @Composable override fun PageHeader(page: SettingPageSpec, onItemClick: (SettingItemSpec) -> Unit) =
        AppearanceControls(page, onItemClick)

    /** One appearance page: actual preference-backed controls and existing specialist editors.
     * Grouped by the same user-facing domains as legado-vox/legado-with-MD3, not by storage modules.
     */
    internal fun appearancePageSpec(): SettingPageSpec {
        val legacy = completeSettingsCatalog().sections.flatMap { it.items }
        val ordered = AppearanceSection.entries.map { section ->
            SettingSectionSpec(getString(section.titleRes), legacy.filter {
                AppearanceSettingsRoutes.groupFor(it.key) == section
            })
        }
        check(ordered.sumOf { it.items.size } == legacy.size) { "Appearance route catalog has an unmapped setting" }
        return SettingPageSpec(R.string.appearance_settings, ordered)
    }

    private fun completeSettingsCatalog(): SettingPageSpec = SettingPageSpec(
        titleRes = R.string.appearance_settings,
        sections = listOf(
            designSection(),
            SettingSectionSpec(
                title = getString(R.string.appearance_fonts_background),
                items = listOf(
                    uiFontSizeSetting(),
                    SettingActionSpec(
                        key = AppearanceSettingsRoutes.FONT_EDITOR,
                        title = getString(R.string.appearance_font_settings),
                        summary = getString(R.string.appearance_font_settings_summary,
                            intSetting(ThemeRuntimeKeys.fontScale(), 0).let {
                                if (it == 0) getString(R.string.appearance_system_font_scale)
                                else String.format(java.util.Locale.ROOT, "%.1f", it / 10f)
                            }),
                        searchKeys = AppearanceSettingsRoutes.searchAliases(AppearanceSettingsRoutes.FONT_EDITOR),
                        onClick = { openCurrentThemeEditor(AppearanceThemeEditorGroup.FONT) }
                    ),
                    SettingActionSpec(
                        key = AppearanceSettingsRoutes.BACKGROUND_EDITOR,
                        title = getString(R.string.appearance_background_settings),
                        summary = getString(R.string.appearance_background_settings_summary),
                        searchKeys = AppearanceSettingsRoutes.searchAliases(AppearanceSettingsRoutes.BACKGROUND_EDITOR),
                        onClick = { openCurrentThemeEditor(AppearanceThemeEditorGroup.IMAGE) }
                    )
                )
            ),
            SettingSectionSpec(
                title = getString(R.string.appearance_home_navigation),
                items = listOf(
                    SettingChoiceSpec(
                        key = PreferKey.defaultHomePage,
                        title = getString(R.string.default_home_page),
                        options = arrayOptions(R.array.default_home_page, R.array.default_home_page_value),
                        selectedValue = stringSetting(PreferKey.defaultHomePage, "bookshelf"),
                        onSelected = { updateStringSetting(PreferKey.defaultHomePage, it) }
                    ),
                    SettingSwitchSpec(
                        key = PreferKey.mainDoubleBackExit,
                        title = getString(R.string.main_double_back_exit),
                        summary = getString(R.string.main_double_back_exit_summary),
                        checked = booleanSetting(PreferKey.mainDoubleBackExit, true),
                        onCheckedChange = { updateBooleanSetting(PreferKey.mainDoubleBackExit, it) }
                    ),
                    SettingActionSpec(
                        key = KEY_NAVIGATION_BAR_MANAGE,
                        title = getString(R.string.navigation_bar_manage),
                        summary = getString(R.string.navigation_bar_manage_summary),
                        searchKeys = AppearanceSettingsRoutes.searchAliases(KEY_NAVIGATION_BAR_MANAGE),
                        onClick = { startActivity<NavigationBarManageActivity>() }
                    ),
                    SettingActionSpec(
                        key = KEY_TOP_BAR_MANAGE,
                        title = getString(R.string.top_bar_manage),
                        summary = getString(R.string.top_bar_manage_summary),
                        onClick = { startActivity<TopBarManageActivity>() }
                    ),
                    SettingActionSpec(
                        key = KEY_DISCOVERY_SUBSCRIPTION_SETTINGS,
                        title = getString(R.string.discovery_subscription_settings_title),
                        summary = getString(R.string.discovery_subscription_settings_summary),
                        onClick = { openConfig(ConfigTag.DISCOVERY_SUBSCRIPTION_CONFIG) }
                    )
                )
            ),
            SettingSectionSpec(
                title = getString(R.string.appearance_layout_motion),
                items = listOf(
                    SettingSwitchSpec(
                        key = PreferKey.mainTransparentStatusBar,
                        title = getString(R.string.main_immersion_status_bar),
                        summary = getString(R.string.main_status_bar_immersion),
                        checked = booleanSetting(PreferKey.mainTransparentStatusBar, false),
                        onCheckedChange = { updateBooleanSetting(PreferKey.mainTransparentStatusBar, it) }
                    ),
                    SettingSwitchSpec(
                        key = PreferKey.immersiveManageBar,
                        title = getString(R.string.manage_bar_immersion),
                        summary = getString(R.string.manage_bar_immersion_summary),
                        checked = booleanSetting(PreferKey.immersiveManageBar, true),
                        onCheckedChange = { updateBooleanSetting(PreferKey.immersiveManageBar, it) }
                    ),
                    SettingSwitchSpec(
                        key = PreferKey.highBrush,
                        title = getString(R.string.high_brush_title),
                        summary = getString(R.string.high_brush_summary),
                        checked = booleanSetting(PreferKey.highBrush, true),
                        onCheckedChange = { updateBooleanSetting(PreferKey.highBrush, it) }
                    ),
                    SettingSwitchSpec(
                        key = PreferKey.antiAlias,
                        title = getString(R.string.anti_alias),
                        summary = getString(R.string.pref_anti_alias_summary),
                        checked = booleanSetting(PreferKey.antiAlias, false),
                        onCheckedChange = { updateBooleanSetting(PreferKey.antiAlias, it) }
                    )
                )
            ),
            SettingSectionSpec(
                title = getString(R.string.appearance_cards_lists),
                items = listOf(
                    SettingActionSpec(
                        key = AppearanceSettingsRoutes.SURFACE_EDITOR,
                        title = getString(R.string.appearance_surface_settings),
                        summary = getString(R.string.appearance_surface_settings_summary),
                        searchKeys = AppearanceSettingsRoutes.searchAliases(AppearanceSettingsRoutes.SURFACE_EDITOR),
                        onClick = { openCurrentThemeEditor(AppearanceThemeEditorGroup.INTERFACE) }
                    ),
                    SettingActionSpec(
                        key = KEY_BOOK_INFO_MANAGE,
                        title = getString(R.string.book_info_manage),
                        summary = getString(R.string.book_info_manage_summary),
                        onClick = { startActivity<BookInfoManageActivity>() }
                    ),
                    SettingActionSpec(
                        key = ConfigTag.COVER_CONFIG,
                        title = getString(R.string.cover_config),
                        summary = getString(R.string.cover_config_summary),
                        onClick = { openConfig(ConfigTag.COVER_CONFIG) }
                    )
                )
            ),
            SettingSectionSpec(
                title = getString(R.string.appearance_reader_launch),
                items = listOf(
                    SettingActionSpec(
                        key = KEY_BUBBLE_MANAGE,
                        title = getString(R.string.bubble_manage),
                        summary = getString(R.string.bubble_manage_summary),
                        onClick = { startActivity<BubbleManageActivity>() }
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
                        title = getString(R.string.appearance_share_templates),
                        summary = getString(R.string.appearance_share_templates_summary),
                        searchKeys = listOf("分享模板", "摘录模板", "笔记模板", "正文分享"),
                        onClick = { startActivity<ShareNoteTemplateManageActivity>() }
                    ),
                    SettingActionSpec(
                        key = ConfigTag.WELCOME_CONFIG,
                        title = getString(R.string.welcome_style),
                        summary = getString(R.string.welcome_style_summary),
                        onClick = { openConfig(ConfigTag.WELCOME_CONFIG) }
                    )
                )
            )
        )
    )

    private fun openConfig(configTag: String) = startActivity<ConfigActivity> {
        putExtra("configTag", configTag)
    }

    private fun openCurrentThemeEditor(group: AppearanceThemeEditorGroup) = startActivity<ThemeManageActivity> {
        putExtra(AppearanceSettingsRoutes.EDITOR_GROUP_EXTRA, group.name)
    }

    private fun arrayOptions(entries: Int, values: Int): List<SettingChoiceOption> {
        val labels = resources.getStringArray(entries)
        return resources.getStringArray(values).mapIndexed { index, value ->
            SettingChoiceOption(value, labels.getOrElse(index) { value })
        }
    }

    private fun designSection(): SettingSectionSpec {
        val settings = UiDesignPreferences.read(requireContext())
        val systemAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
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
            title = getString(R.string.appearance_theme_colors),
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
                    summary = if (AppConfig.isEInkMode) getString(R.string.ui_design_engine_eink) else null,
                    onSelected = { value -> updateDesign { it.copy(engine = UiDesignEngine.valueOf(value)) } }
                ),
                SettingChoiceSpec(
                    key = PreferKey.themeMode,
                    title = getString(R.string.theme_mode),
                    summary = getString(R.string.theme_mode_desc),
                    options = arrayOptions(R.array.theme_mode, R.array.theme_mode_v),
                    selectedValue = stringSetting(PreferKey.themeMode, "0"),
                    searchKeys = AppearanceSettingsRoutes.searchAliases(PreferKey.themeMode),
                    onSelected = { updateStringSetting(PreferKey.themeMode, it) }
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
                glassSetting(),
                glassBlurSetting(),
                readerGlassOpacitySetting(),
                readerGlassLinkSetting(),
                surfaceBlurSetting(UiGlassSurface.READER_TOP), surfaceOpacitySetting(UiGlassSurface.READER_TOP),
                surfaceBlurSetting(UiGlassSurface.READER_BOTTOM), surfaceOpacitySetting(UiGlassSurface.READER_BOTTOM),
                surfaceBlurSetting(UiGlassSurface.PLAYER_DOCK), surfaceOpacitySetting(UiGlassSurface.PLAYER_DOCK),
                surfaceBlurSetting(UiGlassSurface.PLAYER_SHEET), surfaceOpacitySetting(UiGlassSurface.PLAYER_SHEET),
                surfaceBlurSetting(UiGlassSurface.MAIN_TOP), surfaceOpacitySetting(UiGlassSurface.MAIN_TOP),
                surfaceBlurSetting(UiGlassSurface.MAIN_NAV), surfaceOpacitySetting(UiGlassSurface.MAIN_NAV),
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
                SettingActionSpec(
                    key = AppearanceSettingsRoutes.KIT_MANAGE,
                    title = getString(R.string.appearance_kit_manage),
                    summary = getString(R.string.appearance_kit_summary),
                    onClick = { startActivity<AppearanceKitActivity>() }
                ),
                SettingActionSpec(
                    key = AppearanceSettingsRoutes.COLOR_EDITOR,
                    title = getString(R.string.appearance_original_color_editor),
                    summary = getString(R.string.appearance_original_color_editor_summary),
                    searchKeys = AppearanceSettingsRoutes.searchAliases(AppearanceSettingsRoutes.COLOR_EDITOR),
                    onClick = { openCurrentThemeEditor(AppearanceThemeEditorGroup.COLOR) }
                ),
                SettingActionSpec(
                    key = KEY_THEME_MANAGE,
                    title = getString(R.string.appearance_theme_packages),
                    summary = getString(R.string.theme_list_summary),
                    onClick = { startActivity<ThemeManageActivity>() }
                ),
                SettingChoiceSpec(
                    key = PreferKey.launcherIcon,
                    title = getString(R.string.change_icon),
                    summary = getString(R.string.change_icon_summary),
                    options = iconOptions(),
                    selectedValue = stringSetting(PreferKey.launcherIcon, DEFAULT_LAUNCHER_ICON),
                    visible = Build.VERSION.SDK_INT >= 26,
                    onSelected = { updateStringSetting(PreferKey.launcherIcon, it) }
                )
            )
        )
    }

    private fun uiFontSizeSetting(): SettingChoiceSpec {
        val settings = UiDesignPreferences.read(requireContext())
        val options = buildList {
            add(SettingChoiceOption("0", getString(R.string.appearance_font_follow_theme)))
            add(SettingChoiceOption("-1", getString(R.string.appearance_system_font_scale)))
            for (scale in 8..16) {
                val amount = String.format(java.util.Locale.ROOT, "%.1f×", scale / 10f)
                add(SettingChoiceOption(scale.toString(), when (scale) {
                    9 -> getString(R.string.appearance_font_compact, amount)
                    10 -> getString(R.string.appearance_font_normal, amount)
                    13 -> getString(R.string.appearance_font_large, amount)
                    else -> amount
                }))
            }
        }
        return SettingChoiceSpec(
            key = UiDesignPreferences.FONT_SCALE,
            title = getString(R.string.appearance_ui_font_size),
            options = options,
            selectedValue = settings.uiFontScale.toString(),
            summary = getString(R.string.appearance_ui_font_size_summary),
            onSelected = { raw ->
                val value = raw.toIntOrNull()?.let(UiDesignPreferences::normalizedFontScale)
                if (value != null && value != UiDesignPreferences.read(requireContext()).uiFontScale) {
                    updateDesign { it.copy(uiFontScale = value) }
                    // The observed Compose density updates in place, including
                    // the current preview. Legacy Android Views receive the chosen
                    // configuration on their next open. No global RECREATE: that
                    // would reset multiple hosts and their playback overlays.
                }
            }
        )
    }

    private fun glassSetting(): SettingSwitchSpec {
        val settings = UiDesignPreferences.read(requireContext())
        val glassUnavailable = AppConfig.isEInkMode
        val staticOnly = Build.VERSION.SDK_INT < Build.VERSION_CODES.S
        return SettingSwitchSpec(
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
    }

    private fun glassBlurSetting(): SettingChoiceSpec {
        val context = requireContext()
        val selected = UiDesignPreferences.readGlassBlur(context)
        val supported = UiDesignPreferences.isGlassHardwareAllowed(context)
        val permitted = UiDesignPreferences.read(context).glass
        return SettingChoiceSpec(
            key = UiDesignPreferences.GLASS_BLUR,
            title = getString(R.string.glass_legacy_blur),
            selectedValue = selected.name,
            options = listOf(
                SettingChoiceOption(UiGlassBlurStrength.OFF.name, getString(R.string.ui_design_glass_blur_off)),
                SettingChoiceOption(UiGlassBlurStrength.LOW.name, getString(R.string.ui_design_glass_blur_low)),
                SettingChoiceOption(UiGlassBlurStrength.MEDIUM.name, getString(R.string.ui_design_glass_blur_medium)),
                SettingChoiceOption(UiGlassBlurStrength.HIGH.name, getString(R.string.ui_design_glass_blur_high))
            ),
            summary = getString(if (!supported) R.string.ui_design_glass_static
                else R.string.ui_design_glass_blur_summary),
            enabled = supported && permitted,
            onSelected = { value ->
                UiDesignPreferences.writeGlassBlur(context, UiGlassBlurStrength.fromPref(value))
                refreshSettings()
            }
        )
    }

    private fun readerGlassOpacitySetting(): SettingActionSpec {
        val context = requireContext()
        val opacity = UiDesignPreferences.readReaderGlassOpacity(context)
        val label = opacity?.let { getString(R.string.appearance_reader_opacity_value, it) }
            ?: getString(R.string.appearance_reader_opacity_default)
        return SettingActionSpec(
            key = UiDesignPreferences.READER_GLASS_OPACITY,
            title = getString(R.string.appearance_reader_opacity),
            summary = getString(R.string.appearance_reader_opacity_summary, label),
            onClick = {
                val permit = currentEntryPermit
                NumberPickerDialog(context)
                    .setTitle(getString(R.string.appearance_reader_opacity))
                    .setMinValue(0)
                    .setMaxValue(100)
                    // Only used as picker initial value; opening/canceling Default never writes.
                    .setValue(opacity ?: 50)
                    .setCustomButton(R.string.appearance_reader_opacity_reset) {
                        if (permit?.invoke() == true) {
                            UiDesignPreferences.resetReaderGlassOpacity(context)
                            refreshSettings()
                        }
                    }
                    .show { value ->
                        if (permit?.invoke() == true) {
                            UiDesignPreferences.writeReaderGlassOpacity(context, value)
                            refreshSettings()
                        }
                    }
            }
        )
    }

    private fun surfaceLabel(surface: UiGlassSurface): String = getString(when (surface) {
        UiGlassSurface.READER_TOP -> R.string.glass_reader_top
        UiGlassSurface.READER_BOTTOM -> R.string.glass_reader_bottom
        UiGlassSurface.PLAYER_DOCK -> R.string.glass_player_dock
        UiGlassSurface.PLAYER_SHEET -> R.string.glass_player_sheet
        UiGlassSurface.MAIN_NAV -> R.string.glass_main_nav
        UiGlassSurface.MAIN_TOP -> R.string.glass_main_top
    })

    private fun readerGlassLinkSetting(): SettingSwitchSpec {
        val context = requireContext()
        return SettingSwitchSpec(
            key = UiDesignPreferences.READER_GLASS_LINKED,
            title = getString(R.string.glass_reader_link),
            summary = getString(R.string.glass_reader_link_summary),
            checked = UiDesignPreferences.isReaderGlassLinked(context),
            onCheckedChange = { linked ->
                UiDesignPreferences.setReaderGlassLinked(context, linked)
                refreshSettings()
            }
        )
    }

    private fun surfaceSettingsEnabled(surface: UiGlassSurface): Boolean =
        UiDesignPreferences.isGlassHardwareAllowed(requireContext()) &&
            !(surface == UiGlassSurface.READER_BOTTOM && UiDesignPreferences.isReaderGlassLinked(requireContext()))

    private fun currentMainTopProfile() = UiDesignPreferences.readMainTopGlassProfile(
        requireContext(), TopBarConfig.activeDirName(AppConfig.isNightTheme) != TopBarConfig.DEFAULT_DIR_NAME
    )

    private fun currentSurfaceSettings(surface: UiGlassSurface) =
        if (surface == UiGlassSurface.MAIN_TOP) currentMainTopProfile().settings
        else UiDesignPreferences.readGlassSurface(requireContext(), surface)

    private fun surfaceBlurSetting(surface: UiGlassSurface): SettingChoiceSpec {
        val context = requireContext()
        val topProfile = if (surface == UiGlassSurface.MAIN_TOP) currentMainTopProfile() else null
        val settings = topProfile?.settings ?: currentSurfaceSettings(surface)
        return SettingChoiceSpec(
            key = UiDesignPreferences.surfaceStrengthKey(surface),
            title = getString(R.string.glass_surface_blur, surfaceLabel(surface)),
            selectedValue = if (topProfile != null && !topProfile.explicit) "MAIN_TOP_AUTO" else settings.strength.name,
            options = (if (topProfile != null) listOf(
                SettingChoiceOption("MAIN_TOP_AUTO", getString(R.string.glass_main_top_auto))
            ) else emptyList()) + listOf(
                SettingChoiceOption(UiGlassBlurStrength.OFF.name, getString(R.string.ui_design_glass_blur_off)),
                SettingChoiceOption(UiGlassBlurStrength.LOW.name, getString(R.string.ui_design_glass_blur_low)),
                SettingChoiceOption(UiGlassBlurStrength.MEDIUM.name, getString(R.string.ui_design_glass_blur_medium)),
                SettingChoiceOption(UiGlassBlurStrength.HIGH.name, getString(R.string.ui_design_glass_blur_high))
            ),
            summary = getString(if (surface == UiGlassSurface.READER_BOTTOM && UiDesignPreferences.isReaderGlassLinked(context))
                R.string.glass_linked_bottom else if (!UiDesignPreferences.isGlassHardwareAllowed(context))
                R.string.glass_surface_unavailable else if (topProfile != null)
                R.string.glass_main_top_profile_summary else R.string.glass_surface_blur_summary),
            enabled = surfaceSettingsEnabled(surface),
            onSelected = { raw ->
                if (surface == UiGlassSurface.MAIN_TOP && raw == "MAIN_TOP_AUTO") {
                    UiDesignPreferences.resetGlassSurface(context, surface)
                    refreshSettings()
                }
                val strength = UiGlassBlurStrength.entries.firstOrNull { it.name == raw }
                if (strength != null) {
                    val current = currentSurfaceSettings(surface)
                    UiDesignPreferences.writeGlassSurface(context, surface, current.copy(strength = strength))
                    refreshSettings()
                }
            }
        )
    }

    private fun surfaceOpacitySetting(surface: UiGlassSurface): SettingActionSpec {
        val context = requireContext()
        val settings = currentSurfaceSettings(surface)
        val title = getString(R.string.glass_surface_opacity, surfaceLabel(surface))
        return SettingActionSpec(
            key = UiDesignPreferences.surfaceOpacityKey(surface),
            title = title,
            summary = if (surface == UiGlassSurface.READER_BOTTOM && UiDesignPreferences.isReaderGlassLinked(context))
                getString(R.string.glass_linked_bottom)
            else getString(if (surface == UiGlassSurface.MAIN_TOP) R.string.glass_main_top_opacity_summary
                else R.string.glass_surface_opacity_summary, settings.opacityPercent),
            enabled = surfaceSettingsEnabled(surface),
            onClick = {
                val permit = currentEntryPermit
                NumberPickerDialog(context)
                    .setTitle(title)
                    .setMinValue(0)
                    .setMaxValue(100)
                    .setValue(settings.opacityPercent)
                    .setCustomButton(R.string.glass_surface_reset) {
                        if (permit?.invoke() == true) {
                            UiDesignPreferences.resetGlassSurface(context, surface)
                            refreshSettings()
                        }
                    }
                    .show { opacity ->
                        if (permit?.invoke() == true) {
                            val current = currentSurfaceSettings(surface)
                            UiDesignPreferences.writeGlassSurface(context, surface, current.copy(opacityPercent = opacity))
                            refreshSettings()
                        }
                    }
            }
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
        val token = java.util.UUID.randomUUID().toString()
        seedToken = token
        val args = picker.arguments ?: Bundle().also { picker.arguments = it }
        args.putString(SEED_TOKEN_STATE, token)
        bindSeedPicker(picker, token)
        picker.show(childFragmentManager, SEED_COLOR_DIALOG_TAG)
    }

    override fun onSettingPreferenceChanged(key: String) {
        when (key) {
            PreferKey.launcherIcon -> LauncherIconHelp.changeIcon(
                stringSetting(PreferKey.launcherIcon, DEFAULT_LAUNCHER_ICON)
            )

            PreferKey.highBrush -> (activity as? BaseActivity<*>)?.applyPreferredRefreshRate()

            PreferKey.mainTransparentStatusBar,
            PreferKey.transparentStatusBar,
            PreferKey.immersiveManageBar,
            PreferKey.immNavigationBar -> recreateActivities()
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
        private const val STACK_STATE = "appearance_nav_stack"
        private const val SEED_TOKEN_STATE = "appearance_seed_opening_token"
        private const val DEFAULT_LAUNCHER_ICON = "ic_launcher"
        private const val SEED_COLOR_DIALOG_TAG = "ui_design_seed_picker"
        private const val SEED_COLOR_DIALOG_ID = 9401
        private const val KEY_THEME_MANAGE = "theme_manage"
        private const val KEY_NAVIGATION_BAR_MANAGE = "navigation_bar_manage"
        private const val KEY_DISCOVERY_SUBSCRIPTION_SETTINGS = "discoverySubscriptionSettings"
        private const val KEY_TOP_BAR_MANAGE = "top_bar_manage"
        private const val KEY_BOOK_INFO_MANAGE = "book_info_manage"
        private const val KEY_BUBBLE_MANAGE = "bubble_manage"
        private const val KEY_SHARE_NOTE_TEMPLATE_MANAGE = "share_note_template_manage"
        private const val KEY_EPUB_LOADING_TEMPLATES = "epub_loading_templates"
    }
}
