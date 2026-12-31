package io.legado.app.help.readaloud.speech

import android.content.Context
import android.speech.tts.TextToSpeech
import com.google.gson.JsonParser
import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.plugin.FileTtsHostAdapter
import io.legado.app.help.readaloud.plugin.FileTtsHostIdentity
import io.legado.app.help.readaloud.plugin.TtsVoicePackRepository
import io.legado.app.lib.dialogs.SelectItem
import io.legado.app.utils.GSON
import io.legado.tts.plugin.api.TtsEngineMode
import io.legado.tts.plugin.api.TtsEngineProvider
import java.io.File

data class SpeechVoiceOption(
    val key: String,
    val engineType: String,
    val engineValue: String,
    val engineName: String,
    val speakerName: String,
    val toneID: String = "",
    val groupId: String = "",
    val groupName: String = "",
    val explicitSpeaker: Boolean = false,
    val description: String = "",
    val avatarPath: String = "",
    val tags: List<String> = emptyList(),
    val gender: Int = 0,
    val styles: List<SpeechEmotion> = emptyList(),
    val speed: Float = 1.0f,
    val pitch: Float = 1.0f,
    val volume: Float = 1.0f,
    val sampleRate: Int = 24000,
    val locale: String = ""
) {
    fun toRoute(emotion: SpeechEmotion? = null, source: String = SpeechRoute.SOURCE_MANUAL): SpeechRoute {
        return SpeechRoute(
            engineType = engineType,
            engineValue = engineValue,
            speakerName = speakerName,
            toneID = toneID,
            emotionName = emotion?.emotionName.orEmpty(),
            emotionTag = emotion?.emotionTag.orEmpty(),
            groupId = groupId,
            groupName = groupName,
            source = source
        )
    }
}

data class SpeechVoiceEngineGroup(
    val key: String,
    val title: String,
    val subtitle: String,
    val engineType: String,
    val engineValue: String,
    val options: List<SpeechVoiceOption>,
    val emotions: List<SpeechEmotion> = emptyList(),
    val loginKey: String = "",
    val loginUrl: String? = null,
    val warning: String = "",
    val hasPerSpeakerStyles: Boolean = false
)

object SpeechVoiceCatalogRepository {

    fun speakerGroups(source: HttpTTS): List<SpeechCatalogGroup<SpeechSpeaker>> {
        val legacy = NextEdgeVoiceCatalog.groups(source)
        if (source.speakersJson.isBlank()) return legacy
        val declared = SpeechVoiceCatalogParser.parseSpeakerGroups(source.speakersJson)
        if (legacy.isEmpty()) return declared
        val knownIds = legacy.flatMap { it.items }.map { it.toneID }.toSet()
        return declared.map { group -> group.copy(items = group.items.filter { it.toneID in knownIds }) }
            .filter { it.items.isNotEmpty() }
    }

    fun emotions(source: HttpTTS): List<SpeechEmotion> {
        val legacy = NextEdgeVoiceCatalog.styles(source)
        if (source.emotionsJson.isBlank()) return legacy
        val declared = SpeechVoiceCatalogParser.flattenEmotions(source.emotionsJson)
        if (NextEdgeVoiceCatalog.groups(source).isEmpty()) return declared
        val knownTags = legacy.map { it.emotionTag }.toSet()
        return declared.filter { it.emotionTag in knownTags }
    }

    fun allGroups(
        context: Context,
        httpTtsList: List<HttpTTS>,
        includeSystem: Boolean = true,
        includeArchived: Boolean = false,
        includeDisabledPlugins: Boolean = false
    ): List<SpeechVoiceEngineGroup> {
        return io.legado.app.help.knowledge.KnowledgeVoiceCatalog.enrichGroups(buildList {
            if (includeSystem) addAll(systemGroups(context))
            addAll(httpGroups(httpTtsList, includeArchived = includeArchived))
            addAll(pluginGroups(includeDisabled = includeDisabledPlugins))
        })
    }

    fun pluginGroups(
        engines: List<TtsVoicePackEngine> = TtsVoicePackRepository.safeAllEngines(),
        speakers: List<TtsVoicePackSpeaker> = TtsVoicePackRepository.safeAllSpeakers(),
        providers: List<TtsEngineProvider> = TtsPluginManager.safeAllProviders(includeDisabled = true),
        includeDisabled: Boolean = false,
        disabledCheck: (String) -> Boolean = TtsPluginManager::isEngineManuallyDisabled,
        includeSuppressedSpeakers: Boolean = false
    ): List<SpeechVoiceEngineGroup> {
        // Never let APK Room rows or alias-supporting providers shadow the reserved namespace.
        val apkProviders = providers.filterNot { FileTtsHostIdentity.reserved(it.descriptor.engineCode) }
        val apkEngines = engines.filterNot { FileTtsHostIdentity.reserved(it.engineCode) }
        val apkSpeakers = speakers.filterNot { FileTtsHostIdentity.reserved(it.engineCode) }
        val providerByCode = LinkedHashMap<String, TtsEngineProvider>()
        apkProviders.forEach { provider ->
            val code = provider.descriptor.engineCode.trim()
            if (code.isNotEmpty()) providerByCode[code.lowercase()] = provider
        }
        val speakersByEngine = apkSpeakers.groupBy { it.engineCode.lowercase() }
        val engineByCode = LinkedHashMap<String, TtsVoicePackEngine>()
        apkEngines.forEach { engineByCode[it.engineCode.lowercase()] = it }

        val allCodes = LinkedHashMap<String, String>()
        apkEngines.forEach { allCodes[it.engineCode.lowercase()] = it.engineCode }
        apkProviders.forEach { provider ->
            val code = provider.descriptor.engineCode.trim()
            if (code.isNotEmpty() && code.lowercase() !in allCodes) {
                allCodes[code.lowercase()] = code
            }
        }

        val apkGroups = allCodes.mapNotNull { (lowerCode, engineCode) ->
            val engine = engineByCode[lowerCode]
            val provider = providerByCode[lowerCode]
                ?: apkProviders.firstOrNull { it.supportsEngine(engineCode) }
            val canonicalCode = provider?.descriptor?.engineCode?.trim()?.ifBlank { engineCode } ?: engineCode
            val manuallyDisabled = disabledCheck(canonicalCode) || disabledCheck(engineCode)
            if (manuallyDisabled && !includeDisabled) {
                return@mapNotNull null
            }
            val packSpeakers = speakersByEngine[lowerCode].orEmpty()
            val builtInSpeakers = if (packSpeakers.isEmpty()) {
                runCatching { provider?.builtInSpeakers().orEmpty() }.getOrDefault(emptyList())
            } else {
                emptyList()
            }

            val rawOptions = if (packSpeakers.isNotEmpty()) {
                packSpeakers.map { sp ->
                    val speakerStyles = TtsPluginManager.parseStylesJson(sp.stylesJson)
                        .map { SpeechEmotion(it.name, it.code) }
                    val tags = parseStringArrayJson(sp.tagsJson)
                    SpeechVoiceOption(
                        key = "plugin:$engineCode:${sp.code}",
                        engineType = SpeechRoute.ENGINE_PLUGIN,
                        engineValue = engineCode,
                        engineName = engine?.name?.ifBlank { engineCode }
                            ?: provider?.descriptor?.displayName?.ifBlank { engineCode }
                            ?: engineCode,
                        speakerName = sp.name.ifBlank { sp.code },
                        toneID = sp.code,
                        groupId = if (sp.isOnline) "online" else "offline",
                        groupName = sp.groupName.ifBlank { if (sp.isOnline) "在线" else "离线" },
                        explicitSpeaker = true,
                        description = sp.desc,
                        avatarPath = sp.avatarPath,
                        tags = tags,
                        gender = sp.gender,
                        styles = speakerStyles,
                        speed = sp.speed,
                        pitch = sp.pitch,
                        volume = sp.volume,
                        sampleRate = sp.sampleRate,
                        locale = sp.locale
                    )
                }
            } else if (builtInSpeakers.isNotEmpty()) {
                builtInSpeakers.map { sp ->
                    val speakerStyles = sp.styles.map { SpeechEmotion(it.name, it.code) }
                    SpeechVoiceOption(
                        key = "plugin:$engineCode:${sp.code}",
                        engineType = SpeechRoute.ENGINE_PLUGIN,
                        engineValue = engineCode,
                        engineName = engine?.name?.ifBlank { null }
                            ?: provider?.descriptor?.displayName?.ifBlank { engineCode }
                            ?: engineCode,
                        speakerName = sp.name.ifBlank { sp.code },
                        toneID = sp.code,
                        groupId = if (sp.isOnline) "online" else "offline",
                        groupName = sp.groupName.ifBlank { if (sp.isOnline) "在线" else "离线" },
                        explicitSpeaker = true,
                        description = sp.description,
                        avatarPath = sp.avatarPath,
                        tags = sp.tags,
                        gender = sp.gender,
                        styles = speakerStyles,
                        speed = sp.defaultSpeed,
                        pitch = sp.defaultPitch,
                        volume = sp.defaultVolume,
                        sampleRate = sp.sampleRate,
                        locale = sp.locale
                    )
                }
            } else if (provider != null) {
                listOf(
                    SpeechVoiceOption(
                        key = "plugin:$engineCode:default",
                        engineType = SpeechRoute.ENGINE_PLUGIN,
                        engineValue = engineCode,
                        engineName = engine?.name?.ifBlank { null }
                            ?: provider.descriptor.displayName.ifBlank { engineCode },
                        speakerName = engine?.name?.ifBlank { null }
                            ?: provider.descriptor.displayName.ifBlank { engineCode },
                        explicitSpeaker = false,
                        description = provider.descriptor.description
                    )
                )
            } else {
                emptyList()
            }

            val options = if (includeSuppressedSpeakers) rawOptions else {
                val suppressed = TtsEngineMetadataStore.pluginSpeakerStatuses(engineCode)
                rawOptions.filter { voice ->
                    if (voice.toneID.isBlank()) suppressed.isEmpty() else voice.toneID !in suppressed
                }
            }
            // Filter after choosing the actual catalog; suppressing the last pack row
            // must not expose built-in/default fallback as a new selectable voice.
            if (options.isEmpty() && engine == null) return@mapNotNull null

            val emotionMap = LinkedHashMap<String, SpeechEmotion>()
            options.forEach { opt ->
                opt.styles.forEach { style ->
                    if (style.emotionTag !in emotionMap) {
                        emotionMap[style.emotionTag] = style
                    }
                }
            }

            val styleSignatures = options
                .filter { it.explicitSpeaker }
                .map { it.styles.map { s -> s.emotionTag }.toSet() }
            val nonEmptyStyleSets = styleSignatures.filter { it.isNotEmpty() }.distinct()
            val hasEmptyAndNonEmpty = styleSignatures.any { it.isEmpty() } && nonEmptyStyleSets.isNotEmpty()
            val hasPerSpeakerStyles = nonEmptyStyleSets.size >= 2 || hasEmptyAndNonEmpty

            val baseWarning = resolvePluginWarning(engineCode, engine, provider)
            val warning = when {
                manuallyDisabled -> "已在插件管理中停用"
                else -> baseWarning
            }
            val title = engine?.name?.ifBlank { engineCode }
                ?: provider?.descriptor?.displayName?.ifBlank { engineCode }
                ?: engineCode
            val modeLabel = when {
                engine?.isOffline == true -> "离线语音包"
                provider?.descriptor?.mode == TtsEngineMode.OFFLINE -> "插件离线"
                provider?.descriptor?.mode == TtsEngineMode.HYBRID -> "插件混合"
                else -> "插件在线"
            }
            val subtitle = buildList {
                add(modeLabel)
                val explicitCount = options.count { it.explicitSpeaker }
                if (explicitCount > 0) add("${explicitCount} 个发言人")
                if (emotionMap.isNotEmpty()) add("${emotionMap.size} 个风格")
                if (warning.isNotBlank()) add(warning)
            }.joinToString(" · ")

            SpeechVoiceEngineGroup(
                key = "plugin:$engineCode",
                title = title,
                subtitle = subtitle,
                engineType = SpeechRoute.ENGINE_PLUGIN,
                engineValue = engineCode,
                options = options,
                emotions = emotionMap.values.toList(),
                warning = warning,
                hasPerSpeakerStyles = hasPerSpeakerStyles
            )
        }
        return apkGroups + filePluginGroups(providers, includeDisabled, includeSuppressedSpeakers)
    }

    private fun filePluginGroups(
        providers: List<TtsEngineProvider>,
        includeDisabled: Boolean,
        includeSuppressedSpeakers: Boolean
    ): List<SpeechVoiceEngineGroup> = FileTtsHostAdapter.catalogEntries().mapNotNull { entry ->
        val provider = entry.provider ?: return@mapNotNull null
        if (providers.none { it === provider } || (!includeDisabled && !entry.ready)) return@mapNotNull null
        val code = entry.record.engineId.canonicalEngineCode
        val suppressed = if (includeSuppressedSpeakers) emptyMap()
            else TtsEngineMetadataStore.pluginSpeakerStatuses(code)
        val title = provider.descriptor.displayName.ifBlank { code }
        val options = entry.speakers.filter { FileTtsHostIdentity.exactSpeaker(code, it.code) && it.code !in suppressed }
            .map { sp ->
                SpeechVoiceOption(
                    key = "plugin:$code:${sp.code}", engineType = SpeechRoute.ENGINE_PLUGIN,
                    engineValue = code, engineName = title, speakerName = sp.name.ifBlank { sp.code },
                    toneID = sp.code, groupId = "online", groupName = sp.groupName.ifBlank { "在线" },
                    explicitSpeaker = true, description = sp.description, avatarPath = sp.avatarPath,
                    tags = sp.tags, gender = sp.gender, styles = sp.styles.map { SpeechEmotion(it.name, it.code) },
                    speed = sp.defaultSpeed, pitch = sp.defaultPitch, volume = sp.defaultVolume,
                    sampleRate = sp.sampleRate, locale = sp.locale
                )
            }
        val emotions = options.flatMap { it.styles }.distinctBy { it.emotionTag }
        val signatures = options.map { it.styles.map { style -> style.emotionTag }.toSet() }.distinct()
        SpeechVoiceEngineGroup(
            key = "plugin:$code", title = title,
            subtitle = listOf("文件插件在线", "${options.size} 个发言人", entry.warning.orEmpty()).filter { it.isNotBlank() }.joinToString(" · "),
            engineType = SpeechRoute.ENGINE_PLUGIN, engineValue = code,
            options = options, emotions = emotions, warning = entry.warning.orEmpty(),
            hasPerSpeakerStyles = signatures.size > 1
        )
    }

    fun httpGroups(
        httpTtsList: List<HttpTTS>,
        includeArchived: Boolean = false
    ): List<SpeechVoiceEngineGroup> {
        return httpTtsList.mapNotNull { httpTts ->
            val archived = TtsEngineMetadataStore.isHttpArchived(httpTts.id)
            if (archived && !includeArchived) return@mapNotNull null
            val emotions = emotions(httpTts)
            val speakerGroups = speakerGroups(httpTts)
            val speakerWarning = if (httpTts.speakersJson.isNotBlank() && speakerGroups.isEmpty()) {
                "发言人 JSON 无效"
            } else {
                ""
            }
            val warning = listOf(
                "已移入失效归档".takeIf { archived },
                speakerWarning.takeIf { it.isNotBlank() }
            ).filterNotNull().joinToString(" · ")
            val options = if (speakerGroups.isEmpty()) {
                listOf(
                    SpeechVoiceOption(
                        key = "http:${httpTts.id}:default",
                        engineType = SpeechRoute.ENGINE_HTTP,
                        engineValue = httpTts.id.toString(),
                        engineName = httpTts.name.ifBlank { "HTTP TTS" },
                        speakerName = httpTts.name.ifBlank { "HTTP TTS" },
                        explicitSpeaker = false
                    )
                )
            } else {
                speakerGroups.flatMap { group ->
                    group.items.map { speaker ->
                        SpeechVoiceOption(
                            key = "http:${httpTts.id}:${speaker.groupId}:${speaker.toneID}",
                            engineType = SpeechRoute.ENGINE_HTTP,
                            engineValue = httpTts.id.toString(),
                            engineName = httpTts.name.ifBlank { "HTTP TTS" },
                            speakerName = speaker.speakerName,
                            toneID = speaker.toneID,
                            groupId = speaker.groupId,
                            groupName = speaker.groupName,
                            explicitSpeaker = true,
                            tags = speaker.tags
                        )
                    }
                }
            }
            val subtitle = buildList {
                val explicitCount = options.count { it.explicitSpeaker }
                if (explicitCount > 0) add("${explicitCount} 个发言人")
                if (emotions.isNotEmpty()) add("${emotions.size} 个情绪")
                if (warning.isNotBlank()) add(warning)
            }.joinToString(" · ").ifBlank { "普通 HTTP TTS" }
            SpeechVoiceEngineGroup(
                key = "http:${httpTts.id}",
                title = httpTts.name.ifBlank { "HTTP TTS" },
                subtitle = subtitle,
                engineType = SpeechRoute.ENGINE_HTTP,
                engineValue = httpTts.id.toString(),
                options = options,
                emotions = emotions,
                loginKey = httpTts.id.toString(),
                loginUrl = httpTts.loginUrl,
                warning = warning
            )
        }
    }

    fun systemGroups(context: Context): List<SpeechVoiceEngineGroup> {
        val engines = runCatching {
            val tts = TextToSpeech(context.applicationContext, null)
            try {
                tts.engines.map { it.label.toString() to it.name }
            } finally {
                tts.shutdown()
            }
        }.getOrDefault(emptyList())
        return (listOf("系统默认" to "") + engines)
            .distinctBy { it.second }
            .map { (title, value) ->
                val engineValue = GSON.toJson(SelectItem(title, value))
                val option = SpeechVoiceOption(
                    key = "system:$value",
                    engineType = SpeechRoute.ENGINE_SYSTEM,
                    engineValue = engineValue,
                    engineName = title,
                    speakerName = title,
                    explicitSpeaker = false
                )
                SpeechVoiceEngineGroup(
                    key = "system:$value",
                    title = title,
                    subtitle = if (value.isBlank()) "系统默认" else "系统 TTS",
                    engineType = SpeechRoute.ENGINE_SYSTEM,
                    engineValue = engineValue,
                    options = listOf(option)
                )
            }
    }

    fun assignableRoutes(httpTtsList: List<HttpTTS>): List<SpeechRoute> {
        val httpGroups = httpGroups(httpTtsList, includeArchived = false)
        val activePluginGroups = pluginGroups(includeDisabled = false).filter { it.warning.isBlank() }
        val explicitVoices = (httpGroups + activePluginGroups)
            .flatMap { group -> group.options.map { it to group.emotions.firstOrNull() } }
            .filter { (option, _) -> option.explicitSpeaker }
            .map { (option, emotion) -> option.toRoute(emotion, SpeechRoute.SOURCE_AUTO) }
            .filterNot(SpeechVoiceGroupRepository::isBlockedRoute)
        if (explicitVoices.isNotEmpty()) return explicitVoices
        val defaults = (httpGroups + activePluginGroups)
            .flatMap { group -> group.options.map { it.toRoute(group.emotions.firstOrNull(), SpeechRoute.SOURCE_AUTO) } }
            .filterNot(SpeechVoiceGroupRepository::isBlockedRoute)
        if (defaults.isNotEmpty()) return defaults
        val systemDefault = SpeechRoute(
            engineType = SpeechRoute.ENGINE_SYSTEM,
            engineValue = GSON.toJson(SelectItem("系统默认", "")),
            speakerName = "系统默认",
            source = SpeechRoute.SOURCE_AUTO
        )
        return listOf(systemDefault).filterNot(SpeechVoiceGroupRepository::isBlockedRoute)
    }

    private fun resolvePluginWarning(
        engineCode: String,
        engine: TtsVoicePackEngine?,
        provider: TtsEngineProvider?
    ): String {
        if (provider == null) return "未安装或未启用对应插件"
        val missing = runCatching {
            TtsPluginManager.missingRequiredConfigFields(engineCode)
        }.getOrDefault(emptyList())
        if (missing.isNotEmpty()) {
            return "缺少必填配置：${missing.joinToString("、") { it.label }}"
        }
        val requiresOfflinePack = engine?.isOffline == true || provider.descriptor.mode == TtsEngineMode.OFFLINE
        if (requiresOfflinePack) {
            val packDir = engine?.packPath?.takeIf { it.isNotBlank() }?.let(::File)
            val valid = packDir != null && packDir.exists() && packDir.isDirectory &&
                runCatching { provider.validatePack(packDir) }.getOrDefault(false)
            if (engine != null && !valid) {
                return "离线语音包缺失或校验未通过"
            }
        }
        return ""
    }

    private fun parseStringArrayJson(json: String?): List<String> {
        val raw = json?.trim().orEmpty()
        if (raw.isEmpty() || raw == "[]") return emptyList()
        return runCatching {
            val root = JsonParser.parseString(raw)
            if (!root.isJsonArray) return emptyList()
            buildList {
                for (elem in root.asJsonArray) {
                    if (elem != null && elem.isJsonPrimitive) {
                        val value = elem.asString.trim()
                        if (value.isNotEmpty()) add(value)
                    }
                }
            }
        }.getOrDefault(emptyList())
    }
}
