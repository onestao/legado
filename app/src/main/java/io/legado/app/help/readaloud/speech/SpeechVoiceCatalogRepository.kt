package io.legado.app.help.readaloud.speech

import android.content.Context
import android.speech.tts.TextToSpeech
import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.plugin.TtsVoicePackRepository
import io.legado.app.lib.dialogs.SelectItem
import io.legado.app.utils.GSON
import io.legado.tts.plugin.api.TtsEngineMode
import io.legado.tts.plugin.api.TtsEngineProvider

data class SpeechVoiceOption(
    val key: String,
    val engineType: String,
    val engineValue: String,
    val engineName: String,
    val speakerName: String,
    val toneID: String = "",
    val groupId: String = "",
    val groupName: String = "",
    val explicitSpeaker: Boolean = false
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
    val warning: String = ""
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
        includeSystem: Boolean = true
    ): List<SpeechVoiceEngineGroup> {
        return buildList {
            if (includeSystem) addAll(systemGroups(context))
            addAll(httpGroups(httpTtsList))
            addAll(pluginGroups())
        }
    }

    fun pluginGroups(
        engines: List<TtsVoicePackEngine> = TtsVoicePackRepository.safeAllEngines(),
        speakers: List<TtsVoicePackSpeaker> = TtsVoicePackRepository.safeAllSpeakers(),
        providers: List<TtsEngineProvider> = TtsPluginManager.safeAllProviders()
    ): List<SpeechVoiceEngineGroup> {
        val providerByCode = LinkedHashMap<String, TtsEngineProvider>()
        providers.forEach { provider ->
            val code = provider.descriptor.engineCode.trim()
            if (code.isNotEmpty()) providerByCode[code.lowercase()] = provider
        }
        val speakersByEngine = speakers.groupBy { it.engineCode.lowercase() }
        val engineByCode = LinkedHashMap<String, TtsVoicePackEngine>()
        engines.forEach { engineByCode[it.engineCode.lowercase()] = it }

        val allCodes = LinkedHashMap<String, String>()
        engines.forEach { allCodes[it.engineCode.lowercase()] = it.engineCode }
        providers.forEach { provider ->
            val code = provider.descriptor.engineCode.trim()
            if (code.isNotEmpty() && code.lowercase() !in allCodes) {
                allCodes[code.lowercase()] = code
            }
        }

        return allCodes.mapNotNull { (lowerCode, engineCode) ->
            val engine = engineByCode[lowerCode]
            val provider = providerByCode[lowerCode]
                ?: providers.firstOrNull { it.supportsEngine(engineCode) }
            val packSpeakers = speakersByEngine[lowerCode].orEmpty()
            val builtInSpeakers = if (packSpeakers.isEmpty()) {
                runCatching { provider?.builtInSpeakers().orEmpty() }.getOrDefault(emptyList())
            } else {
                emptyList()
            }

            val options = if (packSpeakers.isNotEmpty()) {
                packSpeakers.map { sp ->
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
                        explicitSpeaker = true
                    )
                }
            } else if (builtInSpeakers.isNotEmpty()) {
                builtInSpeakers.map { sp ->
                    SpeechVoiceOption(
                        key = "plugin:$engineCode:${sp.code}",
                        engineType = SpeechRoute.ENGINE_PLUGIN,
                        engineValue = engineCode,
                        engineName = provider?.descriptor?.displayName?.ifBlank { engineCode } ?: engineCode,
                        speakerName = sp.name.ifBlank { sp.code },
                        toneID = sp.code,
                        groupId = if (sp.isOnline) "online" else "offline",
                        groupName = sp.groupName.ifBlank { if (sp.isOnline) "在线" else "离线" },
                        explicitSpeaker = true
                    )
                }
            } else if (provider != null) {
                listOf(
                    SpeechVoiceOption(
                        key = "plugin:$engineCode:default",
                        engineType = SpeechRoute.ENGINE_PLUGIN,
                        engineValue = engineCode,
                        engineName = provider.descriptor.displayName.ifBlank { engineCode },
                        speakerName = provider.descriptor.displayName.ifBlank { engineCode },
                        explicitSpeaker = false
                    )
                )
            } else {
                emptyList()
            }

            if (options.isEmpty() && engine == null) return@mapNotNull null

            val emotionMap = LinkedHashMap<String, SpeechEmotion>()
            packSpeakers.forEach { sp ->
                TtsPluginManager.parseStylesJson(sp.stylesJson).forEach { style ->
                    if (style.code !in emotionMap) {
                        emotionMap[style.code] = SpeechEmotion(style.name, style.code)
                    }
                }
            }
            builtInSpeakers.forEach { sp ->
                sp.styles.forEach { style ->
                    if (style.code !in emotionMap) {
                        emotionMap[style.code] = SpeechEmotion(style.name, style.code)
                    }
                }
            }

            val warning = if (provider == null) "未安装或未启用对应插件" else ""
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
                warning = warning
            )
        }
    }

    fun httpGroups(httpTtsList: List<HttpTTS>): List<SpeechVoiceEngineGroup> {
        return httpTtsList.map { httpTts ->
            val emotions = emotions(httpTts)
            val speakerGroups = speakerGroups(httpTts)
            val speakerWarning = if (httpTts.speakersJson.isNotBlank() && speakerGroups.isEmpty()) {
                "发言人 JSON 无效"
            } else {
                ""
            }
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
                            explicitSpeaker = true
                        )
                    }
                }
            }
            val subtitle = buildList {
                val explicitCount = options.count { it.explicitSpeaker }
                if (explicitCount > 0) add("${explicitCount} 个发言人")
                if (emotions.isNotEmpty()) add("${emotions.size} 个情绪")
                if (speakerWarning.isNotBlank()) add(speakerWarning)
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
                warning = speakerWarning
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
        val httpGroups = httpGroups(httpTtsList)
        val activePluginGroups = pluginGroups().filter { it.warning.isBlank() }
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
}
