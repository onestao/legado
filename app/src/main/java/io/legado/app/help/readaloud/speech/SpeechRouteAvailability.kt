package io.legado.app.help.readaloud.speech

import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.readaloud.plugin.TtsPluginManager

enum class RouteAvailabilityStatus {
    AVAILABLE,
    PLUGIN_ENGINE_DISABLED,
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
            status == RouteAvailabilityStatus.HTTP_ARCHIVED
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
                when {
                    TtsPluginManager.isEngineManuallyDisabled(code) -> RouteAvailability(
                        status = RouteAvailabilityStatus.PLUGIN_ENGINE_DISABLED,
                        badgeLabel = "已停用",
                        detail = "已在插件管理中停用"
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
