package io.legado.app.help.readaloud.speech

import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.plugin.FileTtsHostAdapter

enum class RouteAvailabilityStatus {
    AVAILABLE,
    PLUGIN_ENGINE_DISABLED,
    PLUGIN_SPEAKER_DISABLED,
    PLUGIN_SPEAKER_REMOVED,
    PLUGIN_UNAVAILABLE,
    HTTP_ARCHIVED,
    HTTP_MISSING,
    SPEAKER_BLOCKED,
    SPEAKER_MISSING
}

data class RouteAvailability(
    val status: RouteAvailabilityStatus,
    val badgeLabel: String = "",
    val detail: String = ""
) {
    val playable: Boolean
        get() = status == RouteAvailabilityStatus.AVAILABLE

    /** True when the user explicitly disabled or archived this engine (must not markInvalidRoute). */
    val isUserSuppressed: Boolean
        get() = status == RouteAvailabilityStatus.PLUGIN_ENGINE_DISABLED ||
            status == RouteAvailabilityStatus.HTTP_ARCHIVED ||
            status == RouteAvailabilityStatus.PLUGIN_SPEAKER_DISABLED ||
            status == RouteAvailabilityStatus.PLUGIN_SPEAKER_REMOVED
}

/**
 * Single source of truth distinguishing "exists structurally" from "allowed to read aloud".
 */
object SpeechRouteAvailability {

    fun evaluate(
        route: SpeechRoute?,
        httpById: Map<Long, HttpTTS> = safeHttpById(),
        checkBlocked: Boolean = true
    ): RouteAvailability {
        if (route == null || !route.isConfigured) {
            return RouteAvailability(RouteAvailabilityStatus.AVAILABLE)
        }
        if (TtsPluginManager.isFileEngineCode(route.engineValue) &&
            route.engineType != SpeechRoute.ENGINE_PLUGIN) {
            return RouteAvailability(
                status = RouteAvailabilityStatus.PLUGIN_UNAVAILABLE,
                badgeLabel = "文件插件不可用",
                detail = "文件插件音色需要明确的插件路由"
            )
        }
        return when (route.engineType) {
            SpeechRoute.ENGINE_HTTP -> {
                val id = route.engineValue.toLongOrNull()
                val source = id?.let { httpById[it] }
                when {
                    id == null || source == null -> RouteAvailability(
                        status = RouteAvailabilityStatus.HTTP_MISSING,
                        badgeLabel = "已删除",
                        detail = "HTTP 音源不存在"
                    )
                    TtsEngineMetadataStore.isHttpArchived(id) -> RouteAvailability(
                        status = RouteAvailabilityStatus.HTTP_ARCHIVED,
                        badgeLabel = "已归档",
                        detail = "已移入失效归档"
                    )
                    checkBlocked && safeIsBlocked(route) -> RouteAvailability(
                        status = RouteAvailabilityStatus.SPEAKER_BLOCKED,
                        badgeLabel = "已失效",
                        detail = "该发言人已被标记失效"
                    )
                    route.toneID.isNotBlank() && hasMissingHttpSpeaker(source, route.toneID) -> RouteAvailability(
                        status = RouteAvailabilityStatus.SPEAKER_MISSING,
                        badgeLabel = "音色失效",
                        detail = "音源目录中已不存在该音色"
                    )
                    else -> RouteAvailability(RouteAvailabilityStatus.AVAILABLE)
                }
            }
            SpeechRoute.ENGINE_PLUGIN -> {
                val code = route.engineValue
                val resourceFailure by lazy {
                    runCatching { TtsPluginManager.playbackResourceFailure(code) }
                        .getOrElse { "无法读取本机插件引擎配置或语音包" }
                }
                val dynamicStatus by lazy { TtsPluginManager.dynamicToneStatus(code, route.toneID) }
                val speakerSuppression = TtsEngineMetadataStore.pluginSpeakerPlaybackSuppression(code, route.toneID)
                when {
                    speakerSuppression == PluginSpeakerStatus.REMOVED -> RouteAvailability(
                        status = RouteAvailabilityStatus.PLUGIN_SPEAKER_REMOVED,
                        badgeLabel = "已从本机移除",
                        detail = "该发音人已从本机目录移除，可在发音人管理恢复"
                    )
                    speakerSuppression == PluginSpeakerStatus.DISABLED -> RouteAvailability(
                        status = RouteAvailabilityStatus.PLUGIN_SPEAKER_DISABLED,
                        badgeLabel = if (route.toneID.isBlank()) "默认音色不明确" else "已停用",
                        detail = if (route.toneID.isBlank()) "存在停用或已移除发音人，默认音色不明确，请选择具体可用发音人"
                            else "该发音人已停用，可在发音人管理恢复"
                    )
                    TtsPluginManager.isEngineManuallyDisabled(code) -> RouteAvailability(
                        status = RouteAvailabilityStatus.PLUGIN_ENGINE_DISABLED,
                        badgeLabel = "已停用",
                        detail = "已在插件管理中停用"
                    )
                    TtsPluginManager.isFileEngineCode(code) && resourceFailure != null -> RouteAvailability(
                        status = RouteAvailabilityStatus.PLUGIN_UNAVAILABLE,
                        badgeLabel = "文件插件不可用",
                        detail = resourceFailure.orEmpty()
                    )
                    TtsPluginManager.findProvider(code, includeDisabled = false) == null -> RouteAvailability(
                        status = RouteAvailabilityStatus.PLUGIN_UNAVAILABLE,
                        badgeLabel = "未启用",
                        detail = "对应插件未安装或未启用"
                    )
                    resourceFailure != null -> RouteAvailability(
                        status = RouteAvailabilityStatus.PLUGIN_UNAVAILABLE,
                        badgeLabel = "引擎或语音包不可用",
                        detail = resourceFailure.orEmpty()
                    )
                    runCatching { TtsPluginManager.missingRequiredConfigFields(code).isNotEmpty() }
                        .getOrDefault(false) -> RouteAvailability(
                        status = RouteAvailabilityStatus.PLUGIN_UNAVAILABLE,
                        badgeLabel = "缺少配置",
                        detail = "引擎缺少必填配置"
                    )
                    TtsPluginManager.isFileEngineCode(code) && !FileTtsHostAdapter.containsSpeaker(code, route.toneID) -> RouteAvailability(
                        status = RouteAvailabilityStatus.SPEAKER_MISSING,
                        badgeLabel = "音色不可用",
                        detail = "请选择文件插件当前清单中的具体音色"
                    )
                    dynamicStatus == TtsPluginManager.DynamicVoiceStatus.MISSING -> RouteAvailability(
                        status = RouteAvailabilityStatus.SPEAKER_MISSING,
                        badgeLabel = "音色不可用", detail = "当前来源确认不再提供此音色"
                    )
                    dynamicStatus == TtsPluginManager.DynamicVoiceStatus.UNKNOWN -> RouteAvailability(
                        status = RouteAvailabilityStatus.PLUGIN_UNAVAILABLE,
                        badgeLabel = "来源未核对", detail = "历史音色已保留，请选择已核对的音色"
                    )
                    dynamicStatus == TtsPluginManager.DynamicVoiceStatus.VERIFIED &&
                        !TtsPluginManager.dynamicStyleAllowed(code, route.toneID, route.emotionTag) -> RouteAvailability(
                        status = RouteAvailabilityStatus.SPEAKER_MISSING,
                        badgeLabel = "风格不可用", detail = "当前动态音色不支持此风格"
                    )
                    checkBlocked && safeIsBlocked(route) -> RouteAvailability(
                        status = RouteAvailabilityStatus.SPEAKER_BLOCKED,
                        badgeLabel = "已失效",
                        detail = "该发言人已被标记失效"
                    )
                    else -> RouteAvailability(RouteAvailabilityStatus.AVAILABLE)
                }
            }
            else -> {
                if (checkBlocked && safeIsBlocked(route)) {
                    RouteAvailability(
                        status = RouteAvailabilityStatus.SPEAKER_BLOCKED,
                        badgeLabel = "已失效",
                        detail = "该发言人已被标记失效"
                    )
                } else {
                    RouteAvailability(RouteAvailabilityStatus.AVAILABLE)
                }
            }
        }
    }

    fun isPlayable(
        route: SpeechRoute?,
        httpById: Map<Long, HttpTTS> = safeHttpById()
    ): Boolean = evaluate(route, httpById).playable

    fun statusSuffixForDisplay(
        route: SpeechRoute?,
        httpById: Map<Long, HttpTTS> = safeHttpById()
    ): String? {
        val eval = evaluate(route, httpById)
        return eval.badgeLabel.takeIf { it.isNotBlank() && !eval.playable }
    }

    private fun hasMissingHttpSpeaker(source: HttpTTS, toneID: String): Boolean {
        val speakers = SpeechVoiceCatalogRepository.speakerGroups(source).flatMap { it.items }
        return speakers.isNotEmpty() && speakers.none { it.toneID == toneID }
    }

    private fun safeHttpById(): Map<Long, HttpTTS> {
        return runCatching { appDb.httpTTSDao.all.associateBy { it.id } }.getOrDefault(emptyMap())
    }

    private fun safeIsBlocked(route: SpeechRoute): Boolean {
        return runCatching { SpeechVoiceGroupRepository.isBlockedRoute(route) }.getOrDefault(false)
    }
}
