package io.legado.app.ui.main.my

import android.content.Context
import android.content.SharedPreferences
import android.content.res.XmlResourceParser
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import top.yukonga.miuix.kmp.basic.TopAppBarState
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
        // The actual layout contains only the Compose host. Tolerate an old
        // resource shell during an in-place preview, without creating a second toolbar.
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
            return
        }
        if (!isCurrent(next)) return
        presentedLease.value = next
        if (mountedBody == null) installComposeContent()
        mountedBody?.apply {
            importantForAccessibility = if (next.interactive) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            descendantFocusability = if (next.interactive) ViewGroup.FOCUS_AFTER_DESCENDANTS
                else ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
    }

    private fun clearOwnedSearchFocus() {
        val body = mountedBody ?: return
        if (body.hasFocus()) {
            body.clearFocus()
            (body.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                ?.hideSoftInputFromWindow(body.windowToken, 0)
        }
    }

    private fun retireComposeContent() {
        val actual = mountedBody ?: return
        mountedBody = null
        // Removing the actual host before disposal prevents a still-attached
        // ComposeView from recreating its composition after a viewport exit.
        (actual.parent as? ViewGroup)?.removeView(actual)
        actual.disposeComposition()
    }

    override fun onDestroyView() {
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

    private fun installComposeContent() {
        check(mountedBody == null)
        val composeView = ComposeView(requireContext()).apply {
            id = R.id.settings_overview_content_compose
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                val lease = presentedLease.value ?: return@setContent
                LegadoComposeTheme {
                    val palette = rememberAppManagementPalette()
                    val canInteract = remember(lease) { { isCurrent(lease, true) } }
                    val scroll = if (useMiuixChrome() && !AppConfig.isEInkMode)
                        MiuixScrollBehavior(state = topState, canScroll = canInteract) else null
                    val focusManager = LocalFocusManager.current
                    LaunchedEffect(lease.interactionGeneration) {
                        if (!canInteract()) focusManager.clearFocus(force = true)
                    }
                    // Same authored header/body and one actual native scroll state.
                    // A later foreground slot may move this owner; it must not clone it.
                    Column(Modifier.fillMaxSize().background(palette.settings.page).statusBarsPadding()
                        .then(scroll?.let { Modifier.nestedScroll(it.nestedScrollConnection) } ?: Modifier)
                        .then(if (lease.interactive) Modifier else Modifier.pointerInput(lease.interactionGeneration) {
                            awaitPointerEventScope {
                                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                            }
                        })
                        .onGloballyPositioned {
                            if (scroll != null && isCurrent(lease)) {
                                val limit = topState.heightOffsetLimit
                                myMeasuredTopOffset(measuredTopLimit, topState.heightOffset, limit)
                                    ?.let { topState.heightOffset = it }
                                measuredTopLimit = limit
                            }
                        }) {
                        AppChromeTopBar(
                            title = stringResource(R.string.my), color = palette.settings.page,
                            contentColor = palette.settings.primaryText, palette = palette, onBack = null,
                            largeTitle = true, miuixScrollBehavior = scroll
                        ) {
                            key(lease.interactionGeneration) {
                                AppChromeIconAction(R.drawable.ic_help, stringResource(R.string.help),
                                    palette.settings.primaryText,
                                    onClick = { if (canInteract()) showHelp("appHelp") })
                            }
                        }
                        // A superseded focus/IME owner must not survive even if
                        // false→true interaction revocation occurs before recomposition.
                        key(lease.interactionGeneration) {
                            AppChromeSearch(query = searchQueryState.value, hint = stringResource(R.string.search),
                                palette = palette, onQueryChange = { if (canInteract()) applySearchQuery(it) },
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                                    .focusProperties { canFocus = lease.interactive })
                        }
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
        mountedBody = composeView
        binding.preFragment.addView(composeView)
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
