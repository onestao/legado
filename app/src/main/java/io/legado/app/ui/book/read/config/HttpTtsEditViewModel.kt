package io.legado.app.ui.book.read.config

import android.app.Application
import android.os.Bundle
import io.legado.app.base.BaseViewModel
import io.legado.app.constant.EventBus
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.ConcurrentRateLimiter.Companion.concurrentRecordMap
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechVoiceCatalogRepository
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.utils.getClipText
import io.legado.app.utils.isJsonArray
import io.legado.app.utils.isJsonObject
import io.legado.app.utils.postEvent
import io.legado.app.utils.toastOnUi
import java.util.concurrent.Callable

class HttpTtsEditViewModel(app: Application) : BaseViewModel(app) {

    var id: Long? = null
    var httpTTS: HttpTTS? = null

    fun initData(arguments: Bundle?, success: (httpTTS: HttpTTS) -> Unit) {
        execute {
            if (id == null) {
                val argumentId = arguments?.getLong("id")
                if (argumentId != null && argumentId != 0L) {
                    id = argumentId
                    val source = appDb.httpTTSDao.get(argumentId)
                    httpTTS = source
                    return@execute source
                }
            }
            return@execute null
        }.onSuccess {
            it?.let {
                success.invoke(it)
            }
        }
    }

    fun save(httpTTS: HttpTTS, success: ((HttpTTS) -> Unit)? = null) {
        val expected = this.httpTTS
        val expectedId = id
        execute {
            val saved = appDb.runInTransaction(Callable {
                val dao = appDb.httpTTSDao
                val targetId = expectedId ?: HttpTTS.nextId { dao.get(it) != null }
                val current = dao.get(targetId)
                require(current == expected) { "音源已在别处修改，请重新打开后再保存" }
                val updated = httpTTS.copy(id = targetId, lastUpdateTime = System.currentTimeMillis())
                requireSafeHttpTtsUpdate(current, updated)
                dao.insert(updated)
                current to updated
            })
            if (saved.first == null) {
                TtsEngineMetadataStore.onHttpTtsNewlyCreated(listOf(saved.second.id))
            } else {
                TtsEngineMetadataStore.markHttpProbeStaleIfConfigChanged(saved.second)
            }
            notifyHttpTtsSaved(listOf(saved.second))
            saved.second
        }.onError {
            context.toastOnUi(it.localizedMessage ?: "保存音源失败")
        }.onSuccess {
            id = it.id
            this@HttpTtsEditViewModel.httpTTS = it
            success?.invoke(it)
        }
    }

    private fun importSource(text: String, previous: HttpTTS, onSuccess: (HttpTTS) -> Unit) {
        val text1 = text.trim()
        execute {
            when {
                text1.isJsonObject() -> {
                    HttpTTS.parseImport(text1).getOrThrow().mergeWith(previous)
                }
                text1.isJsonArray() -> {
                    HttpTTS.parseImportArray(text1).getOrThrow().first().mergeWith(previous)
                }
                else -> {
                    throw NoStackTraceException("格式不对")
                }
            }
        }.onSuccess {
            onSuccess.invoke(it)
        }.onError {
            context.toastOnUi(it.localizedMessage)
        }
    }

    fun importFromClip(previous: HttpTTS, onSuccess: (httpTTS: HttpTTS) -> Unit) {
        val text = context.getClipText()
        if (text.isNullOrBlank()) {
            context.toastOnUi("剪贴板为空")
        } else {
            importSource(text, previous, onSuccess)
        }
    }

}

// Check only removed catalog identities on the changed engine; a saved label is not identity.
// This guard never rewrites a book, character, group, or global setting.
internal fun requireSafeHttpTtsUpdate(previous: HttpTTS?, updated: HttpTTS) {
    require(updated.name.isNotBlank() && updated.url.isNotBlank()) { "音源名称和 URL 不能为空" }
    val removedTones = if (updated.speakersJson != previous?.speakersJson ||
        updated.jsLib != previous?.jsLib || updated.url != previous?.url
    ) {
        HttpTTS.catalogIds(updated.speakersJson, HttpTTS.Catalog.SPEAKERS)
        val ids = SpeechVoiceCatalogRepository.speakerGroups(updated).flatMap { it.items }.map { it.toneID }.toSet()
        previous?.let(SpeechVoiceCatalogRepository::speakerGroups).orEmpty()
            .flatMap { it.items }.map { it.toneID }.toSet() - ids
    } else emptySet()
    val removedEmotions = if (updated.emotionsJson != previous?.emotionsJson ||
        updated.jsLib != previous?.jsLib || updated.url != previous?.url
    ) {
        HttpTTS.catalogIds(updated.emotionsJson, HttpTTS.Catalog.EMOTIONS)
        val ids = SpeechVoiceCatalogRepository.emotions(updated).map { it.emotionTag }.toSet()
        previous?.let(SpeechVoiceCatalogRepository::emotions).orEmpty().map { it.emotionTag }.toSet() - ids
    } else emptySet()
    if (removedTones.isEmpty() && removedEmotions.isEmpty()) return

    val engineId = updated.id.toString()
    fun SpeechRoute.referencesRemoved(): Boolean =
        engineType == SpeechRoute.ENGINE_HTTP && engineValue == engineId &&
            (toneID in removedTones || emotionTag in removedEmotions)

    val inVoiceGroups = removedTones.isNotEmpty() && appDb.readAloudSpeakerGroupDao.items().any {
        it.engineType == SpeechRoute.ENGINE_HTTP && it.engineValue == engineId && it.toneID in removedTones
    }
    val inCharacters = appDb.bookCharacterDao.allCharacters().any {
        SpeechRoute.fromJson(it.speechRouteJson).referencesRemoved()
    }
    val inBooks = appDb.bookDao.all.any {
        SpeechRoute.fromTtsEngineValue(it.getTtsEngine()).referencesRemoved()
    }
    val inActive = SpeechRoute.fromTtsEngineValue(AppConfig.ttsEngine).referencesRemoved() ||
        SpeechRoute.fromTtsEngineValue(ReadBook.book?.getTtsEngine()).referencesRemoved()
    require(!inVoiceGroups && !inCharacters && !inBooks && !inActive) {
        "更新会移除仍在使用的发言人或情绪。请先保留这些条目，或添加为新音源；原配音未修改。"
    }
}

internal fun notifyHttpTtsSaved(saved: List<HttpTTS>) {
    if (saved.isEmpty()) return
    saved.forEach { concurrentRecordMap.remove(it.getKey()) }
    ReadAloud.refreshReadAloudClass()
    postEvent(
        EventBus.READ_ALOUD_CONFIG_CHANGED,
        Bundle().apply {
            putString(EventBus.READ_ALOUD_CONFIG_SCOPE, EventBus.READ_ALOUD_CONFIG_SCOPE_ENGINE)
        }
    )
}
