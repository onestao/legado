package io.legado.app.ui.config.compose

import android.content.SharedPreferences
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.content.edit
import androidx.fragment.app.Fragment
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.showComposeChoiceListDialog
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.getPrefInt
import io.legado.app.utils.getPrefString
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.putPrefInt

internal const val SETTINGS_SEARCH_ORIGIN_EXTRA = "settingsSearchOrigin"
private const val TARGET_CONSUMED_STATE = "setting_search_target_consumed"

private val safeSearchActionKeys = setOf(
    io.legado.app.ui.config.AppearanceSettingsRoutes.KIT_MANAGE,
    io.legado.app.ui.config.AppearanceSettingsRoutes.FONT_EDITOR,
    io.legado.app.ui.config.AppearanceSettingsRoutes.COLOR_EDITOR,
    io.legado.app.lib.theme.UiDesignPreferences.READER_GLASS_OPACITY,
    io.legado.app.ui.config.AppearanceSettingsRoutes.BACKGROUND_EDITOR,
    io.legado.app.ui.config.AppearanceSettingsRoutes.SURFACE_EDITOR,
    io.legado.app.ui.config.ConfigTag.WELCOME_CONFIG,
    "theme_manage", "navigation_bar_manage", "discoverySubscriptionSettings", "top_bar_manage", "book_info_manage", "bubble_manage",
    "read_aloud_capsule_manage", "share_note_template_manage", "epub_loading_templates", "coverRule", "coverCollectionManage",
    "networkDns", "webDavAccountManage", "s3ContainerManage", "libraryContainerManage",
    "aiContextCompression", "aiWorldBookManage", "aiDefaultModelSettings", "aiImageGallery",
    "aiImageProviderManage", "aiManageProviders", "aiAddMcpServer", "aiManageMcpServers",
    PreferKey.aiSkillPrompt, PreferKey.aiAgentMaxToolRounds, PreferKey.aiReadToolMode,
    PreferKey.aiFreeSearchEngine, PreferKey.aiFreeSearchPool, PreferKey.aiFreeSearchSearxngUrl, PreferKey.aiFreeSearchDegoogUrl,
    PreferKey.aiTavilyApiKey, PreferKey.aiTavilyBaseUrl, PreferKey.aiTavilyTopic, PreferKey.aiTavilySearchDepth, PreferKey.aiTavilyMaxResults,
    PreferKey.discoveryPageLayout, PreferKey.contentSelectMenuConfig, "localPassword", PreferKey.userAgent,
    PreferKey.defaultBookTreeUri, PreferKey.checkSource, PreferKey.videoSetting,
    PreferKey.webDavDir, PreferKey.webDavDeviceName, PreferKey.backupPath, PreferKey.restoreIgnore,
    PreferKey.welcomeImage, PreferKey.welcomeImageDark, io.legado.app.ui.config.ConfigTag.COVER_CONFIG
)

internal fun dispatchSettingSearchTarget(item: SettingItemSpec, autoOpen: Boolean, onOpen: (SettingItemSpec) -> Unit): Boolean {
    if (!autoOpen || !item.enabled || !item.visible) return false
    val mayOpen = when (item) {
        is SettingChoiceSpec -> true
        is SettingActionSpec -> item.key in safeSearchActionKeys
        is SettingSwitchSpec, is SettingSliderSpec -> false
    }
    if (mayOpen) onOpen(item)
    return mayOpen
}

internal fun shouldReportMissingSettingTarget(
    optedIn: Boolean,
    fromSettingsSearch: Boolean,
    hasPendingTarget: Boolean,
    ownerResumed: Boolean
): Boolean = optedIn && fromSettingsSearch && hasPendingTarget && ownerResumed

abstract class ComposeSettingFragment : Fragment(),
    SharedPreferences.OnSharedPreferenceChangeListener {

    @get:StringRes
    protected abstract val titleRes: Int

    protected open val applyActivityTitle: Boolean = true

    protected open val autoOpenTargetItem: Boolean = true

    /** Opt-in non-interactive feedback for a missing explicit Settings Search result. */
    protected open val reportMissingSearchTarget: Boolean = false

    /** Opt-in one-shot target receipt survives Activity and process recreation. */
    protected open val persistSearchTargetConsumption: Boolean = false

    protected open fun onSearchTargetUnavailable() = Unit

    protected open val drawPanelImage: Boolean = true

    /** Opt-in compact dialog layout; full-screen settings keep the original presentation. */
    protected open val compactDialog: Boolean = false

    /** Separate persisted scroll positions for dialog tabs. */
    protected open val compactDialogKey: String = "default"

    /** Optional specialist controls: the page spec still owns storage, search and callbacks. */
    protected open fun pageHeaderKeys(page: SettingPageSpec): Set<String> = emptySet()

    @Composable protected open fun PageHeader(page: SettingPageSpec, onItemClick: (SettingItemSpec) -> Unit) = Unit

    private val refreshTick = mutableIntStateOf(0)
    private val scrollTargetKey = mutableStateOf<String?>(null)
    private var targetKeyHandled = false

    protected val prefs: SharedPreferences
        get() = requireContext().defaultSharedPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (persistSearchTargetConsumption && savedInstanceState?.getBoolean(TARGET_CONSUMED_STATE) == true) {
            discardPendingSettingTarget()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (persistSearchTargetConsumption) outState.putBoolean(TARGET_CONSUMED_STATE, targetKeyHandled)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return ComposeView(requireContext()).apply {
            id = R.id.settings_fullpage_content_compose
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                refreshTick.intValue
                LegadoComposeTheme {
                    RenderSettingsContent()
                }
            }
        }
    }

    /** Default pages retain their existing rendering and search behavior. */
    @Composable
    protected open fun RenderSettingsContent() {
        observeSettingsRevision()
        val page = buildPageSpec()
        RenderSettingPage(page, pageHeaderKeys(page))
    }

    /** Appearance Nav3 entries reuse the actual page and Fragment callback owner.
     * A non-current entry must neither consume search targets nor invoke setting actions. */
    @Composable
    protected fun RenderSettingPage(
        page: SettingPageSpec,
        headerKeys: Set<String>,
        targetActive: Boolean = true,
        actionPermit: (() -> Boolean)? = null,
    ) {
        val rendered = if (actionPermit == null) page else page.copy(
            sections = page.sections.map { section ->
                section.copy(items = section.items.map { it.withActionPermit(actionPermit) })
            }
        )
        SettingSpecScreen(
            page = rendered,
            pageHeaderKeys = headerKeys,
            pageHeader = if (headerKeys.isEmpty()) null else {
                { PageHeader(rendered) { if (actionPermit?.invoke() != false) handleItemClick(it) } }
            },
            scrollTargetKey = scrollTargetKey.value.takeIf { targetActive },
            drawPanelImage = drawPanelImage,
            compactDialog = compactDialog,
            compactDialogKey = compactDialogKey,
            onTargetReady = { key -> if (actionPermit?.invoke() != false) handleTargetReady(key, actionPermit) },
            onTargetMissing = { if (actionPermit?.invoke() != false) consumeMissingTarget() },
            onItemClick = { if (actionPermit?.invoke() != false) handleItemClick(it) }
        )
    }

    /** Cancel a pending search target on an explicit route change; it must not
     * subsequently execute against a different page or a re-opened entry. */
    protected fun discardPendingSettingTarget() {
        targetKeyHandled = true
        scrollTargetKey.value = null
        activity?.intent?.removeExtra("targetKey")
        activity?.intent?.removeExtra(SETTINGS_SEARCH_ORIGIN_EXTRA)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (applyActivityTitle) {
            activity?.setTitle(titleRes)
        }
    }

    override fun onResume() {
        super.onResume()
        prefs.registerOnSharedPreferenceChangeListener(this)
        if (applyActivityTitle) {
            activity?.setTitle(titleRes)
        }
        consumeTargetKey()
        refreshSettings()
    }

    override fun onPause() {
        prefs.unregisterOnSharedPreferenceChangeListener(this)
        super.onPause()
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        refreshSettings()
        if (key != null) {
            onSettingPreferenceChanged(key)
        }
    }

    protected abstract fun buildPageSpec(): SettingPageSpec

    protected open fun normalizeTargetKey(rawKey: String): String = rawKey

    protected open fun onSettingPreferenceChanged(key: String) = Unit

    /** Read in the actual page composition, not only its enclosing ComposeView. */
    protected fun observeSettingsRevision(): Int = refreshTick.intValue

    protected fun refreshSettings() {
        refreshTick.intValue += 1
    }

    protected fun booleanSetting(
        key: String,
        defaultValue: Boolean
    ): Boolean {
        return requireContext().getPrefBoolean(key, defaultValue)
    }

    protected fun stringSetting(
        key: String,
        defaultValue: String
    ): String {
        return requireContext().getPrefString(key, defaultValue) ?: defaultValue
    }

    protected fun intSetting(
        key: String,
        defaultValue: Int
    ): Int {
        return requireContext().getPrefInt(key, defaultValue)
    }

    protected fun updateBooleanSetting(
        key: String,
        value: Boolean
    ) {
        requireContext().putPrefBoolean(key, value)
    }

    protected fun updateStringSetting(
        key: String,
        value: String
    ) {
        prefs.edit { putString(key, value) }
    }

    protected fun updateIntSetting(
        key: String,
        value: Int
    ) {
        requireContext().putPrefInt(key, value)
    }

    private fun consumeTargetKey() {
        if (targetKeyHandled) return
        val rawTargetKey = activity?.intent?.getStringExtra("targetKey")?.trim().orEmpty()
        if (rawTargetKey.isBlank()) return
        scrollTargetKey.value = normalizeTargetKey(rawTargetKey)
    }

    private fun handleTargetReady(targetKey: String, actionPermit: (() -> Boolean)? = null) {
        if (targetKeyHandled) return
        if (findItem(targetKey) == null) return consumeMissingTarget()
        targetKeyHandled = true
        scrollTargetKey.value = null
        val fromMySearch = activity?.intent?.getBooleanExtra(SETTINGS_SEARCH_ORIGIN_EXTRA, false) == true
        activity?.intent?.removeExtra("targetKey")
        activity?.intent?.removeExtra(SETTINGS_SEARCH_ORIGIN_EXTRA)
        view?.post {
            if (!isAdded || view == null || actionPermit?.invoke() == false) return@post
            findItem(targetKey)?.let { raw ->
                val item = if (actionPermit == null) raw else raw.withActionPermit(actionPermit)
                if (fromMySearch) dispatchSettingSearchTarget(item, autoOpenTargetItem, ::handleItemClick)
                else if (autoOpenTargetItem) handleItemClick(item)
            }
        }
    }

    private fun consumeMissingTarget() {
        if (targetKeyHandled) return
        val notify = reportMissingSearchTarget && shouldReportMissingSettingTarget(
            optedIn = true,
            fromSettingsSearch = activity?.intent?.getBooleanExtra(SETTINGS_SEARCH_ORIGIN_EXTRA, false) == true,
            hasPendingTarget = !scrollTargetKey.value.isNullOrBlank(),
            ownerResumed = isAdded && view != null && isResumed
        )
        targetKeyHandled = true
        scrollTargetKey.value = null
        activity?.intent?.removeExtra("targetKey")
        activity?.intent?.removeExtra(SETTINGS_SEARCH_ORIGIN_EXTRA)
        if (notify) onSearchTargetUnavailable()
    }

    private fun findItem(targetKey: String): SettingItemSpec? {
        return buildPageSpec().sections
            .asSequence()
            .flatMap { it.items.asSequence() }
            .firstOrNull { it.visible && (it.key == targetKey || targetKey in it.searchKeys) }
    }

    private fun handleItemClick(item: SettingItemSpec) {
        if (!item.enabled) return
        when (item) {
            is SettingActionSpec -> item.onClick()
            is SettingSwitchSpec -> item.onCheckedChange(!item.checked)
            is SettingChoiceSpec -> showChoiceDialog(item)
            is SettingSliderSpec -> Unit
        }
    }

    private fun showChoiceDialog(item: SettingChoiceSpec) {
        showComposeChoiceListDialog(
            title = item.title,
            labels = item.options.map { it.label },
            selectedIndex = item.options.indexOfFirst { it.value == item.selectedValue },
            descriptions = item.options.map { it.description?.toString().orEmpty() },
            iconNames = item.options.map { it.iconName.orEmpty() },
            negativeText = getString(R.string.cancel),
            onSelected = { index ->
                item.options.getOrNull(index)?.value?.let(item.onSelected)
            }
        )
    }
}
