package io.legado.app.ui.main.explore

import android.animation.ValueAnimator
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.graphics.Color as AndroidColor
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.addCallback
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import com.google.android.flexbox.FlexboxLayout
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.data.appDb
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.rule.ExploreKind
import io.legado.app.databinding.ActivityThemeManageBinding
import io.legado.app.databinding.ItemFilletCompleteTextBinding
import io.legado.app.databinding.ItemFilletSelectorSingleBinding
import io.legado.app.databinding.ItemFilletTextBinding
import io.legado.app.databinding.ItemFindBookBinding
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.applyUiBodyTypefaceDeep
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.uiTypeface
import io.legado.app.help.source.exploreKinds
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.main.bookshelf.compose.BookshelfListRenderConfig
import io.legado.app.ui.main.bookshelf.compose.rememberBookshelfListRenderConfig
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.config.installManagementRouteHeader
import io.legado.app.ui.widget.compose.RouteHeader
import io.legado.app.ui.widget.compose.RouteHeaderAction
import io.legado.app.ui.widget.compose.LocalAppManagementMenuObserver
import io.legado.app.ui.widget.compose.ComposeConfirmDialog
import io.legado.app.ui.widget.compose.ComposeTextInputDialog
import io.legado.app.ui.widget.compose.AppManagementListRow
import io.legado.app.ui.widget.compose.AppManagementMenuAction
import io.legado.app.ui.widget.compose.appSettingPanelBackground
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import io.legado.app.ui.widget.compose.showComposeConfirmDialog
import io.legado.app.ui.widget.compose.showComposeTextInputDialog
import io.legado.app.utils.GSON
import io.legado.app.utils.dpToPx
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.Collections
import java.util.IdentityHashMap
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

class DiscoverySuiteManageActivity : BaseActivity<ActivityThemeManageBinding>() {

    // BaseActivity checks this once when it installs its historical finish callback.
    // Keep admission fixed for this Activity instance, not for changing child modes.
    private val platformRootBackAdmitted by lazy(LazyThreadSafetyMode.NONE) {
        if (Build.VERSION.SDK_INT < 36) false else DiscoverySuiteRootBackPolicy.canInstall(
            Build.VERSION.SDK_INT, applicationInfo.targetSdkVersion,
            intent.getBooleanExtra(EXTRA_FROM_EXPLORE, false),
            isTaskRoot, AppConfig.isEInkMode, ValueAnimator.areAnimatorsEnabled()
        )
    }
    override val usePlatformRootBack: Boolean get() = platformRootBackAdmitted
    private var listBackCallback: OnBackPressedCallback? = null
    private var listBackResumed = false
    private var listBackObserversInstalled = false
    private var listBackLayoutTree: ViewTreeObserver? = null
    private val listMenuTokens = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
    private val listDialogs = Collections.newSetFromMap(IdentityHashMap<DialogFragment, Boolean>())
    private val listMenuObserver: (Any, Boolean) -> Unit = { token, active ->
        if (active) listMenuTokens.add(token) else listMenuTokens.remove(token)
        syncListBackOwner()
    }
    private val listBackLayoutListener = ViewTreeObserver.OnGlobalLayoutListener { syncListBackOwner() }
    private val listDialogCallbacks = object : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentPreAttached(fm: FragmentManager, f: Fragment, context: Context) {
            if (f is DialogFragment) {
                listDialogs.add(f)
                syncListBackOwner()
            }
        }

        override fun onFragmentDetached(fm: FragmentManager, f: Fragment) {
            if (f is DialogFragment) {
                listDialogs.remove(f)
                syncListBackOwner()
            }
        }
    }

    override val binding by viewBinding(ActivityThemeManageBinding::inflate)

    private var configState by mutableStateOf(DiscoverySuiteStore.load())
    private var selectedSuiteIdState by mutableStateOf(DiscoverySuiteStore.selectedSuiteId())
    private var sourceTagOptionsState by mutableStateOf<List<DiscoverySuiteSourceTagOptions>>(emptyList())
    private var loadingTagsState by mutableStateOf(false)
    private var loadingSourceTagUrlsState by mutableStateOf<Set<String>>(emptySet())
    private var loadedSourceTagUrlsState by mutableStateOf<Set<String>>(emptySet())
    private val navigation by viewModels<DiscoverySuiteManageNavigation>()
    private var screenModeState: DiscoverySuiteManageMode
        get() = navigation.mode
        set(value) {
            navigation.mode = value
            syncListBackOwner()
        }
    private var tagsEpoch = DiscoverySuiteTagEpoch()
    private var sourceOptionsEpoch by mutableStateOf(Any())
    private val activityOwner = Any()
    private var sourceFingerprints = emptyMap<String, String>()
    private var savingState by mutableStateOf(false)
    private var saving: Boolean
        get() = savingState
        set(value) {
            savingState = value
            syncListBackOwner()
        }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        navigation.activityOwner = activityOwner
        navigation.discardRequest = null
        listBackCallback = onBackPressedDispatcher.addCallback(this, true) {
            if (usePlatformRootBack && screenModeState == DiscoverySuiteManageMode.List) {
                // Child or opening modal owns its own Back. Do not finish the
                // page during its pending transaction or menu action handoff.
                if (!listBackResumed || !hasWindowFocus() || !ownsActivity() ||
                    listMenuTokens.isNotEmpty() || listDialogOwned() ||
                    navigation.editor != null || navigation.discardRequest != null || saving
                ) return@addCallback
                if (listImeVisible() == true) {
                    ViewCompat.getWindowInsetsController(binding.root)?.hide(WindowInsetsCompat.Type.ime())
                    return@addCallback
                }
            }
            handleBackNavigation()
        }
        if (usePlatformRootBack) {
            listDialogs.addAll(supportFragmentManager.fragments.filterIsInstance<DialogFragment>())
            supportFragmentManager.registerFragmentLifecycleCallbacks(listDialogCallbacks, false)
            listBackObserversInstalled = true
            listBackLayoutTree = binding.root.viewTreeObserver.also {
                it.addOnGlobalLayoutListener(listBackLayoutListener)
            }
        }
        syncListBackOwner()
        initComposeHeader()
        initComposeContent()
        refreshConfig()
    }

    override fun onResume() {
        super.onResume()
        refreshConfig()
        loadSourceOptions()
    }

    private fun listImeVisible(): Boolean? =
        ViewCompat.getRootWindowInsets(binding.root)?.isVisible(WindowInsetsCompat.Type.ime())

    private fun listDialogOwned(): Boolean =
        listDialogs.isNotEmpty() || supportFragmentManager.fragments.any { it is DialogFragment }

    private fun syncListBackOwner() {
        val callback = listBackCallback ?: return
        if (!usePlatformRootBack) return // historical callback stays enabled
        val enabled = !DiscoverySuiteRootBackPolicy.allowsPlatformExit(
            admitted = usePlatformRootBack,
            inTask = !isTaskRoot,
            windowReady = listBackResumed && hasWindowFocus() && ownsActivity(),
            listMode = screenModeState == DiscoverySuiteManageMode.List,
            hasEditor = navigation.editor != null,
            hasDiscard = navigation.discardRequest != null,
            saving = saving,
            menuOwned = listMenuTokens.isNotEmpty(),
            dialogOwned = listDialogOwned(),
            imeVisible = listImeVisible(),
            eInk = AppConfig.isEInkMode,
            animationsEnabled = ValueAnimator.areAnimatorsEnabled()
        )
        if (callback.isEnabled != enabled) callback.isEnabled = enabled
    }

    override fun onPostResume() {
        super.onPostResume()
        listBackResumed = true
        syncListBackOwner()
    }

    override fun onPause() {
        listBackResumed = false
        syncListBackOwner()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        syncListBackOwner()
    }

    override fun onDestroy() {
        listBackCallback?.remove()
        listBackCallback = null
        if (listBackObserversInstalled) {
            listBackObserversInstalled = false
            supportFragmentManager.unregisterFragmentLifecycleCallbacks(listDialogCallbacks)
            val installedTree = listBackLayoutTree
            listBackLayoutTree = null
            installedTree?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(listBackLayoutListener)
            binding.root.viewTreeObserver.takeIf { it !== installedTree && it.isAlive }
                ?.removeOnGlobalLayoutListener(listBackLayoutListener)
            listMenuTokens.clear()
            listDialogs.clear()
        }
        super.onDestroy()
    }

    private fun initComposeHeader() {
        installManagementRouteHeader(binding.titleBar) {
            val mode = screenModeState
            val title = when (mode) {
                DiscoverySuiteManageMode.List -> stringResource(R.string.discovery_suite_manage_title)
                is DiscoverySuiteManageMode.Detail -> stringResource(R.string.discovery_suite_manage)
                is DiscoverySuiteManageMode.WidgetEditor -> stringResource(
                    if (mode.widgetId == null) R.string.discovery_suite_add_widget else R.string.edit
                )
            }
            RouteHeader(
                title = title,
                onBack = ::handleBackNavigation,
                actions = when (mode) {
                    DiscoverySuiteManageMode.List -> listOf(
                        RouteHeaderAction(
                            id = MENU_CREATE_SUITE,
                            label = stringResource(R.string.discovery_suite_create),
                            icon = painterResource(R.drawable.ic_add),
                            onClick = {
                                if (ownsActivity() && screenModeState == DiscoverySuiteManageMode.List) {
                                    showCreateSuiteDialog()
                                }
                            },
                        ),
                    )
                    is DiscoverySuiteManageMode.Detail -> listOf(
                        RouteHeaderAction(
                            id = MENU_ADD_WIDGET,
                            label = stringResource(R.string.discovery_suite_add_widget),
                            icon = painterResource(R.drawable.ic_add),
                            visible = configState.suites.any { it.id == mode.suiteId },
                            onClick = {
                                // The exact suite and mode still own this action.
                                if (ownsActivity() && screenModeState == mode) {
                                    configState.suites.firstOrNull { it.id == mode.suiteId }?.let {
                                        openWidgetEditor(it, null)
                                    }
                                }
                            },
                        ),
                    )
                    is DiscoverySuiteManageMode.WidgetEditor -> emptyList()
                },
            )
        }
    }

    private fun initComposeContent() {
        val container = binding.recyclerView.parent as? ViewGroup ?: return
        val index = container.indexOfChild(binding.recyclerView)
        container.removeView(binding.recyclerView)
        container.removeView(binding.tabBar)
        container.removeView(binding.tvSummary)
        container.removeView(binding.btnAdd)
        val composeView = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            setContent {
                LegadoComposeTheme {
                    when (val mode = screenModeState) {
                        is DiscoverySuiteManageMode.WidgetEditor -> {
                            val session = navigation.editor
                            if (session != null && session.owner == mode.owner) {
                                val optionsEpoch = sourceOptionsEpoch
                                DiscoverySuiteWidgetEditorScreen(
                                    session = session,
                                    valid = session.matches(configState.suites.firstOrNull { it.id == mode.suiteId }),
                                    listState = navigation.editorScroll,
                                    sourceOptions = sourceTagOptionsState,
                                    refreshToken = sourceOptionsEpoch,
                                    canEdit = navigation.discardRequest == null && !saving,
                                    loadingOptions = loadingTagsState,
                                    loadingSourceUrls = loadingSourceTagUrlsState,
                                    loadedSourceUrls = loadedSourceTagUrlsState,
                                    onLoadSourceTags = { source ->
                                        if (ownsEditor(session.owner) && sourceTagOptionsState.any { it === source } &&
                                            navigation.editor?.selectedSourceUrl == source.sourceUrl &&
                                            navigation.discardRequest == null && !saving
                                        ) loadSourceTags(source.sourceUrl)
                                    },
                                    onRetrySourceTags = { source ->
                                        if (ownsEditor(session.owner) && sourceTagOptionsState.any { it === source } &&
                                            navigation.editor?.selectedSourceUrl == source.sourceUrl &&
                                            navigation.discardRequest == null && !saving
                                        ) loadSourceTags(source.sourceUrl, retryFailed = true)
                                    },
                                    onEdit = { transform -> edit(session.owner, transform) },
                                    onSelectSource = { source -> selectSource(session.owner, source) },
                                    onEnsureSource = {
                                        if (sourceOptionsEpoch === optionsEpoch && ownsEditor(session.owner)) {
                                            val current = navigation.editor
                                            val fallback = current?.fallbackSource(sourceTagOptionsState.map { it.sourceUrl })
                                            sourceTagOptionsState.firstOrNull { it.sourceUrl == fallback }?.let {
                                                selectSource(session.owner, it)
                                            }
                                        }
                                    },
                                    onClearSource = { source ->
                                        if (sourceTagOptionsState.any { it === source }) {
                                            edit(session.owner) { draft ->
                                                if (draft.selectedSourceUrl != source.sourceUrl) draft
                                                else draft.copy(targets = draft.targets.filterNot { it.sourceUrl == source.sourceUrl })
                                            }
                                        }
                                    },
                                    onToggle = { source, option ->
                                        if (sourceTagOptionsState.any { it === source } &&
                                            source.tags.any { it === option } &&
                                            navigation.editor?.selectedSourceUrl == source.sourceUrl
                                        ) sourceFingerprints[source.sourceUrl]?.let { fingerprint ->
                                            edit(session.owner) { draft ->
                                                val updated = draft.toggleResolved(option.kind, option.toTarget(), fingerprint)
                                                if (updated == draft) toastOnUi("已达当前控件的 Tag 数量上限")
                                                updated
                                            }
                                        }
                                    },
                                    onSave = { saveWidget(session.owner) },
                                    onCancel = { if (ownsEditor(session.owner)) handleBackNavigation() }
                                )
                                val discardRequest = navigation.discardRequest?.takeIf { it.owner == session.owner }
                                if (discardRequest != null) {
                                    AlertDialog(
                                        onDismissRequest = { dismissDiscard(session.owner, discardRequest) },
                                        title = { Text("放弃未保存的修改？") },
                                        text = { Text("继续编辑将保留已填写内容。") },
                                        confirmButton = {
                                            TextButton(onClick = {
                                                if (ownsEditor(session.owner) &&
                                                    session.canResolveDiscard((screenModeState as? DiscoverySuiteManageMode.WidgetEditor)?.owner,
                                                        navigation.discardRequest, discardRequest)
                                                ) {
                                                    closeWidgetEditor(session.owner)
                                                }
                                            }) { Text("放弃修改") }
                                        },
                                        dismissButton = {
                                            TextButton(onClick = { dismissDiscard(session.owner, discardRequest) }) { Text("继续编辑") }
                                        }
                                    )
                                }
                            }
                        }
                        is DiscoverySuiteManageMode.Detail -> {
                            val suite = configState.suites.firstOrNull { it.id == mode.suiteId }
                            DiscoverySuiteDetailScreen(
                                suite = suite,
                                listState = navigation.detailScroll,
                                loadingOptions = loadingTagsState,
                                sourceCount = sourceTagOptionsState.size,
                                tagOptionCount = sourceTagOptionsState.sumOf { it.tags.size },
                                onOpacityMultiplierChange = ::updateSuiteOpacityMultiplier,
                                onEditWidget = { targetSuite, targetWidget ->
                                    openWidgetEditor(targetSuite, targetWidget)
                                },
                                onDeleteWidget = ::confirmDeleteWidget,
                                onReorderWidgets = ::reorderWidgets
                            )
                        }
                        DiscoverySuiteManageMode.List -> {
                            CompositionLocalProvider(
                                LocalAppManagementMenuObserver provides listMenuObserver.takeIf { usePlatformRootBack }
                            ) {
                                DiscoverySuiteListScreen(
                                    config = configState,
                                    listState = navigation.listScroll,
                                    selectedSuiteId = selectedSuiteIdState,
                                    loadingOptions = loadingTagsState,
                                    sourceCount = sourceTagOptionsState.size,
                                    tagOptionCount = sourceTagOptionsState.sumOf { it.tags.size },
                                    onOpenSuite = ::openSuiteDetail,
                                    onSetCurrentSuite = ::selectSuite,
                                    onRenameSuite = ::showRenameSuiteDialog,
                                    onAliasSuite = ::showSuiteAliasDialog,
                                    onDeleteSuite = ::confirmDeleteSuite
                                )
                            }
                        }
                    }
                }
            }
        }
        container.addView(composeView, index.coerceAtMost(container.childCount))
    }

    private fun handleBackNavigation() {
        if (!ownsActivity()) return
        when (val mode = screenModeState) {
            is DiscoverySuiteManageMode.WidgetEditor -> {
                val session = navigation.editor ?: return
                when (session.backDecision(mode.owner, navigation.discardRequest, saving)) {
                    DiscoveryEditorBackDecision.Ignore -> Unit
                    DiscoveryEditorBackDecision.Confirm -> navigation.discardRequest = DiscoveryEditorDiscardRequest(session.owner)
                    DiscoveryEditorBackDecision.Close -> closeWidgetEditor(session.owner)
                }
            }
            is DiscoverySuiteManageMode.Detail -> {
                setScreenMode(DiscoverySuiteManageMode.List)
            }
            DiscoverySuiteManageMode.List -> finish()
        }
    }

    private fun openSuiteDetail(suite: DiscoverySuite) {
        if (!ownsActivity() || screenModeState != DiscoverySuiteManageMode.List) return
        navigation.detailScroll = LazyListState()
        setScreenMode(DiscoverySuiteManageMode.Detail(suite.id))
    }

    private fun setScreenMode(mode: DiscoverySuiteManageMode) {
        screenModeState = mode.validatedAgainst(configState)
    }

    private fun refreshConfig() {
        val config = DiscoverySuiteStore.load()
        val selectedId = DiscoverySuiteStore.selectedSuiteId()
            .takeIf { id -> config.suites.any { it.id == id } }
            ?: config.suites.firstOrNull()?.id.orEmpty()
        if (selectedId != DiscoverySuiteStore.selectedSuiteId()) {
            DiscoverySuiteStore.setSelectedSuiteId(selectedId)
        }
        configState = config
        selectedSuiteIdState = selectedId
        screenModeState = screenModeState.validatedAgainst(config)
    }

    private fun loadSourceOptions() {
        val epoch = Any()
        sourceOptionsEpoch = epoch
        tagsEpoch = DiscoverySuiteTagEpoch()
        sourceFingerprints = emptyMap()
        sourceTagOptionsState = emptyList()
        loadedSourceTagUrlsState = emptySet()
        loadingSourceTagUrlsState = emptySet()
        loadingTagsState = true
        lifecycleScope.launch {
            try {
                val options = withContext(IO) {
                    appDb.bookSourceDao.allEnabledPart
                        .filter { it.enabledExplore && it.hasExploreUrl }
                        .take(MAX_MANAGER_SOURCES)
                        .map { source ->
                            DiscoverySuiteSourceTagOptions(
                                sourceName = source.bookSourceName,
                                sourceUrl = source.bookSourceUrl,
                                kinds = emptyList(),
                                tags = emptyList()
                            )
                        }
                }
                if (ownsActivity() && sourceOptionsEpoch === epoch) sourceTagOptionsState = options
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // Leave the list empty; never retain a stale catalog after a failed refresh.
            } finally {
                if (ownsActivity() && sourceOptionsEpoch === epoch) loadingTagsState = false
            }
        }
    }

    private fun loadSourceTags(sourceUrl: String, retryFailed: Boolean = false) {
        val owner = navigation.editor?.owner ?: return
        if (!ownsEditor(owner) || sourceUrl.isBlank()) return
        if (sourceUrl in loadingSourceTagUrlsState || sourceUrl in loadedSourceTagUrlsState) return
        val previous = sourceTagOptionsState.firstOrNull { it.sourceUrl == sourceUrl } ?: return
        if (previous.resolverFailed && !retryFailed) return
        val epoch = tagsEpoch
        val token = epoch.begin(sourceUrl) ?: return
        loadingSourceTagUrlsState = loadingSourceTagUrlsState + sourceUrl
        lifecycleScope.launch {
            try {
                val result = withContext(IO) {
                    val source = currentExploreSource(sourceUrl) ?: return@withContext null
                    val fingerprint = sourceFingerprint(source)
                    val option = source.buildSourceTagOptions()
                    val current = currentExploreSource(sourceUrl) ?: return@withContext null
                    if (sourceFingerprint(current) != fingerprint) null else option to fingerprint
                }
                if (tagsEpoch === epoch && epoch.owns(sourceUrl, token) && ownsEditor(owner) &&
                    sourceTagOptionsState.any { it === previous } && result != null
                ) {
                    sourceTagOptionsState = sourceTagOptionsState.map {
                        if (it === previous) result.first else it
                    }
                    if (!admitsDiscoveryTagCatalog(result.first.resolverFailed, result.first.tags.isNotEmpty())) {
                        // The resolver returned a cached diagnostic, not a successful catalog.
                        sourceFingerprints = sourceFingerprints - sourceUrl
                        loadedSourceTagUrlsState = loadedSourceTagUrlsState - sourceUrl
                    } else {
                        sourceFingerprints = sourceFingerprints + (sourceUrl to result.second)
                        loadedSourceTagUrlsState = loadedSourceTagUrlsState + sourceUrl
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // Failed or superseded requests remain retryable.
            } finally {
                if (ownsActivity() && tagsEpoch === epoch && epoch.finish(sourceUrl, token)) {
                    loadingSourceTagUrlsState = loadingSourceTagUrlsState - sourceUrl
                }
            }
        }
    }

    private fun currentExploreSource(url: String): BookSource? =
        appDb.bookSourceDao.getBookSource(url)?.takeIf {
            it.enabled && it.enabledExplore && !it.exploreUrl.isNullOrBlank()
        }

    // BookSource.equals compares only its URL; compare persisted fields and discovery cache inputs.
    private fun sourceFingerprint(source: BookSource): String =
        MessageDigest.getInstance("SHA-256").digest(
            GSON.toJson(listOf(
                GSON.toJson(source), source.getVariable(), source.get("type"), source.get("order"),
                source.get("hostIndex"), source.get("host")
            )).toByteArray(Charsets.UTF_8)
        ).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private suspend fun BookSource.buildSourceTagOptions(): DiscoverySuiteSourceTagOptions {
        val result = ArrayList<DiscoverySuiteTagOption>()
        var currentGroup = ""
        val resolved = exploreKinds().withoutDiscoveryResolverDiagnostics()
        val kinds = resolved.kinds
        kinds.forEachIndexed { index, kind ->
            if (index == 0 && kind.isSuiteLeadingBlankPlaceholder()) {
                return@forEachIndexed
            }
            val url = kind.normalizedSuiteDiscoverUrl()
            val action = kind.action?.takeIf { it.isNotBlank() }
            if (url.isNullOrBlank() && action.isNullOrBlank() && kind.isSuiteDiscoverGroupKind()) {
                currentGroup = kind.suiteDiscoverGroupTitle()
                return@forEachIndexed
            }
            val selectableUrl = kind.discoverySelectableUrl()
            if (selectableUrl != null) {
                result += DiscoverySuiteTagOption(
                    sourceName = bookSourceName,
                    sourceUrl = bookSourceUrl,
                    tagTitle = kind.suiteDiscoverTagText(),
                    tagUrl = selectableUrl,
                    group = currentGroup,
                    kind = kind
                )
            }
        }
        val tags = if (result.any { it.group.isNotBlank() }) {
            result.map {
                if (it.group.isBlank()) it.copy(group = getString(R.string.discover_group_other)) else it
            }
        } else {
            result
        }
        return DiscoverySuiteSourceTagOptions(
            sourceName = bookSourceName,
            sourceUrl = bookSourceUrl,
            kinds = kinds,
            tags = tags.distinctBy { it.key },
            resolverFailed = resolved.failed
        )
    }

    private fun saveConfig(transform: (DiscoverySuiteConfig) -> DiscoverySuiteConfig) {
        DiscoverySuiteStore.save(transform(DiscoverySuiteStore.load()))
        refreshConfig()
    }

    private fun selectSuite(suite: DiscoverySuite) {
        if (!ownsActivity() || screenModeState != DiscoverySuiteManageMode.List) return
        DiscoverySuiteStore.setSelectedSuiteId(suite.id)
        refreshConfig()
    }

    private fun showOwnedListDialog(dialog: DialogFragment) {
        if (usePlatformRootBack) {
            listDialogs.add(dialog)
            syncListBackOwner()
        }
        try {
            showDialogFragment(dialog)
        } catch (failure: Throwable) {
            listDialogs.remove(dialog)
            syncListBackOwner()
            throw failure
        }
    }

    private fun showRootListTextDialog(
        title: String,
        hint: String,
        initialValue: String = "",
        validateInput: ((String) -> Boolean)? = null,
        onPositive: (String) -> Unit
    ) {
        // Exactly the existing adapter defaults. Keep one real DialogFragment
        // identity from pre-admission until its detach; never save any text.
        if (!usePlatformRootBack) {
            showComposeTextInputDialog(title, hint, initialValue,
                validateInput = validateInput, onPositive = onPositive)
            return
        }
        showOwnedListDialog(ComposeTextInputDialog.create(
            title = title,
            hint = hint,
            initialValue = initialValue,
            positiveText = getString(android.R.string.ok),
            negativeText = getString(android.R.string.cancel),
            validateInput = validateInput,
            onPositive = onPositive
        ))
    }

    private fun showRootListConfirmDialog(title: String, message: String,
        dangerPositive: Boolean, onPositive: () -> Unit) {
        if (!usePlatformRootBack) {
            showComposeConfirmDialog(title, message, dangerPositive = dangerPositive, onPositive = onPositive)
            return
        }
        showOwnedListDialog(ComposeConfirmDialog.create(
            title = title,
            message = message,
            positiveText = getString(android.R.string.ok),
            negativeText = getString(android.R.string.cancel),
            dangerPositive = dangerPositive,
            onPositive = onPositive
        ))
    }

    private fun showCreateSuiteDialog() {
        showRootListTextDialog(
            title = getString(R.string.discovery_suite_create),
            hint = getString(R.string.discovery_suite_name),
            validateInput = { it.trim().isNotEmpty() },
            onPositive = { name ->
                if (!ownsActivity() || screenModeState != DiscoverySuiteManageMode.List) return@showRootListTextDialog
                val suite = DiscoverySuiteStore.newSuite(name)
                navigation.detailScroll = LazyListState()
                DiscoverySuiteStore.setSelectedSuiteId(suite.id)
                saveConfig { config -> config.copy(suites = config.suites + suite) }
                setScreenMode(DiscoverySuiteManageMode.Detail(suite.id))
            }
        )
    }

    private fun showRenameSuiteDialog(suite: DiscoverySuite) {
        showRootListTextDialog(
            title = getString(R.string.discovery_suite_rename),
            hint = getString(R.string.discovery_suite_name),
            initialValue = suite.name,
            validateInput = { it.trim().isNotEmpty() },
            onPositive = { name ->
                if (!ownsActivity() || screenModeState != DiscoverySuiteManageMode.List) return@showRootListTextDialog
                updateSuite(suite.id) { it.copy(name = name.trim()) }
            }
        )
    }

    private fun showSuiteAliasDialog(suite: DiscoverySuite) {
        showRootListTextDialog(
            title = getString(R.string.discovery_suite_alias),
            hint = getString(R.string.discovery_suite_alias),
            initialValue = suite.alias,
            onPositive = { alias ->
                if (!ownsActivity() || screenModeState != DiscoverySuiteManageMode.List) return@showRootListTextDialog
                updateSuite(suite.id) { it.copy(alias = alias.trim()) }
            }
        )
    }

    private fun confirmDeleteSuite(suite: DiscoverySuite) {
        showRootListConfirmDialog(
            title = getString(R.string.discovery_suite_delete),
            message = suite.displayName,
            dangerPositive = true,
            onPositive = {
                if (!ownsActivity() || screenModeState != DiscoverySuiteManageMode.List) return@showRootListConfirmDialog
                saveConfig { config ->
                    val suites = config.suites.filterNot { it.id == suite.id }
                    if (selectedSuiteIdState == suite.id) {
                        DiscoverySuiteStore.setSelectedSuiteId(suites.firstOrNull()?.id.orEmpty())
                    }
                    config.copy(suites = suites)
                }
            }
        )
    }

    private fun ownsActivity(): Boolean =
        !isDestroyed && !isFinishing && navigation.activityOwner === activityOwner

    private fun ownsEditor(owner: Long): Boolean =
        ownsActivity() && (screenModeState as? DiscoverySuiteManageMode.WidgetEditor)?.owner == owner &&
            navigation.editor?.owner == owner

    private fun selectSource(owner: Long, source: DiscoverySuiteSourceTagOptions) {
        if (!ownsEditor(owner) || sourceTagOptionsState.none { it === source }) return
        edit(owner) { it.copy(selectedSourceUrl = source.sourceUrl) }
        if (navigation.editor?.selectedSourceUrl == source.sourceUrl &&
            navigation.discardRequest == null && !saving
        ) loadSourceTags(source.sourceUrl)
    }

    private fun dismissDiscard(owner: Long, request: DiscoveryEditorDiscardRequest) {
        if (ownsEditor(owner) && navigation.editor?.canResolveDiscard(
                (screenModeState as? DiscoverySuiteManageMode.WidgetEditor)?.owner, navigation.discardRequest, request
            ) == true
        ) navigation.discardRequest = null
    }

    private fun edit(owner: Long, transform: (DiscoverySuiteEditorSession) -> DiscoverySuiteEditorSession) {
        if (!ownsEditor(owner) || saving || navigation.discardRequest != null) return
        navigation.editor = navigation.editor?.let(transform)?.let { draft ->
            draft.copy(selectedEvidence = draft.selectedEvidence.filterKeys { it in draft.targets })
        }
    }

    private fun openWidgetEditor(suite: DiscoverySuite, widget: DiscoverySuiteWidget?) {
        if (!ownsActivity() || screenModeState != DiscoverySuiteManageMode.Detail(suite.id)) return
        val current = DiscoverySuiteStore.load().suites.firstOrNull { it.id == suite.id } ?: return
        if (widget != null && current.widgets.firstOrNull { it.id == widget.id } != widget) {
            refreshConfig()
            return
        }
        val type = widget?.type?.let(DiscoverySuiteWidgetType::sanitize) ?: DiscoverySuiteWidgetType.RandomBooks.value
        val title = widget?.title.orEmpty().ifBlank {
            when (type) {
                DiscoverySuiteWidgetType.TagBar.value -> "Tag 导航"
                DiscoverySuiteWidgetType.RankButtons.value -> "排行榜按钮"
                DiscoverySuiteWidgetType.RankedList.value -> "排行榜列表"
                DiscoverySuiteWidgetType.WaterfallBooks.value -> "瀑布流"
                DiscoverySuiteWidgetType.HorizontalBooks.value -> "横排滑动"
                else -> "随机推荐"
            }
        }
        val owner = ++navigation.nextOwner
        val creationId = if (widget == null) DiscoverySuiteStore.newBookWidget(title, type).id else null
        navigation.editor = DiscoverySuiteEditorSession(owner, current, widget, title, type, creationId)
        navigation.editorScroll = LazyListState()
        navigation.discardRequest = null
        setScreenMode(DiscoverySuiteManageMode.WidgetEditor(suite.id, widget?.id, owner))
        loadSourceOptions()
    }

    private fun closeWidgetEditor(owner: Long) {
        if (!ownsEditor(owner)) return
        val suiteId = navigation.editor?.suiteId ?: return
        navigation.editor = null
        navigation.discardRequest = null
        setScreenMode(DiscoverySuiteManageMode.Detail(suiteId))
        loadSourceOptions()
    }

    private fun saveWidget(owner: Long) {
        val session = navigation.editor ?: return
        if (!ownsEditor(owner) || saving || navigation.discardRequest != null) return
        val fingerprints = session.newSourceFingerprints()
        if (fingerprints.values.any { it == null }) {
            toastOnUi("书源 Tag 已变化，请重新选择后保存")
            return
        }
        saving = true
        val epoch = sourceOptionsEpoch
        lifecycleScope.launch {
            try {
                val valid = withContext(IO) {
                    fingerprints.all { (url, fingerprint) ->
                        currentExploreSource(url)?.let(::sourceFingerprint) == fingerprint
                    }
                }
                if (!ownsEditor(owner) || sourceOptionsEpoch !== epoch || navigation.editor !== session) return@launch
                if (!valid) {
                    toastOnUi("书源配置已变化，请重新加载 Tag")
                    loadSourceOptions()
                    return@launch
                }
                persistWidget(session)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                toastOnUi("保存失败，修改仍保留")
            } finally {
                saving = false
            }
        }
    }

    private fun persistWidget(session: DiscoverySuiteEditorSession) {
        val suiteId = session.suiteId
        val oldWidget = session.original
        val title = session.title
        val type = session.type
        val targets = session.targets
        val latest = DiscoverySuiteStore.load()
        val current = latest.suites.firstOrNull { it.id == suiteId }
        if (!session.matches(current)) {
            refreshConfig()
            toastOnUi("控件已被修改或删除，无法保存旧草稿")
            return
        }
        if (targets.isEmpty()) {
            toastOnUi(R.string.find_empty)
            return
        }
        val cleanType = DiscoverySuiteWidgetType.sanitize(type)
        val defaultTitle = when (cleanType) {
            DiscoverySuiteWidgetType.TagBar.value -> getString(R.string.discovery_suite_default_tag_bar_title)
            DiscoverySuiteWidgetType.RankButtons.value -> "排行榜按钮"
            DiscoverySuiteWidgetType.RankedList.value -> getString(R.string.discovery_suite_widget_type_ranked_list)
            DiscoverySuiteWidgetType.WaterfallBooks.value -> getString(R.string.discovery_suite_widget_type_waterfall_books)
            DiscoverySuiteWidgetType.HorizontalBooks.value -> getString(R.string.discovery_suite_widget_type_horizontal_books)
            else -> getString(R.string.discovery_suite_default_random_title)
        }
        val cleanTargets = targets
        if (cleanTargets.size > 30 || cleanTargets.any {
                it.sourceUrl.isBlank() || it.tagUrl.isBlank() || it.sourceUrl != it.sourceUrl.trim() ||
                    it.tagUrl != it.tagUrl.trim() || it.title != it.title.trim().take(60)
            } || cleanTargets.distinctBy { it.selectionKey() }.size != cleanTargets.size ||
            (cleanType == DiscoverySuiteWidgetType.HorizontalBooks.value && cleanTargets.size != 1)
        ) {
            toastOnUi("Tag 数量或内容不符合保存要求，请调整后重试")
            return
        }
        if (oldWidget == null && current!!.widgets.size >= 50) {
            toastOnUi("套件控件数量已达上限，修改仍保留")
            return
        }
        if (cleanType in setOf(
                DiscoverySuiteWidgetType.RankButtons.value,
                DiscoverySuiteWidgetType.RankedList.value
            ) && cleanTargets.size !in 3..9
        ) {
            toastOnUi("排行榜控件需要选择 3-9 个 Tag")
            return
        }
        val submittedTitle = title.trim()
        val finalTitle = when {
            cleanType in setOf(
                DiscoverySuiteWidgetType.RankedList.value,
                DiscoverySuiteWidgetType.WaterfallBooks.value
            ) && (submittedTitle.isBlank() ||
                submittedTitle == getString(R.string.discovery_suite_default_random_title)) -> defaultTitle
            else -> submittedTitle.ifBlank { defaultTitle }
        }
        val baseWidget = oldWidget ?: DiscoverySuiteStore.newBookWidget(defaultTitle, cleanType)
            .copy(id = session.creationId ?: return)
        val widget = baseWidget.copy(
            title = finalTitle,
            type = cleanType,
            targets = cleanTargets,
            displayLimit = when (cleanType) {
                DiscoverySuiteWidgetType.TagBar.value -> cleanTargets.size.coerceIn(1, 30)
                DiscoverySuiteWidgetType.RankButtons.value -> cleanTargets.size.coerceIn(3, 9)
                DiscoverySuiteWidgetType.HorizontalBooks.value -> DEFAULT_WIDGET_DISPLAY_LIMIT
                DiscoverySuiteWidgetType.RankedList.value -> DEFAULT_RANKED_WIDGET_BOOK_COUNT
                DiscoverySuiteWidgetType.WaterfallBooks.value -> DEFAULT_WATERFALL_WIDGET_BOOK_COUNT
                else -> DEFAULT_RANDOM_WIDGET_POOL_LIMIT
            }
        )
        val updated = latest.copy(suites = latest.suites.map { suite ->
            if (suite.id != suiteId) suite else suite.copy(widgets = if (oldWidget == null) {
                suite.widgets + widget
            } else {
                suite.widgets.map { if (it.id == oldWidget.id) widget else it }
            })
        })
        if (GSON.toJson(updated).length > 96 * 1024) {
            toastOnUi("套件配置已超过存储上限，修改仍保留")
            return
        }
        DiscoverySuiteStore.save(updated)
        val stored = DiscoverySuiteStore.load().suites.firstOrNull { it.id == suiteId }
            ?.widgets?.firstOrNull { it.id == widget.id }
        refreshConfig()
        if (stored == null || stored.copy(order = widget.order) != widget) {
            toastOnUi("未完整保存，修改仍保留")
            return
        }
        closeWidgetEditor(session.owner)
    }

    private fun reorderWidgets(suite: DiscoverySuite, orderedWidgets: List<DiscoverySuiteWidget>) {
        if (!ownsActivity() || screenModeState != DiscoverySuiteManageMode.Detail(suite.id)) return
        val normalizedWidgets = orderedWidgets.keepWaterfallWidgetsAtBottom()
        val orderById = normalizedWidgets.mapIndexed { index, widget -> widget.id to index }.toMap()
        updateSuite(suite.id) { current ->
            current.copy(
                widgets = current.widgets
                    .map { widget ->
                        orderById[widget.id]?.let { order -> widget.copy(order = order) } ?: widget
                    }
                    .sortedBy { it.order }
            )
        }
    }

    private fun confirmDeleteWidget(suite: DiscoverySuite, widget: DiscoverySuiteWidget) {
        showComposeConfirmDialog(
            title = getString(R.string.delete),
            message = widget.title.ifBlank { getString(R.string.discovery_suite_add_widget) },
            dangerPositive = true,
            onPositive = {
                if (!ownsActivity() || screenModeState != DiscoverySuiteManageMode.Detail(suite.id)) return@showComposeConfirmDialog
                updateSuite(suite.id) { current ->
                    current.copy(widgets = current.widgets.filterNot { it.id == widget.id })
                }
            }
        )
    }

    private fun updateSuiteOpacityMultiplier(suite: DiscoverySuite, value: Float) {
        if (!ownsActivity() || screenModeState != DiscoverySuiteManageMode.Detail(suite.id)) return
        updateSuite(suite.id) { current ->
            current.copy(opacityMultiplier = value.coerceIn(1f, 4f))
        }
    }

    private fun updateSuite(
        suiteId: String,
        transform: (DiscoverySuite) -> DiscoverySuite
    ) {
        saveConfig { config ->
            config.copy(
                suites = config.suites.map { suite ->
                    if (suite.id == suiteId) transform(suite) else suite
                }
            )
        }
    }

    companion object {
        internal const val EXTRA_FROM_EXPLORE = "discoverySuiteFromExplore"
        private const val MAX_MANAGER_SOURCES = 200
        private const val MENU_CREATE_SUITE = 1
        private const val MENU_ADD_WIDGET = 2
    }
}

internal sealed class DiscoverySuiteManageMode {
    object List : DiscoverySuiteManageMode()
    data class Detail(val suiteId: String) : DiscoverySuiteManageMode()
    data class WidgetEditor(val suiteId: String, val widgetId: String?, val owner: Long) : DiscoverySuiteManageMode()
}

private fun DiscoverySuiteManageMode.validatedAgainst(
    config: DiscoverySuiteConfig
): DiscoverySuiteManageMode {
    return when (this) {
        is DiscoverySuiteManageMode.Detail -> {
            if (config.suites.any { it.id == suiteId }) this else DiscoverySuiteManageMode.List
        }
        // Keep invalidated editor drafts visible until the user explicitly leaves.
        is DiscoverySuiteManageMode.WidgetEditor -> this
        DiscoverySuiteManageMode.List -> this
    }
}

internal class DiscoverySuiteManageNavigation : ViewModel() {
    var mode by mutableStateOf<DiscoverySuiteManageMode>(DiscoverySuiteManageMode.List)
    var editor by mutableStateOf<DiscoverySuiteEditorSession?>(null)
    var discardRequest by mutableStateOf<DiscoveryEditorDiscardRequest?>(null)
    var nextOwner = 0L
    var activityOwner: Any? = null
    val listScroll = LazyListState()
    var detailScroll = LazyListState()
    var editorScroll = LazyListState()
}

private data class DiscoverySuiteSourceTagOptions(
    val sourceName: String,
    val sourceUrl: String,
    val kinds: List<ExploreKind>,
    val tags: List<DiscoverySuiteTagOption>,
    val resolverFailed: Boolean = false
)

private data class DiscoverySuiteTagOption(
    val sourceName: String,
    val sourceUrl: String,
    val tagTitle: String,
    val tagUrl: String,
    val group: String = "",
    val kind: ExploreKind
) {
    val key: String
        get() = "${sourceUrl.trim()}\n${tagUrl.trim()}"

    fun toTarget(): DiscoverySuiteWidgetTarget {
        return DiscoverySuiteWidgetTarget(
            sourceUrl = sourceUrl.trim(),
            tagUrl = tagUrl.trim(),
            title = "$sourceName - $tagTitle".trim().take(60).trim()
        )
    }
}

@Composable
private fun DiscoverySuiteListScreen(
    config: DiscoverySuiteConfig,
    listState: LazyListState,
    selectedSuiteId: String,
    loadingOptions: Boolean,
    sourceCount: Int,
    tagOptionCount: Int,
    onOpenSuite: (DiscoverySuite) -> Unit,
    onSetCurrentSuite: (DiscoverySuite) -> Unit,
    onRenameSuite: (DiscoverySuite) -> Unit,
    onAliasSuite: (DiscoverySuite) -> Unit,
    onDeleteSuite: (DiscoverySuite) -> Unit
) {
    val renderConfig = rememberBookshelfListRenderConfig()
    val managementPalette = rememberAppManagementPalette()
    val palette = renderConfig.palette
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding(),
        contentPadding = PaddingValues(bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text(
                text = if (loadingOptions) {
                    "Tag 加载中..."
                } else {
                    "${sourceCount} 个书源 / 已加载 ${tagOptionCount} 个 Tag"
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, top = 14.dp, end = 18.dp),
                fontSize = 13.sp,
                fontFamily = palette.bodyFontFamily,
                color = palette.secondaryText
            )
        }
        items(config.suites, key = { it.id }) { suite ->
            val isCurrent = suite.id == selectedSuiteId
            AppManagementListRow(
                title = suite.displayName,
                subtitle = if (isCurrent) {
                    "当前套件 · ${suite.widgets.size} 个控件"
                } else {
                    "${suite.widgets.size} 个控件"
                },
                selected = isCurrent,
                selectionVisible = false,
                palette = managementPalette,
                minHeight = 58.dp,
                moreActions = buildList {
                    add(AppManagementMenuAction(text = stringResource(R.string.edit), onClick = { onOpenSuite(suite) }))
                    if (!isCurrent) {
                        add(AppManagementMenuAction(text = "设为当前", onClick = { onSetCurrentSuite(suite) }))
                    }
                    add(AppManagementMenuAction(text = "重命名", onClick = { onRenameSuite(suite) }))
                    add(AppManagementMenuAction(text = "别名", onClick = { onAliasSuite(suite) }))
                    add(AppManagementMenuAction(text = "删除", danger = true, onClick = { onDeleteSuite(suite) }))
                },
                onClick = { onOpenSuite(suite) }
            )
        }
        if (config.suites.isEmpty()) {
            item {
                EmptyManageState(renderConfig = renderConfig)
            }
        }
        item {
            Spacer(modifier = Modifier.height(18.dp))
        }
    }
}

@Composable
private fun DiscoverySuiteDetailScreen(
    suite: DiscoverySuite?,
    listState: LazyListState,
    loadingOptions: Boolean,
    sourceCount: Int,
    tagOptionCount: Int,
    onOpacityMultiplierChange: (DiscoverySuite, Float) -> Unit,
    onEditWidget: (DiscoverySuite, DiscoverySuiteWidget) -> Unit,
    onDeleteWidget: (DiscoverySuite, DiscoverySuiteWidget) -> Unit,
    onReorderWidgets: (DiscoverySuite, List<DiscoverySuiteWidget>) -> Unit
) {
    val renderConfig = rememberBookshelfListRenderConfig()
    val palette = renderConfig.palette
    val widgetSnapshot = suite?.widgets.orEmpty()
    var orderedWidgets by remember(suite?.id) { mutableStateOf(widgetSnapshot, referentialEqualityPolicy()) }
    LaunchedEffect(suite?.id, widgetSnapshot) {
        orderedWidgets = widgetSnapshot
    }
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        val fromIndex = from.index
        val toIndex = to.index
        if (fromIndex in orderedWidgets.indices && toIndex in orderedWidgets.indices) {
            orderedWidgets = orderedWidgets.toMutableList().apply {
                add(toIndex, removeAt(fromIndex))
            }
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
    ) {
        Text(
            text = if (loadingOptions) {
                "Tag 加载中..."
            } else {
                "${sourceCount} 个书源 / 已加载 ${tagOptionCount} 个 Tag"
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, top = 14.dp, end = 18.dp),
            fontSize = 13.sp,
            fontFamily = palette.bodyFontFamily,
            color = palette.secondaryText
        )
        if (suite == null) {
            Text(
                text = "套件不存在",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 48.dp),
                fontSize = 16.sp,
                fontFamily = palette.bodyFontFamily,
                color = palette.secondaryText
            )
        } else {
            SuiteOpacityMultiplierRow(
                suite = suite,
                renderConfig = renderConfig,
                onValueChange = { value -> onOpacityMultiplierChange(suite, value) }
            )
            if (orderedWidgets.isEmpty()) {
                Text(
                    text = "还没有控件",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 24.dp),
                    fontSize = 15.sp,
                    fontFamily = palette.bodyFontFamily,
                    color = palette.secondaryText
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(bottom = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    items(orderedWidgets, key = { it.id }) { widget ->
                        ReorderableItem(reorderState, key = widget.id) {
                            WidgetManageRow(
                                widget = widget,
                                renderConfig = renderConfig,
                                onEdit = { onEditWidget(suite, widget) },
                                onDelete = { onDeleteWidget(suite, widget) },
                                dragHandle = {
                                    Box(
                                        modifier = Modifier
                                            .padding(end = 4.dp)
                                            .size(42.dp)
                                            .draggableHandle(
                                                onDragStopped = {
                                                    onReorderWidgets(suite, orderedWidgets)
                                                }
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_drag_handle),
                                            contentDescription = stringResource(R.string.sort),
                                            tint = palette.secondaryText,
                                            modifier = Modifier.size(24.dp)
                                        )
                                    }
                                }
                            )
                        }
                    }
                }
                            }
        }
    }
}

@Composable
private fun SuiteOpacityMultiplierRow(
    suite: DiscoverySuite,
    renderConfig: BookshelfListRenderConfig,
    onValueChange: (Float) -> Unit
) {
    val palette = renderConfig.palette
    val value = suite.opacityMultiplier.coerceIn(1f, 4f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(palette.panelRadius))
            .appSettingPanelBackground(
                normalColor = palette.rowColor,
                panelImage = renderConfig.panelImage,
                borderColor = palette.borderColor,
                radiusPx = palette.panelRadiusPx
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "透明度倍率",
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = palette.bodyFontFamily,
                color = palette.primaryText
            )
            Text(
                text = "当前 ${"%.2f".format(value)}x，仅增强套件页面板不透明度",
                fontSize = 12.sp,
                fontFamily = palette.bodyFontFamily,
                color = palette.secondaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        CompactAction(text = "-0.25", renderConfig = renderConfig) {
            onValueChange((value - 0.25f).coerceAtLeast(1f))
        }
        CompactAction(text = "+0.25", renderConfig = renderConfig) {
            onValueChange((value + 0.25f).coerceAtMost(4f))
        }
    }
}

@Composable
private fun DiscoverySuiteWidgetEditorScreen(
    session: DiscoverySuiteEditorSession,
    valid: Boolean,
    listState: LazyListState,
    sourceOptions: List<DiscoverySuiteSourceTagOptions>,
    refreshToken: Any,
    canEdit: Boolean,
    loadingOptions: Boolean,
    loadingSourceUrls: Set<String>,
    loadedSourceUrls: Set<String>,
    onLoadSourceTags: (DiscoverySuiteSourceTagOptions) -> Unit,
    onRetrySourceTags: (DiscoverySuiteSourceTagOptions) -> Unit,
    onEdit: ((DiscoverySuiteEditorSession) -> DiscoverySuiteEditorSession) -> Unit,
    onSelectSource: (DiscoverySuiteSourceTagOptions) -> Unit,
    onEnsureSource: () -> Unit,
    onClearSource: (DiscoverySuiteSourceTagOptions) -> Unit,
    onToggle: (DiscoverySuiteSourceTagOptions, DiscoverySuiteTagOption) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit
) {
    val renderConfig = rememberBookshelfListRenderConfig()
    val palette = renderConfig.palette
    val widget = session.original
    val title = session.title
    val type = session.type
    val selectedKeys = session.targets.map { "${it.sourceUrl}\n${it.tagUrl}" }.toSet()
    val selectedSourceUrl = session.selectedSourceUrl
    LaunchedEffect(session.owner, refreshToken, canEdit, sourceOptions, selectedSourceUrl) {
        if (canEdit) onEnsureSource()
    }
    val selectedSource = sourceOptions.firstOrNull { it.sourceUrl == selectedSourceUrl }
    val selectedSourceIsLoading = selectedSource?.sourceUrl in loadingSourceUrls
    val selectedSourceLoaded = selectedSource?.sourceUrl in loadedSourceUrls
    LaunchedEffect(session.owner, refreshToken, canEdit, selectedSource?.sourceUrl) {
        if (canEdit) selectedSource
            ?.takeIf { it.sourceUrl.isNotBlank() && it.sourceUrl !in loadingSourceUrls && it.sourceUrl !in loadedSourceUrls }
            ?.let(onLoadSourceTags)
    }
    val sourceQuery = session.sourceQuery
    val filteredSources = remember(sourceOptions, sourceQuery) {
        val query = sourceQuery.trim()
        if (query.isBlank()) {
            sourceOptions
        } else {
            sourceOptions.filter {
                it.sourceName.contains(query, ignoreCase = true) ||
                    it.sourceUrl.contains(query, ignoreCase = true)
            }
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Column(
                    modifier = Modifier
                        .padding(horizontal = 18.dp, vertical = 16.dp)
                        .clip(RoundedCornerShape(palette.panelRadius))
                        .appSettingPanelBackground(
                            normalColor = palette.rowColor,
                            panelImage = renderConfig.panelImage,
                            borderColor = palette.borderColor,
                            radiusPx = palette.panelRadiusPx
                        )
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = if (widget == null) {
                            "添加控件"
                        } else {
                            "编辑控件"
                        },
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = palette.titleFontFamily,
                        color = palette.primaryText
                    )
                    SuiteEditorTextField(
                        value = title,
                        onValueChange = { value -> onEdit { it.copy(title = value.take(40)) } },
                        label = "控件标题",
                        renderConfig = renderConfig
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        WidgetTypeChip(
                            text = "随机推荐",
                            selected = type == DiscoverySuiteWidgetType.RandomBooks.value,
                            renderConfig = renderConfig
                        ) {
                            onEdit { it.withType(DiscoverySuiteWidgetType.RandomBooks.value) }
                        }
                        WidgetTypeChip(
                            text = "Tag 按键栏",
                            selected = type == DiscoverySuiteWidgetType.TagBar.value,
                            renderConfig = renderConfig
                        ) {
                            onEdit { it.withType(DiscoverySuiteWidgetType.TagBar.value) }
                        }
                        WidgetTypeChip(
                            text = "排行榜按钮",
                            selected = type == DiscoverySuiteWidgetType.RankButtons.value,
                            renderConfig = renderConfig
                        ) {
                            onEdit { it.withType(DiscoverySuiteWidgetType.RankButtons.value) }
                        }
                        WidgetTypeChip(
                            text = "排行榜列表",
                            selected = type == DiscoverySuiteWidgetType.RankedList.value,
                            renderConfig = renderConfig
                        ) {
                            onEdit { it.withType(DiscoverySuiteWidgetType.RankedList.value) }
                        }
                        WidgetTypeChip(
                            text = "瀑布流",
                            selected = type == DiscoverySuiteWidgetType.WaterfallBooks.value,
                            renderConfig = renderConfig
                        ) {
                            onEdit { it.withType(DiscoverySuiteWidgetType.WaterfallBooks.value) }
                        }
                        WidgetTypeChip(
                            text = "横排滑动",
                            selected = type == DiscoverySuiteWidgetType.HorizontalBooks.value,
                            renderConfig = renderConfig
                        ) {
                            onEdit { it.withType(DiscoverySuiteWidgetType.HorizontalBooks.value) }
                        }
                    }
                    Text(
                        text = when {
                            loadingOptions -> "书源加载中..."
                            sourceOptions.isEmpty() -> "没有可用书源"
                            selectedSourceIsLoading -> "正在加载当前书源 Tag；已选 ${selectedKeys.size} 个"
                            selectedSourceLoaded && selectedSource?.tags.isNullOrEmpty() -> "当前书源没有可用 Tag；已选 ${selectedKeys.size} 个"
                            type == DiscoverySuiteWidgetType.HorizontalBooks.value -> "横排滑动控件只能选择 1 个 Tag；已选 ${selectedKeys.size} 个"
                            type == DiscoverySuiteWidgetType.RankButtons.value -> "排行榜按钮需要选择 3-9 个 Tag；已选 ${selectedKeys.size} 个"
                            type == DiscoverySuiteWidgetType.RankedList.value -> "排行榜列表需要选择 3-9 个 Tag；已选 ${selectedKeys.size} 个"
                            type == DiscoverySuiteWidgetType.WaterfallBooks.value -> "瀑布流控件会固定在所有控件底部；已选 ${selectedKeys.size} 个 Tag"
                            else -> "先选书源，再选择该书源下的 Tag；已选 ${selectedKeys.size} 个"
                        },
                        fontSize = 14.sp,
                        fontFamily = palette.bodyFontFamily,
                        color = palette.secondaryText
                    )
                    if (sourceOptions.isNotEmpty()) {
                        SuiteEditorTextField(
                            value = sourceQuery,
                            onValueChange = { value -> onEdit { it.copy(sourceQuery = value.take(40)) } },
                            label = "搜索书源",
                            renderConfig = renderConfig
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(filteredSources, key = { it.sourceUrl }) { source ->
                                SourceOptionChip(
                                    source = source,
                                    selected = source.sourceUrl == selectedSource?.sourceUrl,
                                    loading = source.sourceUrl in loadingSourceUrls,
                                    loaded = source.sourceUrl in loadedSourceUrls,
                                    renderConfig = renderConfig
                                ) {
                                    onSelectSource(source)
                                }
                            }
                        }
                        if (selectedKeys.isNotEmpty()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "已选 ${selectedKeys.size} 个",
                                    fontSize = 13.sp,
                                    fontFamily = palette.bodyFontFamily,
                                    color = palette.secondaryText
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    CompactAction(text = "清空当前源", renderConfig = renderConfig) {
                                        selectedSource?.let(onClearSource)
                                    }
                                    CompactAction(text = "清空全部", renderConfig = renderConfig, danger = true) {
                                        onEdit { it.copy(targets = emptyList()) }
                                    }
                                }
                            }
                        }
                        selectedSource?.let { source ->
                            when {
                                source.sourceUrl in loadingSourceUrls -> {
                                    SourceTagsStatePanel(
                                        text = "${source.sourceName} Tag 加载中...",
                                        renderConfig = renderConfig
                                    )
                                }
                                source.resolverFailed && source.tags.isEmpty() -> {
                                    SourceTagsStatePanel(
                                        text = "当前书源 Tag 加载失败，没有可选 Tag",
                                        renderConfig = renderConfig,
                                        actionText = "重新加载",
                                        onAction = { onRetrySourceTags(source) }
                                    )
                                }
                                source.sourceUrl !in loadedSourceUrls -> {
                                    SourceTagsStatePanel(
                                        text = "${source.sourceName} 尚未加载 Tag",
                                        renderConfig = renderConfig,
                                        actionText = "加载",
                                        onAction = { onLoadSourceTags(source) }
                                    )
                                }
                                source.tags.isEmpty() -> {
                                    SourceTagsStatePanel(
                                        text = "${source.sourceName} 没有可用 Tag",
                                        renderConfig = renderConfig
                                    )
                                }
                                else -> {
                                    ClassicDiscoverPreview(
                                        source = source,
                                        selectedKeys = selectedKeys,
                                        renderConfig = renderConfig,
                                        onToggle = { option -> onToggle(source, option) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        if (!valid) {
            Text("原控件或套件已变更。旧修改仍保留，无法保存到已失效的目标。",
                color = palette.primaryText, modifier = Modifier.padding(horizontal = 18.dp))
        }
        EditorBottomBar(
            renderConfig = renderConfig,
            onCancel = onCancel,
            onSave = onSave
        )
    }
}

@Composable
private fun SourceTagsStatePanel(
    text: String,
    renderConfig: BookshelfListRenderConfig,
    actionText: String? = null,
    onAction: (() -> Unit)? = null
) {
    val palette = renderConfig.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(palette.panelRadius))
            .appSettingPanelBackground(
                normalColor = palette.rowColor,
                panelImage = renderConfig.panelImage,
                borderColor = palette.borderColor,
                radiusPx = palette.panelRadiusPx
            )
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontSize = 14.sp,
            fontFamily = palette.bodyFontFamily,
            color = palette.secondaryText,
            modifier = Modifier.weight(1f)
        )
        if (actionText != null && onAction != null) {
            Spacer(modifier = Modifier.width(8.dp))
            CompactAction(text = actionText, renderConfig = renderConfig, onClick = onAction)
        }
    }
}

@Composable
private fun SourceOptionChip(
    source: DiscoverySuiteSourceTagOptions,
    selected: Boolean,
    loading: Boolean,
    loaded: Boolean,
    renderConfig: BookshelfListRenderConfig,
    onClick: () -> Unit
) {
    val palette = renderConfig.palette
    SuiteThemeChipSurface(
        selected = selected,
        renderConfig = renderConfig,
        modifier = Modifier
            .widthIn(min = 118.dp, max = 172.dp),
        height = 48.dp,
        horizontalPadding = 16.dp,
        onClick = onClick
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = source.sourceName,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                fontFamily = palette.bodyFontFamily,
                color = if (selected) palette.accent else palette.primaryText
            )
            Text(
                text = when {
                    loading -> "加载中"
                    loaded -> "${source.tags.size} 个 Tag"
                    else -> "未加载"
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 11.sp,
                fontFamily = palette.bodyFontFamily,
                color = palette.secondaryText
            )
        }
    }
}

@Composable
private fun ClassicDiscoverPreview(
    source: DiscoverySuiteSourceTagOptions,
    selectedKeys: Set<String>,
    renderConfig: BookshelfListRenderConfig,
    onToggle: (DiscoverySuiteTagOption) -> Unit
) {
    val palette = renderConfig.palette
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(palette.panelRadius))
            .appSettingPanelBackground(
                normalColor = palette.rowColor,
                panelImage = renderConfig.panelImage,
                borderColor = palette.borderColor,
                radiusPx = palette.panelRadiusPx
            )
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "${source.sourceName} · 经典发现预览 · ${source.tags.size} 个可选 Tag",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = palette.bodyFontFamily,
            color = palette.primaryText
        )
        if (source.resolverFailed) {
            Text(
                text = "部分 Tag 加载失败，仅展示可选项",
                fontSize = 13.sp,
                fontFamily = palette.bodyFontFamily,
                color = palette.secondaryText
            )
        }
        AndroidView(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 260.dp, max = 520.dp),
            factory = { context -> FrameLayout(context) },
            update = { container ->
                renderClassicDiscoverPreview(
                    container = container,
                    source = source,
                    selectedKeys = selectedKeys,
                    onToggle = onToggle
                )
            }
        )
    }
}

private fun renderClassicDiscoverPreview(
    container: FrameLayout,
    source: DiscoverySuiteSourceTagOptions,
    selectedKeys: Set<String>,
    onToggle: (DiscoverySuiteTagOption) -> Unit
) {
    val context = container.context
    val inflater = LayoutInflater.from(context)
    val itemBinding = ItemFindBookBinding.inflate(inflater, container, false)
    val flexbox = itemBinding.flexbox
    itemBinding.root.setPadding(0, 0, 0, 0)
    itemBinding.llTitle.isClickable = false
    itemBinding.tvName.text = source.sourceName
    itemBinding.rotateLoading.visibility = View.GONE
    itemBinding.ivStatus.visibility = View.GONE
    flexbox.visibility = View.VISIBLE
    flexbox.removeAllViews()
    val tagsByUrl = source.tags.associateBy { it.tagUrl }
    source.kinds.forEachIndexed { index, kind ->
        if (kind.isDiscoveryResolverError()) return@forEachIndexed
        if (index == 0 && kind.isSuiteLeadingBlankPlaceholder()) {
            return@forEachIndexed
        }
        when (kind.type) {
            ExploreKind.Type.url -> {
                val url = kind.normalizedSuiteDiscoverUrl()
                val option = url?.let(tagsByUrl::get)
                if (option == null) {
                    addClassicTextPreview(inflater, flexbox, kind, selected = false, enabled = false)
                } else {
                    addClassicUrlTagPreview(
                        inflater = inflater,
                        flexbox = flexbox,
                        kind = kind,
                        option = option,
                        selected = option.key in selectedKeys,
                        onClick = {
                            onToggle(option)
                        }
                    )
                }
            }
            ExploreKind.Type.select -> addClassicSelectPreview(inflater, flexbox, kind)
            ExploreKind.Type.text,
            "password" -> addClassicInputPreview(inflater, flexbox, kind)
            else -> addClassicTextPreview(inflater, flexbox, kind, selected = false, enabled = false)
        }
    }
    val scrollView = NestedScrollView(context).apply {
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        isFillViewport = false
        addView(
            itemBinding.root,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
    }
    container.removeAllViews()
    container.addView(
        scrollView,
        FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    )
}

private fun addClassicUrlTagPreview(
    inflater: LayoutInflater,
    flexbox: FlexboxLayout,
    kind: ExploreKind,
    option: DiscoverySuiteTagOption,
    selected: Boolean,
    onClick: () -> Unit
) {
    val tv = ItemFilletTextBinding.inflate(inflater, flexbox, false).root
    flexbox.addView(tv)
    tv.text = if (selected) "✓ ${option.tagTitle}" else option.tagTitle
    tv.maxLines = 1
    tv.ellipsize = TextUtils.TruncateAt.END
    tv.setPadding(14.dpToPx(), 4.dpToPx(), 14.dpToPx(), 4.dpToPx())
    applyClassicDiscoverFlexStyle(tv, kind)
    applyClassicDiscoverTagSelectedStyle(tv, selected)
    tv.setOnClickListener { onClick() }
}

private fun addClassicTextPreview(
    inflater: LayoutInflater,
    flexbox: FlexboxLayout,
    kind: ExploreKind,
    selected: Boolean,
    enabled: Boolean
) {
    val tv = ItemFilletTextBinding.inflate(inflater, flexbox, false).root
    flexbox.addView(tv)
    tv.text = kind.suiteDiscoverTagText()
    tv.typeface = flexbox.context.uiTypeface()
    tv.maxLines = 1
    tv.ellipsize = TextUtils.TruncateAt.END
    tv.isEnabled = enabled
    tv.alpha = if (enabled) 1f else 0.78f
    applyClassicDiscoverFlexStyle(tv, kind)
    applyClassicDiscoverTagSelectedStyle(tv, selected)
}

private fun addClassicSelectPreview(
    inflater: LayoutInflater,
    flexbox: FlexboxLayout,
    kind: ExploreKind
) {
    val binding = ItemFilletSelectorSingleBinding.inflate(inflater, flexbox, false)
    flexbox.addView(binding.root)
    binding.spName.text = kind.suiteDiscoverTagText()
    binding.root.applyUiBodyTypefaceDeep(binding.root.context.uiTypeface())
    val chars = kind.chars?.filterNotNull().orEmpty()
    val adapter = ArrayAdapter(binding.root.context, R.layout.item_text_common, chars)
    adapter.setDropDownViewResource(R.layout.item_spinner_dropdown)
    binding.spType.adapter = adapter
    val selected = chars.indexOf(kind.default).coerceAtLeast(0)
    if (chars.isNotEmpty()) {
        binding.spType.setSelection(selected, false)
    }
    binding.spType.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = Unit
        override fun onNothingSelected(parent: AdapterView<*>?) = Unit
    }
    applyClassicDiscoverFlexStyle(binding.root, kind)
}

private fun addClassicInputPreview(
    inflater: LayoutInflater,
    flexbox: FlexboxLayout,
    kind: ExploreKind
) {
    val input = ItemFilletCompleteTextBinding.inflate(inflater, flexbox, false).root
    flexbox.addView(input)
    input.hint = kind.suiteDiscoverTagText()
    input.setText(kind.default.orEmpty())
    input.typeface = input.context.uiTypeface()
    input.isFocusable = false
    input.isFocusableInTouchMode = false
    applyClassicDiscoverFlexStyle(input, kind)
}

private fun applyClassicDiscoverFlexStyle(view: View, kind: ExploreKind) {
    val style = kind.style()
    view.layoutParams = FlexboxLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply {
        setMargins(3.dpToPx(), 3.dpToPx(), 3.dpToPx(), 3.dpToPx())
        flexGrow = style.layout_flexGrow
        flexShrink = style.layout_flexShrink
        alignSelf = style.alignSelf()
        flexBasisPercent = style.layout_flexBasisPercent
        isWrapBefore = style.layout_wrapBefore
    }
    when (style.layout_justifySelf) {
        "flex_start" -> setClassicDiscoverGravity(view, Gravity.START)
        "flex_end", "right" -> setClassicDiscoverGravity(view, Gravity.END)
        else -> setClassicDiscoverGravity(view, Gravity.CENTER)
    }
}

private fun setClassicDiscoverGravity(view: View, gravity: Int) {
    when (view) {
        is TextView -> view.gravity = gravity
        is LinearLayout -> view.gravity = gravity
    }
}

private fun applyClassicDiscoverTagSelectedStyle(tv: TextView, selected: Boolean) {
    val context = tv.context
    if (!selected) {
        tv.background = ContextCompat.getDrawable(context, R.drawable.selector_fillet_btn_bg)
        tv.setTextColor(context.primaryTextColor)
        return
    }
    val accent = context.accentColor
    val bg = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 16.dpToPx().toFloat()
        setColor(
            AndroidColor.argb(
                34,
                AndroidColor.red(accent),
                AndroidColor.green(accent),
                AndroidColor.blue(accent)
            )
        )
        setStroke(1.dpToPx(), accent)
    }
    tv.background = bg
    tv.setTextColor(accent)
}

@Composable
private fun FilterChip(
    text: String,
    selected: Boolean,
    renderConfig: BookshelfListRenderConfig,
    onClick: () -> Unit
) {
    val palette = renderConfig.palette
    SuiteThemeChipSurface(
        selected = selected,
        renderConfig = renderConfig,
        height = 34.dp,
        horizontalPadding = 13.dp,
        onClick = onClick
    ) {
        Text(
            text = text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            fontFamily = palette.bodyFontFamily,
            color = if (selected) palette.accent else palette.primaryText
        )
    }
}

@Composable
private fun EmptyManageState(
    renderConfig: BookshelfListRenderConfig
) {
    val palette = renderConfig.palette
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 72.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "还没有套件",
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = palette.titleFontFamily,
            color = palette.primaryText
        )
    }
}

@Composable
private fun WidgetManageRow(
    widget: DiscoverySuiteWidget,
    renderConfig: BookshelfListRenderConfig,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    dragHandle: (@Composable () -> Unit)? = null
) {
    val palette = renderConfig.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .clip(RoundedCornerShape(palette.panelRadius))
            .appSettingPanelBackground(
                normalColor = palette.rowColor,
                panelImage = renderConfig.panelImage,
                borderColor = palette.borderColor,
                radiusPx = palette.panelRadiusPx
            )
            .clickable(onClick = onEdit)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        dragHandle?.invoke()
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = widget.title.ifBlank {
                    when (widget.type) {
                        DiscoverySuiteWidgetType.TagBar.value -> "Tag 导航"
                        DiscoverySuiteWidgetType.RankButtons.value -> "排行榜按钮"
                        DiscoverySuiteWidgetType.RankedList.value -> "排行榜列表"
                        DiscoverySuiteWidgetType.WaterfallBooks.value -> "瀑布流"
                        DiscoverySuiteWidgetType.HorizontalBooks.value -> "横排滑动"
                        else -> "随机推荐"
                    }
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = palette.bodyFontFamily,
                color = palette.primaryText
            )
            Text(
                text = "${widget.typeLabel()} · ${widget.targets.size} 个 Tag",
                fontSize = 13.sp,
                fontFamily = palette.bodyFontFamily,
                color = palette.secondaryText
            )
        }
        CompactAction(text = "编辑", renderConfig = renderConfig, onClick = onEdit)
        Spacer(modifier = Modifier.width(8.dp))
        CompactAction(text = "删除", renderConfig = renderConfig, danger = true, onClick = onDelete)
    }
}

@Composable
private fun WidgetTypeChip(
    text: String,
    selected: Boolean,
    renderConfig: BookshelfListRenderConfig,
    onClick: () -> Unit
) {
    val palette = renderConfig.palette
    SuiteThemeChipSurface(
        selected = selected,
        renderConfig = renderConfig,
        height = 38.dp,
        horizontalPadding = 16.dp,
        onClick = onClick
    ) {
        Text(
            text = text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            fontFamily = palette.bodyFontFamily,
            color = if (selected) palette.accent else palette.primaryText
        )
    }
}

@Composable
private fun SuiteEditorTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    renderConfig: BookshelfListRenderConfig
) {
    val palette = renderConfig.palette
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        shape = RoundedCornerShape(palette.actionRadius),
        label = {
            Text(
                text = label,
                fontFamily = palette.bodyFontFamily
            )
        },
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = palette.primaryText,
            unfocusedTextColor = palette.primaryText,
            cursorColor = palette.accent,
            focusedBorderColor = palette.accent,
            unfocusedBorderColor = palette.borderColor?.let { Color(it) }
                ?: palette.secondaryText.copy(alpha = 0.28f),
            focusedLabelColor = palette.accent,
            unfocusedLabelColor = palette.secondaryText
        )
    )
}

@Composable
private fun TagOptionRow(
    option: DiscoverySuiteTagOption,
    checked: Boolean,
    renderConfig: BookshelfListRenderConfig,
    onClick: () -> Unit
) {
    val palette = renderConfig.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .clip(RoundedCornerShape(palette.panelRadius))
            .appSettingPanelBackground(
                normalColor = palette.rowColor,
                panelImage = renderConfig.panelImage,
                borderColor = palette.borderColor,
                radiusPx = palette.panelRadiusPx
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = { onClick() })
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = option.tagTitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = palette.bodyFontFamily,
                color = palette.primaryText
            )
            Text(
                text = listOf(option.group, option.sourceName)
                    .filter { it.isNotBlank() }
                    .joinToString(" · "),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 12.sp,
                fontFamily = palette.bodyFontFamily,
                color = palette.secondaryText
            )
        }
    }
}

@Composable
private fun EditorBottomBar(
    renderConfig: BookshelfListRenderConfig,
    onCancel: () -> Unit,
    onSave: () -> Unit
) {
    val palette = renderConfig.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 12.dp)
            .clip(RoundedCornerShape(palette.panelRadius))
            .appSettingPanelBackground(
                normalColor = palette.rowColor,
                panelImage = renderConfig.panelImage,
                borderColor = palette.borderColor,
                radiusPx = palette.panelRadiusPx
            )
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        PrimaryTextButton(
            text = "取消",
            renderConfig = renderConfig,
            modifier = Modifier.weight(1f),
            onClick = onCancel
        )
        PrimaryTextButton(
            text = "保存",
            renderConfig = renderConfig,
            modifier = Modifier.weight(1f),
            onClick = onSave
        )
    }
}

@Composable
private fun PrimaryTextButton(
    text: String,
    renderConfig: BookshelfListRenderConfig,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val palette = renderConfig.palette
    SuiteThemeChipSurface(
        selected = false,
        renderConfig = renderConfig,
        modifier = modifier.fillMaxWidth(),
        height = 44.dp,
        horizontalPadding = 12.dp,
        onClick = onClick
    ) {
        Text(
            text = text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = palette.bodyFontFamily,
            color = palette.accent
        )
    }
}

@Composable
private fun CompactAction(
    text: String,
    renderConfig: BookshelfListRenderConfig,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    val palette = renderConfig.palette
    SuiteThemeChipSurface(
        selected = false,
        renderConfig = renderConfig,
        height = 32.dp,
        horizontalPadding = 10.dp,
        onClick = onClick
    ) {
        Text(
            text = text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = palette.bodyFontFamily,
            color = if (danger) Color(0xFFD44848) else palette.accent
        )
    }
}

@Composable
private fun SuiteThemeChipSurface(
    selected: Boolean,
    renderConfig: BookshelfListRenderConfig,
    modifier: Modifier = Modifier,
    height: androidx.compose.ui.unit.Dp,
    horizontalPadding: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    val palette = renderConfig.palette
    val radiusPx = with(LocalDensity.current) { palette.actionRadius.toPx() }
    Box(
        modifier = modifier
            .height(height)
            .clip(RoundedCornerShape(palette.actionRadius))
            .appSettingPanelBackground(
                normalColor = if (selected) palette.rowPressedColor else palette.rowColor,
                panelImage = renderConfig.panelImage,
                borderColor = palette.borderColor,
                radiusPx = radiusPx
            )
            .clickable(onClick = onClick)
            .padding(horizontal = horizontalPadding),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

private fun DiscoverySuiteWidget.typeLabel(): String {
    return when (type) {
        DiscoverySuiteWidgetType.TagBar.value -> "Tag 按键栏"
        DiscoverySuiteWidgetType.RankButtons.value -> "排行榜按钮"
        DiscoverySuiteWidgetType.RankedList.value -> "排行榜列表"
        DiscoverySuiteWidgetType.WaterfallBooks.value -> "瀑布流"
        DiscoverySuiteWidgetType.HorizontalBooks.value -> "横排滑动"
        else -> "随机推荐"
    }
}

private fun List<DiscoverySuiteWidget>.keepWaterfallWidgetsAtBottom(): List<DiscoverySuiteWidget> {
    return filterNot { it.type == DiscoverySuiteWidgetType.WaterfallBooks.value } +
        filter { it.type == DiscoverySuiteWidgetType.WaterfallBooks.value }
}

private fun ExploreKind.normalizedSuiteDiscoverUrl(): String? {
    if (isDiscoveryResolverError()) return null
    return url?.trim()?.takeIf {
        it.isNotBlank() && !it.equals("null", ignoreCase = true)
    }
}

private fun ExploreKind.suiteDiscoverTagText(): String {
    val rawViewName = viewName
    if (!rawViewName.isNullOrBlank() &&
        rawViewName.length in 3..28 &&
        rawViewName.first() == '\'' &&
        rawViewName.last() == '\''
    ) {
        return rawViewName.substring(1, rawViewName.length - 1)
    }
    return title.ifBlank { type }
}

private fun ExploreKind.suiteDiscoverGroupTitle(): String {
    val raw = suiteDiscoverTagText().trim()
    if (raw.isBlank()) return "分类"
    val normalized = raw
        .replace(Regex("[\\p{So}\\p{Sk}\\uFE0F]+"), " ")
        .replace(Regex("[\\uFF1A:|/\\\\]+"), " ")
        .replace(Regex("\\s{2,}"), " ")
        .trim()
    return normalized.ifBlank { raw }
}

private fun ExploreKind.isSuiteDiscoverGroupKind(): Boolean {
    if (!normalizedSuiteDiscoverUrl().isNullOrBlank()) return false
    if (!action.isNullOrBlank()) return false
    if (!isSuiteFullWidthKind()) return false
    return type == ExploreKind.Type.toggle || action.isNullOrBlank()
}

private fun ExploreKind.isSuiteLeadingBlankPlaceholder(): Boolean {
    if (!isSuiteFullWidthKind()) return false
    if (!normalizedSuiteDiscoverUrl().isNullOrBlank()) return false
    if (!action.isNullOrBlank()) return false
    val text = suiteDiscoverTagText().trim()
    if (text.isNotBlank() && text != ExploreKind.Type.button) return false
    return type == ExploreKind.Type.button || action.isNullOrBlank()
}

private fun ExploreKind.isSuiteFullWidthKind(): Boolean {
    val style = style()
    return style.layout_flexBasisPercent >= 0.95f ||
        (style.layout_flexGrow >= 1f && style.layout_flexBasisPercent < 0f)
}
