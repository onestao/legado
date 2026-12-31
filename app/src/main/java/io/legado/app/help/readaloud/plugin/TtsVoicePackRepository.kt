package io.legado.app.help.readaloud.plugin

import android.content.Context
import android.net.Uri
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import io.legado.app.data.appDb
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.help.readaloud.ReadAloudConfigChangeNotifier
import io.legado.app.constant.AppLog
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechVoiceGroupRepository
import io.legado.app.help.readaloud.speech.PluginSpeakerStatus
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.constant.EventBus
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.model.ReadAloud
import io.legado.tts.plugin.api.TtsPluginException
import io.legado.tts.plugin.api.TtsVoiceStyle
import splitties.init.appCtx
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.Callable
import java.util.zip.ZipFile

object TtsVoicePackRepository {
    private val packMutationLock = Any()

    fun packsRootDir(context: Context = appCtx): File {
        return File(context.filesDir, "tts_packs").apply { mkdirs() }
    }

    fun enginePackDir(engineCode: String, context: Context = appCtx): File {
        val safe = MultiTtsPackImporter.sanitizeEngineCode(engineCode)
        return File(packsRootDir(context), safe)
    }

    fun safeAllEngines(): List<TtsVoicePackEngine> {
        return runCatching { appDb.ttsPluginDao.allEngines() }.getOrDefault(emptyList())
    }

    fun safeAllSpeakers(): List<TtsVoicePackSpeaker> {
        return runCatching { appDb.ttsPluginDao.allSpeakers() }.getOrDefault(emptyList())
    }

    fun packDiskSizeBytes(engineCode: String, context: Context = appCtx): Long {
        val engineDir = runCatching {
            appDb.ttsPluginDao.getEngine(engineCode)?.packPath
                ?.takeIf { it.isNotBlank() }
                ?.let(::File)
        }.getOrNull() ?: enginePackDir(engineCode, context)
        return directorySize(engineDir)
    }

    fun importFromUris(context: Context, uris: List<Uri>): ImportPackSummary {
        if (uris.isEmpty()) {
            throw TtsPluginException("未选择任何语音包文件")
        }
        if (uris.size == 1) {
            return importFromUri(context, uris.first())
        }
        val importerNames = LinkedHashSet<String>()
        val engineNames = ArrayList<String>()
        val warnings = ArrayList<String>()
        var totalEngines = 0
        var totalSpeakers = 0
        var successCount = 0
        var lastError: Throwable? = null

        uris.forEachIndexed { idx, uri ->
            try {
                val summary = importFromUri(context, uri)
                successCount++
                importerNames.add(summary.importerName)
                totalEngines += summary.engineCount
                totalSpeakers += summary.speakerCount
                engineNames.addAll(summary.engineNames)
                warnings.addAll(summary.packWarnings)
            } catch (t: Throwable) {
                lastError = t
                val label = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "第 ${idx + 1} 个文件"
                warnings.add("$label 导入失败：${t.message ?: t.javaClass.simpleName}")
            }
        }
        if (successCount == 0) {
            throw lastError ?: TtsPluginException("全部语音包均导入失败")
        }
        return ImportPackSummary(
            importerName = importerNames.joinToString(" / "),
            engineCount = totalEngines,
            speakerCount = totalSpeakers,
            engineNames = engineNames,
            packWarnings = warnings
        )
    }

    fun importFromUri(context: Context, uri: Uri): ImportPackSummary =
        synchronized(packMutationLock) { importFromUriLocked(context, uri) }

    private fun importFromUriLocked(context: Context, uri: Uri): ImportPackSummary {
        val tempDir = File(context.cacheDir, "tts_pack_import").apply { mkdirs() }
        val tempZip = File(tempDir, "pack-${UUID.randomUUID()}.zip")
        try {
            copyUriToFile(context, uri, tempZip)
            val entryNames = readZipEntryNames(tempZip)
            val importer = TtsPluginManager.allImporters().firstOrNull {
                runCatching { it.canImport(tempZip, entryNames) }.getOrDefault(false)
            } ?: throw TtsPluginException("未找到支持该语音包格式的导入器")

            val rootDir = packsRootDir(context)
            val importedItems = if (importer is MultiTtsPackImporter) {
                importer.importPackWithMeta(tempZip, rootDir)
            } else {
                importer.importPack(tempZip, rootDir).map { pack ->
                    MultiTtsPackImporter.ImportedPackWithMeta(pack, emptyMap())
                }
            }
            if (importedItems.isEmpty()) {
                throw TtsPluginException("语音包导入结果为空")
            }

            val now = System.currentTimeMillis()
            var totalSpeakers = 0
            val engineNames = ArrayList<String>(importedItems.size)
            val warnings = ArrayList<String>()
            appDb.runInTransaction(Callable {
                val dao = appDb.ttsPluginDao
                importedItems.forEach { item ->
                    val pack = item.pack
                    val matchingEngines = dao.matchingDynamicEngineRows(pack.engineCode)
                    require(matchingEngines.isEmpty() || DynamicSpeakerCatalogSafety.exactSourceCode(
                        pack.engineCode, matchingEngines.map { it.engineCode })) { "语音包引擎标识冲突" }
                    val existing = matchingEngines.singleOrNull()
                    val existingSpeakers = dao.speakersByEngine(pack.engineCode)
                    require(existingSpeakers.all { it.engineCode == pack.engineCode } &&
                        existingSpeakers.map { it.code }.toSet().size == existingSpeakers.size &&
                        pack.speakers.map { it.code }.toSet().size == pack.speakers.size) { "语音包音色标识冲突" }
                    val existingByCode = existingSpeakers.associateBy { it.code }
                    var nextSortOrder = (existingSpeakers.maxOfOrNull { it.sortOrder } ?: -1) + 1
                    val mergedName = when {
                        item.hasExplicitEngineMeta && pack.engineName.isNotBlank() -> pack.engineName
                        existing != null && existing.name.isNotBlank() -> existing.name
                        else -> pack.engineName.ifBlank { pack.engineCode }
                    }
                    val mergedNote = pack.note.ifBlank { existing?.note.orEmpty() }
                    val mergedOffline = (existing?.isOffline == true) || pack.isOfflinePack
                    val mergedEngine = TtsVoicePackEngine(
                        engineCode = pack.engineCode,
                        name = mergedName,
                        engineType = pack.engineType.ifBlank { existing?.engineType?.ifBlank { "inner" } ?: "inner" },
                        note = mergedNote,
                        packPath = pack.packDir?.absolutePath ?: existing?.packPath.orEmpty(),
                        isOffline = mergedOffline,
                        configJson = existing?.configJson ?: "{}",
                        sourcePluginId = importer.importerId,
                        updatedAt = now
                    )
                    if (existing == null) dao.insertRestoredEngine(mergedEngine)
                    else dao.updateRestoredEngine(mergedEngine)
                    // 对齐 MultiTTS：同引擎二次导入（多语音包叠加/增量单音色包）合并发音人而非整表清空，
                    // 同 code 覆盖更新元数据，已导入的其他音色完整保留。
                    val speakerEntities = pack.speakers.map { sp ->
                        val prev = existingByCode[sp.code]
                        val extendDefaults = item.speakerExtendDefaults[sp.code].orEmpty()
                        val sortOrder = prev?.sortOrder ?: nextSortOrder++
                        TtsVoicePackSpeaker(
                            id = prev?.id ?: "${pack.engineCode}:${sp.code}",
                            engineCode = pack.engineCode,
                            code = sp.code,
                            name = sp.name,
                            desc = sp.description,
                            groupName = sp.groupName,
                            gender = sp.gender,
                            locale = sp.locale,
                            sampleRate = sp.sampleRate,
                            speed = prev?.speed ?: sp.defaultSpeed,
                            pitch = prev?.pitch ?: sp.defaultPitch,
                            volume = prev?.volume ?: sp.defaultVolume,
                            param = sp.param,
                            extendUiJson = prev?.extendUiJson ?: MultiTtsYamlParser.encodeExtendDefaultsJson(extendDefaults),
                            stylesJson = encodeStylesJson(sp.styles),
                            avatarPath = sp.avatarPath.ifBlank { prev?.avatarPath.orEmpty() },
                            isOnline = sp.isOnline,
                            tagsJson = JsonArray().apply { sp.tags.forEach(::add) }.toString(),
                            sortOrder = sortOrder
                        )
                    }
                    speakerEntities.forEach { row ->
                        // ABORT on cross-engine ID collision; don't let REPLACE erase another pack.
                        if (row.code in existingByCode) dao.updateSpeaker(row)
                        else dao.insertDynamicSpeaker(row)
                    }
                    totalSpeakers += speakerEntities.size
                    val displayName = mergedName.ifBlank { pack.engineCode }
                    engineNames.add(displayName)

                    val provider = TtsPluginManager.findProvider(pack.engineCode)
                    val packDir = pack.packDir
                    if (provider != null && packDir != null) {
                        val valid = runCatching { provider.validatePack(packDir) }.getOrDefault(false)
                        if (!valid) {
                            warnings.add("$displayName：离线/语音包结构校验未通过")
                        }
                    }
                }
            })
            TtsPluginManager.bumpCatalogVersion()
            ReadAloud.refreshReadAloudClass()
            ReadAloudConfigChangeNotifier.notifyEngine()
            return ImportPackSummary(
                importerName = importer.displayName,
                engineCount = importedItems.size,
                speakerCount = totalSpeakers,
                engineNames = engineNames,
                packWarnings = warnings
            )
        } finally {
            tempZip.delete()
        }
    }

    fun updateSpeakerTuning(
        engineCode: String,
        speakerCode: String,
        speed: Float,
        pitch: Float,
        volume: Float
    ): Boolean {
        val dao = appDb.ttsPluginDao
        val existing = dao.getSpeaker(engineCode, speakerCode) ?: return false
        val clampedSpeed = speed.coerceIn(0.5f, 2.0f)
        val clampedPitch = pitch.coerceIn(0.5f, 2.0f)
        val clampedVolume = volume.coerceIn(0.2f, 2.0f)
        dao.updateSpeaker(
            existing.copy(
                speed = clampedSpeed,
                pitch = clampedPitch,
                volume = clampedVolume
            )
        )
        TtsPluginManager.bumpCatalogVersion()
        ReadAloudConfigChangeNotifier.notifyEngine()
        return true
    }

    fun resetSpeakerTuning(engineCode: String, speakerCode: String): Boolean {
        return updateSpeakerTuning(engineCode, speakerCode, speed = 1.0f, pitch = 1.0f, volume = 1.0f)
    }

    // Local visibility/use management; keep every source row, pack asset and
    // saved binding intact. Removing a voice is a reversible local exclusion.
    fun setPluginSpeakerEnabled(engineCode: String, speakerCode: String, enabled: Boolean): Boolean =
        changePluginSpeakerStatus(
            engineCode, speakerCode,
            if (enabled) PluginSpeakerStatus.ENABLED else PluginSpeakerStatus.DISABLED
        )

    fun restorePluginSpeaker(engineCode: String, speakerCode: String): Boolean =
        setPluginSpeakerEnabled(engineCode, speakerCode, enabled = true)

    fun removePluginSpeakerFromCatalog(engineCode: String, speakerCode: String): Boolean =
        changePluginSpeakerStatus(engineCode, speakerCode, PluginSpeakerStatus.REMOVED)

    private fun changePluginSpeakerStatus(
        engineCode: String,
        speakerCode: String,
        target: PluginSpeakerStatus
    ): Boolean {
        val exactEngineCode = engineCode.trim()
        require(exactEngineCode.isNotBlank() && speakerCode.isNotBlank()) { "发音人标识无效" }
        val dao = appDb.ttsPluginDao

        // Built-in descriptors may be supplied by plugin code. Query outside Room,
        // never fetch a network catalog just to change a local setting.
        val builtinGeneration = TtsPluginManager.catalogVersion.value
        val builtinExists = if (target != PluginSpeakerStatus.ENABLED &&
            TtsEngineMetadataStore.pluginSpeakerStatus(exactEngineCode, speakerCode) == PluginSpeakerStatus.ENABLED &&
            dao.speakersByEngine(exactEngineCode).isEmpty()
        ) {
            runCatching {
                TtsPluginManager.findProvider(exactEngineCode, includeDisabled = true)
                    ?.builtInSpeakers()?.any { it.code == speakerCode } == true
            }.getOrDefault(false)
        } else false

        val changed = appDb.runInTransaction(Callable {
            val packed = dao.speakersByEngine(exactEngineCode)
            TtsPluginManager.withSpeakerPolicyCommit {
                val current = TtsEngineMetadataStore.pluginSpeakerStatus(exactEngineCode, speakerCode)
                if (current == target) return@withSpeakerPolicyCommit false
                if (current == PluginSpeakerStatus.REMOVED && target == PluginSpeakerStatus.DISABLED) {
                    throw TtsPluginException("发音人已移除，请先恢复")
                }
                // A stale catalog cannot create a suppression for an unknown ID.
                // Restoration of previously suppressed IDs remains possible.
                if (current == PluginSpeakerStatus.ENABLED) {
                    val exists = if (packed.isNotEmpty()) packed.any { it.code == speakerCode }
                        else builtinExists && TtsPluginManager.catalogVersion.value == builtinGeneration
                    if (!exists) throw TtsPluginException("发音人目录已变更，请刷新后重试")
                }
                if (target == PluginSpeakerStatus.REMOVED) {
                    // Same Room write gate as new character/book/group references;
                    // admission lock also excludes new synthesis registrations.
                    val refs = pluginEngineReferences(exactEngineCode, speakerCode)
                    if (refs.hasReferences) {
                        throw TtsPluginException("发音人仍被${refs.blockers()}使用，未从本机移除。可停用并保留原设置。")
                    }
                }
                TtsEngineMetadataStore.setPluginSpeakerStatus(exactEngineCode, speakerCode, target)
            }
        })
        if (changed) {
            TtsPluginManager.bumpCatalogVersion()
            // Refresh management and player labels. Normal playback checks the
            // policy for new synthesis; don't cancel a currently streaming cue.
            ReadAloudConfigChangeNotifier.notify(EventBus.READ_ALOUD_CONFIG_SCOPE_SPEAKER_CATALOG)
        }
        return changed
    }

    fun pluginEngineReferences(engineCode: String, speakerCode: String? = null): PluginEngineReferences {
        val groupDao = appDb.readAloudSpeakerGroupDao
        val historical = groupDao.groups()
            .filter(SpeechVoiceGroupRepository::isInvalidGroup)
            .mapTo(HashSet()) { it.id }
        val activeBookUrl = BaseReadAloudService.activeBookUrl
        val activeBook = if (BaseReadAloudService.isRun && activeBookUrl.isNotBlank()) {
            ReadBook.book?.takeIf { it.bookUrl == activeBookUrl } ?: appDb.bookDao.getBook(activeBookUrl)
        } else null
        val activeRoute = if (BaseReadAloudService.isRun) {
            (BaseReadAloudService.activeSpeechRoutesSnapshot() +
                SpeechRoute.fromTtsEngineValue(activeBook?.getTtsEngine() ?: AppConfig.ttsEngine))
                .firstOrNull { it.engineType == SpeechRoute.ENGINE_PLUGIN &&
                    it.engineValue.equals(engineCode, ignoreCase = true) &&
                    (speakerCode == null || it.toneID.isBlank() || it.toneID == speakerCode) }
        } else null
        val activeSynthesis = if (speakerCode == null) TtsPluginManager.hasActiveReadAloudSynthesis(engineCode)
            else TtsPluginManager.hasActivePluginSpeakerSynthesis(engineCode, speakerCode)
        val synthesisRoute = if (activeSynthesis)
            SpeechRoute(engineType = SpeechRoute.ENGINE_PLUGIN, engineValue = engineCode, toneID = speakerCode.orEmpty()) else null
        return PluginEngineReferencePolicy.inspect(
            code = engineCode,
            characters = appDb.bookCharacterDao.allCharacters().asSequence().map { SpeechRoute.fromJson(it.speechRouteJson) },
            books = appDb.bookDao.all.asSequence().map { SpeechRoute.fromTtsEngineValue(it.getTtsEngine()) },
            groups = groupDao.items().asSequence().map {
                PluginEngineReferencePolicy.GroupMember(it.engineType, it.engineValue, it.groupId in historical, it.toneID)
            },
            globalDefault = SpeechRoute.fromTtsEngineValue(AppConfig.ttsEngine),
            currentBook = SpeechRoute.fromTtsEngineValue(ReadBook.book?.getTtsEngine()),
            activePlayback = activeRoute ?: synthesisRoute,
            speakerCode = speakerCode
        )
    }

    fun deletePack(engineCode: String, context: Context = appCtx) {
        synchronized(packMutationLock) {
            val dao = appDb.ttsPluginDao
            val removed = appDb.runInTransaction(Callable<TtsVoicePackEngine?> {
                val candidates = dao.allEngines().filter { it.engineCode.equals(engineCode, ignoreCase = true) }
                if (candidates.isEmpty()) return@Callable null
                if (candidates.size != 1) throw TtsPluginException("音源标识不唯一，未删除。")
                val engine = candidates.single()
                PluginEngineReferencePolicy.deleteIfUnreferenced({ pluginEngineReferences(engine.engineCode) }) {
                    dao.deleteSpeakersByEngine(engine.engineCode)
                    dao.deleteEngine(engine.engineCode)
                    engine
                }
            }) ?: return
            val code = removed.engineCode
            // Do not cancel a sibling instance sharing the same loaded provider.
            runCatching { TtsPluginManager.cancelExactEngine(code) }
            // The database deletion is committed; failed/unsafe residue cleanup must never
            // delete another source or reconstruct/clear a newly written route.
            runCatching {
                val provenImporter = removed.sourcePluginId == MultiTtsPackImporter.IMPORTER_ID ||
                    TtsPluginManager.allImporters().any { it.importerId == removed.sourcePluginId }
                appDb.runInTransaction(Callable<Unit> {
                    val remaining = dao.allEngines()
                    if (remaining.any { it.engineCode.equals(code, ignoreCase = true) } ||
                        pluginEngineReferences(code).hasReferences) return@Callable
                    val root = packsRootDir(context).canonicalFile
                    fun paths(engine: TtsVoicePackEngine): List<File> = listOfNotNull(
                        enginePackDir(engine.engineCode, context),
                        engine.packPath.takeIf { it.isNotBlank() }?.let(::File)
                    )
                    val ownedElsewhere = remaining.flatMap(::paths).map { it.canonicalFile }
                    val pack = removed.packPath.takeIf { it.isNotBlank() && provenImporter }?.let(::File)
                    val instance = enginePackDir(code, context)
                        .takeIf { removed.engineType == TtsPluginManager.ENGINE_TYPE_PLUGIN_INSTANCE }
                    listOfNotNull(pack, instance).distinctBy { it.absolutePath }.forEach { dir ->
                        val actual = dir.canonicalFile
                        val exclusivelyOwned = dir.parentFile?.canonicalFile == root &&
                            actual == File(root, dir.name) && ownedElsewhere.none {
                                it == actual || it.path.startsWith(actual.path + File.separator) ||
                                    actual.path.startsWith(it.path + File.separator)
                            }
                        if (dir.exists() && (!exclusivelyOwned || !deleteOwnedTree(actual))) {
                            AppLog.put("音源记录已删除，部分语音包文件仍保留：$code")
                        }
                    }
                    if (removed.packPath.isNotBlank() && pack == null && removed.engineType != TtsPluginManager.ENGINE_TYPE_PLUGIN_INSTANCE) {
                        AppLog.put("音源记录已删除，来源未确认的目录仍保留：$code")
                    }
                    // A sanitized cache name can be shared by two different engine codes.
                    // Keep caches for explicit cache maintenance rather than risk clearing a sibling.
                })
            }.onFailure { AppLog.put("音源记录已删除，清理语音包残留失败：$code", it) }
            TtsPluginManager.bumpCatalogVersion()
            if (!BaseReadAloudService.isRun) ReadAloudConfigChangeNotifier.notifyEngine()
        }
    }

    private fun deleteOwnedTree(file: File): Boolean {
        if (!file.exists()) return true
        if (file.absoluteFile != file.canonicalFile) return false // Never traverse links.
        val childrenRemoved = if (file.isDirectory) {
            file.listFiles()?.map(::deleteOwnedTree)?.all { it } ?: false
        } else true
        return childrenRemoved && file.delete()
    }

    internal fun encodeStylesJson(styles: List<TtsVoiceStyle>): String {
        if (styles.isEmpty()) return "[]"
        val arr = JsonArray()
        styles.forEach { style ->
            arr.add(
                JsonObject().apply {
                    addProperty("code", style.code)
                    addProperty("name", style.name)
                    addProperty("paramKey", style.paramKey)
                }
            )
        }
        return arr.toString()
    }

    private fun directorySize(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        var total = 0L
        file.listFiles().orEmpty().forEach { child ->
            total += directorySize(child)
        }
        return total
    }

    private fun copyUriToFile(context: Context, uri: Uri, dest: File) {
        val input = context.contentResolver.openInputStream(uri)
            ?: if (uri.scheme == "file" && uri.path != null) File(uri.path!!).inputStream() else null
            ?: throw TtsPluginException("无法打开所选语音包文件")
        input.use { src ->
            FileOutputStream(dest).use { out ->
                src.copyTo(out)
            }
        }
    }

    private fun readZipEntryNames(file: File): Set<String> {
        return try {
            ZipFile(file).use { zip ->
                val names = LinkedHashSet<String>()
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    names.add(entries.nextElement().name.replace('\\', '/').trimStart('/'))
                }
                names
            }
        } catch (e: Exception) {
            throw TtsPluginException("无法读取 zip 压缩包：${e.message}", e)
        }
    }
}
