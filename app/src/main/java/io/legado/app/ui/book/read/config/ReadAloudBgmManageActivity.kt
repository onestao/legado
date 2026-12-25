package io.legado.app.ui.book.read.config

import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import androidx.compose.ui.platform.ComposeView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.viewbinding.ViewBinding
import io.legado.app.ui.widget.compose.setLegadoContent
import io.legado.app.ui.widget.compose.showComposeActionListDialog
import io.legado.app.ui.widget.compose.showComposeChoiceListDialog
import io.legado.app.ui.widget.compose.showComposeConfirmDialog
import io.legado.app.ui.widget.compose.showComposeNumberPickerDialog
import io.legado.app.ui.management.SecondaryListEpoch
import io.legado.app.ui.widget.compose.showComposeTextInputDialog
import android.provider.OpenableColumns
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.data.appDb
import io.legado.app.data.entities.ReadAloudBgmGroup
import io.legado.app.data.entities.ReadAloudBgmTrack
import io.legado.app.help.readaloud.ReadAloudConfigChangeNotifier
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.utils.MD5Utils
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class ReadAloudBgmManageActivity : BaseActivity<ViewBinding>() {
    private lateinit var composeView: ComposeView
    override val binding: ViewBinding by lazy {
        composeView = ComposeView(this).apply {
            id = R.id.compose_root
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        }
        object : ViewBinding { override fun getRoot(): View = composeView }
    }

    // UI projection; the existing Activity remains the only mutable
    // owner of DAO data, expansion, selection and scope.
    private var presentation by mutableStateOf(BgmManagementPresentation())
    private var groups: List<ReadAloudBgmGroup> = emptyList()
    private var tracks: List<ReadAloudBgmTrack> = emptyList()
    private val selectedIds = linkedSetOf<Long>()
    private val expandedGroupIds = linkedSetOf<Long>()
    private var expandedGroupsInitialized = false
    private val listGeneration = SecondaryListEpoch()
    private var currentAssetType: String = ReadAloudBgmTrack.TYPE_BGM
    private var pendingPackageAssetType: String = ReadAloudBgmTrack.TYPE_SFX
    private var pendingExportPackageFile: File? = null
    private var importing = false
    private var importingText = ""

    private val currentAssetLabel: String
        get() = assetLabel(currentAssetType)

    private val importAudio = registerForActivityResult(HandleFileContract()) { result ->
        result.uri?.let { uri ->
            if (importing) return@registerForActivityResult
            lifecycleScope.launch {
                setImporting(true, "正在导入${currentAssetLabel}…")
                kotlin.runCatching {
                    withContext(Dispatchers.IO) { importTrack(uri) }
                }.onSuccess {
                    selectedIds.clear()
                    notifyAudioChanged()
                    finishImportingAndLoad()
                    toastOnUi("导入完成")
                }.onFailure {
                    finishImportingAndLoad()
                    toastOnUi(it.localizedMessage ?: "导入失败")
                }
            }
        }
    }

    private val importAudios = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isEmpty()) return@registerForActivityResult
        if (importing) return@registerForActivityResult
        lifecycleScope.launch {
            setImporting(true, "正在批量导入${currentAssetLabel}…")
            var success = 0
            kotlin.runCatching {
                withContext(Dispatchers.IO) {
                    uris.forEach { uri ->
                        runCatching {
                            importTrack(uri)
                            success += 1
                        }
                    }
                }
            }.onSuccess {
                selectedIds.clear()
                if (success > 0) notifyAudioChanged()
                finishImportingAndLoad()
                toastOnUi("已导入 $success 个${currentAssetLabel}")
            }.onFailure {
                finishImportingAndLoad()
                toastOnUi(it.localizedMessage ?: "批量导入失败")
            }
        }
    }

    private val importAudioPackage = registerForActivityResult(HandleFileContract()) { result ->
        result.uri?.let { uri ->
            val assetType = pendingPackageAssetType
            confirmImportAudioPackage(uri, assetType)
        }
    }

    private val exportAudioPackage = registerForActivityResult(HandleFileContract()) { result ->
        pendingExportPackageFile?.delete()
        pendingExportPackageFile = null
        result.uri?.let {
            toastOnUi("已导出${currentAssetLabel} ZIP")
        }
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        composeView.setLegadoContent {
            ReadAloudBgmManageScreen(
                state = presentation,
                onBack = ::finish,
                onAssetType = ::switchAssetType,
                onImport = ::showImportActions,
                onExport = ::exportCurrentAudioPackage,
                onAddGroup = { showGroupEditor() },
                onManageGroups = ::showGroupManage,
                onToggleGroup = ::toggleGroup,
                onSelectGroup = ::toggleGroupSelection,
                onTrackClick = { scope, id -> onVisibleTrack(scope, id, longPress = false) },
                onTrackLongClick = { scope, id -> onVisibleTrack(scope, id, longPress = true) },
                onToggleTrack = { scope, id -> onVisibleTrack(scope, id, longPress = true) },
                onMoveSelected = ::moveSelected,
                onDeleteSelected = ::deleteSelected,
                onCancelSelection = {
                    selectedIds.clear()
                    publish()
                    load()
                }
            )
        }
        load()
    }

    override fun onDestroy() {
        pendingExportPackageFile?.delete()
        pendingExportPackageFile = null
        super.onDestroy()
    }

    private fun showImportActions() {
        if (importing) {
            toastOnUi(importingText.ifBlank { "正在导入，请稍候" })
            return
        }
        showComposeActionListDialog(
            "导入智能音频",
            listOf(
                "批量导入${currentAssetLabel}",
                "导入单个${currentAssetLabel}",
                "导入配乐 ZIP",
                "导入音效 ZIP",
                "新增分组",
                "管理分组"
            )
        ) { index ->
            when (index) {
                0 -> importAudios.launch("audio/*")
                1 -> importAudio.launch {
                    mode = HandleFileContract.FILE
                    title = "导入${currentAssetLabel}"
                    allowExtensions = arrayOf("mp3", "wav", "m4a", "aac", "ogg", "flac")
                }
                2 -> openAudioPackageImport(ReadAloudBgmTrack.TYPE_BGM)
                3 -> openAudioPackageImport(ReadAloudBgmTrack.TYPE_SFX)
                4 -> showGroupEditor()
                5 -> showGroupManage()
            }
        }
    }

    private fun openAudioPackageImport(assetType: String) {
        if (importing) return
        pendingPackageAssetType = ReadAloudBgmTrack.normalizeAssetType(assetType)
        importAudioPackage.launch {
            mode = HandleFileContract.FILE
            title = "导入${assetLabel(pendingPackageAssetType)} ZIP"
            allowExtensions = arrayOf("zip")
        }
    }

    private fun confirmImportAudioPackage(uri: Uri, assetType: String) {
        val normalized = ReadAloudBgmTrack.normalizeAssetType(assetType)
        val label = assetLabel(normalized)
        showComposeActionListDialog(
            "导入${label} ZIP",
            listOf(
                "清空旧${label}并导入",
                "追加导入"
            ),
            dangerIndices = setOf(0)
        ) { index ->
            val replaceOld = index == 0
            lifecycleScope.launch {
                setImporting(true, "正在导入${label} ZIP…")
                kotlin.runCatching {
                    withContext(Dispatchers.IO) {
                        importAudioPackage(uri, normalized, replaceOld = replaceOld)
                    }
                }.onSuccess { count ->
                    currentAssetType = normalized
                    listGeneration.begin()
                    groups = emptyList()
                    tracks = emptyList()
                    selectedIds.clear()
                    expandedGroupIds.clear()
                    expandedGroupsInitialized = false
                    publish(emptyList(), importingText)
                    notifyAudioChanged()
                    finishImportingAndLoad()
                    toastOnUi("已导入 $count 个${label}")
                }.onFailure {
                    finishImportingAndLoad()
                    toastOnUi(it.localizedMessage ?: "音频包导入失败")
                }
            }
        }
    }

    private fun exportCurrentAudioPackage() {
        if (importing) {
            toastOnUi(importingText.ifBlank { "正在处理，请稍候" })
            return
        }
        val assetType = currentAssetType
        val label = assetLabel(assetType)
        lifecycleScope.launch {
            setImporting(true, "正在整理${label} ZIP…")
            val result = kotlin.runCatching {
                withContext(Dispatchers.IO) { buildAudioPackageZip(assetType) }
            }
            finishImportingAndLoad()
            result.onSuccess { data ->
                pendingExportPackageFile?.delete()
                pendingExportPackageFile = data
                exportAudioPackage.launch {
                    mode = HandleFileContract.EXPORT
                    title = "导出${label} ZIP"
                    fileData = HandleFileContract.FileData(
                        "${label}包_${System.currentTimeMillis()}.zip",
                        data,
                        "application/zip"
                    )
                }
            }.onFailure {
                toastOnUi(it.localizedMessage ?: "${label} ZIP 导出失败")
            }
        }
    }

    private fun load() {
        val generation = listGeneration.begin()
        val assetType = currentAssetType
        lifecycleScope.launch {
            val data = withContext(Dispatchers.IO) {
                appDb.readAloudBgmDao.groupsByType(assetType) to appDb.readAloudBgmDao.enabledTracksByType(assetType)
            }
            if (!listGeneration.accepts(generation) || assetType != currentAssetType) return@launch
            groups = data.first
            tracks = data.second
            selectedIds.retainAll(tracks.map { it.id }.toSet())
            publish()
        }
    }

    private fun summaryText(): String = if (importing) {
        importingText.ifBlank { "正在导入…" }
    } else if (tracks.isEmpty()) {
        if (currentAssetType == ReadAloudBgmTrack.TYPE_SFX) {
            "暂无音效。导入短音频并添加标签后，AI 可以为开门、脚步、撞击等候选事件选择音效。"
        } else {
            "暂无配乐。导入音乐后，AI 可以按段落范围选择配乐。"
        }
    } else {
        "${tracks.size} 个${currentAssetLabel} · ${groups.size.coerceAtLeast(1)} 个分组 · 已选 ${selectedIds.size}"
    }

    private fun publish(rows: List<BgmAudioRow> = buildRows(), summary: String = summaryText()) {
        presentation = BgmManagementPresentation(
            assetType = currentAssetType, summary = summary, rows = rows,
            selectedIds = selectedIds.toSet(), importing = importing
        )
    }

    private fun switchAssetType(assetType: String) {
        if (importing) return
        val normalized = ReadAloudBgmTrack.normalizeAssetType(assetType)
        if (currentAssetType == normalized) return
        currentAssetType = normalized
        groups = emptyList()
        tracks = emptyList()
        selectedIds.clear()
        expandedGroupIds.clear()
        expandedGroupsInitialized = false
        publish(emptyList(), getString(R.string.loading))
        load()
    }

    private fun setImporting(value: Boolean, text: String = "") {
        importing = value
        importingText = if (value) text else ""
        // Do not initialize expansion before authoritative DAO rows arrive.
        publish(if (presentation.rows.isNotEmpty()) buildRows() else emptyList())
    }

    private fun finishImportingAndLoad() {
        setImporting(false)
        load()
    }

    private fun assetLabel(assetType: String): String {
        return if (ReadAloudBgmTrack.normalizeAssetType(assetType) == ReadAloudBgmTrack.TYPE_SFX) {
            "音效"
        } else {
            "配乐"
        }
    }

    private fun notifyAudioChanged() {
        ReadAloudConfigChangeNotifier.notifyAudio()
    }

    private fun showGroupEditor(group: ReadAloudBgmGroup? = null) {
        val editAssetType = group?.assetType ?: currentAssetType
        showComposeTextInputDialog(
            title = if (group == null) "新增分组" else "编辑分组",
            hint = "分组名称",
            initialValue = group?.name.orEmpty(),
            maxLines = 1,
            validateInput = { value ->
                value.isNotBlank().also { valid ->
                    if (!valid) toastOnUi("分组名称不能为空")
                }
            },
            onPositive = { value ->
                val name = value.trim()
                lifecycleScope.launch(Dispatchers.IO) {
                    val now = System.currentTimeMillis()
                    if (group == null) {
                        appDb.readAloudBgmDao.insertGroup(
                            ReadAloudBgmGroup(
                                name = name,
                                assetType = editAssetType,
                                sortOrder = (appDb.readAloudBgmDao.maxGroupOrderByType(editAssetType) ?: 0) + 1,
                                createdAt = now,
                                updatedAt = now
                            )
                        )
                    } else {
                        appDb.readAloudBgmDao.updateGroup(group.copy(name = name, updatedAt = now))
                    }
                    notifyAudioChanged()
                    launch(Dispatchers.Main) { load() }
                }
            }
        )
    }

    private fun showGroupManage() {
        val managedGroups = groups.filterNot { it.isDefaultGroup() }
        if (managedGroups.isEmpty()) {
            toastOnUi("暂无分组")
            return
        }
        showComposeChoiceListDialog(
            "管理分组", managedGroups.map { it.displayName() },
            descriptions = bgmGroupChoiceDescriptions(managedGroups, tracks, currentAssetLabel)
        ) { index ->
            val group = managedGroups[index]
            showComposeActionListDialog(group.displayName(), listOf("编辑分组", "删除分组"), dangerIndices = setOf(1)) { action ->
                when (action) {
                    0 -> showGroupEditor(group)
                    1 -> confirmDeleteGroup(group)
                }
            }
        }
    }

    private fun confirmDeleteGroup(group: ReadAloudBgmGroup) {
        if (group.isDefaultGroup()) {
            toastOnUi("默认分组不能删除")
            return
        }
        showComposeConfirmDialog(
            title = "删除分组",
            message = "确定删除“${group.displayName()}”？组内${currentAssetLabel}会移回默认分组，本地文件不会删除。",
            dangerPositive = true,
            onPositive = {
                lifecycleScope.launch(Dispatchers.IO) {
                    appDb.readAloudBgmDao.resetTrackGroup(group.id, group.assetType)
                    appDb.readAloudBgmDao.deleteGroup(group.id, group.assetType)
                    notifyAudioChanged()
                    withContext(Dispatchers.Main) {
                        selectedIds.clear()
                        load()
                    }
                }
            }
        )
    }

    private suspend fun importTrack(uri: Uri):Unit =
        io.legado.app.help.storage.BgmAssetOwnership.withOperation {
        val groupId = ensureDefaultGroup(currentAssetType)
        val displayName = displayName(uri).ifBlank { "${currentAssetType}-${System.currentTimeMillis()}" }
        val extension = displayName.substringAfterLast('.', "mp3").lowercase()
        val folder = File(filesDir, "readAloudAudio/$currentAssetType").apply { mkdirs() }
        val target = File(folder, "${System.currentTimeMillis()}_${displayName.toSafeFileName(extension)}")
        contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        } ?: error("无法读取音频文件")
        val checksum = target.inputStream().use { MD5Utils.md5Encode(it) }
        val duration = readDuration(target)
        val now = System.currentTimeMillis()
        appDb.readAloudBgmDao.insertTrack(
            ReadAloudBgmTrack(
                groupId = groupId,
                assetType = currentAssetType,
                name = displayName.substringBeforeLast('.'),
                fileName = displayName,
                filePath = target.absolutePath,
                checksum = checksum,
                durationMs = duration,
                sortOrder = (appDb.readAloudBgmDao.maxTrackOrder(groupId, currentAssetType) ?: 0) + 1,
                createdAt = now,
                updatedAt = now
            )
        )
        Unit
    }

    private suspend fun importAudioPackage(
        uri: Uri,
        assetType: String,
        replaceOld: Boolean
    ): Int = io.legado.app.help.storage.BgmAssetOwnership.withOperation {
        val normalizedType = ReadAloudBgmTrack.normalizeAssetType(assetType)
        val metadata = readAudioPackageMetadata(uri)
        if (replaceOld) {
            // Commit explicit row deletion before removing bytes. A failed DB
            // transaction must never delete still-owned local media.
            val old=appDb.runInTransaction(java.util.concurrent.Callable{
                appDb.readAloudBgmDao.tracksByType(normalizedType).also {
                    appDb.readAloudBgmDao.deleteTracksByType(normalizedType)
                    appDb.readAloudBgmDao.deleteGroupsByType(normalizedType)
                }
            })
            val surviving=appDb.readAloudBgmDao.tracks()
            old.forEach { track -> io.legado.app.help.storage.ProtectedBgmAssets.deleteManaged(filesDir,track,surviving) }
        }
        val folder = File(filesDir, "readAloudAudio/$normalizedType").apply { mkdirs() }
        val groupIds = mutableMapOf<String, Long>()
        val nextSortByGroup = mutableMapOf<Long, Int>()
        var imported = 0
        contentResolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val entryName = entry.name
                    if (!entry.isDirectory && entryName.isSupportedAudioEntry()) {
                        val fileName = entryName.substringAfterLast('/').ifBlank {
                            "audio-${System.currentTimeMillis()}.mp3"
                        }
                        val info = metadata[fileName.lowercase(Locale.ROOT)]
                            ?: metadata[entryName.substringAfterLast('/').lowercase(Locale.ROOT)]
                        val extension = fileName.substringAfterLast('.', "mp3").lowercase(Locale.ROOT)
                        val target = File(
                            folder,
                            "${System.currentTimeMillis()}_${imported}_${fileName.toSafeFileName(extension)}"
                        )
                        target.outputStream().use { output -> zip.copyTo(output) }
                        val checksum = target.inputStream().use { MD5Utils.md5Encode(it) }
                        val fallbackGroup = fallbackGroupName(entryName)
                        val groupName = info?.groupName?.ifBlank { fallbackGroup } ?: fallbackGroup
                        val groupId = groupIds.getOrPut(groupName) { ensureGroup(groupName, normalizedType) }
                        val sortOrder = nextSortByGroup.getOrPut(groupId) {
                            (appDb.readAloudBgmDao.maxTrackOrder(groupId, normalizedType) ?: 0) + 1
                        }
                        nextSortByGroup[groupId] = sortOrder + 1
                        val now = System.currentTimeMillis()
                        appDb.readAloudBgmDao.insertTrack(
                            ReadAloudBgmTrack(
                                groupId = groupId,
                                assetType = normalizedType,
                                name = info?.name?.ifBlank { fallbackTrackName(fileName) }
                                    ?: fallbackTrackName(fileName),
                                fileName = fileName,
                                filePath = target.absolutePath,
                                tags = info?.tags?.ifBlank { fallbackTags(groupName, fileName) }
                                    ?: fallbackTags(groupName, fileName),
                                checksum = checksum,
                                durationMs = readDuration(target),
                                defaultVolume = (info?.volume ?: 1f).coerceIn(0f, 1f),
                                sortOrder = sortOrder,
                                createdAt = now,
                                updatedAt = now
                            )
                        )
                        imported += 1
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
        } ?: error("无法读取音频包")
        if (imported == 0) error("音频包内没有可导入的音频")
        imported
    }

    private fun buildAudioPackageZip(assetType: String): File {
        val normalizedType = ReadAloudBgmTrack.normalizeAssetType(assetType)
        val exportTracks = appDb.readAloudBgmDao.enabledTracksByType(normalizedType)
        if (exportTracks.isEmpty()) error("暂无可导出的${assetLabel(normalizedType)}")
        val exportGroups = appDb.readAloudBgmDao.groupsByType(normalizedType).associateBy { it.id }
        val entries = buildPackageExportEntries(exportTracks, exportGroups)
        if (entries.isEmpty()) error("没有可导出的本地音频文件")
        val output = File.createTempFile("read_aloud_${normalizedType}_", ".zip", cacheDir)
        runCatching {
        ZipOutputStream(output.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("config.yaml"))
            zip.write(buildPackageConfigYaml(entries).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            entries.forEach { entry ->
                zip.putNextEntry(ZipEntry(entry.entryName))
                entry.file.inputStream().use { input -> input.copyTo(zip) }
                zip.closeEntry()
            }
        }
        }.onFailure {
            output.delete()
            throw it
        }
        return output
    }

    private fun buildPackageExportEntries(
        exportTracks: List<ReadAloudBgmTrack>,
        exportGroups: Map<Long, ReadAloudBgmGroup>
    ): List<PackageExportEntry> {
        val usedNames = linkedSetOf<String>()
        return exportTracks.mapNotNull { track ->
            val file = File(track.filePath)
            if (!file.exists() || file.length() <= 0L) return@mapNotNull null
            val groupName = exportGroups[track.groupId]?.name
                ?.takeUnless { it == "默认分组" }
                ?: "默认分组"
            val extension = track.fileName.substringAfterLast('.', "mp3").lowercase(Locale.ROOT)
            val safeFileName = track.fileName
                .ifBlank { "${track.displayName()}.$extension" }
                .toSafeFileName(extension)
            val folder = groupName.toZipPathSegment()
            var entryName = "$folder/$safeFileName"
            var index = 1
            while (!usedNames.add(entryName.lowercase(Locale.ROOT))) {
                val base = safeFileName.substringBeforeLast('.', safeFileName)
                val ext = safeFileName.substringAfterLast('.', "")
                entryName = if (ext.isBlank()) {
                    "$folder/${base}_$index"
                } else {
                    "$folder/${base}_$index.$ext"
                }
                index += 1
            }
            PackageExportEntry(
                track = track,
                groupName = groupName,
                entryName = entryName,
                file = file
            )
        }
    }

    private fun buildPackageConfigYaml(entries: List<PackageExportEntry>): String {
        return buildString {
            entries.forEach { entry ->
                val track = entry.track
                val tags = track.tags.split(',', '，')
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                val desc = (listOf(entry.groupName) + tags)
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString("｜")
                appendLine("- name: ${track.displayName().toYamlScalar()}")
                appendLine("  desc: ${desc.toYamlScalar()}")
                appendLine("  param: ${entry.entryName.toYamlScalar()}")
                appendLine("  volume: ${track.defaultVolume.coerceIn(0f, 1f)}")
            }
        }
    }

    private fun readAudioPackageMetadata(uri: Uri): Map<String, PackageAudioInfo> {
        val configText = contentResolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && entry.name.substringAfterLast('/') == "config.yaml") {
                        return@use zip.readTextLimited(MAX_AUDIO_PACKAGE_CONFIG_BYTES)
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
                ""
            }
        }.orEmpty()
        return parsePackageAudioConfig(configText)
    }

    private fun ZipInputStream.readTextLimited(maxBytes: Int): String {
        val output = ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = read(buffer)
            if (read < 0) break
            total += read
            require(total <= maxBytes) { "音频包配置文件过大" }
            output.write(buffer, 0, read)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private fun parsePackageAudioConfig(text: String): Map<String, PackageAudioInfo> {
        if (text.isBlank()) return emptyMap()
        val result = linkedMapOf<String, PackageAudioInfo>()
        var name = ""
        var desc = ""
        var param = ""
        var volume = 1f

        fun commit() {
            val fileName = param.substringAfterLast('/').trim()
            if (!fileName.isSupportedAudioFileName()) return
            val groupName = desc.substringBefore('｜')
                .substringBefore('|')
                .trim()
                .ifBlank { "默认分组" }
            val tags = desc.replace('｜', ',')
                .replace('|', ',')
                .split(',', '，')
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(",")
            result[fileName.lowercase(Locale.ROOT)] = PackageAudioInfo(
                name = name.ifBlank { fileName.substringBeforeLast('.') },
                groupName = groupName,
                tags = tags,
                volume = volume
            )
        }

        text.lineSequence().forEach { rawLine ->
            val line = rawLine.trimStart()
            if (line.startsWith("- ")) {
                commit()
                name = ""
                desc = ""
                param = ""
                volume = 1f
            }
            when {
                line.startsWith("name:") -> name = line.substringAfter(':').cleanYamlScalar()
                line.startsWith("desc:") -> desc = line.substringAfter(':').cleanYamlScalar()
                line.startsWith("param:") -> param = line.substringAfter(':').cleanYamlScalar()
                line.startsWith("volume:") -> volume = line.substringAfter(':').cleanYamlScalar()
                    .toFloatOrNull()
                    ?: 1f
            }
        }
        commit()
        return result
    }

    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) return cursor.getString(index).orEmpty()
            }
        }
        return uri.lastPathSegment.orEmpty().substringAfterLast('/')
    }

    private fun readDuration(file: File): Long {
        return runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.absolutePath)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally {
                retriever.release()
            }
        }.getOrDefault(0L)
    }

    private fun ensureDefaultGroup(assetType: String = currentAssetType): Long {
        val normalized = ReadAloudBgmTrack.normalizeAssetType(assetType)
        groups.firstOrNull { (it.id == 0L || it.name == "默认分组") && it.assetType == normalized }?.let { return it.id }
        appDb.readAloudBgmDao.groupsByType(normalized).firstOrNull { it.name == "默认分组" }?.let { return it.id }
        val now = System.currentTimeMillis()
        return appDb.readAloudBgmDao.insertGroup(
            ReadAloudBgmGroup(name = "默认分组", assetType = normalized, sortOrder = 0, createdAt = now, updatedAt = now)
        )
    }

    private fun ensureGroup(name: String, assetType: String = currentAssetType): Long {
        val normalizedType = ReadAloudBgmTrack.normalizeAssetType(assetType)
        val normalized = name.trim().ifBlank { "默认分组" }
        if (normalized == "默认分组") return ensureDefaultGroup(normalizedType)
        appDb.readAloudBgmDao.groupsByType(normalizedType).firstOrNull { it.name == normalized }?.let { return it.id }
        val now = System.currentTimeMillis()
        return appDb.readAloudBgmDao.insertGroup(
            ReadAloudBgmGroup(
                name = normalized,
                assetType = normalizedType,
                sortOrder = (appDb.readAloudBgmDao.maxGroupOrderByType(normalizedType) ?: 0) + 1,
                createdAt = now,
                updatedAt = now
            )
        )
    }

    private fun showTrackActions(track: ReadAloudBgmTrack) {
        showComposeActionListDialog(track.displayName(), listOf("编辑标签", "默认音量", "移动分组", "删除"), dangerIndices = setOf(3)) { index ->
            when (index) {
                0 -> showTagsEditor(track)
                1 -> showVolumeEditor(track)
                2 -> moveTracks(listOf(track.id))
                3 -> confirmDelete(listOf(track.id))
            }
        }
    }

    private fun showTagsEditor(track: ReadAloudBgmTrack) {
        showComposeTextInputDialog(
            title = "编辑标签",
            hint = "标签用逗号分隔，例如 紧张,日常,战斗",
            initialValue = track.tags,
            onPositive = { value ->
                val tags = value
                    .split(',', '，')
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString(",")
                lifecycleScope.launch(Dispatchers.IO) {
                    appDb.readAloudBgmDao.updateTrack(track.copy(tags = tags, updatedAt = System.currentTimeMillis()))
                    notifyAudioChanged()
                    launch(Dispatchers.Main) { load() }
                }
            }
        )
    }

    private fun showVolumeEditor(track: ReadAloudBgmTrack) {
        val current = (track.defaultVolume * 100).toInt().coerceIn(0, 100)
        showComposeNumberPickerDialog(
            title = "${track.assetTypeLabel()}默认音量",
            value = current,
            minValue = 0,
            maxValue = 100,
            onValue = { value ->
                lifecycleScope.launch(Dispatchers.IO) {
                    appDb.readAloudBgmDao.updateTrack(
                        track.copy(
                            defaultVolume = (value / 100f).coerceIn(0f, 1f),
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    notifyAudioChanged()
                    launch(Dispatchers.Main) { load() }
                }
            }
        )
    }

    private fun moveSelected() {
        val ids = selectedIds.toList()
        if (ids.isEmpty()) {
            toastOnUi("请先长按选择${currentAssetLabel}")
            return
        }
        moveTracks(ids)
    }

    private fun moveTracks(ids: List<Long>) {
        val options = listOf(ReadAloudBgmGroup(id = 0L, name = "默认分组", assetType = currentAssetType)) +
            groups.filterNot { it.isDefaultGroup() }
        showComposeChoiceListDialog(
            "选择分组", options.map { it.displayName() },
            descriptions = bgmGroupChoiceDescriptions(options, tracks, currentAssetLabel)
        ) { index ->
            val groupId = options[index].id
            lifecycleScope.launch(Dispatchers.IO) {
                appDb.readAloudBgmDao.moveTracks(ids, groupId)
                notifyAudioChanged()
                withContext(Dispatchers.Main) {
                    selectedIds.clear()
                    load()
                }
            }
        }
    }

    private fun deleteSelected() {
        val ids = selectedIds.toList()
        if (ids.isEmpty()) {
            toastOnUi("请先长按选择${currentAssetLabel}")
            return
        }
        confirmDelete(ids)
    }

    private fun confirmDelete(ids: List<Long>) {
        showComposeConfirmDialog(
            title = "删除${currentAssetLabel}",
            message = "确定删除选中的 ${ids.size} 个${currentAssetLabel}？文件也会从本地移除。",
            dangerPositive = true,
            onPositive = {
                lifecycleScope.launch(Dispatchers.IO) {
                    io.legado.app.help.storage.BgmAssetOwnership.withOperation{
                        val removed=appDb.runInTransaction(java.util.concurrent.Callable{
                            ids.mapNotNull { appDb.readAloudBgmDao.track(it) }.also {
                                appDb.readAloudBgmDao.deleteTracks(ids)
                            }
                        })
                        val surviving=appDb.readAloudBgmDao.tracks()
                        removed.forEach { track ->
                            io.legado.app.help.storage.ProtectedBgmAssets.deleteManaged(filesDir,track,surviving)
                        }
                    }
                    notifyAudioChanged()
                    withContext(Dispatchers.Main) {
                        selectedIds.clear()
                        load()
                    }
                }
            }
        )
    }

    private fun String.toSafeFileName(extension: String): String {
        val safe = replace(Regex("""[\\/:*?"<>|]"""), "_").ifBlank { "$currentAssetType.$extension" }
        return if (safe.contains('.')) safe else "$safe.$extension"
    }

    private fun String.toZipPathSegment(): String {
        return replace(Regex("""[\\/:*?"<>|]"""), "_")
            .trim()
            .ifBlank { "默认分组" }
    }

    private fun String.toYamlScalar(): String {
        return "\"" + replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }

    private fun String.cleanYamlScalar(): String {
        val value = trim()
        if (value.isBlank() || value == "null" || value.startsWith("|")) return ""
        return value.trim('"', '\'')
    }

    private fun fallbackGroupName(entryName: String): String {
        val firstSegment = entryName.split('/').firstOrNull()
            ?.trim()
            ?.takeIf { it.isNotBlank() && it != entryName.substringAfterLast('/') }
        return firstSegment ?: "默认分组"
    }

    private fun fallbackTrackName(fileName: String): String {
        return fileName.substringBeforeLast('.')
            .replace(Regex("""^\d+[-_ ]*"""), "")
            .trim()
            .ifBlank { fileName.substringBeforeLast('.') }
    }

    private fun fallbackTags(groupName: String, fileName: String): String {
        val bracketTags = Regex("""[（(【\[]([^）)】\]]+)[）)】\]]""")
            .findAll(fileName)
            .map { it.groupValues.getOrNull(1).orEmpty().trim() }
            .filter { it.isNotBlank() }
        return (sequenceOf(groupName.takeIf { it != "默认分组" }.orEmpty()) + bracketTags)
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(",")
    }

    private fun String.isSupportedAudioEntry(): Boolean {
        return substringAfterLast('/').isSupportedAudioFileName()
    }

    private fun String.isSupportedAudioFileName(): Boolean {
        val ext = substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext in supportedAudioExtensions
    }

    private fun ReadAloudBgmGroup.isDefaultGroup(): Boolean {
        return id == 0L || name == "默认分组"
    }

    private fun buildRows(): List<BgmAudioRow> {
        val result = projectBgmRows(
            assetType = currentAssetType, groups = groups, tracks = tracks,
            expanded = expandedGroupIds, expansionInitialized = expandedGroupsInitialized,
            selected = selectedIds
        )
        expandedGroupIds.clear()
        expandedGroupIds.addAll(result.expanded)
        expandedGroupsInitialized = true
        return result.rows
    }

    private fun toggleGroup(expectedAssetType: String, groupId: Long) {
        if (expectedAssetType != currentAssetType || importing || presentation.rows.none { it is BgmAudioRow.GroupHeader && it.group.id == groupId }) return
        if (!expandedGroupIds.add(groupId)) {
            expandedGroupIds.remove(groupId)
        }
        publish()
    }

    private fun toggleGroupSelection(expectedAssetType: String, groupId: Long) {
        if (expectedAssetType != currentAssetType || importing || presentation.rows.none { it is BgmAudioRow.GroupHeader && it.group.id == groupId }) return
        val ids = tracks.filter { it.groupId == groupId }.map { it.id }
        if (ids.isEmpty()) return
        if (ids.all { it in selectedIds }) {
            selectedIds.removeAll(ids.toSet())
        } else {
            selectedIds.addAll(ids)
        }
        publish()
        load()
    }

    private fun onVisibleTrack(expectedAssetType: String, id: Long, longPress: Boolean) {
        if (expectedAssetType != currentAssetType || importing ||
            presentation.rows.none { it is BgmAudioRow.TrackItem && it.track.id == id }) return
        val track = tracks.firstOrNull { it.id == id && it.normalizedAssetType() == currentAssetType } ?: return
        if (longPress || selectedIds.isNotEmpty()) {
            if (!selectedIds.add(id)) selectedIds.remove(id)
            publish()
            load()
        } else {
            showTrackActions(track)
        }
    }

    companion object {
        private const val MAX_AUDIO_PACKAGE_CONFIG_BYTES = 1024 * 1024
        private val supportedAudioExtensions = setOf("mp3", "wav", "m4a", "aac", "ogg", "flac")
    }

    private data class PackageAudioInfo(
        val name: String,
        val groupName: String,
        val tags: String,
        val volume: Float
    )

    private data class PackageExportEntry(
        val track: ReadAloudBgmTrack,
        val groupName: String,
        val entryName: String,
        val file: File
    )
}
