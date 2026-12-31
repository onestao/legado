package io.legado.app.help.readaloud.speech

import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.plugin.file.FileTtsCacheIdentity
import io.legado.tts.plugin.api.TtsCancellationSignal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream

/** A stale snapshot is a cancelled request, not a provider failure or blacklist verdict. */
internal class StaleFilePluginSynthesisException :
    CancellationException("文件音源已变化，请重新加载当前朗读")

/** Immutable generation/config identity captured before constructing a cache key. */
internal data class FilePluginPlaybackFence(
    val route: SpeechRoute,
    val expected: FileTtsCacheIdentity,
    val publicationEpoch: Long
) {
    val cacheKeyPrefix get() = expected.cacheKeyPrefix

    fun isCurrent(): Boolean = TtsPluginManager.isFileCacheIdentityCurrent(route.engineValue, expected, publicationEpoch) &&
        SpeechRouteAvailability.isPlayable(route)

    fun requireCurrent() {
        if (!isCurrent()) throw StaleFilePluginSynthesisException()
    }

    /** Short filesystem publication or read admission, never blocking synthesis under the lock. */
    fun <T : Any> whileCurrent(action: () -> T): T =
        TtsPluginManager.withFileCacheIdentityCurrent(route.engineValue, expected, publicationEpoch) {
            if (!SpeechRouteAvailability.isPlayable(route)) throw StaleFilePluginSynthesisException()
            action()
        } ?: throw StaleFilePluginSynthesisException()

    /** Null means non-file route; malformed or unavailable reserved routes fail closed. */
    companion object {
        fun capture(route: SpeechRoute?): FilePluginPlaybackFence? {
            val value = route ?: return null
            if (!TtsPluginManager.isFileEngineCode(value.engineValue)) return null
            if (value.engineType != SpeechRoute.ENGINE_PLUGIN) throw StaleFilePluginSynthesisException()
            // A retired or malformed reserved route cannot fall through to the legacy APK API.
            val (identity, epoch) = TtsPluginManager.fileAdmissionIdentity(value.engineValue)
                ?: throw StaleFilePluginSynthesisException()
            return FilePluginPlaybackFence(value, identity, epoch).also { it.requireCurrent() }
        }
    }

    fun synthesize(
        text: String,
        speechRate: Int,
        signal: TtsCancellationSignal,
        scope: String,
        resolvedSpeed: Float? = null,
        speedOverride: Float? = null,
        pitchOverride: Float? = null,
        volumeOverride: Float? = null,
        maxAttempts: Int? = null
    ): ByteArray {
        requireCurrent()
        val receipt = try { TtsPluginManager.synthesizeToBytesWithReceipt(
            route = route, text = text, speechRate = speechRate, externalCancellation = signal,
            scope = scope, resolvedSpeed = resolvedSpeed, speedOverride = speedOverride,
            pitchOverride = pitchOverride, volumeOverride = volumeOverride,
            maxAttempts = maxAttempts ?: 3, expectedFileIdentity = expected,
            expectedFilePublicationEpoch = publicationEpoch
        ) } catch (cancelled: CancellationException) {
            if (!isCurrent()) throw StaleFilePluginSynthesisException()
            throw cancelled
        }
        if (signal.isCancelled) throw CancellationException("音源请求已取消")
        if (receipt.fileIdentity != expected || receipt.filePublicationEpoch != publicationEpoch) throw StaleFilePluginSynthesisException()
        requireCurrent()
        return receipt.bytes
    }

    suspend fun synthesizeBytes(text: String, speechRate: Int, scope: String,
                               resolvedSpeed: Float? = null): ByteArray {
        val signal = TtsCancellationSignal()
        val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) signal.cancel()
        }
        try {
            val bytes = withContext(Dispatchers.IO) {
                synthesize(text, speechRate, signal, scope, resolvedSpeed = resolvedSpeed)
            }
            currentCoroutineContext().ensureActive()
            requireCurrent()
            return bytes
        } finally {
            handle?.dispose()
        }
    }

    suspend fun synthesizeStream(text: String, speechRate: Int, scope: String,
                                resolvedSpeed: Float? = null): ByteArrayInputStream {
        val bytes = synthesizeBytes(text, speechRate, scope, resolvedSpeed)
        return whileCurrent { ByteArrayInputStream(bytes) }
    }
}
