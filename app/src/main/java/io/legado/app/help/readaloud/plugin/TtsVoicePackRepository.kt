package io.legado.app.help.readaloud.plugin

import android.content.Context
import android.net.Uri
import io.legado.app.data.appDb
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.help.readaloud.ReadAloudConfigChangeNotifier
import io.legado.app.help.readaloud.speech.SpeechRouteSanitizer
import com.google.gson.JsonArray
import com.google.gson.JsonObject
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

    fun importFromUri(context: Context, uri: Uri): ImportPackSummary {
        val tempDir = File(context.cacheDir, "tts_pack_import").apply { mkdirs() }
        val tempZip = File(tempDir, "pack-${UUID.randomUUID()}.zip")
        try {
            copyUriToFile(context, uri, tempZip)
            val entryNames = readZipEntryNames(tempZip)
            val importer = TtsPluginManager.allImporters().firstOrNull {
                runCatching { it.canImport(tempZip, entryNames) }.getOrDefault(false)
            } ?: throw TtsPluginException("未找到支持该语音包格式的导入器")

            val packs = importer.importPack(tempZip, packsRootDir(context))
            if (packs.isEmpty()) {
                throw TtsPluginException("语音包导入结果为空")
            }

            val now = System.currentTimeMillis()
            var totalSpeakers = 0
            val engineNames = ArrayList<String>(packs.size)
            appDb.runInTransaction(Callable {
                val dao = appDb.ttsPluginDao
                packs.forEach { pack ->
                    val existing = dao.getEngine(pack.engineCode)
                    dao.upsertEngine(
                        TtsVoicePackEngine(
                            engineCode = pack.engineCode,
                            name = pack.engineName.ifBlank { pack.engineCode },
                            engineType = pack.engineType.ifBlank { "inner" },
                            note = pack.note,
                            packPath = pack.packDir?.absolutePath ?: existing?.packPath.orEmpty(),
                            isOffline = pack.isOfflinePack,
                            configJson = existing?.configJson ?: "{}",
                            sourcePluginId = importer.importerId,
                            updatedAt = now
                        )
                    )
                    dao.deleteSpeakersByEngine(pack.engineCode)
                    val speakerEntities = pack.speakers.mapIndexed { idx, sp ->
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
                            extendUiJson = "",
                            stylesJson = encodeStylesJson(sp.styles),
                            avatarPath = sp.avatarPath,
                            isOnline = sp.isOnline,
                            tagsJson = JsonArray().apply { sp.tags.forEach(::add) }.toString(),
                            sortOrder = idx
                        )
                    }
                    if (speakerEntities.isNotEmpty()) {
                        dao.upsertSpeakers(speakerEntities)
                    }
                    totalSpeakers += speakerEntities.size
                    engineNames.add(pack.engineName.ifBlank { pack.engineCode })
                }
            })
            TtsPluginManager.bumpCatalogVersion()
            ReadAloudConfigChangeNotifier.notifySpeech()
            return ImportPackSummary(
                importerName = importer.displayName,
                engineCount = packs.size,
                speakerCount = totalSpeakers,
                engineNames = engineNames
            )
        } finally {
            tempZip.delete()
        }
    }

    fun deletePack(engineCode: String, context: Context = appCtx) {
        val existing = appDb.ttsPluginDao.getEngine(engineCode)
        appDb.runInTransaction(Callable {
            appDb.ttsPluginDao.deleteEngine(engineCode)
            SpeechRouteSanitizer.cleanDeletedPluginEngine(engineCode)
        })
        existing?.packPath?.takeIf { it.isNotBlank() }?.let { path ->
            runCatching { File(path).deleteRecursively() }
        }
        runCatching { enginePackDir(engineCode, context).deleteRecursively() }
        TtsPluginManager.bumpCatalogVersion()
        ReadAloudConfigChangeNotifier.notifySpeech()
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
