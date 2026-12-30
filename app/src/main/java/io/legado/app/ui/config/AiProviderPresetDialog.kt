package io.legado.app.ui.config

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.core.os.ConfigurationCompat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.legado.app.R
import io.legado.app.help.ai.AiProviderCategory
import io.legado.app.help.ai.AiProviderEndpoints
import io.legado.app.help.ai.AiProviderPreset
import io.legado.app.help.ai.AiProviderPresets
import io.legado.app.ui.widget.compose.AppChromeSearch
import io.legado.app.ui.widget.compose.AppDialogFrame
import io.legado.app.ui.widget.compose.AppDialogSize
import io.legado.app.ui.widget.compose.ComposeDialogFragment
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import io.legado.app.ui.widget.compose.LegadoMiuixCard
import io.legado.app.ui.widget.compose.LegadoMiuixChoiceRow
import io.legado.app.ui.widget.compose.rememberAppDialogStyle
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import io.legado.app.ui.widget.compose.setLegadoContent
import io.legado.app.ui.widget.compose.toMiuixPalette

/**
 * Compare the exact validated inference route, not a guessed common prefix.
 * A bare versionless provider URL and its actual equivalent /v1 or full
 * endpoint therefore share an identity. Preserve query, region, path, port
 * and API mode. This private identity can contain query values: never show/log it.
 */
internal fun providerPresetEndpointKey(base: String, apiMode: String): Pair<String, String>? =
    try {
        AiProviderEndpoints.chatUrl(base, apiMode) to apiMode
    } catch (_: IllegalArgumentException) {
        null
    }

@StringRes
private fun AiProviderCategory.displayLabel() = when (this) {
    AiProviderCategory.DOMESTIC -> R.string.ai_preset_domestic
    AiProviderCategory.INTERNATIONAL -> R.string.ai_preset_international
    AiProviderCategory.AGGREGATOR -> R.string.ai_preset_aggregator
    AiProviderCategory.LOCAL -> R.string.ai_preset_local
}

internal fun providerPresetLocalizedNote(context: Context, preset: AiProviderPreset): String {
    if (AiProviderPresets.isWorkspaceTemplate(preset.baseUrl)) return context.getString(R.string.ai_preset_workspace_note)
    if (preset.category == AiProviderCategory.LOCAL) return context.getString(R.string.ai_preset_local_note)
    if (preset.id == "claude") return context.getString(R.string.ai_preset_claude_note)
    if (preset.id == "gemini") return context.getString(R.string.ai_preset_gemini_note)
    return if (ConfigurationCompat.getLocales(context.resources.configuration)[0]?.language == "zh" && preset.note.isNotBlank())
        preset.note
    else context.getString(R.string.ai_preset_endpoint_note)
}

/** Only a preset ID/custom marker passes back. Never put endpoints, key material
 * or model mutations in arguments/results; parent opens the editable draft. */
class AiProviderPresetDialog : ComposeDialogFragment() {
    override val dialogSize: AppDialogSize = AppDialogSize.Management
    private var delivered = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setLegadoContent {
                AiProviderPresetSelector(
                    configuredIds = remember { arguments?.getStringArrayList(ARG_CONFIGURED).orEmpty().toSet() },
                    onChoose = { id ->
                        // A stale/double click must not launch another edit Activity.
                        if (!delivered && isAdded && !parentFragmentManager.isStateSaved && claimTerminalAction()) {
                            delivered = true
                            parentFragmentManager.setFragmentResult(RESULT_KEY, Bundle().apply {
                                putString(RESULT_PRESET, id)
                                putString(RESULT_OWNER, arguments?.getString(ARG_OWNER))
                            })
                            dismissAllowingStateLoss()
                        }
                    },
                    onCancel = { dismissAllowingStateLoss() }
                )
            }
        }

    companion object {
        const val TAG = "AiProviderPresetDialog"
        const val RESULT_KEY = "aiProviderPresetResult"
        const val RESULT_PRESET = "presetId"
        internal const val RESULT_OWNER = "presetOwner"
        private const val ARG_OWNER = "presetOwner"
        const val CUSTOM = "custom"
        private const val ARG_CONFIGURED = "configuredPresetIds"

        fun create(configuredIds: Set<String>, owner: String? = null) = AiProviderPresetDialog().apply {
            arguments = Bundle().apply { putStringArrayList(ARG_CONFIGURED, ArrayList(configuredIds)); putString(ARG_OWNER, owner) }
        }
    }
}

@Composable
private fun AiProviderPresetSelector(
    configuredIds: Set<String>,
    onChoose: (String) -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    val style = rememberAppDialogStyle()
    val palette = rememberAppManagementPalette()
    var query by rememberSaveable { mutableStateOf("") }
    val needle = query.trim()
    val visible = AiProviderPresets.all.filter { preset ->
        needle.isBlank() || listOf(preset.name, preset.id, preset.baseUrl,
            context.getString(preset.category.displayLabel()), providerPresetLocalizedNote(context, preset))
            .plus(preset.suggestedModels).any { it.contains(needle, ignoreCase = true) }
    }
    AppDialogFrame(
        title = stringResource(R.string.ai_preset_picker_title),
        message = stringResource(R.string.ai_preset_picker_description),
        scrollContent = false,
        modifier = Modifier.testTag("ai-provider-preset-picker"),
        content = {
            AppChromeSearch(query, stringResource(R.string.ai_preset_search), palette, { query = it },
                Modifier.testTag("ai-provider-preset-search"))
            Spacer(Modifier.height(8.dp))
            // Custom is always available even when filtering, not an external preset.
            LegadoMiuixCard(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .testTag("ai-provider-preset-custom").clickable { onChoose(AiProviderPresetDialog.CUSTOM) },
                color = style.fieldSurface, contentColor = style.primaryText,
                cornerRadius = style.actionRadius, insidePadding = PaddingValues(12.dp)
            ) {
                Text(stringResource(R.string.ai_preset_custom), fontWeight = FontWeight.SemiBold, color = style.primaryText)
                Text(stringResource(R.string.ai_preset_custom_summary), color = style.secondaryText,
                    style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 338.dp).testTag("ai-provider-preset-list"),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (visible.isEmpty()) item {
                    Text(stringResource(R.string.ai_preset_no_matches), color = style.secondaryText,
                        modifier = Modifier.padding(vertical = 12.dp))
                }
                AiProviderCategory.entries.forEach { category ->
                    val group = visible.filter { it.category == category }
                    if (group.isNotEmpty()) {
                        item(key = "category:${category.name}") {
                            Text(stringResource(category.displayLabel()), color = style.secondaryText,
                                style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(top = 4.dp, start = 4.dp).semantics { heading() }.testTag("ai-provider-preset-category:${category.name}"))
                        }
                        items(group, key = { it.id }) { preset ->
                            val configured = preset.id in configuredIds
                            LegadoMiuixCard(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .testTag("ai-provider-preset:${preset.id}")
                                    .clickable { onChoose(preset.id) },
                                color = style.fieldSurface, contentColor = style.primaryText,
                                cornerRadius = style.actionRadius, insidePadding = PaddingValues(12.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(preset.name, color = style.primaryText, fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(stringResource(if (configured) R.string.ai_preset_configured else R.string.ai_preset_choose),
                                        color = if (configured) style.secondaryText else style.accent,
                                        style = MaterialTheme.typography.labelMedium)
                                }
                                Text(preset.baseUrl, color = style.secondaryText, style = MaterialTheme.typography.bodySmall,
                                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                                if (preset.suggestedModels.isNotEmpty()) Text(
                                    stringResource(R.string.ai_preset_example_label, preset.suggestedModels.take(2).joinToString(" · ")),
                                    color = style.secondaryText, style = MaterialTheme.typography.bodySmall, maxLines = 2,
                                    overflow = TextOverflow.Ellipsis)
                                val note = providerPresetLocalizedNote(context, preset)
                                Text(note, color = style.secondaryText, style = MaterialTheme.typography.bodySmall,
                                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
        actions = {
            LegadoMiuixActionButton(text = stringResource(R.string.cancel), palette = style.toMiuixPalette(),
                onClick = onCancel, modifier = Modifier.fillMaxWidth())
        }
    )
}

@Composable
internal fun AiProviderPresetHint(preset: AiProviderPreset) {
    val context = LocalContext.current
    val style = rememberAppDialogStyle()
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
        .testTag("ai-provider-preset-draft-hint")) {
        Text(stringResource(R.string.ai_preset_draft, preset.name), color = style.primaryText,
            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        Text(providerPresetLocalizedNote(context, preset), color = style.secondaryText,
            style = MaterialTheme.typography.bodySmall)
    }
}

/** A distinct source-labelled list shown only after a live fetch failed/returned
 * no IDs on the same provider. No suggested ID is imported by default. */
class AiProviderSuggestedModelsDialog : ComposeDialogFragment() {
    override val dialogSize: AppDialogSize = AppDialogSize.Management
    private var onAdd: ((List<String>) -> Unit)? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setLegadoContent {
                LaunchedEffect(onAdd == null) { if (onAdd == null) dismissAllowingStateLoss() }
                val style = rememberAppDialogStyle()
                val palette = style.toMiuixPalette()
                val models = remember { arguments?.getStringArrayList(ARG_MODELS).orEmpty() }
                val reason = remember { arguments?.getString(ARG_REASON).orEmpty() }
                var selected by remember { mutableStateOf(setOf<String>()) }
                AppDialogFrame(
                    title = stringResource(R.string.ai_preset_suggestions_title),
                    message = stringResource(R.string.ai_preset_suggestions_warning, reason),
                    scrollContent = false,
                    modifier = Modifier.testTag("ai-provider-suggested-models"),
                    content = {
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 340.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(models, key = { it }) { id ->
                                LegadoMiuixChoiceRow(text = id, selected = id in selected,
                                    showSelectedMark = true, palette = palette, minHeight = 48.dp,
                                    onClick = { selected = if (id in selected) selected - id else selected + id })
                            }
                        }
                    },
                    actions = {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            LegadoMiuixActionButton(stringResource(R.string.cancel), palette,
                                onClick = { dismissAllowingStateLoss() }, modifier = Modifier.weight(1f))
                            if (selected.isNotEmpty()) {
                                LegadoMiuixActionButton(stringResource(R.string.ai_preset_add_examples, selected.size), palette,
                                    onClick = {
                                        val callback = onAdd ?: return@LegadoMiuixActionButton
                                        if (!claimTerminalAction()) return@LegadoMiuixActionButton
                                        onAdd = null
                                        dismissAllowingStateLoss()
                                        callback(models.filter { it in selected })
                                    }, modifier = Modifier.weight(1f), primary = true)
                            } else {
                                Text(stringResource(R.string.ai_preset_select_examples), color = style.secondaryText,
                                    modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                )
            }
        }

    companion object {
        private const val ARG_MODELS = "modelIds"
        private const val ARG_REASON = "safeCatalogReason"
        fun create(modelIds: List<String>, safeReason: String, onAdd: (List<String>) -> Unit) = AiProviderSuggestedModelsDialog().apply {
            // Only the already-guarded fixed catalog diagnostic or localized
            // reason reaches arguments; never save a Throwable/debugLog/URL.
            arguments = Bundle().apply {
                putStringArrayList(ARG_MODELS, ArrayList(modelIds))
                putString(ARG_REASON, safeReason)
            }
            this.onAdd = onAdd
        }
    }
}
