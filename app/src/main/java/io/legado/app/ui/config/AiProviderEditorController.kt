package io.legado.app.ui.config

import androidx.activity.OnBackPressedCallback
import androidx.activity.addCallback
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.currentStateAsState
import io.legado.app.R
import io.legado.app.constant.EventBus
import io.legado.app.help.ai.AiChatService
import io.legado.app.help.ai.AiProviderPreset
import io.legado.app.help.ai.AiProviderPresets
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.main.ai.AI_API_MODE_CHAT_COMPLETIONS
import io.legado.app.ui.main.ai.AI_API_MODE_RESPONSES
import io.legado.app.ui.main.ai.AiModelConfig
import io.legado.app.ui.main.ai.AiChatException
import io.legado.app.ui.main.ai.AiProviderConfig
import io.legado.app.ui.widget.compose.ComposeActionListDialog
import io.legado.app.ui.widget.compose.ComposeConfirmDialog
import io.legado.app.ui.widget.compose.ComposeFetchedModelDialog
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import io.legado.app.ui.widget.compose.rememberAppDialogStyle
import io.legado.app.ui.widget.compose.toMiuixPalette
import io.legado.app.ui.widget.dialog.WaitDialog
import io.legado.app.utils.postEvent
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class AiProviderEditorController(
    private val host: androidx.fragment.app.FragmentActivity,
    private val session: AiProviderEditorSession,
    private val platformRootBack: Boolean,
    private val onClose: () -> Unit,
    private val onSaved: (String) -> Unit,
    private val entryActive: () -> Boolean = { true },
    private val interactionAllowed: () -> Boolean = { true },
    private val registerRootBack: Boolean = true
) {
    private val lease = session.attach()
    private var detached = false
    private fun ownerActive(): Boolean = !detached && session.owns(lease) && entryActive() &&
        !host.isFinishing && !host.isDestroyed && !host.isChangingConfigurations &&
        !host.supportFragmentManager.isStateSaved &&
        host.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
    private fun active(): Boolean = ownerActive() && interactionAllowed()

    private fun actionBlockReason(): String? = when {
        !ownerActive() -> when {
            detached || !session.owns(lease) || !entryActive() -> "owner"
            host.supportFragmentManager.isStateSaved -> "state-saved"
            !host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) -> "host-lifecycle"
            else -> "host-inactive"
        }
        !interactionAllowed() -> "scene"
        fetchingModels -> "fetch"
        ownedDialog != null -> "modal"
        else -> null
    }

    private fun logGate(action: String, reason: String) {
        // Bounded categories only. No provider identifiers, names, URLs,
        // draft values, secrets, headers or exceptions.
        android.util.Log.d("AiProviderOwner", "action=" + action + " gate=" + reason)
    }
    private var waitDialog: WaitDialog? = null
    private var fetchingModels by mutableStateOf(false)
    private var modelSelectionActive by mutableStateOf(false)
    private var clearModelSelection: (() -> Unit)? = null
    private var fetchJob: kotlinx.coroutines.Job? = null
    private var localBackCallback: OnBackPressedCallback? = null
    private var modalGeneration = 0L
    private var ownedDialog by mutableStateOf<io.legado.app.ui.widget.compose.ComposeDialogFragment?>(null)
    private val ownedTag: String get() = OWNED_TAG_PREFIX + session.provisionalId
    private fun beginModal(): Long {
        ++modalGeneration
        val old = ownedDialog
        ownedDialog = null
        old?.dismissAllowingStateLoss()
        return modalGeneration
    }
    private fun showOwnedDialog(dialog: io.legado.app.ui.widget.compose.ComposeDialogFragment) {
        if (!active()) return
        val token = modalGeneration
        ownedDialog = dialog
        dialog.installTerminalActionGate {
            if (ownedDialog === dialog && modalGeneration == token) {
                ownedDialog = null
                ++modalGeneration
            }
        }
        dialog.showNow(host.supportFragmentManager, ownedTag)
    }
    private fun ownsModal(token: Long): Boolean = active() && modalGeneration == token
    private fun consumeModal(token: Long): Boolean {
        if (!ownsModal(token)) return false
        ownedDialog = null
        ++modalGeneration
        return true
    }
    private var currentTab by session::currentTab
    private var providerName by session::providerName
    private var providerBaseUrl by session::providerBaseUrl
    private var providerApiKey by session::providerApiKey
    private var providerHeaders by session::providerHeaders
    private var promptCache by session::promptCache
    private var apiMode by session::apiMode
    private var modelList by session::modelList
    private var modelSummary by session::modelSummary
    private var modelScope by session::modelScope
    private var renderedCurrentModelId by mutableStateOf<String?>(null)
    private var providerId by session::providerId
    private var preset by session::preset
    private var loadedProvider by session::loadedProvider

    private fun updateBackGuard() {
        localBackCallback?.isEnabled = !platformRootBack ||
            AiProviderEditorBackPolicy.interceptBack(
                opening = session.openingBackForm, current = session.formValues(),
                configTab = currentTab == TAB_CONFIG, fetching = fetchingModels)
    }

    private fun resetBackBaseline() {
        session.resetBaseline()
        updateBackGuard()
    }

    private inline fun editProviderDraft(update: () -> Unit) {
        if (!active()) return
        update()
        updateBackGuard()
    }

    fun initialize(initialProviderId: String?, initialPresetId: String?, restoredProvisionalId: String?) {
        if (!session.initialized) {
            val safeProvisional = restoredProvisionalId?.takeIf {
                runCatching { java.util.UUID.fromString(it).toString() == it }.getOrDefault(false)
            }
            safeProvisional?.let { session.provisionalId = it }
            providerId = initialProviderId ?: safeProvisional?.takeIf { candidate ->
                AppConfig.aiProviderList.any { it.id == candidate }
            }
            val provider = currentProvider()
            loadedProvider = provider
            preset = if (providerId == null) initialPresetId?.let(AiProviderPresets::find) else null
            apiMode = normalizeApiMode(provider?.apiMode ?: preset?.apiMode)
            session.bindProvider(provider)
            if (providerId == null) preset?.let {
                providerName = it.name
                providerBaseUrl = it.baseUrl
            }
            session.initialized = true
            session.resetBaseline()
        }
        // Restored callback dialogs belong to the destroyed host, not the retained
        // draft. Drop them instead of reconstructing a stale destructive callback.
        (host.supportFragmentManager.findFragmentByTag(ownedTag) as? androidx.fragment.app.DialogFragment)
            ?.dismissAllowingStateLoss()
        if (registerRootBack) localBackCallback = host.onBackPressedDispatcher.addCallback(host, true) { requestBackFromHost() }
        updateBackGuard()
        reloadModels()
    }

    fun detach() {
        if (detached) return
        detached = true
        clearModelSelection = null
        modelSelectionActive = false
        ++modalGeneration
        ownedDialog?.dismissAllowingStateLoss()
        ownedDialog = null
        session.detach(lease)
        localBackCallback?.remove()
        localBackCallback = null
        fetchJob?.cancel()
        fetchJob = null
        waitDialog?.setOnCancelListener(null)
        waitDialog?.dismiss()
        waitDialog = null
        fetchingModels = false
    }

    private fun closeEditor() {
        // Terminal explicit close revokes this logical session before host navigation.
        if (!ownerActive()) return
        session.close(lease)
        detach()
        onClose()
    }

    fun canPredictivePop(): Boolean = !session.isDirty() && !fetchingModels &&
        !modelSelectionActive && ownedDialog == null

    fun requestBackFromHost() {
        if (!ownerActive() || fetchingModels) return
        if (ownedDialog != null) return
        if (modelSelectionActive) {
            if (active()) clearModelSelection?.invoke()
            return
        }
        if (!session.isDirty()) { closeEditor(); return }
        if (!active()) return
        val token = beginModal()
        val opening = session.formValues()
        val dialog = ComposeConfirmDialog.create(
            title = host.getString(R.string.ai_editor_discard_title),
            message = host.getString(R.string.ai_editor_discard_message),
            positiveText = host.getString(R.string.ai_editor_discard),
            negativeText = host.getString(R.string.cancel),
            dangerPositive = true,
            onPositive = {
                if (consumeModal(token) && session.formValues() == opening) closeEditor()
            }
        )
        // FragmentManager owns modal Back. A new host invalidates all old callbacks.
        showOwnedDialog(dialog)
    }
    // ── Root Composable ──────────────────────────────────────────────────────

    @Composable
    fun Render(nested: Boolean = false, entryInteractive: Boolean = true) {
        val tabLabels = listOf(
            stringResource(R.string.ai_provider_config),
            stringResource(R.string.ai_model_manage)
        )
        val isModelTab = currentTab == TAB_MODEL
        val hostLifecycleState by host.lifecycle.currentStateAsState()
        val tabEnabled = entryInteractive && hostLifecycleState.isAtLeast(Lifecycle.State.RESUMED) &&
            actionBlockReason() == null

        Column(modifier = Modifier.fillMaxSize().then(if (nested) Modifier.statusBarsPadding() else Modifier)) {
            // Title bar
            val title = stringResource(if (providerId == null) R.string.ai_add_provider else R.string.ai_edit_provider)
            if (nested) {
                val palette = io.legado.app.ui.widget.compose.rememberAppManagementPalette()
                io.legado.app.ui.widget.compose.AppChromeTopBar(
                    title = title, color = palette.settings.page, contentColor = palette.settings.primaryText,
                    palette = palette, onBack = { if (active()) requestBackFromHost() }
                ) {}
            } else AppDialogTitleBar(title = title)
            // Tab bar
            AiProviderTabBar(
                tabs = tabLabels,
                selectedIndex = if (isModelTab) 1 else 0,
                enabled = tabEnabled,
                onTabSelected = { index ->
                    switchTab(if (index == 1) TAB_MODEL else TAB_CONFIG)
                }
            )
            // Content
            if (isModelTab) {
                AiModelManageTab(
                    models = modelList,
                    currentModelId = renderedCurrentModelId,
                    providerName = modelSummary,
                    providerScope = modelScope,
                    onModelClick = { showModelActions(it) },
                    onBatchDelete = ::confirmBatchRemoveModels,
                    onAddModel = { showEditModelDialog() },
                    onFetchModels = { fetchModels() },
                    // Same explicit remaining-height viewport as the config tab:
                    // the model list and bottom actions own the space below
                    // the actual toolbar/tab bar, not a second full-root size.
                    modifier = Modifier.weight(1f),
                    actionPermit = { !nested || active() },
                    onSelectionState = if (nested) { selected, clear ->
                        if (ownerActive() && currentTab == TAB_MODEL) {
                            modelSelectionActive = selected
                            clearModelSelection = clear.takeIf { selected }
                        }
                    } else null
                )
            } else {
                if (providerId == null) preset?.let { AiProviderPresetHint(it) }
                AiProviderConfigTab(
                    name = providerName,
                    onNameChange = { value -> editProviderDraft { providerName = value } },
                    baseUrl = providerBaseUrl,
                    onBaseUrlChange = { value -> editProviderDraft { providerBaseUrl = value } },
                    apiKey = providerApiKey,
                    onApiKeyChange = { value -> editProviderDraft { providerApiKey = value } },
                    headers = providerHeaders,
                    onHeadersChange = { value -> editProviderDraft { providerHeaders = value } },
                    apiModeLabel = "${stringResource(R.string.ai_api_mode)}: " + stringResource(
                        if (apiMode == AI_API_MODE_RESPONSES) R.string.ai_provider_mode_responses
                        else R.string.ai_provider_mode_chat
                    ),
                    onApiModeClick = { showApiModeSelector() },
                    promptCache = promptCache,
                    onPromptCacheChange = { value -> editProviderDraft { promptCache = value } },
                    modifier = Modifier.weight(1f)
                )
            }
            // Save button (config tab only)
            if (!isModelTab) {
                val style = rememberAppDialogStyle()
                val palette = style.toMiuixPalette()
                LegadoMiuixActionButton(
                    text = stringResource(R.string.action_save),
                    palette = palette,
                    onClick = { saveProvider(showToast = true) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 16.dp)
                        .testTag("ai-provider-save-action"),
                    primary = true,
                    cornerRadius = style.panelRadius
                )
            }
        }
    }

    // ── Tab switching ────────────────────────────────────────────────────────

    private fun switchTab(tab: String) {
        actionBlockReason()?.let { logGate("tab", it); return }
        if (tab != currentTab) {
            ++modalGeneration
            modelSelectionActive = false
            clearModelSelection = null
        }
        if (tab == TAB_MODEL && currentSavedProvider() == null) return
        currentTab = tab
        logGate("tab", "selected")
        updateBackGuard()
        if (tab == TAB_MODEL) reloadModels()
    }

    // ── Provider binding ─────────────────────────────────────────────────────

    private fun bindProvider(provider: AiProviderConfig?) = session.bindProvider(provider)

    // ── API mode ─────────────────────────────────────────────────────────────

    private fun showApiModeSelector() {
        if (!active()) return
        val modes = listOf(AI_API_MODE_CHAT_COMPLETIONS, AI_API_MODE_RESPONSES)
        val labels = listOf(
            host.getString(R.string.ai_provider_mode_chat),
            host.getString(R.string.ai_provider_mode_responses)
        )
        val token = beginModal()
        showOwnedDialog(
            ComposeActionListDialog.create(
                title = host.getString(R.string.ai_api_mode),
                labels = labels,
                negativeText = host.getString(R.string.cancel),
                onSelected = { index ->
                    if (!consumeModal(token) || currentTab != TAB_CONFIG) return@create
                    modes.getOrNull(index)?.let { selectedMode ->
                        editProviderDraft { apiMode = selectedMode }
                    }
                }
            )
        )
    }

    // ── Save / load ──────────────────────────────────────────────────────────

    private fun draftMatches(scope: AiProviderConfig): Boolean = session.draftMatches(scope)

    private fun saveProvider(showToast: Boolean) {
        if (!active() || fetchingModels || currentTab != TAB_CONFIG) {
            logGate("save", actionBlockReason() ?: "not-config")
            return
        }
        val token = beginModal()
        val name = providerName.trim()
        val baseUrl = providerBaseUrl.trim()
        val apiKey = providerApiKey.trim()
        val headers = providerHeaders.trim()
        val selectedPreset = preset
        when {
            name.isEmpty() -> { host.toastOnUi(R.string.ai_provider_name_required); return }
            baseUrl.isEmpty() -> { host.toastOnUi(R.string.ai_provider_url_required); return }
            baseUrl.contains("{WorkspaceId}", ignoreCase = true) ||
                AiProviderPresets.isWorkspaceTemplate(baseUrl) ||
                (selectedPreset != null && AiProviderPresets.isWorkspaceTemplate(selectedPreset.baseUrl) &&
                    AiProviderPresets.match(baseUrl)?.id != selectedPreset.id) -> {
                host.toastOnUi(R.string.ai_preset_workspace_invalid); return
            }
            providerPresetEndpointKey(baseUrl, apiMode) == null -> {
                host.toastOnUi(R.string.ai_preset_url_invalid); return
            }
        }
        val expected = loadedProvider
        if (providerId != null && (expected == null || currentProvider() != expected)) {
            host.toastOnUi(R.string.ai_preset_stale); return
        }
        val updated = expected?.copy(name = name, baseUrl = baseUrl, apiKey = apiKey,
            headers = headers, apiMode = apiMode, promptCache = promptCache)
            ?: AiProviderConfig(id = session.provisionalId, name = name, baseUrl = baseUrl, apiKey = apiKey,
                headers = headers, apiMode = apiMode, promptCache = promptCache)
        val key = providerPresetEndpointKey(updated.baseUrl, updated.apiMode)
        fun matchingAccounts() = AppConfig.aiProviderList.filter {
            it.id != updated.id && key != null && providerPresetEndpointKey(it.baseUrl, it.apiMode) == key
        }
        fun duplicates(accounts: List<AiProviderConfig>): Boolean {
            if (accounts.any { it.apiKey.trim() == updated.apiKey && it.headers.orEmpty().trim() == updated.headers.orEmpty().trim() }) {
                host.toastOnUi(R.string.ai_preset_duplicate)
                return true
            }
            if (accounts.any { it.name.trim().equals(updated.name, ignoreCase = true) }) {
                host.toastOnUi(R.string.ai_preset_account_name_required)
                return true
            }
            return false
        }
        fun commit(expectedAccounts: List<AiProviderConfig>? = null) {
            if (!consumeModal(token)) return
            if (currentTab != TAB_CONFIG || loadedProvider != expected || !draftMatches(updated)) {
                host.toastOnUi(R.string.ai_preset_stale); return
            }
            if (expected == null) {
                val accounts = matchingAccounts()
                if (duplicates(accounts)) return
                // A changed endpoint-account set requires another explicit review.
                if (accounts != expectedAccounts.orEmpty()) {
                    host.toastOnUi(R.string.ai_preset_stale); return
                }
            }
            if (!AppConfig.saveAiProviderExact(expected, updated,
                    if (expected == null) expectedAccounts.orEmpty() else null)) {
                host.toastOnUi(R.string.ai_preset_save_failed); return
            }
            val saved = AppConfig.aiProviderList.firstOrNull { it.id == updated.id }
            if (saved == null) { host.toastOnUi(R.string.ai_preset_save_failed); return }
            providerId = saved.id
            loadedProvider = saved
            onSaved(saved.id)
            // Rebind the normalized persisted record without ever promoting a default.
            apiMode = normalizeApiMode(saved.apiMode)
            bindProvider(saved)
            preset = null
            // Only the already successful save/rebind resets local Back admission.
            resetBackBaseline()
            notifyAiConfigChanged()
            if (showToast) host.toastOnUi(R.string.ai_provider_saved)
            reloadModels()
        }
        val accounts = if (expected == null) matchingAccounts() else emptyList()
        if (expected == null && duplicates(accounts)) return
        if (expected == null && accounts.isNotEmpty()) {
            showOwnedDialog(ComposeConfirmDialog.create(
                title = host.getString(R.string.ai_preset_separate_account_title),
                message = host.getString(R.string.ai_preset_separate_account_message),
                positiveText = host.getString(R.string.action_save),
                negativeText = host.getString(R.string.cancel),
                onPositive = { commit(accounts) }
            ))
        } else commit()
    }

    /** A tab click is navigation, not permission to save credentials or start a request. */
    private fun currentSavedProvider(): AiProviderConfig? {
        val saved = loadedProvider
        if (saved == null || providerId == null || !draftMatches(saved)) {
            logGate("saved-provider", "unsaved-or-dirty")
            host.toastOnUi(R.string.ai_preset_save_before_models)
            return null
        }
        if (currentProvider() != saved) {
            logGate("saved-provider", "stale")
            host.toastOnUi(R.string.ai_preset_stale)
            reloadModels()
            return null
        }
        return saved
    }

    private fun ownsModelScope(scope: AiProviderConfig): Boolean =
        active() && currentTab == TAB_MODEL &&
            providerId == scope.id && loadedProvider == scope && draftMatches(scope) && currentProvider() == scope

    private fun currentProvider(): AiProviderConfig? {
        val id = providerId ?: return null
        return AppConfig.aiProviderList.firstOrNull { it.id == id }
    }

    private fun reloadModels() {
        renderedCurrentModelId = AppConfig.aiCurrentModelId
        val provider = currentProvider()
        modelScope = provider
        val models = provider?.let { p ->
            AppConfig.aiModelConfigList.filter { it.providerId == p.id }
        }.orEmpty()
        modelSummary = if (provider == null) {
            host.getString(R.string.ai_current_provider_summary_empty)
        } else {
            "${provider.name} · ${host.getString(R.string.ai_manage_models_summary, models.size)}"
        }
        modelList = models
    }

    // ── Model CRUD ───────────────────────────────────────────────────────────

    private fun showEditModelDialog(model: AiModelConfig? = null) {
        if (!active()) return
        val provider = currentSavedProvider() ?: return
        if (!ownsModelScope(provider) ||
            (model != null && (model.providerId != provider.id ||
                AppConfig.aiModelConfigList.firstOrNull { it.id == model.id } != model))) return
        val token = beginModal()
        showOwnedDialog(io.legado.app.ui.widget.compose.ComposeTextInputDialog.create(
            title = host.getString(if (model == null) R.string.ai_add_model else R.string.ai_edit_model),
            hint = host.getString(R.string.ai_model_input_hint),
            initialValue = model?.modelId.orEmpty(),
            positiveText = host.getString(android.R.string.ok),
            negativeText = host.getString(android.R.string.cancel),
            onPositive = { if (consumeModal(token)) saveModel(provider, model, it) }
        ))
    }

    private fun saveModel(scope: AiProviderConfig, oldModel: AiModelConfig?, modelId: String) {
        if (!active()) return
        val trimmedModelId = modelId.trim()
        if (trimmedModelId.isEmpty()) return
        if (!ownsModelScope(scope) || (oldModel != null && oldModel.providerId != scope.id)) {
            host.toastOnUi(R.string.ai_preset_stale); reloadModels(); return
        }
        if (oldModel == null) {
            when (AppConfig.appendAiModelsExact(scope, listOf(trimmedModelId))) {
                null -> host.toastOnUi(R.string.ai_preset_stale)
                0 -> host.toastOnUi(R.string.ai_model_exists)
                else -> { notifyAiConfigChanged(); host.toastOnUi(R.string.ai_model_added) }
            }
            reloadModels()
            return
        }
        val providerId = scope.id
        val models = AppConfig.aiModelConfigList.toMutableList()
        if (models.firstOrNull { it.id == oldModel.id } != oldModel) {
            host.toastOnUi(R.string.ai_preset_stale); reloadModels(); return
        }
        val exists = models.any {
            it.providerId == providerId && it.modelId == trimmedModelId && it.id != oldModel.id
        }
        if (exists) {
            host.toastOnUi(R.string.ai_model_exists)
            return
        }
        val updated = oldModel.copy(providerId = providerId, modelId = trimmedModelId)
        val index = models.indexOfFirst { it.id == updated.id }
        if (index >= 0) models[index] = updated else models.add(updated)
        AppConfig.aiModelConfigList = models
        notifyAiConfigChanged()
        reloadModels()
        host.toastOnUi(R.string.ai_model_saved)
    }

    private fun showModelActions(model: AiModelConfig) {
        if (!active()) return
        val scope = modelScope ?: return
        if (!ownsModelScope(scope) || model.providerId != scope.id ||
            AppConfig.aiModelConfigList.firstOrNull { it.id == model.id } != model) return
        val token = beginModal()
        val actions = listOf(
            host.getString(R.string.ai_set_current),
            host.getString(R.string.edit),
            host.getString(R.string.delete)
        )
        showOwnedDialog(
            ComposeActionListDialog.create(
                title = model.modelId,
                labels = actions,
                dangerIndices = setOf(2),
                negativeText = host.getString(R.string.cancel),
                onSelected = { index ->
                    if (!consumeModal(token) || !ownsModelScope(scope) || model.providerId != scope.id ||
                        AppConfig.aiModelConfigList.firstOrNull { it.id == model.id } != model)
                        return@create
                    when (index) {
                        0 -> {
                            AppConfig.aiCurrentModelId = model.id
                            notifyAiConfigChanged()
                            reloadModels()
                        }
                        1 -> showEditModelDialog(model)
                        2 -> confirmRemoveModel(model)
                    }
                }
            )
        )
    }

    private fun confirmRemoveModel(model: AiModelConfig) {
        if (!active()) return
        val scope = modelScope ?: return
        if (!ownsModelScope(scope) || model.providerId != scope.id ||
            AppConfig.aiModelConfigList.firstOrNull { it.id == model.id } != model) return
        val token = beginModal()
        val impact = AppConfig.aiModelDeletionImpact(setOf(model.id))
        showOwnedDialog(
            ComposeConfirmDialog.create(
                title = model.modelId,
                message = host.getString(R.string.ai_remove_model_confirm) + aiModelDeletionMessage(host, impact),
                positiveText = host.getString(R.string.delete),
                negativeText = host.getString(R.string.cancel),
                dangerPositive = true,
                onPositive = {
                    if (!consumeModal(token) || !ownsModelScope(scope)) return@create
                    val latest = AppConfig.aiModelConfigList.firstOrNull { it.id == model.id }
                    if (latest == null || latest.providerId != scope.id) {
                        // Do not re-confirm a model now owned by another provider.
                        host.toastOnUi(R.string.ai_preset_stale)
                        reloadModels()
                    } else if (latest != model || AppConfig.aiModelDeletionImpact(setOf(model.id)) != impact) {
                        confirmRemoveModel(latest)
                    } else {
                        AppConfig.aiModelConfigList = AppConfig.aiModelConfigList.filterNot { it.id == model.id }
                        notifyAiConfigChanged()
                        reloadModels()
                        host.toastOnUi(R.string.ai_model_removed)
                    }
                }
            )
        )
    }

    private fun confirmBatchRemoveModels(selected: List<AiModelConfig>, onFinished: () -> Unit) {
        if (!active()) return
        val scope = modelScope
        val plan = if (scope != null && ownsModelScope(scope))
            AppConfig.previewAiModelBatch(scope, selected) else null
        if (plan == null || scope == null) {
            host.toastOnUi(R.string.ai_batch_stale); reloadModels(); onFinished(); return
        }
        if (plan.blocked) {
            host.toastOnUi(R.string.ai_batch_reference_blocked); reloadModels(); return
        }
        val token = beginModal()
        showOwnedDialog(ComposeConfirmDialog.create(
            title = host.getString(R.string.ai_batch_model_title, plan.modelCount),
            message = host.getString(R.string.ai_batch_model_message, scope.name,
                selected.joinToString(" · ") { it.modelId }),
            positiveText = host.getString(R.string.delete),
            negativeText = host.getString(R.string.cancel),
            dangerPositive = true,
            messageInContent = true,
            onPositive = {
                if (!consumeModal(token)) return@create
                val result = if (!ownsModelScope(scope))
                    AppConfig.AiBatchDeleteResult.STALE else AppConfig.commitAiBatchDelete(plan)
                when (result) {
                    AppConfig.AiBatchDeleteResult.REMOVED -> {
                        notifyAiConfigChanged()
                        host.toastOnUi(host.getString(R.string.ai_batch_removed, plan.modelCount))
                    }
                    AppConfig.AiBatchDeleteResult.STALE -> host.toastOnUi(R.string.ai_batch_stale)
                    AppConfig.AiBatchDeleteResult.REFERENCED -> host.toastOnUi(R.string.ai_batch_reference_blocked)
                    AppConfig.AiBatchDeleteResult.FAILED -> host.toastOnUi(R.string.ai_batch_save_failed)
                }
                reloadModels()
                onFinished()
            }
        ))
    }

    // ── Fetch remote models ──────────────────────────────────────────────────

    private fun fetchModels() {
        if (!active()) return
        if (fetchingModels) return
        val provider = currentSavedProvider() ?: return
        if (!ownsModelScope(provider)) return
        if (provider.baseUrl.contains("{WorkspaceId}", ignoreCase = true) ||
            AiProviderPresets.isWorkspaceTemplate(provider.baseUrl)) {
            host.toastOnUi(R.string.ai_preset_workspace_invalid); return
        }
        if (providerPresetEndpointKey(provider.baseUrl, provider.apiMode) == null) {
            host.toastOnUi(R.string.ai_preset_url_invalid); return
        }
        val token = beginModal()
        fetchingModels = true
        updateBackGuard()
        val requestDialog = WaitDialog(host)
        waitDialog = requestDialog
        requestDialog.setOnCancelListener {
            if (!detached && session.owns(lease) && modalGeneration == token && waitDialog === requestDialog) {
                ++modalGeneration
                fetchingModels = false
                fetchJob?.cancel()
                fetchJob = null
                waitDialog = null
                updateBackGuard()
            }
        }
        requestDialog.setText(R.string.loading)
        requestDialog.show()
        fetchJob = host.lifecycleScope.launch {
            val result = try {
                Result.success(withContext(Dispatchers.IO) { AiChatService.fetchModels(provider) })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            } finally {
                if (!detached && session.owns(lease) && modalGeneration == token && waitDialog === requestDialog) {
                    fetchingModels = false
                    fetchJob = null
                    waitDialog = null
                    updateBackGuard()
                    requestDialog.setOnCancelListener(null)
                    requestDialog.dismiss()
                }
            }
            if (!ownsModal(token)) return@launch
            if (!ownsModelScope(provider)) {
                host.toastOnUi(R.string.ai_preset_stale); reloadModels()
                return@launch
            }
            val modelIds = result.getOrNull().orEmpty()
            if (modelIds.isNotEmpty()) showFetchedModelSelector(provider, modelIds)
            else showSuggestedModelsOrError(provider, result.isSuccess, result.exceptionOrNull())
        }
    }

    private fun showSuggestedModelsOrError(scope: AiProviderConfig, empty: Boolean, error: Throwable? = null) {
        if (!active()) return
        // The catalog backend constructs AiChatException messages from fixed
        // diagnostic strings/HTTP status, not server response text. Never expose
        // other exception messages, causes, debugLog or configured URL/headers.
        val reason = if (empty) host.getString(R.string.ai_fetch_models_empty)
            else safeProviderCatalogDetail(error)?.let { host.getString(R.string.ai_preset_fetch_failed_detail, it) }
                ?: host.getString(R.string.ai_preset_fetch_failed)
        // Only the exact known endpoint and API mode qualify. Never infer from
        // a user-chosen provider name, and never replace/clear the existing list.
        val known = AiProviderPresets.match(scope.baseUrl)?.takeIf { it.apiMode == scope.apiMode }
        val existing = AppConfig.aiModelConfigList.filter { it.providerId == scope.id }.map { it.modelId }.toSet()
        val examples = known?.suggestedModels.orEmpty().distinct().filterNot { it.isBlank() || it in existing }
        if (examples.isEmpty()) {
            host.toastOnUi(reason)
            return
        }
        val token = beginModal()
        showOwnedDialog(AiProviderSuggestedModelsDialog.create(examples, reason) { selected ->
            if (consumeModal(token)) appendFetchedModels(scope, selected)
        })
    }

    private fun showFetchedModelSelector(scope: AiProviderConfig, modelIds: List<String>) {
        if (!active()) return
        val fetchedModelIds = modelIds.asSequence().map { it.trim() }.filter { it.isNotBlank() }.distinct().toList()
        if (fetchedModelIds.isEmpty()) { showSuggestedModelsOrError(scope, empty = true); return }
        val existingIds = AppConfig.aiModelConfigList.filter { it.providerId == scope.id }.map { it.modelId }.toSet()
        // Retain live fetch search, single add, selection and add-all UX.
        val token = beginModal()
        showOwnedDialog(ComposeFetchedModelDialog.create(
            modelIds = fetchedModelIds,
            existingIds = existingIds,
            onAddSingle = { if (consumeModal(token)) appendFetchedModels(scope, listOf(it)) },
            onAddSelected = { if (consumeModal(token)) appendFetchedModels(scope, it) },
            onAddAll = { if (consumeModal(token)) appendFetchedModels(scope, it) }
        ))
    }

    private fun appendFetchedModels(scope: AiProviderConfig, modelIds: List<String>) {
        if (!active()) return
        if (!ownsModelScope(scope)) {
            if (active()) { host.toastOnUi(R.string.ai_preset_stale); reloadModels() }
            return
        }
        when (val count = AppConfig.appendAiModelsExact(scope, modelIds)) {
            null -> host.toastOnUi(R.string.ai_preset_stale)
            0 -> host.toastOnUi(R.string.ai_fetch_models_no_new)
            else -> {
                notifyAiConfigChanged()
                host.toastOnUi(host.getString(R.string.ai_fetch_models_success, count))
            }
        }
        // No explicit default setter. AppConfig retains historical default policy.
        reloadModels()
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private fun notifyAiConfigChanged() {
        postEvent(EventBus.AI_CONFIG_CHANGED, true)
    }

    private fun normalizeApiMode(value: String?): String {
        return if (value?.trim() == AI_API_MODE_RESPONSES) AI_API_MODE_RESPONSES
        else AI_API_MODE_CHAT_COMPLETIONS
    }

    companion object {
        private const val OWNED_TAG_PREFIX = "aiProviderEditorOwnedDialog:"
        private const val TAB_CONFIG = "config"
        private const val TAB_MODEL = "model"
    }
}
