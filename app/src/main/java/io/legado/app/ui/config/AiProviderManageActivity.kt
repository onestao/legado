package io.legado.app.ui.config

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import io.legado.app.ui.widget.compose.AppChromeTopBar
import io.legado.app.ui.widget.compose.AppChromeIconAction
import io.legado.app.ui.widget.compose.AppChromeSearch
import io.legado.app.ui.widget.compose.LegadoComposeTheme

import android.animation.ValueAnimator
import android.os.Build
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.scene.SinglePaneSceneStrategy
import androidx.navigation3.scene.rememberSceneState
import androidx.navigation3.scene.rememberNavigationEventState
import androidx.navigation3.ui.NavDisplay
import androidx.navigationevent.NavigationEventTransitionState.InProgress
import androidx.navigationevent.compose.NavigationBackHandler
import io.legado.app.ui.widget.compose.AppMotionPolicy
import io.legado.app.ui.widget.compose.ComposeDialogFragment
import io.legado.app.ui.widget.compose.ComposeConfirmDialog
import io.legado.app.ui.widget.compose.ComposeChoiceListDialog
import android.content.Context
import android.os.Bundle
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import io.legado.app.ui.widget.compose.AppChromeBackHandler
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.databinding.ActivityAiProviderManageBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.help.ai.AiProviderPresets
import io.legado.app.ui.main.ai.AiProviderConfig
import io.legado.app.ui.widget.compose.AppManagementCard
import io.legado.app.ui.widget.compose.AppListSpacing
import io.legado.app.ui.widget.compose.AppManagementMenuAction
import io.legado.app.ui.widget.compose.AppManagementMoreActionButton
import io.legado.app.ui.widget.compose.AppManagementPalette
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import io.legado.app.utils.postEvent
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding

class AiProviderManageActivity : BaseActivity<ActivityAiProviderManageBinding>() {
    // Quiet page exits are owned by Android; window/modal and selection callbacks
    // keep their existing ownership. Legacy navigation keeps BaseActivity fallback.
    override val usePlatformRootBack get() = !AppConfig.isEInkMode

    override val binding by viewBinding(ActivityAiProviderManageBinding::inflate)
    private var providersState by mutableStateOf<List<AiProviderConfig>>(emptyList())
    private var modelCountsState by mutableStateOf<Map<String, Int>>(emptyMap())
    private var currentProviderIdState by mutableStateOf<String?>(null)

    private val navigation by lazy { ViewModelProvider(this)[AiProviderNavigationOwner::class.java] }
    private var editorController by mutableStateOf<AiProviderEditorController?>(null)
    private var navigationGeneration by mutableLongStateOf(0L)
    private var settledRoute by mutableStateOf<AiProviderNavKey?>(null)
    private var currentEntryPermit by mutableStateOf<(() -> Boolean)?>(null)
    private var predictiveEventInProgress by mutableStateOf<() -> Boolean>({ false })
    private var fallbackGestureGeneration by mutableStateOf<Long?>(null)
    private var hostReadinessRevision by mutableLongStateOf(0L)
    private var listModalToken = 0L
    private var listDialog: ComposeDialogFragment? = null
    private var presetOwner: String? = null
    private val fallbackBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackStarted(backEvent: BackEventCompat) {
            fallbackGestureGeneration = navigationGeneration
        }
        override fun handleOnBackCancelled() { fallbackGestureGeneration = null }
        override fun handleOnBackPressed() {
            val started = fallbackGestureGeneration
            fallbackGestureGeneration = null
            if (started != null && started != navigationGeneration) return
            val child = navigation.stack.lastOrNull() as? AiProviderNavKey.Editor ?: return
            if (settledRoute == child) requestChildBack(child, navigationGeneration)
        }
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        navigation.restore(savedInstanceState?.getString(STATE_NONCE),
            savedInstanceState?.getString(STATE_PROVIDER), savedInstanceState?.getString(STATE_PRESET),
            savedInstanceState?.getString(STATE_SAVED))
        // A new Activity may retain the draft but never destructive list authority.
        navigation.selectedProviders = emptyList()
        // Registered before NavDisplay: synchronously covers the push/pop mount gap
        // and dirty/fetch state when the actual predictive handler is disabled.
        fallbackBack.isEnabled = navigation.stack.size > 1
        onBackPressedDispatcher.addCallback(this, fallbackBack)
        // Old destructive callbacks and preset results must not survive Activity recreation.
        supportFragmentManager.clearFragmentResult(AiProviderPresetDialog.RESULT_KEY)
        listOf(LIST_DIALOG_TAG, AiProviderPresetDialog.TAG).forEach { tag ->
            (supportFragmentManager.findFragmentByTag(tag) as? androidx.fragment.app.DialogFragment)
                ?.dismissAllowingStateLoss()
        }
        supportFragmentManager.setFragmentResultListener(AiProviderPresetDialog.RESULT_KEY, this) { _, result ->
            val id = result.getString(AiProviderPresetDialog.RESULT_PRESET) ?: return@setFragmentResultListener
            val token = result.getString(AiProviderPresetDialog.RESULT_OWNER)
            if (token == null || token != presetOwner || !consumeListModal(listModalToken)) return@setFragmentResultListener
            if (id == AiProviderPresetDialog.CUSTOM) openEdit(null)
            else AiProviderPresets.find(id)?.let { openEdit(null, it.id) }
        }
        (navigation.stack.last() as? AiProviderNavKey.Editor)?.let(::attachEditor)
        binding.composeRoot.setViewCompositionStrategy(
            ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
        )
        binding.composeRoot.setContent { LegadoComposeTheme { RenderNavigation() } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        val key = navigation.stack.lastOrNull() as? AiProviderNavKey.Editor
        outState.putString(STATE_NONCE, key?.nonce)
        outState.putString(STATE_PROVIDER, key?.providerId)
        outState.putString(STATE_PRESET, key?.presetId)
        outState.putString(STATE_SAVED, navigation.savedProviderId)
        super.onSaveInstanceState(outState)
        ++hostReadinessRevision
    }

    override fun onPostResume() {
        super.onPostResume()
        // FragmentActivity clears state-saved independently of Compose lifecycle.
        ++hostReadinessRevision
    }

    override fun onDestroy() {
        ++navigationGeneration
        currentEntryPermit = null
        revokeListModal()
        editorController?.detach()
        editorController = null
        fallbackBack.remove()
        super.onDestroy()
    }

    private fun hostActive() = !isFinishing && !isDestroyed && !isChangingConfigurations &&
        !supportFragmentManager.isStateSaved && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    private fun listActive(generation: Long = navigationGeneration): Boolean =
        hostActive() && generation == navigationGeneration &&
            navigation.stack.lastOrNull() == AiProviderNavKey.Providers && currentEntryPermit?.invoke() == true

    private fun editorOwner(key: AiProviderNavKey.Editor, generation: Long): Boolean =
        generation == navigationGeneration && navigation.stack.lastOrNull() == key

    private fun requestChildBack(key: AiProviderNavKey.Editor, generation: Long) {
        // NavigationEvent completion may still be animating: commit uses exact
        // logical owner, never the interaction/transition permit.
        if (hostActive() && editorOwner(key, generation)) editorController?.requestBackFromHost()
    }

    private fun attachEditor(key: AiProviderNavKey.Editor) {
        val session = navigation.session(key) ?: return
        val generation = navigationGeneration
        editorController = AiProviderEditorController(this, session, platformRootBack = true,
            onClose = { closeEditor(key, generation) }, onSaved = { navigation.saved(key, it) },
            entryActive = { editorOwner(key, generation) },
            interactionAllowed = { currentEntryPermit?.invoke() == true },
            registerRootBack = false
        ).also { it.initialize(navigation.savedProviderId ?: key.providerId, key.presetId, key.nonce) }
    }

    private fun navigationChanging() {
        // Invalidate before changing stack / rendering any new scene.
        fallbackBack.isEnabled = true
        settledRoute = null
        currentEntryPermit = null
        ++navigationGeneration
        revokeListModal()
    }

    private fun closeEditor(key: AiProviderNavKey.Editor, generation: Long) {
        if (!editorOwner(key, generation)) return
        navigationChanging()
        editorController?.detach()
        editorController = null
        navigation.pop(key)
        reload()
    }

    private fun animatorScale(): Float =
        if (Build.VERSION.SDK_INT >= 26) if (ValueAnimator.areAnimatorsEnabled()) 1f else 0f
        else runCatching { android.provider.Settings.Global.getFloat(contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f)

    @Composable
    private fun RenderNavigation() {
        val stack = navigation.stack
        val generation = navigationGeneration
        val child = stack.lastOrNull() as? AiProviderNavKey.Editor
        val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
        val motion = !AppMotionPolicy.reduced(AppConfig.isEInkMode, animatorScale())
        val entries = rememberDecoratedNavEntries(stack,
            entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator<AiProviderNavKey>()),
            entryProvider = { route ->
                val contentKey = when (route) {
                    AiProviderNavKey.Providers -> "ai-provider-list"
                    is AiProviderNavKey.Editor -> "ai-provider-editor:" + route.nonce
                }
                NavEntry(route, contentKey = contentKey) { RenderDestination(route) }
            })
        val scenes = rememberSceneState(entries, sceneStrategies = listOf(SinglePaneSceneStrategy()),
            onBack = { if (child != null) requestChildBack(child, generation) })
        val eventState = key(child?.nonce, generation) { rememberNavigationEventState(scenes) }
        val gestureInProgress = remember(eventState) { { eventState.transitionState is InProgress } }
        SideEffect { predictiveEventInProgress = gestureInProgress }
        // Register exactly one Nav3 predictive owner. The convenience NavDisplay
        // overload would install an unconditional second handler.
        key(child?.nonce, generation) {
            NavigationBackHandler(state = eventState,
                isBackEnabled = child != null && settledRoute == child && editorController?.canPredictivePop() == true,
                onBackCompleted = { if (child != null) requestChildBack(child, generation) })
        }
        NavDisplay(sceneState = scenes, navigationEventState = eventState, modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                if (motion) slideInHorizontally(tween(220)) { direction * it } togetherWith ExitTransition.None
                else EnterTransition.None togetherWith ExitTransition.None
            },
            // Committed close wipes the editor draft immediately. Do not
            // animate a now-empty outgoing form on a non-gesture pop.
            popTransitionSpec = { EnterTransition.None togetherWith ExitTransition.None },
            predictivePopTransitionSpec = {
                if (motion) EnterTransition.None togetherWith slideOutHorizontally(tween(220)) { direction * it }
                else EnterTransition.None togetherWith ExitTransition.None
            })
    }

    @Composable
    private fun RenderDestination(route: AiProviderNavKey) {
        val generation = navigationGeneration
        val entryLifecycle = LocalLifecycleOwner.current.lifecycle
        val lifecycleState by entryLifecycle.currentStateAsState()
        val hostLifecycleState by this@AiProviderManageActivity.lifecycle.currentStateAsState()
        // NavDisplay 1.2 caps each scene/entry lifecycle at STARTED while the
        // scene transition is unsettled or overlaid. Use that actual owner,
        // rather than a second AnimatedContent child clock.
        fun blockedReason(): String? = when {
            generation != navigationGeneration -> "generation"
            navigation.stack.lastOrNull() != route -> "route"
            !hostActive() -> "host"
            fallbackGestureGeneration != null -> "fallback-gesture"
            predictiveEventInProgress() -> "predictive-gesture"
            !entryLifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) -> "scene"
            else -> null
        }
        val permit = remember(route, generation, entryLifecycle) { { blockedReason() == null } }
        // Subscribe to both currentState flows and the host state-saved boundary;
        // callbacks still consult live owner state rather than these render values.
        val revision = hostReadinessRevision
        val reason = when {
            !hostLifecycleState.isAtLeast(Lifecycle.State.RESUMED) -> "host-lifecycle"
            !lifecycleState.isAtLeast(Lifecycle.State.RESUMED) -> "scene-lifecycle"
            else -> blockedReason()
        }
        val interactive = reason == null
        LaunchedEffect(reason, revision, generation) {
            val kind = if (route == AiProviderNavKey.Providers) "list" else "editor"
            android.util.Log.d("AiProviderOwner",
                "scene=" + kind + " gate=" + (reason ?: "open") +
                    " host=" + hostLifecycleState + " entry=" + lifecycleState +
                    " saved=" + supportFragmentManager.isStateSaved + " finishing=" + isFinishing +
                    " destroyed=" + isDestroyed + " changing=" + isChangingConfigurations)
        }
        SideEffect {
            if (generation == navigationGeneration && navigation.stack.lastOrNull() == route) {
                currentEntryPermit = permit
                if (interactive) {
                    settledRoute = route
                    fallbackBack.isEnabled = route is AiProviderNavKey.Editor
                }
            }
        }
        // Expose only the actually settled interaction owner. An unmerged
        // semantics query can still see descendants of a blocked scene.
        val inactive = if (interactive) Modifier.testTag(
            if (route == AiProviderNavKey.Providers) "ai-provider-list-active"
            else "ai-provider-editor-active"
        ) else Modifier.clearAndSetSemantics { }
            .pointerInput(route) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }
        val page = rememberAppManagementPalette().settings.page.copy(alpha = 1f)
        Box(Modifier.fillMaxSize().background(page).then(inactive)) {
            when (route) {
                AiProviderNavKey.Providers -> AiProviderManageScreen(
                    providers = providersState, modelCounts = modelCountsState,
                    currentProviderId = currentProviderIdState, selectionOwner = navigation,
                    actionPermit = { listActive(generation) },
                    onBack = { if (listActive(generation)) finish() },
                    onAdd = { if (listActive(generation)) openPresetPicker() },
                    onOpenProvider = { if (listActive(generation)) openEdit(it) },
                    onBatchDelete = { selected, finished -> if (listActive(generation)) confirmBatchRemoveProviders(selected, finished) },
                    onReorder = { expected, ordered -> listActive(generation) && saveOrder(expected, ordered) },
                    providerActions = { provider, reorder -> providerActions(provider, reorder, generation) }
                )
                is AiProviderNavKey.Editor -> if (editorOwner(route, generation)) {
                    // No nested widget state (including future secret fields)
                    // can be serialized through the parent's entry decorator.
                    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
                        editorController?.Render(nested = true, entryInteractive = interactive)
                    }
                }
            }
        }
    }

    private fun revokeListModal() {
        ++listModalToken
        presetOwner = null
        val old = listDialog
        listDialog = null
        old?.dismissAllowingStateLoss()
    }

    private fun beginListModal(): Long {
        revokeListModal()
        return listModalToken
    }

    private fun showListModal(dialog: ComposeDialogFragment, token: Long, tag: String = LIST_DIALOG_TAG) {
        if (!listActive() || listModalToken != token) return
        listDialog = dialog
        dialog.installTerminalActionGate {
            if (listDialog === dialog && listModalToken == token) {
                listDialog = null
                presetOwner = null
                ++listModalToken
            }
        }
        dialog.showNow(supportFragmentManager, tag)
    }

    private fun consumeListModal(token: Long): Boolean {
        if (!listActive() || listModalToken != token) return false
        listDialog = null
        presetOwner = null
        ++listModalToken
        return true
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun reload() {
        providersState = AppConfig.aiProviderList
        currentProviderIdState = AppConfig.aiCurrentModelConfig?.providerId
        modelCountsState = AppConfig.aiProviderList.associate { provider ->
            provider.id to AppConfig.aiModelConfigList.count { it.providerId == provider.id }
        }
    }

    private fun openPresetPicker() {
        if (!listActive() || navigation.selectedProviders.isNotEmpty() || listDialog?.dialog?.isShowing == true ||
            supportFragmentManager.findFragmentByTag(AiProviderPresetDialog.TAG) != null) return
        val current = AppConfig.aiProviderList
        val configured = AiProviderPresets.all.filter { preset ->
            val key = providerPresetEndpointKey(preset.baseUrl, preset.apiMode)
            key != null && !AiProviderPresets.isWorkspaceTemplate(preset.baseUrl) &&
                current.any { providerPresetEndpointKey(it.baseUrl, it.apiMode) == key }
        }.map { it.id }.toSet()
        // Install the dialog immediately so rapid repeated Add taps cannot create
        // two pending selectors. No persistent state or network work occurs here.
        val token = beginListModal()
        val nonce = java.util.UUID.randomUUID().toString()
        presetOwner = nonce
        showListModal(AiProviderPresetDialog.create(configured, nonce), token, AiProviderPresetDialog.TAG)
    }

    private fun openEdit(provider: AiProviderConfig?, presetId: String? = null) {
        if (!listActive() || navigation.selectedProviders.isNotEmpty()) return
        if (provider != null && AppConfig.aiProviderList.firstOrNull { it.id == provider.id } != provider) return
        navigationChanging()
        val key = navigation.push(provider?.id, presetId)
        if (key != null) attachEditor(key)
    }

    private fun saveOrder(expectedIds: List<String>, orderedIds: List<String>): Boolean {
        val saved = AppConfig.reorderAiProviders(expectedIds, orderedIds)
        reload()
        if (saved) notifyAiConfigChanged()
        return saved
    }

    private fun moveProvider(providerId: String, offset: Int) {
        val ids = AppConfig.aiProviderList.map { it.id }
        val from = ids.indexOf(providerId)
        val to = from + offset
        if (from !in ids.indices || to !in ids.indices) return
        saveOrder(ids, ids.toMutableList().apply { add(to, removeAt(from)) })
    }

    private fun chooseDefaultProvider(provider: AiProviderConfig) {
        if (!listActive()) return
        val current = AppConfig.aiProviderList.firstOrNull { it.id == provider.id } ?: return
        if (current != provider) return
        val models = AppConfig.aiModelConfigList.filter { it.providerId == current.id }
        if (models.isEmpty() || current.baseUrl.isBlank()) {
            toastOnUi(R.string.ai_no_models)
            openEdit(current)
            return
        }
        fun choose(model: io.legado.app.ui.main.ai.AiModelConfig) {
            if (!listActive() || AppConfig.aiProviderList.firstOrNull { it.id == current.id } != current ||
                model.providerId != current.id || AppConfig.aiModelConfigList.firstOrNull { it.id == model.id } != model) return
            if (AppConfig.setDefaultAiProvider(current.id, model.id)) {
                notifyAiConfigChanged()
                reload()
            }
        }
        if (models.size == 1) choose(models.single())
        else {
            val token = beginListModal()
            showListModal(ComposeChoiceListDialog.create(
                title = getString(R.string.ai_set_default_provider),
                labels = models.map { it.modelId },
                selectedIndex = models.indexOfFirst { it.id == AppConfig.aiCurrentModelId },
                negativeText = getString(R.string.cancel)
            ) { index -> if (consumeListModal(token)) models.getOrNull(index)?.let(::choose) }, token)
        }
    }

    private fun providerActions(provider: AiProviderConfig, canReorder: Boolean, generation: Long): List<AppManagementMenuAction> {
        val ids = providersState.map { it.id }
        val index = ids.indexOf(provider.id)
        fun allowed() = listActive(generation) && AppConfig.aiProviderList.firstOrNull { it.id == provider.id } == provider
        return buildList {
            add(AppManagementMenuAction(getString(R.string.ai_set_default_provider), checked = provider.id == currentProviderIdState) { if (allowed()) chooseDefaultProvider(provider) })
            if (canReorder) {
                add(AppManagementMenuAction(getString(R.string.move_up), enabled = index > 0,
                    onClick = { if (allowed()) moveProvider(provider.id, -1) }))
                add(AppManagementMenuAction(getString(R.string.move_down), enabled = index in 0 until ids.lastIndex,
                    onClick = { if (allowed()) moveProvider(provider.id, 1) }))
            }
            add(AppManagementMenuAction(getString(R.string.edit)) { if (allowed()) openEdit(provider) })
            add(AppManagementMenuAction(text = getString(R.string.delete), danger = true,
                onClick = { if (allowed()) confirmRemoveProvider(provider) }))
        }
    }

    private fun providerName(provider: AiProviderConfig): String {
        return provider.name.ifBlank {
            provider.baseUrl.ifBlank { getString(R.string.ai_provider) }
        }
    }

    private fun confirmRemoveProvider(provider: AiProviderConfig) {
        if (!listActive() || AppConfig.aiProviderList.firstOrNull { it.id == provider.id } != provider) return
        val token = beginListModal()
        val removedIds = AppConfig.aiModelConfigList.filter { it.providerId == provider.id }.map { it.id }.toSet()
        val impact = AppConfig.aiModelDeletionImpact(removedIds)
        val relatedModelCount = removedIds.size
        showListModal(ComposeConfirmDialog.create(
            title = providerName(provider),
            message = getString(
                if (relatedModelCount > 0) R.string.ai_remove_provider_confirm_with_models
                else R.string.ai_remove_provider_confirm,
                relatedModelCount
            ) + aiModelDeletionMessage(this, impact),
            positiveText = getString(R.string.delete),
            negativeText = getString(R.string.cancel),
            dangerPositive = true,
            onPositive = {
                if (!consumeListModal(token)) return@create
                val latest = AppConfig.aiProviderList.firstOrNull { it.id == provider.id } ?: return@create
                if (latest != provider) { reload(); return@create }
                val latestIds = AppConfig.aiModelConfigList.filter { it.providerId == provider.id }.map { it.id }.toSet()
                if (latestIds != removedIds || AppConfig.aiModelDeletionImpact(latestIds) != impact) {
                    confirmRemoveProvider(latest)
                    return@create
                }
                AppConfig.aiProviderList = AppConfig.aiProviderList.filterNot { it.id == provider.id }
                notifyAiConfigChanged()
                reload()
                toastOnUi(R.string.ai_provider_removed)
            }
        ), token)
    }

    private fun confirmBatchRemoveProviders(selected: List<AiProviderConfig>, onFinished: () -> Unit) {
        if (!listActive()) return
        val token = beginListModal()
        val plan = AppConfig.previewAiProviderBatch(selected)
        if (plan == null) {
            toastOnUi(R.string.ai_batch_stale); reload(); onFinished(); return
        }
        if (plan.blocked) {
            toastOnUi(R.string.ai_batch_reference_blocked); reload(); return
        }
        showListModal(ComposeConfirmDialog.create(
            title = getString(R.string.ai_batch_provider_title, plan.providerCount),
            message = getString(R.string.ai_batch_provider_message,
                selected.joinToString(" · ") { it.name }, plan.modelCount),
            positiveText = getString(R.string.delete),
            negativeText = getString(R.string.cancel),
            dangerPositive = true,
            messageInContent = true,
            onPositive = {
                if (!consumeListModal(token)) return@create
                when (AppConfig.commitAiBatchDelete(plan)) {
                    AppConfig.AiBatchDeleteResult.REMOVED -> {
                        notifyAiConfigChanged()
                        toastOnUi(getString(R.string.ai_batch_removed, plan.providerCount))
                    }
                    AppConfig.AiBatchDeleteResult.STALE -> toastOnUi(R.string.ai_batch_stale)
                    AppConfig.AiBatchDeleteResult.REFERENCED -> toastOnUi(R.string.ai_batch_reference_blocked)
                    AppConfig.AiBatchDeleteResult.FAILED -> toastOnUi(R.string.ai_batch_save_failed)
                }
                reload()
                onFinished()
            }
        ), token)
    }

    private companion object {
        const val STATE_NONCE = "aiProviderEditorNonce"
        const val STATE_PROVIDER = "aiProviderEditorId"
        const val STATE_PRESET = "aiProviderEditorPreset"
        const val STATE_SAVED = "aiProviderEditorSavedId"
        const val LIST_DIALOG_TAG = "aiProviderListOwnedDialog"
    }

    private fun notifyAiConfigChanged() {
        postEvent(EventBus.AI_CONFIG_CHANGED, true)
    }
}

internal fun aiModelDeletionMessage(context: Context, impact: List<String>): String {
    if (impact.isEmpty()) return ""
    val labels = mapOf(
        PreferKey.aiCurrentModelId to R.string.ai_affected_default,
        PreferKey.aiAskModelId to R.string.ai_affected_ask,
        PreferKey.aiSummaryModelId to R.string.ai_affected_summary,
        PreferKey.aiReadAloudRoleModelId to R.string.ai_affected_role,
        PreferKey.aiReadAloudRoleBackupModelId to R.string.ai_affected_role_backup,
        PreferKey.aiReadAloudAudioModelId to R.string.ai_affected_audio,
        PreferKey.aiReadAloudAudioBackupModelId to R.string.ai_affected_audio_backup
    )
    val names = impact.mapNotNull { labels[it]?.let(context::getString) }
    return if (names.isEmpty()) "" else "\n\n" + context.getString(R.string.ai_delete_model_affected_routes, names.joinToString(" · "))
}

@Composable
private fun AiProviderManageScreen(
    providers: List<AiProviderConfig>,
    modelCounts: Map<String, Int>,
    currentProviderId: String?,
    selectionOwner: AiProviderNavigationOwner,
    actionPermit: () -> Boolean,
    onBack: () -> Unit,
    onAdd: () -> Unit,
    onOpenProvider: (AiProviderConfig) -> Unit,
    onBatchDelete: (List<AiProviderConfig>, () -> Unit) -> Unit,
    onReorder: (List<String>, List<String>) -> Boolean,
    providerActions: (AiProviderConfig, Boolean) -> List<AppManagementMenuAction>
) {
    LegadoComposeTheme {
    val palette = rememberAppManagementPalette()
    var query by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    // Never persist provider objects/credentials or destructive selection in
    // saved state. Recreated screen starts with no authority.
    var selectedProviders by selectionOwner::selectedProviders
    val selectionMode = selectedProviders.isNotEmpty()
    fun clearSelection() { if (actionPermit()) selectedProviders = emptyList() }
    fun toggle(provider: AiProviderConfig) {
        if (!actionPermit()) return
        selectedProviders = if (selectedProviders.any { it.id == provider.id })
            selectedProviders.filterNot { it.id == provider.id } else selectedProviders + provider
    }
    AppChromeBackHandler(enabled = selectionMode && actionPermit()) { clearSelection() }
    LaunchedEffect(providers) {
        if (selectedProviders.any { it !in providers }) selectedProviders = emptyList()
    }
    val allowReorder = !selectionMode && query.isBlank() && providers.size > 1
    val originalIds = providers.map { it.id }
    var orderedProviders by remember { mutableStateOf(providers) }
    LaunchedEffect(providers, allowReorder) { orderedProviders = providers }
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        if (actionPermit() && allowReorder && from.index in orderedProviders.indices && to.index in orderedProviders.indices) {
            orderedProviders = orderedProviders.toMutableList().apply { add(to.index, removeAt(from.index)) }
        }
    }
    val filtered = (if (allowReorder) orderedProviders else providers).filter { provider ->
        providerSearchMatches(query, provider.name, provider.baseUrl)
    }
    CompositionLocalProvider(
        LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = palette.settings.bodyFontFamily)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = palette.settings.page,
            contentColor = palette.settings.primaryText
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
            ) {
                AppChromeTopBar(
                    title = if (selectionMode) stringResource(R.string.ai_batch_selected_count, selectedProviders.size)
                        else stringResource(R.string.ai_provider_manage_title),
                    color = palette.settings.page, contentColor = palette.settings.primaryText,
                    palette = palette, onBack = { if (selectionMode) clearSelection() else onBack() }
                ) {
                }
                AppChromeSearch(query, "搜索名称 / 服务地址", palette, { if (actionPermit()) query = it },
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                Text(
                    text = if (selectionMode) stringResource(R.string.ai_batch_selected_count, selectedProviders.size)
                        else stringResource(R.string.ai_provider_manage_summary) + "\n" + stringResource(R.string.ai_batch_long_press_hint),
                    color = palette.settings.secondaryText,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, top = 6.dp, end = 16.dp)
                )
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(AppListSpacing.Normal)
                ) {
                    if (providers.isEmpty()) {
                        item {
                            AiProviderEmptyCard()
                        }
                    } else if (filtered.isEmpty()) {
                        item { Text("没有匹配的服务商", color = palette.settings.secondaryText,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp)) }
                    } else {
                        items(filtered, key = { it.id }) { provider ->
                            val row: @Composable ((@Composable () -> Unit)?) -> Unit = { handle ->
                                AiProviderCard(
                                    provider = provider,
                                    modelCount = modelCounts[provider.id] ?: 0,
                                    current = provider.id == currentProviderId,
                                    onClick = { if (selectionMode) toggle(provider) else onOpenProvider(provider) },
                                    onLongClick = { toggle(provider) },
                                    selectionMode = selectionMode,
                                    isSelected = selectedProviders.any { it.id == provider.id },
                                    moreActions = if (selectionMode) emptyList() else providerActions(provider, allowReorder),
                                    dragHandle = handle
                                )
                            }
                            if (allowReorder) ReorderableItem(reorderState, key = provider.id) {
                                row {
                                    Box(Modifier.size(48.dp).testTag("ai-provider-drag-${provider.id}").draggableHandle(onDragStopped = {
                                        val ids = orderedProviders.map { it.id }
                                        if (ids != originalIds && !onReorder(originalIds, ids)) orderedProviders = providers
                                    }), contentAlignment = Alignment.Center) {
                                        Icon(painterResource(R.drawable.ic_drag_handle), stringResource(R.string.sort),
                                            tint = palette.settings.secondaryText, modifier = Modifier.size(22.dp))
                                    }
                                }
                            } else row(null)
                        }
                    }
                }
                if (selectionMode) AiBatchSelectionBar(palette.miuix,
                    onSelectVisible = {
                        if (actionPermit()) selectedProviders = (selectedProviders + filtered).distinctBy { it.id }
                    },
                    onCancel = ::clearSelection,
                    onDelete = { onBatchDelete(selectedProviders.toList(), ::clearSelection) })
                else LegadoMiuixActionButton(
                    text = stringResource(R.string.ai_add_provider),
                    palette = palette.miuix,
                    onClick = onAdd,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    primary = true,
                    cornerRadius = palette.miuix.actionRadius,
                    minHeight = 46.dp
                )
            }
        }
    }
}

}

@Composable
private fun AiProviderCard(
    provider: AiProviderConfig,
    modelCount: Int,
    current: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    selectionMode: Boolean,
    isSelected: Boolean,
    moreActions: List<AppManagementMenuAction>,
    dragHandle: (@Composable () -> Unit)? = null
) {
    val palette = rememberAppManagementPalette()
    AppManagementCard(
        palette = palette,
        modifier = Modifier
            .fillMaxWidth().testTag("ai-provider-row-${provider.id}")
            .then(if (selectionMode) Modifier.semantics { selected = isSelected } else Modifier),
        onClick = onClick,
        onLongClick = onLongClick,
        insidePadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = provider.name,
                        color = palette.settings.primaryText,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (current) {
                    AiProviderCurrentBadge(palette)
                }
                Spacer(modifier = Modifier.height(5.dp))
                Text(
                    text = provider.baseUrl.ifBlank { "OpenAI compatible" },
                    color = palette.settings.secondaryText,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.ai_manage_models_summary, modelCount),
                    color = palette.settings.secondaryText,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            dragHandle?.invoke()
            Spacer(modifier = Modifier.width(4.dp))
            if (selectionMode) androidx.compose.material3.Checkbox(checked = isSelected, onCheckedChange = null)
            else AppManagementMoreActionButton(
                actionsProvider = { moreActions },
                palette = palette,
                contentDescription = "${provider.name} · ${stringResource(R.string.more)}"
            )
        }
    }
}

@Composable
private fun AiProviderCurrentBadge(palette: AppManagementPalette) {
    Surface(
        shape = RoundedCornerShape(palette.miuix.actionRadius ?: 12.dp),
        color = palette.settings.accent.copy(alpha = 0.14f),
        contentColor = palette.settings.accent,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Text(
            text = stringResource(R.string.ai_default_provider),
            color = palette.settings.accent,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun AiProviderEmptyCard() {
    val palette = rememberAppManagementPalette()
    AppManagementCard(
        palette = palette,
        modifier = Modifier.fillMaxWidth(),
        insidePadding = PaddingValues(horizontal = 14.dp, vertical = 18.dp)
    ) {
        Text(
            text = stringResource(R.string.ai_current_provider_summary_empty),
            color = palette.settings.primaryText,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.ai_add_provider_summary),
            color = palette.settings.secondaryText,
            fontSize = 13.sp,
            lineHeight = 18.sp
        )
    }
}
