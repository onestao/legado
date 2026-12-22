package io.legado.app.help.readaloud.plugin

import io.legado.tts.plugin.api.TtsPluginException
import io.legado.tts.plugin.api.TtsSpeakerDescriptor
import io.legado.tts.plugin.api.TtsVoicePackData
import io.legado.tts.plugin.api.TtsVoicePackImporter
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Built-in importer for MultiTTS online and offline `.zip` voice packs.
 * Safely strips SnakeYAML Java class tags, defends against Zip Slip / zip bombs,
 * and swaps extracted directories atomically.
 */
class MultiTtsPackImporter : TtsVoicePackImporter {

    override val importerId: String = IMPORTER_ID
    override val displayName: String = "MultiTTS 语音包"

    override fun canImport(archiveFile: File, entryNames: Set<String>): Boolean {
        return findConfigPrefix(entryNames) != null
    }

    override fun importPack(archiveFile: File, targetRootDir: File): List<TtsVoicePackData> {
        return importPackWithMeta(archiveFile, targetRootDir).map { it.pack }
    }

    internal data class ImportedPackWithMeta(
        val pack: TtsVoicePackData,
        val speakerExtendDefaults: Map<String, Map<String, String>>
    )

    internal fun importPackWithMeta(
        archiveFile: File,
        targetRootDir: File
    ): List<ImportedPackWithMeta> {
        if (!archiveFile.exists()) {
            throw TtsPluginException("语音包文件不存在: ${archiveFile.name}")
        }
        targetRootDir.mkdirs()
        ZipFile(archiveFile).use { zip ->
            val entries = java.util.Collections.list(zip.entries())
            if (entries.size > MAX_ENTRY_COUNT) {
                throw TtsPluginException("压缩包文件数量超过上限（$MAX_ENTRY_COUNT）")
            }
            val entryNames = entries.map { normalizeEntryName(it.name) }.toSet()
            val rootPrefix = findConfigPrefix(entryNames)
                ?: throw TtsPluginException("压缩包内未找到 config.yaml")

            val configEntry = findEntry(zip, "${rootPrefix}config.yaml")
                ?: throw TtsPluginException("无法读取 config.yaml")
            val enginesEntry = findEntry(zip, "${rootPrefix}engines.yaml")

            val configText = zip.getInputStream(configEntry).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val configMap = MultiTtsYamlParser.parseRootMap(configText)

            val enginesMeta = LinkedHashMap<String, EngineMeta>()
            if (enginesEntry != null) {
                val enginesText = zip.getInputStream(enginesEntry).bufferedReader(Charsets.UTF_8).use { it.readText() }
                val enginesMap = MultiTtsYamlParser.parseRootMap(enginesText)
                @Suppress("UNCHECKED_CAST")
                val rawEngines = enginesMap["engines"] as? List<Map<String, Any?>> ?: emptyList()
                rawEngines.forEach { raw ->
                    val code = raw["code"]?.toString()?.trim().orEmpty()
                    if (code.isNotEmpty()) {
                        enginesMeta[code] = EngineMeta(
                            code = code,
                            name = raw["name"]?.toString()?.trim().orEmpty().ifBlank { code },
                            type = raw["type"]?.toString()?.trim().orEmpty().ifBlank { "inner" },
                            note = raw["note"]?.toString()?.trim().orEmpty()
                        )
                    }
                }
            }

            if (configMap.isEmpty()) {
                throw TtsPluginException("config.yaml 中未解析出任何发音人配置")
            }

            val packDatas = ArrayList<ImportedPackWithMeta>()
            val singleEngineCode = if (configMap.size == 1) configMap.keys.first() else null
            configMap.forEach { (engineCodeRaw, value) ->
                val engineCode = engineCodeRaw.trim()
                if (engineCode.isEmpty()) return@forEach
                @Suppress("UNCHECKED_CAST")
                val speakerMaps = value as? List<Map<String, Any?>> ?: return@forEach
                val safeCode = sanitizeEngineCode(engineCode)
                val engineDir = File(targetRootDir, safeCode)
                val stagingDir = File(targetRootDir, ".staging-$safeCode-${UUID.randomUUID()}")
                try {
                    stagingDir.mkdirs()
                    extractEngineFiles(
                        zip = zip,
                        entries = entries,
                        rootPrefix = rootPrefix,
                        engineCode = engineCode,
                        isSingleEngine = singleEngineCode == engineCode,
                        destDir = stagingDir
                    )

                    val extendDefaultsBySpeaker = LinkedHashMap<String, Map<String, String>>()
                    val speakers = speakerMaps.mapNotNull { raw ->
                        val parsed = parseSpeaker(raw, engineCode, engineDir, stagingDir) ?: return@mapNotNull null
                        if (parsed.extendDefaults.isNotEmpty()) {
                            extendDefaultsBySpeaker[parsed.descriptor.code] = parsed.extendDefaults
                        }
                        parsed.descriptor
                    }
                    if (speakers.isEmpty()) {
                        stagingDir.deleteRecursively()
                        return@forEach
                    }

                    swapDirectoryAtomically(stagingDir, engineDir)

                    val meta = enginesMeta[engineCode] ?: EngineMeta(
                        code = engineCode,
                        name = engineCode,
                        type = "inner",
                        note = ""
                    )
                    val isOffline = speakers.any { !it.isOnline }
                    packDatas.add(
                        ImportedPackWithMeta(
                            pack = TtsVoicePackData(
                                engineCode = engineCode,
                                engineName = meta.name,
                                engineType = meta.type,
                                note = meta.note,
                                packDir = engineDir,
                                speakers = speakers,
                                isOfflinePack = isOffline
                            ),
                            speakerExtendDefaults = extendDefaultsBySpeaker
                        )
                    )
                } catch (t: Throwable) {
                    stagingDir.deleteRecursively()
                    throw t
                }
            }

            if (packDatas.isEmpty()) {
                throw TtsPluginException("语音包内未包含有效的发音人条目")
            }
            return packDatas
        }
    }

    private fun swapDirectoryAtomically(stagingDir: File, targetDir: File) {
        if (!targetDir.exists()) {
            if (!stagingDir.renameTo(targetDir)) {
                copyDirectoryRecursively(stagingDir, targetDir)
                stagingDir.deleteRecursively()
            }
            return
        }
        val backupDir = File(targetDir.parentFile, ".backup-${targetDir.name}-${UUID.randomUUID()}")
        if (!targetDir.renameTo(backupDir)) {
            targetDir.deleteRecursively()
            if (!stagingDir.renameTo(targetDir)) {
                copyDirectoryRecursively(stagingDir, targetDir)
                stagingDir.deleteRecursively()
            }
            return
        }
        if (stagingDir.renameTo(targetDir)) {
            backupDir.deleteRecursively()
        } else {
            val copied = runCatching {
                copyDirectoryRecursively(stagingDir, targetDir)
                stagingDir.deleteRecursively()
            }.isSuccess
            if (copied) {
                backupDir.deleteRecursively()
            } else {
                targetDir.deleteRecursively()
                backupDir.renameTo(targetDir)
                throw TtsPluginException("替换语音包目录失败")
            }
        }
    }

    private fun copyDirectoryRecursively(src: File, dst: File) {
        if (src.isDirectory) {
            dst.mkdirs()
            src.listFiles().orEmpty().forEach { child ->
                copyDirectoryRecursively(child, File(dst, child.name))
            }
        } else {
            dst.parentFile?.mkdirs()
            src.inputStream().use { input ->
                FileOutputStream(dst).use { output ->
                    input.copyTo(output)
                }
            }
        }
    }

    private fun extractEngineFiles(
        zip: ZipFile,
        entries: List<ZipEntry>,
        rootPrefix: String,
        engineCode: String,
        isSingleEngine: Boolean,
        destDir: File
    ) {
        val canonicalDest = destDir.canonicalFile
        val canonicalDestPrefix = canonicalDest.path + File.separator
        val engineSubPrefix = "${rootPrefix}${engineCode}/"
        var totalExtractedBytes = 0L
        val buffer = ByteArray(16 * 1024)

        for (entry in entries) {
            val normalized = normalizeEntryName(entry.name)
            // Always validate every entry path to reject malicious archives upfront.
            val checkFile = File(canonicalDest, normalized.removePrefix(rootPrefix))
            if (!checkFile.canonicalPath.startsWith(canonicalDestPrefix) && checkFile.canonicalPath != canonicalDest.path) {
                throw TtsPluginException("检测到非法路径条目 (Zip Slip): ${entry.name}")
            }
            if (entry.isDirectory) continue
            if (!normalized.startsWith(rootPrefix)) continue

            val relativeToRoot = normalized.removePrefix(rootPrefix)
            if (relativeToRoot.isEmpty()) continue

            val shouldExtract = isSingleEngine ||
                normalized.startsWith(engineSubPrefix) ||
                relativeToRoot == "engines.yaml" ||
                relativeToRoot == "config.yaml"
            if (!shouldExtract) continue

            val targetFile = File(canonicalDest, relativeToRoot)
            val canonicalTarget = targetFile.canonicalFile
            if (!canonicalTarget.path.startsWith(canonicalDestPrefix)) {
                throw TtsPluginException("检测到非法解压路径: ${entry.name}")
            }
            canonicalTarget.parentFile?.mkdirs()
            zip.getInputStream(entry).use { input ->
                FileOutputStream(canonicalTarget).use { output ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        totalExtractedBytes += read
                        if (totalExtractedBytes > MAX_TOTAL_EXTRACTED_BYTES) {
                            throw TtsPluginException("语音包解压体积超过安全上限（1 GiB）")
                        }
                        output.write(buffer, 0, read)
                    }
                }
            }
        }
    }

    private data class ParsedSpeakerResult(
        val descriptor: TtsSpeakerDescriptor,
        val extendDefaults: Map<String, String>
    )

    private fun parseSpeaker(
        raw: Map<String, Any?>,
        engineCode: String,
        finalEngineDir: File,
        stagingDir: File
    ): ParsedSpeakerResult? {
        val code = raw["code"]?.toString()?.trim().orEmpty()
        val name = raw["name"]?.toString()?.trim().orEmpty().ifBlank { code }
        if (code.isEmpty()) return null

        val desc = raw["desc"]?.toString()?.trim().orEmpty()
        val locale = raw["locale"]?.toString()?.trim().orEmpty().ifBlank { "zh-CN" }
        val param = raw["param"]?.toString()?.trim().orEmpty()
        val sampleRate = raw["sampleRate"].asInt(24000).coerceAtLeast(8000)
        val speed = raw["speed"].asFloat(1.0f)
        val pitch = raw["pitch"].asFloat(1.0f)
        val volume = raw["volume"].asFloat(1.0f)

        // MultiTTS convention: gender 0 = female, 1 = male; type 0 = offline, 1 = online
        val rawGender = raw["gender"].asInt(-1)
        val mappedGender = when (rawGender) {
            0 -> TtsSpeakerDescriptor.GENDER_FEMALE
            1 -> TtsSpeakerDescriptor.GENDER_MALE
            else -> TtsSpeakerDescriptor.GENDER_UNKNOWN
        }
        val rawType = raw["type"].asInt(1)
        val isOnline = rawType != 0

        val extendUiRaw = raw["extendUI"]?.toString()?.trim().orEmpty()
        val styles = MultiTtsYamlParser.parseExtendUiStyles(extendUiRaw)
        val extendDefaults = MultiTtsYamlParser.parseExtendUiDefaults(extendUiRaw)

        val avatarRaw = raw["avatar"]?.toString()?.trim().orEmpty()
        val avatarPath = resolveAvatarPath(finalEngineDir, stagingDir, engineCode, avatarRaw)

        val groupName = when (mappedGender) {
            TtsSpeakerDescriptor.GENDER_FEMALE -> "女声"
            TtsSpeakerDescriptor.GENDER_MALE -> "男声"
            else -> if (isOnline) "在线" else "离线"
        }

        val tags = buildList {
            when (mappedGender) {
                TtsSpeakerDescriptor.GENDER_FEMALE -> add("女声")
                TtsSpeakerDescriptor.GENDER_MALE -> add("男声")
            }
            if (locale.isNotBlank()) add(locale)
            add(if (isOnline) "在线" else "离线")
            if (desc.isNotBlank()) add(desc)
        }

        return ParsedSpeakerResult(
            descriptor = TtsSpeakerDescriptor(
                code = code,
                name = name,
                groupName = groupName,
                gender = mappedGender,
                locale = locale,
                sampleRate = sampleRate,
                param = param,
                defaultSpeed = speed,
                defaultPitch = pitch,
                defaultVolume = volume,
                isOnline = isOnline,
                description = desc,
                avatarPath = avatarPath,
                tags = tags,
                styles = styles
            ),
            extendDefaults = extendDefaults
        )
    }

    private fun resolveAvatarPath(
        finalEngineDir: File,
        stagingDir: File,
        engineCode: String,
        avatar: String
    ): String {
        if (avatar.isBlank()) return ""
        val relativeCandidates = listOf(
            "$engineCode/avatar/$avatar",
            "avatar/$avatar",
            avatar
        )
        val match = relativeCandidates.firstOrNull { rel ->
            val file = File(stagingDir, rel)
            file.exists() && file.isFile
        } ?: return ""
        return File(finalEngineDir, match).absolutePath
    }

    private fun findConfigPrefix(entryNames: Set<String>): String? {
        if ("config.yaml" in entryNames) return ""
        val matching = entryNames.filter { name ->
            val parts = name.split('/')
            parts.size == 2 && parts[1] == "config.yaml"
        }
        return matching.singleOrNull()?.substringBefore("config.yaml")
    }

    private fun findEntry(zip: ZipFile, normalizedPath: String): ZipEntry? {
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val e = entries.nextElement()
            if (normalizeEntryName(e.name) == normalizedPath) return e
        }
        return null
    }

    private fun normalizeEntryName(name: String): String {
        return name.replace('\\', '/').trimStart('/')
    }

    private fun Any?.asInt(default: Int): Int {
        return when (this) {
            is Number -> this.toInt()
            is String -> this.trim().toIntOrNull() ?: this.trim().toDoubleOrNull()?.toInt() ?: default
            else -> default
        }
    }

    private fun Any?.asFloat(default: Float): Float {
        return when (this) {
            is Number -> this.toFloat()
            is String -> this.trim().toFloatOrNull() ?: default
            else -> default
        }
    }

    private data class EngineMeta(
        val code: String,
        val name: String,
        val type: String,
        val note: String
    )

    companion object {
        const val IMPORTER_ID: String = "builtin.multitts"
        private const val MAX_ENTRY_COUNT = 5_000
        private const val MAX_TOTAL_EXTRACTED_BYTES = 1024L * 1024L * 1024L

        fun sanitizeEngineCode(code: String): String {
            return code.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "default" }
        }
    }
}
