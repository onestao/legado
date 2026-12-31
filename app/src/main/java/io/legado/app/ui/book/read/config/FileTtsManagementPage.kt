package io.legado.app.ui.book.read.config

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.coroutines.delay
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.legado.app.help.readaloud.plugin.file.*
import io.legado.app.ui.widget.compose.AppManagementCard
import io.legado.app.ui.widget.compose.rememberAppManagementPalette

private class FileTtsManagementFormLease(val row: FileTtsManagementRow, val operation: FileTtsManagementOperation)

@Composable
internal fun FileTtsManagementPage(controller: FileTtsManagementController, colors: TtsPluginColors, modifier: Modifier = Modifier) {
    // The actual AndroidX launcher has a rememberSaveable registration UUID.
    // Non-persisted owner AND per-attempt composition keys keep old saved registry
    // results from attaching to a newly created owner or a later request.
    controller.pickerAttempt?.let { attempt ->
        key(controller.pickerRegistrationKey, attempt) {
            val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                controller.selected(attempt, uri?.toString())
            }
            LaunchedEffect(attempt) {
                controller.launchPicker(attempt) {
                    launcher.launch(arrayOf("application/json", "application/zip", "application/octet-stream", "*/*"))
                }
            }
        }
    }
    val pick: (FilePluginId?) -> Unit = { id -> controller.choose(id) }
    var form by remember(controller) { mutableStateOf<FileTtsManagementFormLease?>(null) }
    LaunchedEffect(controller) { controller.refresh() }
    val enabled = !controller.busy && !controller.choosing && controller.pending == null
    LazyColumn(modifier, contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text("文件插件通过网络合成语音，不是离线语音包。仅导入你信任的 JSON 或 .ltp 文件。")
            AudioCompactActions {
                PluginControlButton("导入文件", colors, enabled, primary = true) { pick(null) }
                PluginControlButton("刷新", colors, enabled) { controller.refresh() }
            }
            if (controller.busy) CircularProgressIndicator()
            if (controller.status.isNotEmpty()) Text(controller.status)
        }
        items(controller.records, key = { it.record.pluginId.canonicalKey }) { row ->
            val record = row.record
            AppManagementCard(palette = rememberAppManagementPalette(), drawPanelImage = false, insidePadding = PaddingValues(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(record.pluginId.pluginId, style = MaterialTheme.typography.titleMedium)
                    Text("版本 ${record.version} · " + when(record.status) {
                        FileTtsPluginRecordStatus.ACTIVE -> "已启用"
                        FileTtsPluginRecordStatus.DISABLED -> "已停用"
                        FileTtsPluginRecordStatus.CORRUPTED_DISABLED -> "损坏，已停用"
                    })
                    Text("${record.engineId.canonicalEngineCode} · ${record.speakerCodes.size} 个音色")
                    Text("请求目标：${record.securityGrant.targetOrigin}")
                    Text(if (record.hasConfiguredSecrets) "已设置凭据（不可查看）" else "尚未设置凭据")
                    AudioCompactActions {
                        PluginControlButton("更新文件", colors, enabled) { pick(record.pluginId) }
                        PluginControlButton(if(record.status == FileTtsPluginRecordStatus.ACTIVE) "停用" else "启用", colors,
                            enabled && record.status != FileTtsPluginRecordStatus.CORRUPTED_DISABLED) {
                            if (form == null) form = FileTtsManagementFormLease(row, if(record.status == FileTtsPluginRecordStatus.ACTIVE) FileTtsManagementOperation.DISABLE else FileTtsManagementOperation.ENABLE)
                        }
                        PluginControlButton("回滚", colors, enabled && record.hasPreviousVersion) { if (form == null) form = FileTtsManagementFormLease(row, FileTtsManagementOperation.ROLLBACK) }
                        PluginControlButton("删除", colors, enabled, danger = true) { if (form == null) form = FileTtsManagementFormLease(row, FileTtsManagementOperation.DELETE) }
                    }
                    AudioCompactActions {
                        PluginControlButton("普通配置", colors, enabled && row.configKeys.isNotEmpty() && record.status != FileTtsPluginRecordStatus.CORRUPTED_DISABLED) { if (form == null) form = FileTtsManagementFormLease(row, FileTtsManagementOperation.REPLACE_CONFIG) }
                        PluginControlButton("替换凭据", colors, enabled && record.securityGrant.secretKeys.isNotEmpty() && record.status != FileTtsPluginRecordStatus.CORRUPTED_DISABLED) { if (form == null) form = FileTtsManagementFormLease(row, FileTtsManagementOperation.REPLACE_SECRETS) }
                        PluginControlButton("清空凭据", colors, enabled && record.hasConfiguredSecrets && record.status != FileTtsPluginRecordStatus.CORRUPTED_DISABLED, danger = true) { if (form == null) form = FileTtsManagementFormLease(row, FileTtsManagementOperation.CLEAR_SECRETS) }
                    }
                }
            }
        }
    }
    controller.pending?.let { receipt ->
        val report = receipt.report
        val previousGrant = controller.records.firstOrNull { row ->
            val old = row.record
            old.pluginId == report.pluginId &&
                old.generation == report.expectedGeneration &&
                old.contentSha256 == report.currentContentSha256 &&
                old.version == report.currentVersion &&
                old.status == report.expectedStatus
        }?.record
        var authorized by remember(receipt) { mutableStateOf(false) }
        var expired by remember(receipt) { mutableStateOf(System.currentTimeMillis() >= receipt.expiresAtMs) }
        LaunchedEffect(receipt) {
            delay((receipt.expiresAtMs-System.currentTimeMillis()).coerceAtLeast(0L))
            expired = true
        }
        AlertDialog(onDismissRequest = { controller.cancel(receipt) }, title = { Text("核对文件插件") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${report.pluginId.pluginId} · ${report.engineId.canonicalEngineCode}")
                    Text("版本：${report.currentVersion ?: "未安装"} → ${report.version}")
                    Text("内容 SHA-256：${report.currentContentSha256?.take(12) ?: "无"} → ${report.contentSha256.take(12)}")
                    if (previousGrant != null) {
                        Text("原请求目标：${previousGrant.securityGrant.targetOrigin}")
                        Text("原允许访问：${previousGrant.securityGrant.allowedOrigins.sorted().joinToString("、")}")
                        previousGrant.securityGrant.secretHeaderBindings.forEach { (field, headers) -> Text("原凭据绑定：$field → ${headers.sorted().joinToString("、")}") }
                    } else if (report.hasExistingPlugin) {
                        Text("原授权记录已变化或无法核实。请取消预检并刷新后核对。")
                    }
                    Text("变更：" + when(report.kind) {
                        FileTtsPreflightKind.FIRST_INSTALL -> "首次安装"
                        FileTtsPreflightKind.COMPATIBLE_UPDATE -> "更新"
                        FileTtsPreflightKind.SAME_VERSION_CONTENT_UPDATE -> "同版本内容变更"
                        FileTtsPreflightKind.NO_OP_SAME_CONTENT -> "内容相同"
                        FileTtsPreflightKind.REAUTH_REQUIRED -> "需重新授权"
                        else -> "身份或来源冲突"
                    })
                    Text("请求目标：${report.securityGrant.targetOrigin}")
                    Text("允许访问：${report.securityGrant.allowedOrigins.sorted().joinToString("、")}")
                    Text("凭据字段：${report.securityGrant.secretKeys.sorted().joinToString("、").ifEmpty{"无"}}")
                    report.securityGrant.secretHeaderBindings.forEach { (key,headers) -> Text("$key → ${headers.sorted().joinToString("、")}") }
                    Text("新增音色：${report.addedSpeakers.sorted().joinToString("、").ifEmpty{"无"}}")
                    Text("移除音色：${report.removedSpeakers.sorted().joinToString("、").ifEmpty{"无"}}")
                    Text("新增配置：${report.addedConfigKeys.sorted().joinToString("、").ifEmpty{"无"}}")
                    Text("移除配置：${report.removedConfigKeys.sorted().joinToString("、").ifEmpty{"无"}}")
                    if (report.requiresExplicitReauth) {
                        Text("此次授权范围变化，确认前请重新核对：")
                        report.reauthReasons.forEach { reason -> Text(when(reason) {
                            FileTtsReauthReason.ALLOWED_TARGETS_EXPANDED -> "扩大网络访问范围"
                            FileTtsReauthReason.TARGET_ORIGIN_CHANGED -> "更改请求目标"
                            FileTtsReauthReason.SECRET_KEYS_CHANGED -> "凭据字段变化"
                            FileTtsReauthReason.SECRET_HEADER_BINDING_CHANGED -> "凭据请求头绑定变化"
                            FileTtsReauthReason.CONFIG_FIELD_TYPE_CHANGED -> "配置字段类型变化"
                            FileTtsReauthReason.RETIRED_CONFIG_KEY_REINTRODUCED -> "重新引入退役配置"
                        }) }
                        Row { Checkbox(authorized, { authorized = it }); Text("我同意以上重新授权") }
                    }
                    if (expired) Text("预检已过期，请取消后重新选择文件。")
                    if (!report.canApply) Text("此文件不可应用，原有版本不会因此被替换。")
                }
            }, confirmButton = {
                TextButton(enabled = !expired && report.canApply &&
                    (!report.hasExistingPlugin || previousGrant != null) && (!report.requiresExplicitReauth || authorized),
                    onClick = { controller.confirm(receipt,authorized) }) { Text("确认应用") }
            }, dismissButton = { TextButton(onClick = { controller.cancel(receipt) }) { Text("取消") } })
    }
    form?.let { capturedForm ->
        val row = capturedForm.row
        val operation = capturedForm.operation
        key(capturedForm) {
            val secret = operation == FileTtsManagementOperation.REPLACE_SECRETS
            val config = operation == FileTtsManagementOperation.REPLACE_CONFIG
            val keys = if (secret) row.record.securityGrant.secretKeys else if(config) row.configKeys else emptySet()
            val draft = remember { mutableStateMapOf<String,String>() }
            val touched = remember { mutableStateMapOf<String,Boolean>() }
            val title = when(operation) {
                FileTtsManagementOperation.ENABLE -> "启用"
                FileTtsManagementOperation.DISABLE -> "停用"
                FileTtsManagementOperation.DELETE -> "删除文件插件"
                FileTtsManagementOperation.ROLLBACK -> "回滚至 ${row.record.previousVersion.orEmpty()}"
                FileTtsManagementOperation.REPLACE_CONFIG -> "修改普通配置"
                FileTtsManagementOperation.REPLACE_SECRETS -> "整批替换凭据"
                FileTtsManagementOperation.CLEAR_SECRETS -> "清空插件凭据"
            }
            AlertDialog(onDismissRequest = { if (form === capturedForm) { form = null; draft.clear() } }, title = { Text(title) }, text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("插件：${row.record.pluginId.pluginId} · ${row.record.version}")
                    Text(when {
                        secret -> "不会显示旧凭据。请重新输入全部字段；保存后整批替换旧凭据。"
                        config -> "不读取旧值。仅保存勾选的字段；勾选后留空表示移除该字段的自定义值。"
                        else -> "确认执行此操作？现有角色绑定不会由此界面改写。"
                    })
                    keys.sorted().forEach { field ->
                        if(config) Row { Checkbox(touched[field] == true, { touched[field] = it }); Text("替换 $field") }
                        OutlinedTextField(value = draft[field].orEmpty(), onValueChange = { draft[field] = it },
                            label = { Text(field) }, enabled = secret || touched[field] == true,
                            visualTransformation = if(secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                            keyboardOptions = if(secret) KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false) else KeyboardOptions.Default,
                            singleLine = true)
                    }
                }
            }, confirmButton = {
                TextButton(enabled = enabled && when { secret -> keys.all { !draft[it].isNullOrBlank() }; config -> touched.values.any { it }; else -> true },
                    onClick = {
                        if (form !== capturedForm) return@TextButton
                        form = null
                        val values = when { secret -> keys.associateWith { draft[it].orEmpty() }; config -> keys.filter { touched[it] == true }.associateWith { draft[it].orEmpty() }; else -> emptyMap() }
                        draft.clear()
                        controller.mutate(row.record,operation,values)
                    }) { Text("确认") }
            }, dismissButton = { TextButton(onClick = { if (form === capturedForm) { form = null; draft.clear() } }) { Text("取消") } })
            DisposableEffect(Unit) { onDispose { draft.clear() } }
        }
    }
}
