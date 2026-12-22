package io.legado.app.ui.book.read.config

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.plugin.InstalledTtsPluginInfo
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.plugin.TtsPluginStatus
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.composeActionRadius
import io.legado.app.lib.theme.composePanelRadius
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.uiTypeface
import io.legado.app.utils.ColorUtils
import io.legado.tts.plugin.api.TtsConfigField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun TtsPluginManageDialog(
    onDismiss: () -> Unit,
    onImportVoicePack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = rememberTtsPluginColors()
    val plugins by TtsPluginManager.pluginsFlow.collectAsState()
    var pendingTrust by remember { mutableStateOf<InstalledTtsPluginInfo?>(null) }
    var busy by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            TtsPluginManager.refreshPlugins()
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(
            LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = FontFamily(context.uiTypeface()))
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp),
                color = colors.page,
                shape = RoundedCornerShape(context.composePanelRadius()),
                border = BorderStroke(1.dp, colors.stroke)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "TTS 插件管理",
                            color = colors.text,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onDismiss) {
                            Text("关闭", color = colors.subText)
                        }
                    }
                    Text(
                        text = "插件 APK 以同进程方式运行，首次启用或证书变化时需手动确认签名指纹。",
                        color = colors.subText,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(top = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PluginActionPill("重新扫描", colors, enabled = !busy) {
                            busy = true
                            statusMessage = ""
                            scope.launch {
                                val list = withContext(Dispatchers.IO) { TtsPluginManager.refreshPlugins() }
                                statusMessage = "已扫描 ${list.size} 个插件"
                                busy = false
                            }
                        }
                        PluginActionPill("导入语音包 (.zip)", colors, enabled = !busy) {
                            onImportVoicePack()
                        }
                    }
                    if (statusMessage.isNotBlank()) {
                        Text(
                            text = statusMessage,
                            color = colors.subText,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 420.dp)
                            .padding(top = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (plugins.isEmpty()) {
                            item {
                                Text(
                                    text = "未检测到已安装的 TTS 插件 APK。\n可安装实现 io.legado.tts.plugin.ACTION_TTS_PLUGIN 的伴生插件，或直接导入 MultiTTS 语音包。",
                                    color = colors.subText,
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                    modifier = Modifier.padding(vertical = 18.dp)
                                )
                            }
                        } else {
                            items(plugins, key = { it.packageName }) { plugin ->
                                PluginCard(
                                    plugin = plugin,
                                    colors = colors,
                                    busy = busy,
                                    onToggle = { checked ->
                                        if (checked) {
                                            pendingTrust = plugin
                                        } else {
                                            busy = true
                                            scope.launch {
                                                withContext(Dispatchers.IO) {
                                                    TtsPluginManager.setPluginEnabled(plugin.packageName, false)
                                                }
                                                busy = false
                                            }
                                        }
                                    },
                                    onRetrust = { pendingTrust = plugin }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    pendingTrust?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!busy) pendingTrust = null },
            title = { Text("确认信任插件：${target.displayName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("包名：${target.packageName}", fontSize = 12.sp)
                    Text("版本：${target.versionName} (${target.versionCode}) · API v${target.apiVersion}", fontSize = 12.sp)
                    Text("签名 SHA-256：", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        target.certSha256.ifBlank { "(无法读取签名)" },
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        "启用后，该插件的 DEX 与原生库将在 Legado 进程内加载运行。仅在确认插件来源可信时启用。",
                        fontSize = 12.sp,
                        color = colors.subText
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && target.certSha256.isNotBlank(),
                    onClick = {
                        busy = true
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                TtsPluginManager.setPluginEnabled(target.packageName, true)
                            }
                            busy = false
                            pendingTrust = null
                        }
                    }
                ) {
                    Text("信任并启用", color = colors.accent)
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { pendingTrust = null }) {
                    Text("取消", color = colors.subText)
                }
            }
        )
    }
}

@Composable
internal fun TtsPluginEngineConfigDialog(
    engineCode: String,
    engineTitle: String,
    fields: List<TtsConfigField>,
    onDismiss: () -> Unit,
    onSaved: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = rememberTtsPluginColors()
    val values = remember(engineCode) {
        val current = TtsPluginManager.getEngineConfig(engineCode)
        mutableStateMapOf<String, String>().apply {
            fields.forEach { field ->
                put(field.key, current[field.key] ?: field.defaultValue)
            }
        }
    }
    var saving by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = { if (!saving) onDismiss() }) {
        CompositionLocalProvider(
            LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = FontFamily(context.uiTypeface()))
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 480.dp),
                color = colors.page,
                shape = RoundedCornerShape(context.composePanelRadius()),
                border = BorderStroke(1.dp, colors.stroke)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "配置 · $engineTitle",
                            color = colors.text,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(enabled = !saving, onClick = onDismiss) {
                            Text("关闭", color = colors.subText)
                        }
                    }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(fields, key = { it.key }) { field ->
                            OutlinedTextField(
                                value = values[field.key].orEmpty(),
                                onValueChange = { values[field.key] = it },
                                label = { Text(field.label + if (field.required) " *" else "") },
                                placeholder = if (field.hint.isNotBlank()) ({ Text(field.hint) }) else null,
                                singleLine = true,
                                visualTransformation = if (field.secret) {
                                    PasswordVisualTransformation()
                                } else {
                                    VisualTransformation.None
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(enabled = !saving, onClick = onDismiss) {
                            Text("取消", color = colors.subText)
                        }
                        TextButton(
                            enabled = !saving,
                            onClick = {
                                saving = true
                                val snapshot = values.toMap()
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        TtsPluginManager.saveEngineConfig(engineCode, snapshot)
                                    }
                                    saving = false
                                    onSaved()
                                }
                            }
                        ) {
                            Text("保存", color = colors.accent)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PluginCard(
    plugin: InstalledTtsPluginInfo,
    colors: TtsPluginColors,
    busy: Boolean,
    onToggle: (Boolean) -> Unit,
    onRetrust: () -> Unit
) {
    val (statusText, statusColor) = when (plugin.status) {
        TtsPluginStatus.LOADED -> "已加载" to colors.accent
        TtsPluginStatus.DISABLED -> "未启用" to colors.subText
        TtsPluginStatus.CERT_MISMATCH -> "证书已变更" to colors.danger
        TtsPluginStatus.API_INCOMPATIBLE -> "API 不兼容" to colors.danger
        TtsPluginStatus.LOAD_ERROR -> "加载失败" to colors.danger
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = colors.card,
        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
        border = BorderStroke(1.dp, if (plugin.status == TtsPluginStatus.LOADED) colors.accent else colors.stroke)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = plugin.displayName,
                        color = colors.text,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${plugin.packageName} · v${plugin.versionName}",
                        color = colors.subText,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(
                    checked = plugin.enabled && plugin.status != TtsPluginStatus.API_INCOMPATIBLE,
                    enabled = !busy && plugin.status != TtsPluginStatus.API_INCOMPATIBLE,
                    onCheckedChange = onToggle
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(statusText, color = statusColor, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Text("API v${plugin.apiVersion}", color = colors.subText, fontSize = 11.sp)
                if (plugin.certSha256.isNotBlank()) {
                    Text(
                        "SHA256:${plugin.certSha256.take(12)}…",
                        color = colors.subText,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
            if (plugin.description.isNotBlank()) {
                Text(plugin.description, color = colors.subText, fontSize = 11.sp)
            }
            if (plugin.loadedEngineCodes.isNotEmpty()) {
                Text(
                    "已提供引擎：${plugin.loadedEngineCodes.joinToString("、")}",
                    color = colors.text,
                    fontSize = 11.sp
                )
            }
            if (plugin.errorMessage.isNotBlank()) {
                Text(plugin.errorMessage, color = colors.danger, fontSize = 11.sp)
            }
            if (plugin.status == TtsPluginStatus.CERT_MISMATCH) {
                TextButton(enabled = !busy, onClick = onRetrust) {
                    Text("重新确认并信任", color = colors.accent, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun PluginActionPill(
    text: String,
    colors: TtsPluginColors,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        color = colors.card,
        shape = RoundedCornerShape(LocalContext.current.composeActionRadius()),
        border = BorderStroke(1.dp, colors.stroke)
    ) {
        Text(
            text = text,
            color = if (enabled) colors.text else colors.subText,
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
        )
    }
}

private data class TtsPluginColors(
    val page: Color,
    val card: Color,
    val text: Color,
    val subText: Color,
    val stroke: Color,
    val accent: Color,
    val danger: Color
)

@Composable
private fun rememberTtsPluginColors(): TtsPluginColors {
    val context = LocalContext.current
    val night = AppConfig.isNightTheme
    val accent = context.accentColor
    return TtsPluginColors(
        page = Color(if (night) 0xff15171b.toInt() else 0xffffffff.toInt()),
        card = Color(if (night) 0xff20242a.toInt() else 0xfff6f7fa.toInt()),
        text = Color(context.primaryTextColor),
        subText = Color(context.secondaryTextColor),
        stroke = Color(if (night) 0x26ffffff else 0x18000000),
        accent = Color(accent),
        danger = Color(ColorUtils.blendColors(0xffff4444.toInt(), accent, 0.08f))
    )
}
