package io.legado.app.ui.book.read.config

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.widget.EditText
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ThemeConfig
import io.legado.app.ui.widget.compose.*

/** Native themed shell. The professional code and ordinary native editors are
 * stable AndroidView children; composing/changing theme never assigns their text. */
@Composable
internal fun ParagraphRuleEditScreen(
    ready: Boolean,
    loading: Boolean,
    saving: Boolean,
    cookie: Boolean,
    loadFailed: Boolean,
    onMount: (Context, ParagraphEditField) -> EditText,
    onRelease: (ParagraphEditField, EditText) -> Unit,
    onCookie: (Boolean) -> Unit,
    onExpand: () -> Unit,
    onSave: () -> Unit,
    onDebug: () -> Unit,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onHelp: () -> Unit,
    onBack: () -> Unit,
    onRetry: () -> Unit
) {
    val title = stringResource(R.string.paragraph_rule_edit)
    val debugLabel = stringResource(R.string.debug)
    val copyLabel = stringResource(R.string.copy_rule)
    val pasteLabel = stringResource(R.string.paste_rule)
    val helpLabel = stringResource(R.string.help)
    val expandLabel = stringResource(R.string.edit_content)
    val saveLabel = stringResource(R.string.action_save)
    val moreLabel = stringResource(R.string.more)
    val actions = buildList {
        if (ready) {
            add(AppManagementAction(expandLabel, R.drawable.ic_code, onClick = onExpand))
            add(AppManagementAction(saveLabel, R.drawable.ic_save, primary = true, onClick = onSave))
        }
        add(AppManagementAction(moreLabel, R.drawable.ic_more_vert, menuActions = {
            buildList {
                if (ready) {
                    add(AppManagementMenuAction(debugLabel, onClick = onDebug))
                    add(AppManagementMenuAction(copyLabel, onClick = onCopy))
                    add(AppManagementMenuAction(pasteLabel, onClick = onPaste))
                }
                add(AppManagementMenuAction(helpLabel, onClick = onHelp))
            }
        }))
    }
    AppManagementScaffold(title, 0, 0, onBack = onBack, topActions = actions) { palette ->
        val style = rememberAppDialogStyle()
        val context = LocalContext.current
        val density = LocalDensity.current
        val padding = with(density) { 10.dp.roundToPx() }
        val radius = with(density) { style.actionRadius.toPx() }
        val stroke = with(density) { 1.dp.roundToPx().coerceAtLeast(1) }
        val page = if (!AppConfig.isEInkMode && ThemeConfig.hasUsableBgImage(context)) Color.Transparent else palette.settings.page
        Column(
            Modifier.fillMaxSize().background(page)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .imePadding().verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (loading || saving) {
                Text(stringResource(R.string.data_loading), Modifier.testTag("paragraph-editor-loading"), color = style.secondaryText)
            }
            if (loadFailed) {
                LegadoMiuixActionButton(
                    stringResource(R.string.load_error_retry), style.toMiuixPalette(), onRetry,
                    modifier = Modifier.fillMaxWidth().testTag("paragraph-editor-retry")
                )
            }
            AppNativeSectionSurface(palette.settings) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ParagraphNativeField(ParagraphEditField.NAME, ready, style, padding, radius, stroke, onMount, onRelease)
                    ParagraphNativeField(ParagraphEditField.LOGIN_URL, ready, style, padding, radius, stroke, onMount, onRelease)
                    ParagraphNativeField(ParagraphEditField.LOGIN_UI, ready, style, padding, radius, stroke, onMount, onRelease)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.auto_save_cookie), Modifier.weight(1f), color = style.primaryText)
                        LegadoMiuixSwitch(cookie, onCookie, style.toMiuixPalette(),
                            modifier = Modifier.testTag("paragraph-editor-cookie"), enabled = ready)
                    }
                    ParagraphNativeField(ParagraphEditField.TIMEOUT, ready, style, padding, radius, stroke, onMount, onRelease)
                }
            }
            AppNativeSectionSurface(palette.settings) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ParagraphNativeField(ParagraphEditField.SCRIPT, ready, style, padding, radius, stroke, onMount, onRelease)
                    ParagraphNativeField(ParagraphEditField.LIBRARY, ready, style, padding, radius, stroke, onMount, onRelease)
                }
            }
        }
    }
}

@Composable
private fun ParagraphNativeField(
    field: ParagraphEditField,
    ready: Boolean,
    style: AppDialogStyle,
    padding: Int,
    radius: Float,
    stroke: Int,
    onMount: (Context, ParagraphEditField) -> EditText,
    onRelease: (ParagraphEditField, EditText) -> Unit
) {
    val label = field.labelRes?.let { stringResource(it) } ?: "jsLib"
    Text(label, color = style.secondaryText, style = MaterialTheme.typography.labelLarge)
    val chrome = remember(style.primaryText, style.secondaryText, style.fieldSurface, style.stroke,
        padding, radius, stroke) { Any() }
    AndroidView(
        factory = { onMount(it, field) },
        modifier = Modifier.fillMaxWidth().testTag("paragraph-editor-${field.name.lowercase()}"),
        onRelease = { onRelease(field, it) },
        update = { view ->
            if (view.isEnabled != ready) view.isEnabled = ready
            // The field chrome may change with the engine/theme; never assign text
            // or selection here, preserving IME composing spans and native undo.
            if (view.tag !== chrome) {
                view.tag = chrome
                view.setTextColor(style.primaryText.toArgb())
                view.setHintTextColor(style.secondaryText.toArgb())
                view.background = GradientDrawable().apply {
                    cornerRadius = radius
                    setColor(style.fieldSurface.toArgb())
                    setStroke(stroke, style.stroke.toArgb())
                }
                view.setPadding(padding, padding, padding, padding)
            }
        }
    )
}
