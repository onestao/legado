package io.legado.app.ui.book.read.config

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.legado.app.R
import io.legado.app.help.book.highlight.HighlightRule
import io.legado.app.help.book.highlight.HighlightRules
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ThemeConfig
import io.legado.app.help.reader.ReaderAssets
import io.legado.app.ui.widget.compose.*
import java.io.ByteArrayInputStream
import top.yukonga.miuix.kmp.basic.TextField as MiuixTextField

/** The Activity owns the unsaved model; a single preview WebView belongs to this composition. */
@Composable
internal fun HighlightRuleEditScreen(
    rule: HighlightRule, sample: String, ready: Boolean, html: String?,
    typeLabel: String, colorLabel: String, fontLabel: String, imageLabel: String,
    onChange: (HighlightRule) -> Unit, onSampleChange: (String) -> Unit,
    onType: () -> Unit, onColor: () -> Unit, onFont: () -> Unit, onImage: () -> Unit,
    onPreview: () -> Unit, onSave: () -> Unit, onBack: () -> Unit
) {
    val title = stringResource(R.string.highlight_rule_edit)
    AppManagementScaffold(title = title, selectedCount = 0, totalCount = 0,
        onBack = onBack,
        topActions = if (ready) listOf(AppManagementAction(
            stringResource(R.string.action_save), R.drawable.ic_save, primary = true, onClick = onSave
        )) else emptyList()
    ) { palette ->
        val context = LocalContext.current
        val style = rememberAppDialogStyle()
        val page = if (!AppConfig.isEInkMode && ThemeConfig.hasUsableBgImage(context))
            Color.Transparent else palette.settings.page
        Column(Modifier.fillMaxSize().background(page).verticalScroll(rememberScrollState())
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .imePadding().padding(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AppNativeSectionSurface(palette.settings) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HighlightEditField(rule.name, R.string.name, 512, 1, ready, style, "highlight-name") { onChange(rule.copy(name = it)) }
                    HighlightEditField(rule.groupName, R.string.highlight_rule_group, 512, 1, ready, style, "highlight-group") { onChange(rule.copy(groupName = it)) }
                    HighlightEditField(rule.keyword, R.string.highlight_rule_keyword, 16384, 6, ready, style, "highlight-keyword") { onChange(rule.copy(keyword = it)) }
                    HighlightEditSwitch(R.string.enable, rule.enabled, ready, style) { onChange(rule.copy(enabled = it)) }
                }
            }
            AppNativeSectionSurface(palette.settings) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Text(stringResource(R.string.highlight_rule_scope), color = style.primaryText,
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    HighlightEditSwitch(R.string.highlight_rule_global, rule.global, ready, style) { onChange(rule.copy(global = it)) }
                    HighlightEditSwitch(R.string.highlight_rule_title, rule.titleOnly, ready, style) { onChange(rule.copy(titleOnly = it)) }
                    HighlightEditSwitch(R.string.highlight_rule_styled, rule.applyToStyledBooks, ready, style) { onChange(rule.copy(applyToStyledBooks = it)) }
                    HorizontalDivider(color = style.stroke)
                    HighlightEditSwitch(R.string.highlight_rule_regex, rule.isRegex, ready, style) { onChange(rule.copy(isRegex = it)) }
                    HighlightEditSwitch(R.string.highlight_rule_multiline, rule.isMultiline, ready, style) { onChange(rule.copy(isMultiline = it)) }
                }
            }
            AppNativeSectionSurface(palette.settings) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    HighlightEditChoice(R.string.highlight_rule_type, typeLabel, ready, style, onType)
                    HighlightEditChoice(R.string.highlight_rule_color, colorLabel, ready, style, onColor)
                    HighlightEditChoice(R.string.reader_assets_font_label, fontLabel, ready, style, onFont)
                    HighlightEditChoice(R.string.reader_assets_background_label, imageLabel, ready, style, onImage)
                    Spacer(Modifier.height(8.dp))
                    HighlightEditField(rule.styleCssText, R.string.highlight_rule_css, 32768, 14, ready, style, "highlight-css") {
                        onChange(rule.copy(styleCssText = it))
                    }
                }
            }
            AppNativeSectionSurface(palette.settings) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HighlightEditField(sample, R.string.highlight_rule_sample, 4096, 5, ready, style, "highlight-sample", onSampleChange)
                    if (ready) LegadoMiuixActionButton(
                        stringResource(R.string.highlight_rule_preview), style.toMiuixPalette(), onPreview,
                        modifier = Modifier.fillMaxWidth(), minHeight = 48.dp
                    )
                    AndroidView(
                        factory = { previewContext ->
                            WebView(previewContext).apply {
                                if (android.os.Build.VERSION.SDK_INT >= 26)
                                    importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                                settings.apply {
                                    javaScriptEnabled = false
                                    allowFileAccess = false
                                    allowContentAccess = false
                                    blockNetworkLoads = true
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                                        val resource = runCatching {
                                            if (request.method != "GET" && request.method != "HEAD") null
                                            else if (request.url.host == "highlight-preview.epub.local")
                                                HighlightRules.resource(request.url.path.orEmpty().removePrefix("/"), request.method == "HEAD")
                                            else ReaderAssets.resource(request.url.toString(), request.method == "HEAD")
                                        }.getOrNull()
                                        return resource?.let { WebResourceResponse(it.mimeType, it.encoding, it.statusCode, it.reasonPhrase, it.headers, it.stream) }
                                            ?: WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
                                    }
                                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(240.dp)
                            .clip(RoundedCornerShape(style.actionRadius)).testTag("highlight-preview"),
                        onRelease = { view -> view.stopLoading(); view.destroy() },
                        update = { view ->
                            view.setBackgroundColor(style.fieldSurface.toArgb())
                            if (html != null && view.tag != html) {
                                view.tag = html
                                view.loadDataWithBaseURL("https://highlight-preview.epub.local/", html, "text/html", "UTF-8", null)
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun HighlightEditField(value: String, labelId: Int, limit: Int, lines: Int, enabled: Boolean,
    style: AppDialogStyle, tag: String, onChange: (String) -> Unit) {
    val label = stringResource(labelId)
    val change: (String) -> Unit = { edited -> if (edited.length <= limit) onChange(edited) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        if (appUsesMiuix()) {
            MiuixTextField(value = value, onValueChange = change, enabled = enabled,
                modifier = Modifier.fillMaxWidth().testTag(tag), label = label,
                singleLine = lines == 1, minLines = 1, maxLines = lines,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = lines == 1),
                backgroundColor = style.fieldSurface, labelColor = style.secondaryText,
                borderColor = style.accent, cornerRadius = style.actionRadius,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = style.primaryText))
        } else {
            OutlinedTextField(value = value, onValueChange = change, enabled = enabled,
                modifier = Modifier.fillMaxWidth().testTag(tag), label = { Text(label) },
                singleLine = lines == 1, minLines = 1, maxLines = lines,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = lines == 1),
                shape = RoundedCornerShape(style.actionRadius),
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = style.primaryText),
                colors = OutlinedTextFieldDefaults.colors(focusedTextColor = style.primaryText,
                    unfocusedTextColor = style.primaryText, disabledTextColor = style.secondaryText,
                    focusedContainerColor = style.fieldSurface, unfocusedContainerColor = style.fieldSurface,
                    cursorColor = style.accent, focusedBorderColor = style.accent,
                    unfocusedBorderColor = style.stroke, unfocusedLabelColor = style.secondaryText,
                    focusedLabelColor = style.accent))
        }
        Text("${value.length}/$limit", Modifier.align(Alignment.End), color = style.secondaryText,
            style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun HighlightEditSwitch(label: Int, value: Boolean, enabled: Boolean, style: AppDialogStyle,
    change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(label), Modifier.weight(1f), color = style.primaryText, style = MaterialTheme.typography.bodyMedium)
        LegadoMiuixSwitch(value, change, style.toMiuixPalette(), enabled = enabled)
    }
}

@Composable
private fun HighlightEditChoice(label: Int, value: String, enabled: Boolean, style: AppDialogStyle, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = enabled, role = Role.Button, onClick = action)
        .padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f), color = style.primaryText, style = MaterialTheme.typography.bodyMedium)
        Text(value, Modifier.weight(1f), color = style.secondaryText, style = MaterialTheme.typography.bodyMedium)
        Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_arrow_right), null, tint = style.secondaryText)
    }
}
