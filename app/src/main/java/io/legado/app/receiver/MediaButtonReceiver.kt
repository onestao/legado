package io.legado.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import io.legado.app.constant.EventBus
import io.legado.app.data.appDb
import io.legado.app.help.LifecycleHelp
import io.legado.app.help.config.AppConfig
import io.legado.app.model.AudioPlay
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.service.AudioPlayService
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.audio.AudioPlayActivity
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.utils.LogUtils
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.postEvent
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch


/**
 * Created by GKF on 2018/1/6.
 * 监听耳机键
 */
class MediaButtonReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (handleIntent(context, intent) && isOrderedBroadcast) {
            abortBroadcast()
        }
    }

    companion object {

        private const val TAG = "MediaButtonReceiver"
        private var coldLocalStart: Job? = null

        fun handleIntent(context: Context, intent: Intent): Boolean {
            val intentAction = intent.action
            if (Intent.ACTION_MEDIA_BUTTON == intentAction) {
                @Suppress("DEPRECATION")
                val keyEvent = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)
                    ?: return false
                val keycode: Int = keyEvent.keyCode
                val action: Int = keyEvent.action
                if (action == KeyEvent.ACTION_DOWN) {
                    LogUtils.d(TAG, "Receive mediaButton event, keycode:$keycode")
                    when (keycode) {
                        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                            if (context.getPrefBoolean("mediaButtonPerNext", false)) {
                                if (BaseReadAloudService.isRun) ReadAloud.prevChapter(context)
                                else ReadBook.moveToPrevChapter(true, fromReadAloud = true)
                            } else {
                                ReadAloud.prevParagraph(context)
                            }
                        }

                        KeyEvent.KEYCODE_MEDIA_NEXT -> {
                            if (context.getPrefBoolean("mediaButtonPerNext", false)) {
                                if (BaseReadAloudService.isRun) ReadAloud.nextChapter(context)
                                else ReadBook.moveToNextChapter(true, fromReadAloud = true)
                            } else {
                                ReadAloud.nextParagraph(context)
                            }
                        }

                        else -> readAloud(context)
                    }
                }
            }
            return true
        }

        fun readAloud(context: Context, isMediaKey: Boolean = true) {
            when {
                BaseReadAloudService.isRun -> {
                    if (BaseReadAloudService.isPlay()) {
                        ReadAloud.pause(context)
                        AudioPlay.pause(context)
                    } else {
                        ReadAloud.resume(context)
                        AudioPlay.resume(context)
                    }
                }

                AudioPlayService.isRun -> {
                    if (AudioPlayService.pause) {
                        AudioPlay.resume(context)
                    } else {
                        AudioPlay.pause(context)
                    }
                }

                isMediaKey && !AppConfig.readAloudByMediaButton -> {
                    // break
                }

                LifecycleHelp.isExistActivity(ReadBookActivity::class.java) ->
                    postEvent(EventBus.MEDIA_BUTTON, true)

                LifecycleHelp.isExistActivity(AudioPlayActivity::class.java) ->
                    postEvent(EventBus.MEDIA_BUTTON, true)

                else -> if (AppConfig.mediaButtonOnExit || LifecycleHelp.activitySize() > 0 || !isMediaKey) {
                    ReadAloud.upReadAloudClass()
                    val book = ReadBook.book ?: appDb.bookDao.lastReadBook?.also {
                        ReadBook.resetData(it)
                        ReadBook.clearTextChapter()
                    } ?: return
                    val index = ReadBook.durChapterIndex
                    if (!BaseReadAloudService.readAloudNetworkAllowed()) {
                        // Cold media starts are read-aloud-owned, not normal reader browsing.
                        // Never fetch missing text or adjacent content before the service exists.
                        val application = context.applicationContext
                        if (coldLocalStart?.isActive == true) return
                        coldLocalStart = ReadBook.launch {
                            val ready = ReadBook.prepareOfflineReadAloudChapter(index)
                            if (ReadBook.book?.bookUrl != book.bookUrl ||
                                ReadBook.durChapterIndex != index || BaseReadAloudService.isRun) return@launch
                            if (ready) ReadBook.readAloud()
                            else application.toastOnUi("离线朗读：本机没有可用章节正文，请先打开已缓存章节或联网")
                        }
                    } else if (ReadBook.curTextChapter?.isCompleted == true) {
                        ReadBook.readAloud()
                    } else {
                        // This gate is observed again inside the owned content loader before dispatch.
                        ReadBook.loadContent(false, readAloudOwned = true) {
                            if (ReadBook.book?.bookUrl == book.bookUrl && ReadBook.durChapterIndex == index)
                                ReadBook.readAloud()
                        }
                    }
                }
            }
        }
    }

}
