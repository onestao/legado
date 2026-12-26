package io.legado.app.ui.config

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import io.legado.app.ui.widget.compose.AppChromeTopBar
import io.legado.app.ui.widget.compose.AppChromeIconAction
import io.legado.app.ui.widget.compose.AppChromeSearch
import io.legado.app.ui.widget.compose.LegadoComposeTheme

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.compose.foundation.clickable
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
import io.legado.app.ui.widget.compose.showComposeConfirmDialog
import io.legado.app.ui.widget.compose.showComposeChoiceListDialog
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

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        supportFragmentManager.setFragmentResultListener(AiProviderPresetDialog.RESULT_KEY, this) { _, result ->
            val id = result.getString(AiProviderPresetDialog.RESULT_PRESET) ?: return@setFragmentResultListener
            if (isFinishing || isDestroyed) return@setFragmentResultListener
            if (id == AiProviderPresetDialog.CUSTOM) openEdit(null)
            else AiProviderPresets.find(id)?.let { openEdit(null, it.id) }
        }
        binding.composeRoot.setViewCompositionStrategy(
            ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
        )
        binding.composeRoot.setContent {
            AiProviderManageScreen(
                providers = providersState,
                modelCounts = modelCountsState,
                currentProviderId = currentProviderIdState,
                onBack = { finish() },
                onAdd = ::openPresetPicker,
                onOpenProvider = { openEdit(it) },
                onBatchDelete = ::confirmBatchRemoveProviders,
                onReorder = ::saveOrder,
                providerActions = ::providerActions
            )
        }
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
        if (supportFragmentManager.isStateSaved ||
            supportFragmentManager.findFragmentByTag(AiProviderPresetDialog.TAG) != null) return
        val current = AppConfig.aiProviderList
        val configured = AiProviderPresets.all.filter { preset ->
            val key = providerPresetEndpointKey(preset.baseUrl, preset.apiMode)
            key != null && !AiProviderPresets.isWorkspaceTemplate(preset.baseUrl) &&
                current.any { providerPresetEndpointKey(it.baseUrl, it.apiMode) == key }
        }.map { it.id }.toSet()
        // Install the dialog immediately so rapid repeated Add taps cannot create
        // two pending selectors. No persistent state or network work occurs here.
        AiProviderPresetDialog.create(configured).showNow(supportFragmentManager, AiProviderPresetDialog.TAG)
    }

    private fun openEdit(provider: AiProviderConfig?, presetId: String? = null) {
        startActivity(Intent(this, AiProviderEditActivity::class.java).apply {
            provider?.id?.let { putExtra(AiProviderEditActivity.EXTRA_PROVIDER_ID, it) }
            if (provider == null && presetId != null) putExtra(AiProviderEditActivity.EXTRA_PRESET_ID, presetId)
        })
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
        val current = AppConfig.aiProviderList.firstOrNull { it.id == provider.id } ?: return
        val models = AppConfig.aiModelConfigList.filter { it.providerId == current.id }
        if (models.isEmpty() || current.baseUrl.isBlank()) {
            toastOnUi(R.string.ai_no_models)
            openEdit(current)
            return
        }
        fun choose(modelId: String) {
            if (AppConfig.setDefaultAiProvider(current.id, modelId)) {
                notifyAiConfigChanged()
                reload()
            }
        }
        if (models.size == 1) choose(models.single().id)
        else showComposeChoiceListDialog(
            title = getString(R.string.ai_set_default_provider),
            labels = models.map { it.modelId },
            selectedIndex = models.indexOfFirst { it.id == AppConfig.aiCurrentModelId }
        ) { index -> models.getOrNull(index)?.let { choose(it.id) } }
    }

    private fun providerActions(provider: AiProviderConfig, canReorder: Boolean): List<AppManagementMenuAction> {
        val ids = providersState.map { it.id }
        val index = ids.indexOf(provider.id)
        return buildList {
            add(AppManagementMenuAction(getString(R.string.ai_set_default_provider), checked = provider.id == currentProviderIdState) { chooseDefaultProvider(provider) })
            if (canReorder) {
                add(AppManagementMenuAction(getString(R.string.move_up), enabled = index > 0,
                    onClick = { moveProvider(provider.id, -1) }))
                add(AppManagementMenuAction(getString(R.string.move_down), enabled = index in 0 until ids.lastIndex,
                    onClick = { moveProvider(provider.id, 1) }))
            }
            add(AppManagementMenuAction(getString(R.string.edit)) { openEdit(provider) })
            add(AppManagementMenuAction(text = getString(R.string.delete), danger = true,
                onClick = { confirmRemoveProvider(provider) }))
        }
    }

    private fun providerName(provider: AiProviderConfig): String {
        return provider.name.ifBlank {
            provider.baseUrl.ifBlank { getString(R.string.ai_provider) }
        }
    }

    private fun confirmRemoveProvider(provider: AiProviderConfig) {
        val removedIds = AppConfig.aiModelConfigList.filter { it.providerId == provider.id }.map { it.id }.toSet()
        val impact = AppConfig.aiModelDeletionImpact(removedIds)
        val relatedModelCount = removedIds.size
        showComposeConfirmDialog(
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
                val latest = AppConfig.aiProviderList.firstOrNull { it.id == provider.id } ?: return@showComposeConfirmDialog
                val latestIds = AppConfig.aiModelConfigList.filter { it.providerId == provider.id }.map { it.id }.toSet()
                if (latestIds != removedIds || AppConfig.aiModelDeletionImpact(latestIds) != impact) {
                    confirmRemoveProvider(latest)
                    return@showComposeConfirmDialog
                }
                AppConfig.aiProviderList = AppConfig.aiProviderList.filterNot { it.id == provider.id }
                notifyAiConfigChanged()
                reload()
                toastOnUi(R.string.ai_provider_removed)
            }
        )
    }

    private fun confirmBatchRemoveProviders(selected: List<AiProviderConfig>, onFinished: () -> Unit) {
        val plan = AppConfig.previewAiProviderBatch(selected)
        if (plan == null) {
            toastOnUi(R.string.ai_batch_stale); reload(); onFinished(); return
        }
        if (plan.blocked) {
            toastOnUi(R.string.ai_batch_reference_blocked); reload(); return
        }
        showComposeConfirmDialog(
            title = getString(R.string.ai_batch_provider_title, plan.providerCount),
            message = getString(R.string.ai_batch_provider_message,
                selected.joinToString(" · ") { it.name }, plan.modelCount),
            positiveText = getString(R.string.delete),
            negativeText = getString(R.string.cancel),
            dangerPositive = true,
            messageInContent = true,
            onPositive = {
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
        )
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
    var selectedProviders by remember { mutableStateOf<List<AiProviderConfig>>(emptyList()) }
    val selectionMode = selectedProviders.isNotEmpty()
    fun clearSelection() { selectedProviders = emptyList() }
    fun toggle(provider: AiProviderConfig) {
        selectedProviders = if (selectedProviders.any { it.id == provider.id })
            selectedProviders.filterNot { it.id == provider.id } else selectedProviders + provider
    }
    AppChromeBackHandler(enabled = selectionMode) { clearSelection() }
    LaunchedEffect(providers) {
        if (selectedProviders.any { it !in providers }) clearSelection()
    }
    val allowReorder = !selectionMode && query.isBlank() && providers.size > 1
    val originalIds = providers.map { it.id }
    var orderedProviders by remember { mutableStateOf(providers) }
    LaunchedEffect(providers, allowReorder) { orderedProviders = providers }
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        if (allowReorder && from.index in orderedProviders.indices && to.index in orderedProviders.indices) {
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
                AppChromeSearch(query, "搜索名称 / 服务地址", palette, { query = it },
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
                        selectedProviders = (selectedProviders + filtered).distinctBy { it.id }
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
