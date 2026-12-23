package io.legado.app.help.readaloud.plugin

import android.content.Context
import android.net.Uri
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import io.legado.app.data.appDb
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.help.readaloud.ReadAloudConfigChangeNotifier
import io.legado.app.help.readaloud.speech.SpeechRouteSanitizer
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

    fun importFromUri(context: Context, uri: Uri): ImportPackSummary {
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
                    val existing = dao.getEngine(pack.engineCode)
                    val existingSpeakers = dao.speakersByEngine(pack.engineCode)
                    val existingByCode = existingSpeakers.associateBy { it.code }
                    var nextSortOrder = (existingSpeakers.maxOfOrNull { it.sortOrder } ?: -1) + 1
                    val mergedName = when {
                        item.hasExplicitEngineMeta && pack.engineName.isNotBlank() -> pack.engineName
                        existing != null && existing.name.isNotBlank() -> existing.name
                        else -> pack.engineName.ifBlank { pack.engineCode }
                    }
                    val mergedNote = pack.note.ifBlank { existing?.note.orEmpty() }
                    val mergedOffline = (existing?.isOffline == true) || pack.isOfflinePack
                    dao.upsertEngine(
                        TtsVoicePackEngine(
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
                    )
                    // 对齐 MultiTTS：同引擎二次导入（多语音包叠加/增量单音色包）合并发音人而非整表清空，
                    // 同 code 覆盖更新元数据，已导入的其他音色完整保留。
                    val speakerEntities = pack.speakers.map { sp ->
                        val prev = existingByCode[sp.code]
                        val extendDefaults = item.speakerExtendDefaults[sp.code].orEmpty()
                        val sortOrder = prev?.sortOrder ?: nextSortOrder++
                        TtsVoicePackSpeaker(
                            id = "${pack.engineCode}:${sp.code}",
                            engineCode = pack.engineCode,
                            code = sp.code,
                            name = sp.name,
                            desc = sp.description,
                            groupName = sp.groupName,
                            gender = sp.gender,
                            locale = sp.locale,
                            sampleRate = sp.sampleRate,
                            speed = sp.defaultSpeed,
                            pitch = sp.defaultPitch,
                            volume = sp.defaultVolume,
                            param = sp.param,
                            extendUiJson = MultiTtsYamlParser.encodeExtendDefaultsJson(extendDefaults),
                            stylesJson = encodeStylesJson(sp.styles),
                            avatarPath = sp.avatarPath.ifBlank { prev?.avatarPath.orEmpty() },
                            isOnline = sp.isOnline,
                            tagsJson = JsonArray().apply { sp.tags.forEach(::add) }.toString(),
                            sortOrder = sortOrder
                        )
                    }
                    if (speakerEntities.isNotEmpty()) {
                        dao.upsertSpeakers(speakerEntities)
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

    fun deletePack(engineCode: String, context: Context = appCtx) {
        TtsPluginManager.cancelEngine(engineCode)
        TtsPluginManager.clearPluginCache(engineCode, context)
        val existing = appDb.ttsPluginDao.getEngine(engineCode)
        appDb.runInTransaction(Callable {
            appDb.ttsPluginDao.deleteSpeakersByEngine(engineCode)
            appDb.ttsPluginDao.deleteEngine(engineCode)
            SpeechRouteSanitizer.cleanDeletedPluginEngine(engineCode)
        })
        existing?.packPath?.takeIf { it.isNotBlank() }?.let { path ->
            runCatching { File(path).deleteRecursively() }
        }
        runCatching { enginePackDir(engineCode, context).deleteRecursively() }
        TtsPluginManager.bumpCatalogVersion()
        ReadAloud.refreshReadAloudClass()
        ReadAloudConfigChangeNotifier.notifyEngine()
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
