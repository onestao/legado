package io.legado.app.ui.config

import io.legado.app.ui.widget.compose.setLegadoContent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.addCallback
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.viewbinding.ViewBinding
import io.legado.app.R
import io.legado.app.base.BaseActivity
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
import io.legado.app.ui.widget.compose.showComposeTextInputDialog
import io.legado.app.ui.widget.compose.showComposeConfirmDialog
import io.legado.app.ui.widget.compose.toMiuixPalette
import io.legado.app.ui.widget.dialog.WaitDialog
import io.legado.app.utils.postEvent
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AiProviderEditActivity : BaseActivity<ViewBinding>() {

    // The editor has no explicit older manifest opt-in; only the target-36
    // default on Android 16 is admitted here, and only for a clean config tab.
    override val usePlatformRootBack: Boolean
        get() = AiProviderEditorBackPolicy.usePlatformRoot(Build.VERSION.SDK_INT, AppConfig.isEInkMode)

    // ── Compose state ────────────────────────────────────────────────────────
    private var currentTab by mutableStateOf(TAB_CONFIG)
    private var providerName by mutableStateOf("")
    private var providerBaseUrl by mutableStateOf("")
    private var providerApiKey by mutableStateOf("")
    private var providerHeaders by mutableStateOf("")
    private var promptCache by mutableStateOf(false)
    private var apiMode by mutableStateOf(AI_API_MODE_CHAT_COMPLETIONS)
    private var modelList by mutableStateOf<List<AiModelConfig>>(emptyList())
    private var modelSummary by mutableStateOf("")
    // Exact provider snapshot for the displayed model scope; never saved/logged.
    private var modelScope by mutableStateOf<AiProviderConfig?>(null)

    private val waitDialog by lazy { WaitDialog(this) }
    private var providerId by mutableStateOf<String?>(null)
    private var preset by mutableStateOf<AiProviderPreset?>(null)
    private var loadedProvider: AiProviderConfig? = null
    private var fetchingModels = false

    // This is an in-memory opening form comparison, not persisted credentials
    // or the saved-provider CAS/model scope. Never log these values.
    private var openingBackForm: List<Any>? = null
    private var localBackCallback: OnBackPressedCallback? = null

    private fun backFormValues(): List<Any> = listOf(
        providerName, providerBaseUrl, providerApiKey, providerHeaders, promptCache, apiMode
    )

    private fun updateBackGuard() {
        localBackCallback?.isEnabled = AiProviderEditorBackPolicy.interceptBack(
            opening = openingBackForm,
            current = backFormValues(),
            configTab = currentTab == TAB_CONFIG,
            fetching = fetchingModels
        )
    }

    private fun resetBackBaseline() {
        if (localBackCallback == null) return
        openingBackForm = backFormValues()
        updateBackGuard()
    }

    private inline fun editProviderDraft(update: () -> Unit) {
        update()
        updateBackGuard()
    }

    // Minimal ViewBinding shim: BaseActivity requires a ViewBinding.
    // We supply a plain LinearLayout that hosts the ComposeView.
    override val binding by lazy {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            addView(
                ComposeView(this@AiProviderEditActivity).apply {
                    setViewCompositionStrategy(
                        ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
                    )
                    setLegadoContent { AiProviderEditScreen() }
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            )
        }
        object : ViewBinding {
            override fun getRoot(): View = root
        }
    }

    // ── Lifecycle ────────────────────────────────────────────────────────────

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        providerId = savedInstanceState?.getString(STATE_PROVIDER_ID) ?: intent.getStringExtra(EXTRA_PROVIDER_ID)
        val provider = currentProvider()
        loadedProvider = provider
        // Never revive a deleted provider as a new draft, or use preset data to
        // override an existing record. Only the new-provider route prefills.
        preset = if (providerId == null)
            intent.getStringExtra(EXTRA_PRESET_ID)?.let(AiProviderPresets::find) else null
        apiMode = normalizeApiMode(provider?.apiMode ?: preset?.apiMode)
        bindProvider(provider)
        if (providerId == null) preset?.let { selected ->
            providerName = selected.name
            providerBaseUrl = selected.baseUrl
        }
        if (usePlatformRootBack) {
            // The model tab retains the ordinary root callback semantics;
            // enabled child selection/dialog callbacks remain their own owners.
            localBackCallback = onBackPressedDispatcher.addCallback(this, true) { finish() }
            resetBackBaseline()
        }
        reloadModels()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        // Only an already saved identity is carried through recreation, never
        // unsaved credentials/headers or secret-bearing draft fields.
        outState.putString(STATE_PROVIDER_ID, providerId)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        super.onDestroy()
        waitDialog.dismiss()
    }

    // ── Root Composable ──────────────────────────────────────────────────────

    @Composable
    private fun AiProviderEditScreen() {
        val tabLabels = listOf(
            stringResource(R.string.ai_provider_config),
            stringResource(R.string.ai_model_manage)
        )
        val isModelTab = currentTab == TAB_MODEL

        Column(modifier = Modifier.fillMaxSize()) {
            // Title bar
            AppDialogTitleBar(
                title = stringResource(if (providerId == null) R.string.ai_add_provider else R.string.ai_edit_provider)
            )
            // Tab bar
            AiProviderTabBar(
                tabs = tabLabels,
                selectedIndex = if (isModelTab) 1 else 0,
                onTabSelected = { index ->
                    switchTab(if (index == 1) TAB_MODEL else TAB_CONFIG)
                }
            )
            // Content
            if (isModelTab) {
                val provider = currentProvider()
                AiModelManageTab(
                    models = modelList,
                    currentModelId = AppConfig.aiCurrentModelId,
                    providerName = modelSummary,
                    providerScope = modelScope,
                    onModelClick = { showModelActions(it) },
                    onBatchDelete = ::confirmBatchRemoveModels,
                    onAddModel = { showEditModelDialog() },
                    onFetchModels = { fetchModels() }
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
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    primary = true,
                    cornerRadius = style.panelRadius
                )
            }
        }
    }

    // ── Tab switching ────────────────────────────────────────────────────────

    private fun switchTab(tab: String) {
        if (tab == TAB_MODEL && currentSavedProvider() == null) return
        currentTab = tab
        updateBackGuard()
        if (tab == TAB_MODEL) reloadModels()
    }

    // ── Provider binding ─────────────────────────────────────────────────────

    private fun bindProvider(provider: AiProviderConfig?) {
        providerName = provider?.name.orEmpty()
        providerBaseUrl = provider?.baseUrl.orEmpty()
        providerApiKey = provider?.apiKey.orEmpty()
        providerHeaders = provider?.headers.orEmpty()
        promptCache = provider?.promptCache ?: false
    }

    // ── API mode ─────────────────────────────────────────────────────────────

    private fun showApiModeSelector() {
        val modes = listOf(AI_API_MODE_CHAT_COMPLETIONS, AI_API_MODE_RESPONSES)
        val labels = listOf(
            getString(R.string.ai_provider_mode_chat),
            getString(R.string.ai_provider_mode_responses)
        )
        showDialogFragment(
            ComposeActionListDialog.create(
                title = getString(R.string.ai_api_mode),
                labels = labels,
                negativeText = getString(R.string.cancel),
                onSelected = { index ->
                    modes.getOrNull(index)?.let { selectedMode ->
                        editProviderDraft { apiMode = selectedMode }
                    }
                }
            )
        )
    }

    // ── Save / load ──────────────────────────────────────────────────────────

    private fun draftMatches(scope: AiProviderConfig): Boolean =
        providerName.trim() == scope.name && providerBaseUrl.trim() == scope.baseUrl &&
            providerApiKey.trim() == scope.apiKey && providerHeaders.trim() == scope.headers.orEmpty().trim() &&
            apiMode == scope.apiMode && promptCache == scope.promptCache

    private fun saveProvider(showToast: Boolean) {
        val name = providerName.trim()
        val baseUrl = providerBaseUrl.trim()
        val apiKey = providerApiKey.trim()
        val headers = providerHeaders.trim()
        val selectedPreset = preset
        when {
            name.isEmpty() -> { toastOnUi(R.string.ai_provider_name_required); return }
            baseUrl.isEmpty() -> { toastOnUi(R.string.ai_provider_url_required); return }
            baseUrl.contains("{WorkspaceId}", ignoreCase = true) ||
                AiProviderPresets.isWorkspaceTemplate(baseUrl) ||
                (selectedPreset != null && AiProviderPresets.isWorkspaceTemplate(selectedPreset.baseUrl) &&
                    AiProviderPresets.match(baseUrl)?.id != selectedPreset.id) -> {
                toastOnUi(R.string.ai_preset_workspace_invalid); return
            }
            providerPresetEndpointKey(baseUrl, apiMode) == null -> {
                toastOnUi(R.string.ai_preset_url_invalid); return
            }
        }
        val expected = loadedProvider
        if (providerId != null && (expected == null || currentProvider() != expected)) {
            toastOnUi(R.string.ai_preset_stale); return
        }
        val updated = expected?.copy(name = name, baseUrl = baseUrl, apiKey = apiKey,
            headers = headers, apiMode = apiMode, promptCache = promptCache)
            ?: AiProviderConfig(name = name, baseUrl = baseUrl, apiKey = apiKey,
                headers = headers, apiMode = apiMode, promptCache = promptCache)
        val key = providerPresetEndpointKey(updated.baseUrl, updated.apiMode)
        fun matchingAccounts() = AppConfig.aiProviderList.filter {
            it.id != updated.id && key != null && providerPresetEndpointKey(it.baseUrl, it.apiMode) == key
        }
        fun duplicates(accounts: List<AiProviderConfig>): Boolean {
            if (accounts.any { it.apiKey.trim() == updated.apiKey && it.headers.orEmpty().trim() == updated.headers.orEmpty().trim() }) {
                toastOnUi(R.string.ai_preset_duplicate)
                return true
            }
            if (accounts.any { it.name.trim().equals(updated.name, ignoreCase = true) }) {
                toastOnUi(R.string.ai_preset_account_name_required)
                return true
            }
            return false
        }
        fun commit(expectedAccounts: List<AiProviderConfig>? = null) {
            if (isFinishing || isDestroyed || loadedProvider != expected || !draftMatches(updated)) {
                toastOnUi(R.string.ai_preset_stale); return
            }
            if (expected == null) {
                val accounts = matchingAccounts()
                if (duplicates(accounts)) return
                // A changed endpoint-account set requires another explicit review.
                if (accounts != expectedAccounts.orEmpty()) {
                    toastOnUi(R.string.ai_preset_stale); return
                }
            }
            if (!AppConfig.saveAiProviderExact(expected, updated,
                    if (expected == null) expectedAccounts.orEmpty() else null)) {
                toastOnUi(R.string.ai_preset_save_failed); return
            }
            val saved = AppConfig.aiProviderList.firstOrNull { it.id == updated.id }
            if (saved == null) { toastOnUi(R.string.ai_preset_save_failed); return }
            providerId = saved.id
            loadedProvider = saved
            intent.putExtra(EXTRA_PROVIDER_ID, saved.id)
            // Rebind the normalized persisted record without ever promoting a default.
            apiMode = normalizeApiMode(saved.apiMode)
            bindProvider(saved)
            preset = null
            // Only the already successful save/rebind resets local Back admission.
            resetBackBaseline()
            notifyAiConfigChanged()
            if (showToast) toastOnUi(R.string.ai_provider_saved)
            reloadModels()
        }
        val accounts = if (expected == null) matchingAccounts() else emptyList()
        if (expected == null && duplicates(accounts)) return
        if (expected == null && accounts.isNotEmpty()) {
            showComposeConfirmDialog(
                title = getString(R.string.ai_preset_separate_account_title),
                message = getString(R.string.ai_preset_separate_account_message),
                positiveText = getString(R.string.action_save),
                negativeText = getString(R.string.cancel),
                onPositive = { commit(accounts) }
            )
        } else commit()
    }

    /** A tab click is navigation, not permission to save credentials or start a request. */
    private fun currentSavedProvider(): AiProviderConfig? {
        val saved = loadedProvider
        if (saved == null || providerId == null || !draftMatches(saved)) {
            toastOnUi(R.string.ai_preset_save_before_models)
            return null
        }
        if (currentProvider() != saved) {
            toastOnUi(R.string.ai_preset_stale)
            reloadModels()
            return null
        }
        return saved
    }

    private fun ownsModelScope(scope: AiProviderConfig): Boolean =
        !isFinishing && !isDestroyed && currentTab == TAB_MODEL &&
            providerId == scope.id && loadedProvider == scope && currentProvider() == scope

    private fun currentProvider(): AiProviderConfig? {
        val id = providerId ?: return null
        return AppConfig.aiProviderList.firstOrNull { it.id == id }
    }

    private fun reloadModels() {
        val provider = currentProvider()
        modelScope = provider
        val models = provider?.let { p ->
            AppConfig.aiModelConfigList.filter { it.providerId == p.id }
        }.orEmpty()
        modelSummary = if (provider == null) {
            getString(R.string.ai_current_provider_summary_empty)
        } else {
            "${provider.name} · ${getString(R.string.ai_manage_models_summary, models.size)}"
        }
        modelList = models
    }

    // ── Model CRUD ───────────────────────────────────────────────────────────

    private fun showEditModelDialog(model: AiModelConfig? = null) {
        val provider = currentSavedProvider() ?: return
        showComposeTextInputDialog(
            title = getString(if (model == null) R.string.ai_add_model else R.string.ai_edit_model),
            hint = getString(R.string.ai_model_input_hint),
            initialValue = model?.modelId.orEmpty(),
            onPositive = { saveModel(provider, model, it) }
        )
    }

    private fun saveModel(scope: AiProviderConfig, oldModel: AiModelConfig?, modelId: String) {
        val trimmedModelId = modelId.trim()
        if (trimmedModelId.isEmpty()) return
        if (!ownsModelScope(scope)) {
            toastOnUi(R.string.ai_preset_stale); reloadModels(); return
        }
        if (oldModel == null) {
            when (AppConfig.appendAiModelsExact(scope, listOf(trimmedModelId))) {
                null -> toastOnUi(R.string.ai_preset_stale)
                0 -> toastOnUi(R.string.ai_model_exists)
                else -> { notifyAiConfigChanged(); toastOnUi(R.string.ai_model_added) }
            }
            reloadModels()
            return
        }
        val providerId = scope.id
        val models = AppConfig.aiModelConfigList.toMutableList()
        if (models.firstOrNull { it.id == oldModel.id } != oldModel) {
            toastOnUi(R.string.ai_preset_stale); reloadModels(); return
        }
        val exists = models.any {
            it.providerId == providerId && it.modelId == trimmedModelId && it.id != oldModel.id
        }
        if (exists) {
            toastOnUi(R.string.ai_model_exists)
            return
        }
        val updated = oldModel.copy(providerId = providerId, modelId = trimmedModelId)
        val index = models.indexOfFirst { it.id == updated.id }
        if (index >= 0) models[index] = updated else models.add(updated)
        AppConfig.aiModelConfigList = models
        notifyAiConfigChanged()
        reloadModels()
        toastOnUi(R.string.ai_model_saved)
    }

    private fun showModelActions(model: AiModelConfig) {
        val actions = listOf(
            getString(R.string.ai_set_current),
            getString(R.string.edit),
            getString(R.string.delete)
        )
        showDialogFragment(
            ComposeActionListDialog.create(
                title = model.modelId,
                labels = actions,
                dangerIndices = setOf(2),
                negativeText = getString(R.string.cancel),
                onSelected = { index ->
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
        val impact = AppConfig.aiModelDeletionImpact(setOf(model.id))
        showDialogFragment(
            ComposeConfirmDialog.create(
                title = model.modelId,
                message = getString(R.string.ai_remove_model_confirm) + aiModelDeletionMessage(this, impact),
                positiveText = getString(R.string.delete),
                negativeText = getString(R.string.cancel),
                dangerPositive = true,
                onPositive = {
                    val latest = AppConfig.aiModelConfigList.firstOrNull { it.id == model.id }
                    if (latest == null) {
                        // The target no longer exists; never delete by another row's label.
                        reloadModels()
                    } else if (AppConfig.aiModelDeletionImpact(setOf(model.id)) != impact) {
                        confirmRemoveModel(latest)
                    } else {
                        AppConfig.aiModelConfigList = AppConfig.aiModelConfigList.filterNot { it.id == model.id }
                        notifyAiConfigChanged()
                        reloadModels()
                        toastOnUi(R.string.ai_model_removed)
                    }
                }
            )
        )
    }

    private fun confirmBatchRemoveModels(selected: List<AiModelConfig>, onFinished: () -> Unit) {
        val scope = modelScope
        val plan = if (scope != null && currentTab == TAB_MODEL && providerId == scope.id)
            AppConfig.previewAiModelBatch(scope, selected) else null
        if (plan == null || scope == null) {
            toastOnUi(R.string.ai_batch_stale); reloadModels(); onFinished(); return
        }
        if (plan.blocked) {
            toastOnUi(R.string.ai_batch_reference_blocked); reloadModels(); return
        }
        showDialogFragment(ComposeConfirmDialog.create(
            title = getString(R.string.ai_batch_model_title, plan.modelCount),
            message = getString(R.string.ai_batch_model_message, scope.name,
                selected.joinToString(" · ") { it.modelId }),
            positiveText = getString(R.string.delete),
            negativeText = getString(R.string.cancel),
            dangerPositive = true,
            messageInContent = true,
            onPositive = {
                val result = if (currentTab != TAB_MODEL || providerId != scope.id)
                    AppConfig.AiBatchDeleteResult.STALE else AppConfig.commitAiBatchDelete(plan)
                when (result) {
                    AppConfig.AiBatchDeleteResult.REMOVED -> {
                        notifyAiConfigChanged()
                        toastOnUi(getString(R.string.ai_batch_removed, plan.modelCount))
                    }
                    AppConfig.AiBatchDeleteResult.STALE -> toastOnUi(R.string.ai_batch_stale)
                    AppConfig.AiBatchDeleteResult.REFERENCED -> toastOnUi(R.string.ai_batch_reference_blocked)
                    AppConfig.AiBatchDeleteResult.FAILED -> toastOnUi(R.string.ai_batch_save_failed)
                }
                reloadModels()
                onFinished()
            }
        ))
    }

    // ── Fetch remote models ──────────────────────────────────────────────────

    private fun fetchModels() {
        if (fetchingModels) return
        val provider = currentSavedProvider() ?: return
        if (!ownsModelScope(provider)) return
        if (provider.baseUrl.contains("{WorkspaceId}", ignoreCase = true) ||
            AiProviderPresets.isWorkspaceTemplate(provider.baseUrl)) {
            toastOnUi(R.string.ai_preset_workspace_invalid); return
        }
        if (providerPresetEndpointKey(provider.baseUrl, provider.apiMode) == null) {
            toastOnUi(R.string.ai_preset_url_invalid); return
        }
        fetchingModels = true
        updateBackGuard()
        waitDialog.setText(R.string.loading)
        waitDialog.show()
        lifecycleScope.launch {
            val result = try {
                Result.success(withContext(Dispatchers.IO) { AiChatService.fetchModels(provider) })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            } finally {
                fetchingModels = false
                updateBackGuard()
                waitDialog.dismiss()
            }
            if (!ownsModelScope(provider)) {
                if (!isFinishing && !isDestroyed) { toastOnUi(R.string.ai_preset_stale); reloadModels() }
                return@launch
            }
            val modelIds = result.getOrNull().orEmpty()
            if (modelIds.isNotEmpty()) showFetchedModelSelector(provider, modelIds)
            else showSuggestedModelsOrError(provider, result.isSuccess, result.exceptionOrNull())
        }
    }

    private fun showSuggestedModelsOrError(scope: AiProviderConfig, empty: Boolean, error: Throwable? = null) {
        // The catalog backend constructs AiChatException messages from fixed
        // diagnostic strings/HTTP status, not server response text. Never expose
        // other exception messages, causes, debugLog or configured URL/headers.
        val reason = if (empty) getString(R.string.ai_fetch_models_empty)
            else safeProviderCatalogDetail(error)?.let { getString(R.string.ai_preset_fetch_failed_detail, it) }
                ?: getString(R.string.ai_preset_fetch_failed)
        // Only the exact known endpoint and API mode qualify. Never infer from
        // a user-chosen provider name, and never replace/clear the existing list.
        val known = AiProviderPresets.match(scope.baseUrl)?.takeIf { it.apiMode == scope.apiMode }
        val existing = AppConfig.aiModelConfigList.filter { it.providerId == scope.id }.map { it.modelId }.toSet()
        val examples = known?.suggestedModels.orEmpty().distinct().filterNot { it.isBlank() || it in existing }
        if (examples.isEmpty()) {
            toastOnUi(reason)
            return
        }
        showDialogFragment(AiProviderSuggestedModelsDialog.create(examples, reason) { selected ->
            appendFetchedModels(scope, selected)
        })
    }

    private fun showFetchedModelSelector(scope: AiProviderConfig, modelIds: List<String>) {
        val fetchedModelIds = modelIds.asSequence().map { it.trim() }.filter { it.isNotBlank() }.distinct().toList()
        if (fetchedModelIds.isEmpty()) { showSuggestedModelsOrError(scope, empty = true); return }
        val existingIds = AppConfig.aiModelConfigList.filter { it.providerId == scope.id }.map { it.modelId }.toSet()
        // Retain live fetch search, single add, selection and add-all UX.
        showDialogFragment(ComposeFetchedModelDialog.create(
            modelIds = fetchedModelIds,
            existingIds = existingIds,
            onAddSingle = { appendFetchedModels(scope, listOf(it)) },
            onAddSelected = { appendFetchedModels(scope, it) },
            onAddAll = { appendFetchedModels(scope, it) }
        ))
    }

    private fun appendFetchedModels(scope: AiProviderConfig, modelIds: List<String>) {
        if (!ownsModelScope(scope)) {
            if (!isFinishing && !isDestroyed) { toastOnUi(R.string.ai_preset_stale); reloadModels() }
            return
        }
        when (val count = AppConfig.appendAiModelsExact(scope, modelIds)) {
            null -> toastOnUi(R.string.ai_preset_stale)
            0 -> toastOnUi(R.string.ai_fetch_models_no_new)
            else -> {
                notifyAiConfigChanged()
                toastOnUi(getString(R.string.ai_fetch_models_success, count))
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
        const val EXTRA_PROVIDER_ID = "providerId"
        const val EXTRA_PRESET_ID = "providerPresetId"
        private const val STATE_PROVIDER_ID = "savedProviderId"
        private const val TAB_CONFIG = "config"
        private const val TAB_MODEL = "model"
    }
}


/** Display only the catalog's sanitized fixed diagnostics; discard unexpected
 * content even if a future exception source changes. No raw response/cause. */
internal fun safeProviderCatalogDetail(error: Throwable?): String? =
    (error as? AiChatException)?.message?.trim()?.takeIf { message ->
        message.length in 1..240 && message.none { it.isISOControl() } &&
            !message.contains("://") && !message.contains("authorization", ignoreCase = true) &&
            !message.contains("bearer", ignoreCase = true)
    }
