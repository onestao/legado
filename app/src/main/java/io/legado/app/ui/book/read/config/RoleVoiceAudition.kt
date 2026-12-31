package io.legado.app.ui.book.read.config

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.annotation.VisibleForTesting
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.plugin.TtsVoicePackRepository
import io.legado.app.help.readaloud.speech.CueRatePlanner
import io.legado.app.help.readaloud.speech.FilePluginPlaybackFence
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechSpeedManager
import io.legado.app.help.readaloud.speech.SpeechRouteAvailability
import io.legado.app.help.readaloud.speech.SpeechVoiceCatalogRepository
import io.legado.app.service.AudioPlayService
import io.legado.app.service.BaseReadAloudService
import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsEngineProvider
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Deliberately separate from the legacy preview and the reading audio session.
 * Admission, revocation and ExoPlayer ownership are serialized on Main. */
internal object RoleVoiceAudition {
    private const val SAMPLE = "你好，这是当前音色的试听。"
    private const val MAX_BYTES = 2 * 1024 * 1024
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lease = RoleAuditionLease()
    private class Session(
        val ticket: RoleAuditionLease.Ticket,
        val route: SpeechRoute,
        val notify: (String, Boolean) -> Unit,
        val signal: TtsCancellationSignal = TtsCancellationSignal()
    ) {
        var job: Job? = null
        var watchdog: Job? = null
        var player: ExoPlayer? = null
        fun notifySafely(message: String, busy: Boolean): Boolean = runCatching { notify(message, busy) }.isSuccess
    }
    private var active: Session? = null
    private var playerStartCount = 0L
    @VisibleForTesting internal fun playerStartCountForTest(): Long {
        checkMain()
        return playerStartCount
    }
    private fun checkMain() = check(Looper.myLooper() === Looper.getMainLooper())
    private fun reading() = BaseReadAloudService.hasLiveVoicePreviewBlocker() || AudioPlayService.isRun
    fun supports(route: SpeechRoute): Boolean = route.isConfigured &&
        route.source == SpeechRoute.SOURCE_MANUAL && route.toneID.isNotBlank() &&
        route.engineType in setOf(SpeechRoute.ENGINE_HTTP, SpeechRoute.ENGINE_PLUGIN)

    fun toggle(context: Context, owner: Any, route: SpeechRoute, notify: (String, Boolean) -> Unit) {
        checkMain()
        active?.let {
            if (it.ticket.owner === owner && it.route == route && lease.owns(it.ticket)) {
                revoke(owner, "试听已停止")
                return
            }
            runCatching { notify("请先停止当前试听", false) }
            return
        }
        if (reading()) { runCatching { notify("请先结束朗读/播放后试听", false) }; return }
        if (!supports(route)) { runCatching { notify("该音色暂不支持独立试听", false) }; return }
        val ticket = lease.begin(owner, reading = reading()) ?: return
        if (!VoiceSamplePlayer.reserveRoleAudition(ticket)) {
            lease.finish(ticket)
            runCatching { notify("其他试听正在进行，请先停止", false) }
            return
        }
        val session = Session(ticket, route, notify)
        active = session
        if (!session.notifySafely("正在准备试听…", true) || !lease.owns(ticket)) {
            // Broken or synchronously dismissed UI must not reserve a session or issue a request.
            lease.finish(ticket)
            active = null
            VoiceSamplePlayer.releaseRoleAudition(ticket)
            return
        }
        // Independent lifecycle: owner disposal explicitly revokes this exact ticket.
        session.job = scope.launch(start = CoroutineStart.LAZY) { run(context.applicationContext, session) }
        session.watchdog = scope.launch {
            delay(12_000L)
            if (active === session && session.player == null) revoke(owner, "试听准备超时")
        }
        session.job?.start()
    }

    fun stop(owner: Any) { checkMain(); revoke(owner, "试听已停止") }

    /** Called on the service lifecycle Main thread BEFORE audio setup. Never pauses/ resumes reading. */
    fun onReadingServiceStarting() { checkMain(); revoke(null, "请先结束朗读/播放后试听") }

    private fun revoke(owner: Any?, message: String) {
        val session = active ?: return
        if (lease.revoke(owner) !== session.ticket) return
        stopPlayer(session)
        session.watchdog?.cancel()
        session.notifySafely(message, false)
        // Provider cancellation hooks may block; fencing and actual audio stop already happened.
        scope.launch(Dispatchers.IO) { session.signal.cancel() }
        scope.launch(Dispatchers.IO) { session.job?.cancel() }
    }

    private fun stopPlayer(session: Session) {
        val player = session.player ?: return
        session.player = null
        // Do not let an audition-backend exception abort startup of the reader.
        // These calls target only this player, and run on its Main owner.
        runCatching { player.playWhenReady = false }
        runCatching { player.stop() }
        runCatching { player.release() }
    }

    private fun requireCurrent(session: Session) {
        if (!lease.owns(session.ticket) || reading()) throw CancellationException("试听已取消")
    }

    /** Fresh local catalog only. No system TTS initialization, probes or catalog updates. */
    private class Validation(val http: HttpTTS?, val provider: TtsEngineProvider? = null,
        val fingerprint: String? = null, val fileFence: FilePluginPlaybackFence? = null) {
        fun sameAs(other: Validation): Boolean = http == other.http &&
            provider === other.provider && fingerprint == other.fingerprint && fileFence == other.fileFence
    }
    private fun validate(route: SpeechRoute): Validation {
        val http = appDb.httpTTSDao.all
        val provider = if (route.engineType == SpeechRoute.ENGINE_PLUGIN)
            checkNotNull(TtsPluginManager.findProvider(route.engineValue)) else null
        val fileFence = FilePluginPlaybackFence.capture(route)
        val groups = if (route.engineType == SpeechRoute.ENGINE_HTTP)
            SpeechVoiceCatalogRepository.httpGroups(http.filter { it.id == route.engineValue.toLongOrNull() })
        else if (fileFence != null) SpeechVoiceCatalogRepository.pluginGroups(
            engines = emptyList(), speakers = emptyList(), providers = listOf(checkNotNull(provider)),
            includeDisabled = false
        )
        else SpeechVoiceCatalogRepository.pluginGroups(
            engines = TtsVoicePackRepository.safeAllEngines().filter { it.engineCode.equals(route.engineValue, true) },
            speakers = TtsVoicePackRepository.safeAllSpeakers().filter { it.engineCode.equals(route.engineValue, true) },
            providers = listOfNotNull(provider)
        )
        check(isExactCharacterCatalogRoute(route, groups)) { "音色目录已变化，请重新选择" }
        val availability = SpeechRouteAvailability.evaluate(route, http.associateBy { it.id })
        check(availability.playable) { availability.detail.ifBlank { "该音色暂不可用" } }
        if (route.engineType != SpeechRoute.ENGINE_HTTP) {
            return Validation(null, provider,
                fileFence?.cacheKeyPrefix ?: TtsPluginManager.cacheFingerprint(route.engineValue, route.toneID),
                fileFence)
        }
        val source = http.single { it.id == route.engineValue.toLongOrNull() }
        check(source.loginUrl.isNullOrBlank() || !source.getLoginInfo().isNullOrBlank()) { "请先登录该音源" }
        return Validation(source)
    }

    private suspend fun run(context: Context, session: Session) {
        var file: File? = null
        var result = "试听完成"
        try {
            requireCurrent(session)
            val route = session.route
            val percent = AppConfig.speechRatePlayPercent.coerceIn(25, 500)
            val speakSpeed = ((percent + 5) / 10).coerceIn(5, 50)
            val (validated, plan, audioFile) = withContext(Dispatchers.IO) {
                val validated = validate(route)
                val source = validated.http
                session.ticket.takeUnless { it.revoked } ?: throw CancellationException()
                val plan = CueRatePlanner.resolve(route, source, speakSpeed, false, globalRatePercent = percent)
                val target = File.createTempFile("legado-role-audition-", ".audio", context.cacheDir)
                // Publish immediately so every late/cancelled path cleans the private file.
                file = target
                currentCoroutineContext().ensureActive()
                if (!session.ticket.tryAdmitRequest()) throw CancellationException("试听已取消")
                currentCoroutineContext().ensureActive()
                run {
                    if (source != null) {
                        VoiceSamplePlayer.fetchRoleAudio(source, route, SAMPLE, plan.speechRate, target, MAX_BYTES)
                    } else {
                        val auditionScope = "role-audition:${UUID.randomUUID()}"
                        val bytes = validated.fileFence?.synthesize(
                            text = SAMPLE, speechRate = plan.speechRate, signal = session.signal,
                            scope = auditionScope, resolvedSpeed = plan.pluginRate, maxAttempts = 1
                        ) ?: TtsPluginManager.synthesizeToBytes(
                            route = route, text = SAMPLE, speechRate = plan.speechRate,
                            externalCancellation = session.signal, scope = auditionScope,
                            resolvedSpeed = plan.pluginRate, maxAttempts = 1
                        )
                        check(bytes.isNotEmpty() && bytes.size <= MAX_BYTES) { "试听音频大小无效" }
                        target.writeBytes(bytes)
                    }
                    check(validated.sameAs(validate(route))) { "音源已变化，请重新试听" }
                    Triple(validated, plan, target)
                }
            }
            requireCurrent(session)
            validated.fileFence?.requireCurrent()
            session.watchdog?.cancel()
            // Count the actual player creation admission under the live Main-owned ticket.
            playerStartCount++
            val player = ExoPlayer.Builder(context).build()
            session.player = player
            withTimeout(20_000L) {
                suspendCancellableCoroutine<Unit> { done ->
                    player.addListener(object : Player.Listener {
                        override fun onIsPlayingChanged(isPlaying: Boolean) {
                            if (isPlaying && lease.owns(session.ticket)) session.notifySafely("正在试听", true)
                        }
                        override fun onPlaybackStateChanged(playbackState: Int) {
                            val fence = validated.fileFence
                            if (done.isActive && fence != null && playbackState == Player.STATE_READY && !player.playWhenReady) {
                                try {
                                    requireCurrent(session)
                                    fence.whileCurrent { player.play(); Unit }
                                } catch (cancelled: CancellationException) {
                                    done.resumeWithException(cancelled)
                                }
                            } else if (playbackState == Player.STATE_ENDED && done.isActive) done.resume(Unit)
                        }
                        override fun onPlayerError(error: PlaybackException) {
                            if (done.isActive) done.resumeWithException(error)
                        }
                    })
                    player.setMediaItem(MediaItem.fromUri(Uri.fromFile(audioFile)))
                    player.playbackParameters = PlaybackParameters(plan.residual.coerceIn(SpeechSpeedManager.MIN_CORRECTION,
                        SpeechSpeedManager.MAX_CORRECTION), 1f)
                    player.playWhenReady = validated.fileFence == null
                    player.prepare()
                }
            }
        } catch (cancelled: CancellationException) {
            result = "试听已停止或超时"
            throw cancelled
        } catch (_: Exception) {
            result = "试听失败，请检查音色、登录或音源配置"
        } finally {
            val current = lease.owns(session.ticket)
            try {
                stopPlayer(session)
            } finally {
                session.watchdog?.cancel()
                try {
                    if (file?.let { it.exists() && !it.delete() } == true) result = "试听临时文件清理失败"
                } catch (_: Exception) {
                    result = "试听临时文件清理失败"
                } finally {
                    if (lease.finish(session.ticket)) {
                        active = null
                        VoiceSamplePlayer.releaseRoleAudition(session.ticket)
                    }
                    if (current) session.notifySafely(result, false)
                }
            }
        }
    }
}
