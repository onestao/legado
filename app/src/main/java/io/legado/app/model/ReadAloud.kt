package io.legado.app.model

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import io.legado.app.constant.AppLog
import io.legado.app.constant.EventBus
import io.legado.app.constant.IntentAction
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.ReadAloudOfflinePolicy
import io.legado.app.help.readaloud.speech.ReadAloudOriginRegistry
import io.legado.app.help.readaloud.speech.ReadAloudStartPosition
import io.legado.app.help.readaloud.speech.SpeechRouteAvailability
import io.legado.app.help.readaloud.speech.SpeechRouteSanitizer
import io.legado.app.help.readaloud.speech.SpeechVoiceCatalogRepository
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.service.BaseReadAloudService
import io.legado.app.service.HttpReadAloudService
import io.legado.app.service.TTSReadAloudService
import io.legado.app.utils.LogUtils
import io.legado.app.utils.postEvent
import io.legado.app.utils.startForegroundServiceCompat
import io.legado.app.utils.toastOnUi
import splitties.init.appCtx
import java.util.UUID

/** A process-local provenance issuer, never a paid/send authority. */
internal object ReadAloudExplicitOrigin {
    const val EXTRA_TICKET = "reader-explicit-start-origin-ticket"
    val registry = ReadAloudOriginRegistry({ SystemClock.elapsedRealtime() }) { UUID.randomUUID().toString() }
}

object ReadAloud {
    private var aloudClass: Class<*> = getReadAloudClass()
    val ttsEngine get() = ReadBook.book?.getTtsEngine() ?: AppConfig.ttsEngine
    val speechRoute get() = SpeechRouteSanitizer.validOrDefault(SpeechRoute.fromTtsEngineValue(ttsEngine))
    var httpTTS: HttpTTS? = null

    private fun getReadAloudClass(): Class<*> {
        val ttsEngine = ttsEngine
        val route = SpeechRoute.fromTtsEngineValue(ttsEngine)
        val allHttp = appDb.httpTTSDao.all
        val httpById = allHttp.associateBy { it.id }
        val activeHttp = allHttp.filterNot { TtsEngineMetadataStore.isHttpArchived(it.id) }
        if (AppConfig.readAloudOfflineMode != ReadAloudOfflinePolicy.Mode.NORMAL) {
            httpTTS = route.takeIf { it.engineType == SpeechRoute.ENGINE_HTTP }?.engineValue
                ?.toLongOrNull()?.takeUnless(TtsEngineMetadataStore::isHttpArchived)?.let { httpById[it] }
                ?: activeHttp.firstOrNull()
            return HttpReadAloudService::class.java
        }
        if (AppConfig.aiReadAloudRoleEnabled) {
            val preferredHttp = route
                .takeIf { it.engineType == SpeechRoute.ENGINE_HTTP }
                ?.engineValue
                ?.toLongOrNull()
                ?.takeUnless(TtsEngineMetadataStore::isHttpArchived)
                ?.let { httpById[it] }
            httpTTS = preferredHttp ?: activeHttp.firstOrNull()
            return HttpReadAloudService::class.java
        }
        if (ttsEngine.isNullOrBlank() || route.engineType == SpeechRoute.ENGINE_SYSTEM) {
            return TTSReadAloudService::class.java
        }
        if (route.engineType == SpeechRoute.ENGINE_PLUGIN) {
            return if (SpeechRouteAvailability.isPlayable(route, httpById)) {
                HttpReadAloudService::class.java
            } else {
                val hasAlt = SpeechVoiceCatalogRepository.assignableRoutes(activeHttp).any {
                    it.engineType == SpeechRoute.ENGINE_HTTP || it.engineType == SpeechRoute.ENGINE_PLUGIN
                }
                if (hasAlt) HttpReadAloudService::class.java else TTSReadAloudService::class.java
            }
        }
        if (route.engineType == SpeechRoute.ENGINE_HTTP) {
            val id = route.engineValue.toLongOrNull()
            val candidate = id?.let { httpById[it] }
            if (candidate != null && !TtsEngineMetadataStore.isHttpArchived(candidate.id)) {
                httpTTS = candidate
                return HttpReadAloudService::class.java
            }
            httpTTS = activeHttp.firstOrNull()
            val hasAlt = activeHttp.isNotEmpty() || SpeechVoiceCatalogRepository.pluginGroups(includeDisabled = false)
                .any { it.warning.isBlank() }
            return if (hasAlt) HttpReadAloudService::class.java else TTSReadAloudService::class.java
        }
        return TTSReadAloudService::class.java
    }

    fun upReadAloudClass() {
        stop(appCtx)
        aloudClass = getReadAloudClass()
    }

    fun resolveReadAloudClass(): Class<*> {
        return getReadAloudClass()
    }

    fun refreshReadAloudClass(): Class<*> {
        aloudClass = getReadAloudClass()
        return aloudClass
    }

    fun play(
        context: Context,
        play: Boolean = true,
        pageIndex: Int = ReadBook.durPageIndex,
        startPos: Int = 0
    ) {
        // An enabled policy cannot accidentally start the direct legacy system lane.
        if (AppConfig.readAloudOfflineMode != ReadAloudOfflinePolicy.Mode.NORMAL) {
            aloudClass = getReadAloudClass()
        }
        val intent = Intent(context, aloudClass)
        intent.action = IntentAction.play
        intent.putExtra("play", play)
        intent.putExtra("pageIndex", pageIndex)
        intent.putExtra("startPos", startPos)
        LogUtils.d("ReadAloud", intent.toString())
        try {
            context.startForegroundServiceCompat(intent)
        } catch (e: Exception) {
            val msg = "启动朗读服务出错\n${e.localizedMessage}"
            AppLog.put(msg, e)
            context.toastOnUi(msg)
        }
    }

    fun playByEventBus(
        play: Boolean = true,
        pageIndex: Int = ReadBook.durPageIndex,
        startPos: Int = 0
    ) {
        val bundle = Bundle().apply {
            putBoolean("play", play)
            putInt("pageIndex", pageIndex)
            putInt("startPos", startPos)
        }
        postEvent(EventBus.READ_ALOUD_PLAY, bundle)
    }

    fun moveToCue(
        context: Context,
        cueIndex: Int,
        chapterPosition: Int,
        expectedChapterIndex: Int = ReadBook.durChapterIndex,
        play: Boolean = BaseReadAloudService.isPlay()
    ) {
        if (!BaseReadAloudService.isRun) return
        val intent = Intent(context, aloudClass)
        intent.action = IntentAction.moveTo
        intent.putExtra("cueIndex", cueIndex)
        intent.putExtra("chapterPosition", chapterPosition)
        intent.putExtra("expectedChapterIndex", expectedChapterIndex)
        intent.putExtra("play", play)
        context.startForegroundServiceCompat(intent)
    }

    fun playFromPosition(
        context: Context,
        bookUrl: String,
        chapterIndex: Int,
        chapterUrl: String,
        chapterPosition: Int
    ) = startPosition(context, bookUrl, chapterIndex, chapterUrl, chapterPosition, null)

    /** Only a verified explicit UI new-start callback may use this entry.
     * It attributes the start; it does not authorize spending or sends. */
    internal fun playFromExplicitUserStartPosition(
        context: Context, bookUrl: String, chapterIndex: Int, chapterUrl: String, chapterPosition: Int
    ) {
        val position = ReadAloudStartPosition(bookUrl, chapterIndex, chapterUrl, chapterPosition)
        val ticket = runCatching { ReadAloudExplicitOrigin.registry.issue(position) }.getOrNull()
        startPosition(context, bookUrl, chapterIndex, chapterUrl, chapterPosition, ticket)
    }

    private fun startPosition(
        context: Context, bookUrl: String, chapterIndex: Int, chapterUrl: String,
        chapterPosition: Int, originTicket: String?
    ) {
        // An enabled policy cannot accidentally start the direct legacy system lane.
        if (AppConfig.readAloudOfflineMode != ReadAloudOfflinePolicy.Mode.NORMAL) {
            aloudClass = getReadAloudClass()
        }
        val intent = Intent(context, aloudClass)
        intent.action = IntentAction.playFromPosition
        intent.putExtra("bookUrl", bookUrl)
        intent.putExtra("chapterIndex", chapterIndex)
        intent.putExtra("chapterUrl", chapterUrl)
        intent.putExtra("chapterPosition", chapterPosition)
        if (originTicket != null) intent.putExtra(ReadAloudExplicitOrigin.EXTRA_TICKET, originTicket)
        try {
            context.startForegroundServiceCompat(intent)
        } catch (e: Exception) {
            ReadAloudExplicitOrigin.registry.discard(originTicket)
            val msg = "启动选句朗读出错\n${e.localizedMessage}"
            AppLog.put(msg, e)
            context.toastOnUi(msg)
        }
    }

    fun pause(context: Context) {
        if (BaseReadAloudService.isRun) {
            val intent = Intent(context, aloudClass)
            intent.action = IntentAction.pause
            context.startForegroundServiceCompat(intent)
        }
    }

    fun resume(context: Context) {
        if (BaseReadAloudService.isRun) {
            val intent = Intent(context, aloudClass)
            intent.action = IntentAction.resume
            context.startForegroundServiceCompat(intent)
        }
    }

    fun stop(context: Context) {
        ReadAloudExplicitOrigin.registry.invalidate()
        if (BaseReadAloudService.isRun) {
            val intent = Intent(context, aloudClass)
            intent.action = IntentAction.stop
            context.startForegroundServiceCompat(intent)
        }
    }

    fun stopForBookSwitch(context: Context) {
        ReadAloudExplicitOrigin.registry.invalidate()
        if (BaseReadAloudService.isRun) {
            val intent = Intent(context, aloudClass)
            intent.action = IntentAction.stop
            intent.putExtra(IntentAction.stopReason, IntentAction.stopReasonBookSwitch)
            context.startForegroundServiceCompat(intent)
        }
    }

    fun prevParagraph(context: Context) {
        if (BaseReadAloudService.isRun) {
            val intent = Intent(context, aloudClass)
            intent.action = IntentAction.prevParagraph
            context.startForegroundServiceCompat(intent)
        }
    }

    fun nextParagraph(context: Context) {
        if (BaseReadAloudService.isRun) {
            val intent = Intent(context, aloudClass)
            intent.action = IntentAction.nextParagraph
            context.startForegroundServiceCompat(intent)
        }
    }

    fun prevChapter(context: Context, continuePlayback: Boolean = BaseReadAloudService.isPlay()) {
        if (BaseReadAloudService.isRun) {
            val intent = Intent(context, aloudClass)
            intent.action = IntentAction.prev
            intent.putExtra("continuePlayback", continuePlayback)
            context.startForegroundServiceCompat(intent)
        }
    }

    fun nextChapter(context: Context, continuePlayback: Boolean = BaseReadAloudService.isPlay()) {
        if (BaseReadAloudService.isRun) {
            val intent = Intent(context, aloudClass)
            intent.action = IntentAction.next
            intent.putExtra("continuePlayback", continuePlayback)
            context.startForegroundServiceCompat(intent)
        }
    }

    fun selectChapter(
        context: Context,
        chapterIndex: Int,
        continuePlayback: Boolean = BaseReadAloudService.isPlay()
    ) {
        if (BaseReadAloudService.isRun) {
            val intent = Intent(context, aloudClass)
            intent.action = IntentAction.selectChapter
            intent.putExtra("chapterIndex", chapterIndex)
            intent.putExtra("continuePlayback", continuePlayback)
            context.startForegroundServiceCompat(intent)
        }
    }

    fun upTtsSpeechRate(context: Context) {
        if (BaseReadAloudService.isRun) {
            val intent = Intent(context, aloudClass)
            intent.action = IntentAction.upTtsSpeechRate
            context.startForegroundServiceCompat(intent)
        }
    }

    fun setTimer(context: Context, minute: Int) {
        if (BaseReadAloudService.isRun) {
            val intent = Intent(context, aloudClass)
            intent.action = IntentAction.setTimer
            intent.putExtra("minute", minute)
            context.startForegroundServiceCompat(intent)
        }
    }

}
