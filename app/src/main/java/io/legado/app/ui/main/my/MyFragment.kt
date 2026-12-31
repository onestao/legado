package io.legado.app.ui.main.my

import android.content.Context
import android.content.SharedPreferences
import android.content.res.XmlResourceParser
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import top.yukonga.miuix.kmp.basic.TopAppBarState
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import io.legado.app.ui.main.MainPageForegroundSlot
import io.legado.app.ui.main.MainPageRenderLease
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import io.legado.app.ui.widget.compose.useMiuixChrome
import io.legado.app.help.config.AppConfig
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import io.legado.app.R
import io.legado.app.base.BaseFragment
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.databinding.FragmentMyConfigBinding
import io.legado.app.model.AutoTask
import io.legado.app.service.WebService
import io.legado.app.ui.main.MainActivity
import io.legado.app.ui.about.ReadRecordActivity
import io.legado.app.ui.book.bookmark.AllBookmarkActivity
import io.legado.app.ui.book.cache.CacheManageActivity
import io.legado.app.ui.book.read.config.AudioResourceManagementActivity
import io.legado.app.ui.book.source.manage.BookSourceActivity
import io.legado.app.ui.book.toc.rule.TxtTocRuleActivity
import io.legado.app.ui.config.ConfigActivity
import io.legado.app.ui.config.ConfigTag
import io.legado.app.ui.config.AppearanceSettingsRoutes
import io.legado.app.ui.config.RelaySettingsActivity
import io.legado.app.ui.dict.rule.DictRuleActivity
import io.legado.app.ui.file.FileManageActivity
import io.legado.app.ui.main.MainFragmentInterface
import io.legado.app.ui.autoTask.AutoTaskActivity
import io.legado.app.ui.replace.ReplaceRuleActivity
import io.legado.app.ui.rss.source.manage.RssSourceActivity
import io.legado.app.ui.widget.compose.ComposeActionListDialog
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.AppChromeTopBar
import io.legado.app.ui.widget.compose.AppManagementPalette
import io.legado.app.ui.widget.compose.AppChromeIconAction
import io.legado.app.ui.widget.compose.AppChromeSearch
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import io.legado.app.ui.config.compose.SETTINGS_SEARCH_ORIGIN_EXTRA
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.observeEventSticky
import io.legado.app.utils.openUrl
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.sendToClip
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.showHelp
import io.legado.app.utils.startActivity
import io.legado.app.utils.viewbindingdelegate.viewBinding
import io.legado.app.utils.LogUtils
import org.xmlpull.v1.XmlPullParser

// The sole global audio-resource entry; keep the legacy key for search aliases and callbacks.
internal fun audioManagementMyRow(context: Context) = MySettingsRowModel(
    key = "speakEngineManage",
    title = context.getString(R.string.audio_resource_management),
    summary = context.getString(R.string.audio_resource_management_summary),
    searchAliases = listOf("朗读", "引擎", "TTS", "语音", "声音", "发言人", "音频", "插件", "语音包", "音色", "配乐", "音效", "多角色", "朗读引擎管理", "悬浮窗", "悬浮小窗", "胶囊", "播控", "极简按钮", "快捷操作")
)

/** Keep the historical owner key so all preference XML search routes still work. */
internal fun appearanceMyRow(context: Context) = MySettingsRowModel(
    key = AppearanceSettingsRoutes.OVERVIEW_KEY,
    title = context.getString(R.string.appearance_settings),
    summary = context.getString(R.string.appearance_settings_summary),
    searchAliases = listOf("界面设置", "主题模式", "主题风格", "深色模式", "墨水屏",
        "Appearance", "Theme", "配色", "字体", "背景", "导航", "玻璃", "appearanceKit")
)

internal fun appearanceMySection(context: Context) = MySettingsSectionModel(
    title = context.getString(R.string.config_category_appearance),
    rows = listOf(
        appearanceMyRow(context),
        MySettingsRowModel(
            key = "ai_setting",
            title = context.getString(R.string.ai_setting),
            summary = context.getString(R.string.ai_setting_summary)
        )
    )
)

/** The backup page is Compose-owned; the legacy preferences XML is not its index. */
internal fun backupComposeSearchItems(string: (Int) -> String): List<MySettingsSubSearchItem> {
    fun item(key: String, title: Int, vararg summaries: Int) = MySettingsSubSearchItem(
        ownerKey = "web_dav_setting",
        title = string(title),
        summary = summaries.joinToString(" · ", transform = string),
        key = key,
        ownerConfigTag = ConfigTag.BACKUP_CONFIG
    )
    return listOf(
        item("automaticBackupEnabled", R.string.backup_auto_switch,
            R.string.backup_auto_schedule_help, R.string.backup_protection_auto_pause),
        item("automaticBackupType", R.string.backup_auto_type,
            R.string.backup_auto_type_help, R.string.backup_auto_type_full, R.string.backup_auto_type_basic),
        item("protectedBackupMode", R.string.backup_auto_credential,
            R.string.backup_auto_new_help, R.string.backup_reveal_title, R.string.backup_reveal_menu_help),
        item("web_dav_backup", R.string.backup_protection_full, R.string.backup_protection_full_help),
        item("basicBackup", R.string.backup_protection_basic, R.string.backup_protection_basic_help),
        item("web_dav_restore", R.string.p9b_restore_cloud, R.string.p9b_restore_cloud_summary),
        item("restoreLocalBackup", R.string.p9b_restore_local, R.string.p9b_restore_local_summary),
        item("pendingRestoreArchives", R.string.backup_pending_title, R.string.backup_pending_registry_help)
    )
}

/** Prefer exact Compose descriptors; deduplicate only the backup owner, not unrelated routes. */
internal fun mergeBackupComposeSearchItems(
    legacyItems: List<MySettingsSubSearchItem>,
    composeItems: List<MySettingsSubSearchItem>
): List<MySettingsSubSearchItem> {
    val backupKeys = hashSetOf<String>()
    return (composeItems + legacyItems).filter { item ->
        item.ownerKey != "web_dav_setting" || backupKeys.add(item.key)
    }
}

internal fun openMyAudioResources(context: Context) =
    AudioResourceManagementActivity.start(context, AudioResourceManagementActivity.Section.HOME)

class MyFragment() : BaseFragment(R.layout.fragment_my_config),
    MainFragmentInterface,
    SharedPreferences.OnSharedPreferenceChangeListener {

    constructor(position: Int) : this() {
        arguments = Bundle().apply {
            putInt("position", position)
        }
    }

    override val position: Int? get() = arguments?.getInt("position")

    private val binding by viewBinding(FragmentMyConfigBinding::bind)
    private val searchQueryState = mutableStateOf("")
    private var renderRoot: View? = null
    private var renderObserver: AutoCloseable? = null
    private var renderLease: MainPageRenderLease? = null
    private val presentedLease = mutableStateOf<MainPageRenderLease?>(null)
    private var mountedBody: ComposeView? = null
    private data class HeaderFrame(
        val lease: MainPageRenderLease,
        val palette: AppManagementPalette,
        val scroll: ScrollBehavior?,
        val density: Density
    )
    private var headerHost: MySharedHeaderHost<HeaderFrame>? = null
    private var foregroundRegistration: AutoCloseable? = null
    private var firstDrawRegistration: AutoCloseable? = null
    private var splitPresentation = true
    private var bodyCommitted = false
    private var retiring = false
    private lateinit var presentation: MyPagePresentation
    private lateinit var topState: TopAppBarState
    private var measuredTopLimit = -Float.MAX_VALUE
    private var webActionDialog: ComposeActionListDialog? = null
    private val webPreferenceOwner = MyWebPreferenceActionOwner()
    private val webServiceState = mutableStateOf(
        MyWebServiceUiState(checked = false, summary = "")
    )
    private val autoTaskServiceState = mutableStateOf(
        MyWebServiceUiState(checked = false, summary = "")
    )
    private val sections by lazy(LazyThreadSafetyMode.NONE) { buildSections() }
    private val subSearchItems by lazy(LazyThreadSafetyMode.NONE) { buildSubSearchItems() }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        // The authored permanent anchors contain no hidden composition.
        // Tolerate an old resource shell during in-place preview.
        binding.root.findViewById<View>(R.id.title_bar)?.visibility = View.GONE
        binding.root.findViewById<View>(R.id.search_view)?.visibility = View.GONE
        webPreferenceOwner.synchronize { requireContext().putPrefBoolean(PreferKey.webService, WebService.isRun) }
        searchQueryState.value = savedInstanceState?.getString("mySettingsSearchQuery") ?: searchQueryState.value
        presentation = MyPagePresentation(
            searchQueryState.value,
            savedInstanceState?.takeIf { it.containsKey("mySettingsListIndex") }?.let {
                MyPagePresentation.Position(it.getInt("mySettingsListIndex"),
                    it.getInt("mySettingsListOffset"), it.getString("mySettingsListKey"))
            }
        )
        measuredTopLimit = savedInstanceState?.getFloat("mySettingsTopLimit", -Float.MAX_VALUE)
            ?: -Float.MAX_VALUE
        topState = TopAppBarState(
            measuredTopLimit,
            savedInstanceState?.getFloat("mySettingsTopOffset") ?: 0f,
            savedInstanceState?.getFloat("mySettingsTopContent") ?: 0f
        )
        updateSettingsState()
        renderRoot = view
        firstDrawRegistration = (activity as? MainActivity)?.registerMainPageFirstDrawGate(
            view, viewLifecycleOwner, ::allowFirstDraw
        )
        renderObserver = (activity as? MainActivity)?.observeMainPageRenderLease(
            view, viewLifecycleOwner, ::onRenderLeaseChanged
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("mySettingsSearchQuery", searchQueryState.value)
        if (::presentation.isInitialized) presentation.position?.let {
            outState.putInt("mySettingsListIndex", it.index)
            outState.putInt("mySettingsListOffset", it.offset)
            outState.putString("mySettingsListKey", it.key)
        }
        if (::topState.isInitialized) {
            outState.putFloat("mySettingsTopLimit", topState.heightOffsetLimit)
            outState.putFloat("mySettingsTopOffset", topState.heightOffset)
            outState.putFloat("mySettingsTopContent", topState.contentOffset)
        }
        super.onSaveInstanceState(outState)
    }

    override fun observeLiveBus() {
        observeEventSticky<String>(EventBus.WEB_SERVICE) {
            updateWebServiceState()
        }
        observeEventSticky<String>(EventBus.AUTO_TASK_SERVICE) {
            updateAutoTaskServiceState()
        }
    }

    override fun onResume() {
        super.onResume()
        requireContext().defaultSharedPreferences.registerOnSharedPreferenceChangeListener(this)
        updateSettingsState()
    }

    override fun onPause() {
        requireContext().defaultSharedPreferences.unregisterOnSharedPreferenceChangeListener(this)
        super.onPause()
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        when (key) {
            PreferKey.webService -> {
                // SharedPreferences applies our main-thread explicit write synchronously.
                // The explicit action already owns service dispatch; external pref edits
                // still follow the original listener policy.
                webPreferenceOwner.preferenceChanged {
                    if (requireContext().getPrefBoolean(PreferKey.webService)) {
                        WebService.start(requireContext())
                    } else {
                        WebService.stop(requireContext())
                    }
                }
                updateWebServiceState()
            }

            PreferKey.autoTaskService -> updateAutoTaskServiceState()

            "recordLog" -> LogUtils.upLevel()
        }
    }

    private fun isCurrent(lease: MainPageRenderLease, interactive: Boolean = false): Boolean {
        val root = renderRoot ?: return false
        val host = activity as? MainActivity ?: return false
        return view === root && host.isMainPageRenderLeaseCurrent(root, lease, interactive)
    }

    private fun onRenderLeaseChanged(next: MainPageRenderLease?) {
        val previous = renderLease
        if (previous == next) return
        renderLease = next
        if (previous?.interactive == true && previous.interactionGeneration != next?.interactionGeneration) {
            clearOwnedSearchFocus()
        }
        if (next == null) {
            webActionDialog?.dismissAllowingStateLoss()
            webActionDialog = null
            presentedLease.value = null
            retireComposeContent()
            splitPresentation = true
            return
        }
        if (!isCurrent(next)) return
        presentedLease.value = next
        if (mountedBody == null && !retiring) installComposeContent(splitPresentation)
        updateNativeInteraction(next)
    }

    private fun updateNativeInteraction(lease: MainPageRenderLease) {
        listOfNotNull(mountedBody, headerHost?.view).forEach { actual ->
            actual.importantForAccessibility = if (lease.interactive) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            actual.descendantFocusability = if (lease.interactive) ViewGroup.FOCUS_AFTER_DESCENDANTS
                else ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
    }

    private fun clearOwnedSearchFocus() {
        val actual = listOfNotNull(headerHost?.view, mountedBody).firstOrNull { it.hasFocus() } ?: return
        actual.clearFocus()
        (actual.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(actual.windowToken, 0)
    }

    private fun retireComposeContent() {
        if (retiring) return
        retiring = true
        try {
            // D2 restores the adopted actual foreground synchronously when its
            // registration closes. Dispose child before its parent context.
            foregroundRegistration?.close()
            foregroundRegistration = null
            headerHost?.retire()
            headerHost = null
            val actual = mountedBody
            mountedBody = null
            bodyCommitted = false
            if (actual != null) {
                (actual.parent as? ViewGroup)?.removeView(actual)
                actual.disposeComposition()
            }
        } finally {
            retiring = false
        }
    }

    private fun bodyMeasured(): Boolean {
        val actual = mountedBody ?: return false
        val anchor = binding.mySettingsBodyAnchor
        return bodyCommitted && actual.parent === anchor && anchor.childCount == 1 &&
            anchor.isLaidOut && !anchor.isLayoutRequested && actual.isLaidOut && !actual.isLayoutRequested &&
            anchor.width > 0 && actual.width == anchor.width && actual.height == anchor.height &&
            actual.left == 0 && actual.top == 0
    }

    private fun allowFirstDraw(remainingDeferrals: Int): Boolean {
        val lease = renderLease ?: return true
        if (!isCurrent(lease)) return true
        val ready = bodyMeasured() && (!splitPresentation || headerHost?.isMeasured() == true)
        return when (myFirstDrawDecision(splitPresentation, ready, remainingDeferrals)) {
            MyFirstDrawDecision.READY -> true
            MyFirstDrawDecision.DEFER_SPLIT, MyFirstDrawDecision.DEFER_COMBINED -> false
            MyFirstDrawDecision.FALLBACK_TO_COMBINED -> {
                // No duplicate active header: retire both before restoring the
                // original one-composition ordinary C2 owner. No slot is declared.
                Log.w("MyForeground", "Split first measure incomplete; retaining ordinary My presentation")
                clearOwnedSearchFocus()
                splitPresentation = false
                retireComposeContent()
                if (isCurrent(lease)) installComposeContent(split = false)
                false
            }
            MyFirstDrawDecision.EXHAUSTED -> {
                // Central native owner caps deferrals. This is a failed actual
                // readiness witness, never authority to adopt optical material.
                Log.w("MyForeground", "Combined first measure also incomplete")
                false
            }
        }
    }

    override fun onDestroyView() {
        firstDrawRegistration?.close()
        firstDrawRegistration = null
        renderObserver?.close()
        renderObserver = null
        renderLease = null
        renderRoot = null
        presentedLease.value = null
        webActionDialog?.dismissAllowingStateLoss()
        webActionDialog = null
        retireComposeContent()
        super.onDestroyView()
    }

    private fun installComposeContent(split: Boolean) {
        check(mountedBody == null && headerHost == null)
        val root = renderRoot ?: return
        val initialLease = renderLease ?: return
        if (!isCurrent(initialLease)) return
        val headerAnchor = binding.mySettingsHeaderAnchor
        val bodyAnchor = binding.mySettingsBodyAnchor
        headerAnchor.visibility = if (split) View.VISIBLE else View.GONE
        if (split) {
            lateinit var owner: MySharedHeaderHost<HeaderFrame>
            owner = MySharedHeaderHost(
                anchor = headerAnchor, viewId = R.id.my_settings_header_compose,
                content = { frame, owned ->
                    // Android's child ComposeView supplies its own platform
                    // density; retain the actual resolved parent UI font scale.
                    CompositionLocalProvider(LocalDensity provides frame.density) {
                        MySplitHeaderContent(frame, owned)
                    }
                },
                firstCommit = { actual ->
                    val lease = renderLease
                    if (headerHost === owner && lease != null && isCurrent(lease) && view === root) {
                        updateNativeInteraction(lease)
                        val registration = (activity as? MainActivity)?.registerMainPageForegroundSlots(
                            root, viewLifecycleOwner, listOf(MainPageForegroundSlot(headerAnchor, actual,
                                setMaterialOwned = { owned ->
                                    if (headerHost === owner) owner.setMaterialOwned(owned)
                                }))
                        )
                        if (headerHost === owner && isCurrent(lease)) foregroundRegistration = registration
                        else registration?.close()
                    }
                }
            )
            headerHost = owner
        }
        val composeView = ComposeView(requireContext()).apply {
            id = R.id.settings_overview_content_compose
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        }
        mountedBody = composeView
        bodyAnchor.addView(composeView)
        updateNativeInteraction(initialLease)
        composeView.setContent {
            val lease = presentedLease.value ?: return@setContent
            LegadoComposeTheme {
                val palette = rememberAppManagementPalette()
                val canInteract = remember(lease) { { isCurrent(lease, true) } }
                // This actual body is the one factory owner. Its live callback
                // checks the current native receipt; delayed business actions
                // below still use the captured interaction receipt, never this.
                val canScroll = remember(composeView) {
                    { mountedBody === composeView && renderLease?.let { isCurrent(it, true) } == true }
                }
                val scroll = if (useMiuixChrome() && !AppConfig.isEInkMode)
                    MiuixScrollBehavior(state = topState, canScroll = if (split) canScroll else canInteract) else null
                val frame = HeaderFrame(lease, palette, scroll, LocalDensity.current)
                val parentContext = if (split) rememberCompositionContext() else null
                SideEffect {
                    if (mountedBody === composeView && isCurrent(lease)) {
                        bodyCommitted = true
                        if (parentContext != null && headerHost?.publish(parentContext, frame) == false) {
                            // Same mounted composition context should be stable.
                            // If the real owner unexpectedly changes after the
                            // first gate, revoke optical proof now and recover
                            // the original C2 owner outside the active apply.
                            foregroundRegistration?.close()
                            foregroundRegistration = null
                            root.post {
                                if (mountedBody === composeView && isCurrent(lease) && splitPresentation) {
                                    Log.w("MyForeground", "Parent composition context changed; retaining ordinary My presentation")
                                    splitPresentation = false
                                    retireComposeContent()
                                    if (isCurrent(lease)) installComposeContent(split = false)
                                }
                            }
                        }
                    }
                }
                Column(Modifier.fillMaxSize().background(palette.settings.page)
                    .then(if (split) Modifier else Modifier.statusBarsPadding())
                    .then(scroll?.let { Modifier.nestedScroll(it.nestedScrollConnection) } ?: Modifier)
                    .then(blockInactivePointer(lease))
                    .then(if (split) Modifier else Modifier.onGloballyPositioned { measureHeader(frame) })) {
                    if (!split) MyHeaderControls(frame, materialOwned = false)
                    Box(Modifier.weight(1f)) {
                        MySettingsScreen(
                            sections = sections,
                            subSearchItems = subSearchItems,
                            searchQuery = searchQueryState.value,
                            themeModeLabel = "",
                            presentation = presentation,
                            interactive = lease.interactive,
                            interactionGeneration = lease.interactionGeneration,
                            webServiceState = webServiceState.value,
                            autoTaskServiceState = autoTaskServiceState.value,
                            onThemeModeClick = { if (canInteract()) openAppearance(PreferKey.themeMode) },
                            onWebServiceCheckedChange = { if (canInteract()) setWebServiceEnabled(it) },
                            onWebServiceClick = { if (canInteract()) handleWebServiceClick(lease) },
                            onAutoTaskServiceCheckedChange = { if (canInteract()) setAutoTaskServiceEnabled(it) },
                            onAutoTaskServiceClick = { if (canInteract()) handleAutoTaskServiceClick() },
                            onRowClick = { key, target -> if (canInteract()) handleRowClick(key, target) }
                        )
                    }
                }
            }
        }
    }

    private fun blockInactivePointer(lease: MainPageRenderLease): Modifier =
        if (lease.interactive) Modifier else Modifier.pointerInput(lease.interactionGeneration) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }

    private fun measureHeader(frame: HeaderFrame) {
        if (frame.scroll != null && isCurrent(frame.lease)) {
            val limit = topState.heightOffsetLimit
            myMeasuredTopOffset(measuredTopLimit, topState.heightOffset, limit)
                ?.let { topState.heightOffset = it }
            measuredTopLimit = limit
        }
    }

    @Composable
    private fun MySplitHeaderContent(frame: HeaderFrame, materialOwned: Boolean) {
        val headerColor = if (materialOwned) Color.Transparent else frame.palette.settings.page
        Column(Modifier.fillMaxWidth().background(headerColor).statusBarsPadding()
            .then(frame.scroll?.let { Modifier.nestedScroll(it.nestedScrollConnection) } ?: Modifier)
            .then(blockInactivePointer(frame.lease))
            .onGloballyPositioned { measureHeader(frame) }) {
            MyHeaderControls(frame, materialOwned)
        }
    }

    @Composable
    private fun MyHeaderControls(frame: HeaderFrame, materialOwned: Boolean) {
        val lease = frame.lease
        val palette = frame.palette
        val canInteract = remember(lease) { { isCurrent(lease, true) } }
        val focusManager = LocalFocusManager.current
        LaunchedEffect(lease.interactionGeneration) {
            if (!canInteract()) focusManager.clearFocus(force = true)
        }
        val headerColor = if (materialOwned) Color.Transparent else palette.settings.page
        AppChromeTopBar(
            title = stringResource(R.string.my), color = headerColor,
            contentColor = palette.settings.primaryText, palette = palette, onBack = null,
            largeTitle = true, miuixScrollBehavior = frame.scroll
        ) {
            key(lease.interactionGeneration) {
                AppChromeIconAction(R.drawable.ic_help, stringResource(R.string.help),
                    palette.settings.primaryText,
                    onClick = { if (canInteract()) showHelp("appHelp") })
            }
        }
        key(lease.interactionGeneration) {
            AppChromeSearch(query = searchQueryState.value, hint = stringResource(R.string.search),
                palette = palette, onQueryChange = { if (canInteract()) applySearchQuery(it) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                    .focusProperties { canFocus = lease.interactive })
        }
    }

    private fun applySearchQuery(query: String) {
        if (presentation.changeQuery(query)) searchQueryState.value = query
    }

    private fun updateSettingsState() {
        updateWebServiceState()
        updateAutoTaskServiceState()
    }

    private fun updateWebServiceState() {
        webServiceState.value = MyWebServiceUiState(
            checked = WebService.isRun,
            summary = if (WebService.isRun) {
                WebService.hostAddress
            } else {
                getString(R.string.web_service_desc)
            }
        )
    }

    private fun updateAutoTaskServiceState() {
        val enabled = requireContext().getPrefBoolean(PreferKey.autoTaskService)
        autoTaskServiceState.value = MyWebServiceUiState(
            checked = enabled,
            summary = getString(R.string.auto_task_service_desc)
        )
    }

    private fun setWebServiceEnabled(enabled: Boolean) {
        webPreferenceOwner.explicit(
            write = { requireContext().putPrefBoolean(PreferKey.webService, enabled) },
            dispatch = {
                if (enabled) WebService.start(requireContext())
                else WebService.stop(requireContext())
            }
        )
        updateWebServiceState()
    }

    private fun handleWebServiceClick(lease: MainPageRenderLease) {
        if (WebService.isRun) {
            showWebServiceActions(lease)
        } else {
            setWebServiceEnabled(true)
        }
    }

    private fun setAutoTaskServiceEnabled(enabled: Boolean) {
        requireContext().putPrefBoolean(PreferKey.autoTaskService, enabled)
        if (enabled) {
            AutoTask.start(requireContext())
        } else {
            AutoTask.stop(requireContext())
        }
        updateAutoTaskServiceState()
    }

    private fun handleAutoTaskServiceClick() {
        setAutoTaskServiceEnabled(!requireContext().getPrefBoolean(PreferKey.autoTaskService))
    }

    private fun showWebServiceActions(lease: MainPageRenderLease) {
        val url = WebService.hostAddress.takeIf { WebService.isRun } ?: return
        webActionDialog?.dismissAllowingStateLoss()
        lateinit var dialog: ComposeActionListDialog
        dialog = ComposeActionListDialog.create(
            title = getString(R.string.web_service),
            labels = listOf(getString(R.string.copy_text), getString(R.string.open_in_browser)),
            descriptions = listOf(url, url),
            negativeText = getString(R.string.cancel),
            onSelected = { index ->
                // The explicit modal owns its action while that same page is
                // still rendered; own overlay focus isn't another page.
                if (webActionDialog === dialog && isCurrent(lease)) {
                    webActionDialog = null
                    when (index) {
                        0 -> requireContext().sendToClip(url)
                        1 -> requireContext().openUrl(url)
                    }
                }
            }
        )
        webActionDialog = dialog
        showDialogFragment(dialog)
    }

    private fun handleRowClick(key: String, searchTarget: MySettingsSubSearchItem?) {
        if (searchTarget != null) {
            startActivity<ConfigActivity> {
                putExtra("configTag", searchTarget.ownerConfigTag)
                putExtra("targetKey", searchTarget.key)
                putExtra(SETTINGS_SEARCH_ORIGIN_EXTRA, true)
            }
            return
        }
        when (key) {
            "bookSourceManage" -> startActivity<BookSourceActivity>()
            "rssSourceManage" -> startActivity<RssSourceActivity>()
            "speakEngineManage" -> openMyAudioResources(requireContext())
            "replaceManage" -> startActivity<ReplaceRuleActivity>()
            "dictRuleManage" -> startActivity<DictRuleActivity>()
            "txtTocRuleManage" -> startActivity<TxtTocRuleActivity>()
            "autoTaskManage" -> startActivity<AutoTaskActivity>()
            "bookmark" -> startActivity<AllBookmarkActivity>()
            "setting" -> startActivity<ConfigActivity> {
                putExtra("configTag", ConfigTag.OTHER_CONFIG)
            }

            "web_dav_setting" -> startActivity<ConfigActivity> {
                putExtra("configTag", ConfigTag.BACKUP_CONFIG)
            }

            "publicWebRelay" -> startActivity<RelaySettingsActivity>()

            "cacheManage" -> startActivity<CacheManageActivity>()
            AppearanceSettingsRoutes.OVERVIEW_KEY -> openAppearance()
            // Legacy top-level actions now enter the same settings destination.
            AppearanceSettingsRoutes.KIT_MANAGE -> openAppearance(AppearanceSettingsRoutes.KIT_MANAGE)
            PreferKey.themeMode -> openAppearance(PreferKey.themeMode)

            "ai_setting" -> startActivity<ConfigActivity> {
                putExtra("configTag", ConfigTag.AI_CONFIG)
            }

            "fileManage" -> startActivity<FileManageActivity>()
            "readRecord" -> startActivity<ReadRecordActivity>()
            "about" -> (activity as? MainActivity)?.openHomeAbout()
            "exit" -> activity?.finish()
        }
    }

    private fun buildSections(): List<MySettingsSectionModel> {
        return listOf(
            MySettingsSectionModel(
                title = getString(R.string.config_category_content),
                rows = listOf(
                    actionRow("bookSourceManage", R.string.book_source_manage, R.string.book_source_manage_desc),
                    actionRow("rssSourceManage", R.string.rss_source_manage, R.string.rss_source_manage_summary),
                    audioManagementMyRow(requireContext()),
                    actionRow("txtTocRuleManage", R.string.txt_toc_rule, R.string.config_txt_toc_rule),
                    actionRow("replaceManage", R.string.replace_purify, R.string.replace_purify_desc),
                    actionRow("dictRuleManage", R.string.dict_rule, R.string.config_dict_rule)
                )
            ),
            appearanceMySection(requireContext()),
            MySettingsSectionModel(
                title = getString(R.string.config_category_sync),
                rows = listOf(
                    actionRow("web_dav_setting", R.string.backup_restore, R.string.web_dav_set_import_old),
                    actionRow("cacheManage", R.string.cache_manage_title, R.string.cache_manage_summary),
                    actionRow(
                        "publicWebRelay",
                        R.string.public_web_relay,
                        R.string.public_web_relay_summary
                    ),
                    MySettingsRowModel(
                        key = PreferKey.webService,
                        title = getString(R.string.web_service),
                        summary = getString(R.string.web_service_desc),
                        kind = MySettingsRowKind.WebService
                    )
                )
            ),
            MySettingsSectionModel(
                title = getString(R.string.auto_task_group),
                rows = listOf(
                    MySettingsRowModel(
                        key = PreferKey.autoTaskService,
                        title = getString(R.string.auto_task_service),
                        summary = getString(R.string.auto_task_service_desc),
                        kind = MySettingsRowKind.AutoTaskService
                    ),
                    actionRow(
                        key = "autoTaskManage",
                        titleRes = R.string.auto_task_manage,
                        summaryRes = R.string.auto_task_manage_desc
                    )
                )
            ),
            MySettingsSectionModel(
                title = getString(R.string.config_category_tools),
                rows = listOf(
                    actionRow("setting", R.string.other_setting, R.string.other_setting_s),
                    actionRow("bookmark", R.string.bookmark, R.string.all_bookmark),
                    actionRow("readRecord", R.string.read_record, R.string.read_record_summary),
                    actionRow("fileManage", R.string.file_manage, R.string.file_manage_summary),
                    actionRow("about", R.string.about, null),
                    actionRow("exit", R.string.exit, null)
                )
            )
        )
    }

    private fun actionRow(
        key: String,
        titleRes: Int,
        summaryRes: Int?,
        danger: Boolean = false,
        searchAliases: List<String> = emptyList()
    ): MySettingsRowModel {
        return MySettingsRowModel(
            key = key,
            title = getString(titleRes),
            summary = summaryRes?.let(::getString),
            danger = danger,
            searchAliases = searchAliases
        )
    }

    private fun openAppearance(targetKey: String? = null) = startActivity<ConfigActivity> {
        putExtra("configTag", ConfigTag.THEME_CONFIG)
        targetKey?.let { putExtra("targetKey", it) }
    }

    private fun buildSubSearchItems(): List<MySettingsSubSearchItem> {
        val legacyItems = listOf(
            Triple("theme_setting", R.xml.pref_config_theme, ConfigTag.THEME_CONFIG),
            Triple("theme_setting", R.xml.pref_config_cover, ConfigTag.COVER_CONFIG),
            Triple("theme_setting", R.xml.pref_config_welcome, ConfigTag.WELCOME_CONFIG),
            Triple("web_dav_setting", R.xml.pref_config_backup, ConfigTag.BACKUP_CONFIG),
            Triple("ai_setting", R.xml.pref_config_ai, ConfigTag.AI_CONFIG),
            Triple("setting", R.xml.pref_config_other, ConfigTag.OTHER_CONFIG),
            Triple("setting", R.xml.pref_config_network_dns, ConfigTag.NETWORK_DNS_CONFIG),
            Triple(
                "theme_setting",
                R.xml.pref_config_discovery_subscription,
                ConfigTag.DISCOVERY_SUBSCRIPTION_CONFIG
            )
        ).flatMap { (ownerKey, xmlRes, ownerConfigTag) ->
            buildPreferenceXmlSearchItems(ownerKey, xmlRes, ownerConfigTag)
        } + listOf(
            MySettingsSubSearchItem(
                ownerKey = "theme_setting",
                title = getString(R.string.welcome_style),
                summary = getString(R.string.welcome_style_summary),
                key = PreferKey.welcomeShowTime,
                ownerConfigTag = ConfigTag.WELCOME_CONFIG
            )
        )
        return mergeBackupComposeSearchItems(legacyItems, backupComposeSearchItems(::getString))
    }

    private fun buildPreferenceXmlSearchItems(
        ownerKey: String,
        xmlRes: Int,
        ownerConfigTag: String
    ): List<MySettingsSubSearchItem> {
        val items = ArrayList<MySettingsSubSearchItem>()
        val parser: XmlResourceParser = resources.getXml(xmlRes)
        try {
            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                if (eventType == XmlPullParser.START_TAG) {
                    val title = collectPreferenceAttr(parser, "title").orEmpty()
                    val key = collectPreferenceAttr(parser, "key").orEmpty()
                    if (title.isNotBlank() && key.isNotBlank()) {
                        items.add(
                            MySettingsSubSearchItem(
                                ownerKey = ownerKey,
                                title = title,
                                summary = collectPreferenceAttr(parser, "summary").orEmpty(),
                                key = key.removePrefix("search_jump_"),
                                ownerConfigTag = ownerConfigTag
                            )
                        )
                    }
                }
                eventType = parser.next()
            }
        } finally {
            parser.close()
        }
        return items
    }

    private fun collectPreferenceAttr(parser: XmlResourceParser, attrName: String): String? {
        val namespace = "http://schemas.android.com/apk/res/android"
        val attrValue = parser.getAttributeValue(namespace, attrName)?.trim().orEmpty()
        if (attrValue.isBlank()) return null
        val attrRes = parser.getAttributeResourceValue(namespace, attrName, 0)
        return if (attrRes != 0) {
            runCatching {
                getString(attrRes)
            }.getOrNull()?.trim().orEmpty().takeIf { it.isNotBlank() }
        } else {
            attrValue.removePrefix("@").takeIf { it.isNotBlank() }
        }
    }
}
