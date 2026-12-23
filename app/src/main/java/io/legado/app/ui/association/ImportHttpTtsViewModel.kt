package io.legado.app.ui.association

import android.app.Application
import androidx.core.net.toUri
import androidx.lifecycle.MutableLiveData
import io.legado.app.R
import io.legado.app.base.BaseViewModel
import io.legado.app.constant.AppConst
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.http.newCallResponseBody
import io.legado.app.help.http.importHttpClient as okHttpClient
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.ui.book.read.config.notifyHttpTtsSaved
import io.legado.app.ui.book.read.config.requireSafeHttpTtsUpdate
import io.legado.app.utils.isAbsUrl
import io.legado.app.utils.isJsonArray
import io.legado.app.utils.isJsonObject
import io.legado.app.utils.isUri
import io.legado.app.utils.readText
import splitties.init.appCtx
import java.util.concurrent.Callable

class ImportHttpTtsViewModel(app: Application) : BaseViewModel(app) {

    val errorLiveData = MutableLiveData<String>()
    val successLiveData = MutableLiveData<Int>()

    val allSources = androidx.compose.runtime.mutableStateListOf<HttpTTS>()
    private val entries = arrayListOf<HttpTTS.ImportEntry>()
    val checkSources = arrayListOf<HttpTTS?>()
    val selectStatus = androidx.compose.runtime.mutableStateListOf<Boolean>()

    val isSelectAll: Boolean
        get() {
            selectStatus.forEach {
                if (!it) {
                    return false
                }
            }
            return true
        }

    val selectCount: Int
        get() {
            var count = 0
            selectStatus.forEach {
                if (it) {
                    count++
                }
            }
            return count
        }

    fun sourceJson(index: Int): String = entries[index].originalJson

    fun editPreview(index: Int, code: String): Result<Unit> = runCatching {
        val replacement = HttpTTS.parseImport(code).getOrThrow()
        val before = entries[index]
        require(replacement.explicitId == before.explicitId) { "请重新导入以更改音源 ID" }
        val updated = replacement.copy(source = replacement.source.copy(id = before.source.id))
        entries[index] = updated
        allSources[index] = updated.source
    }

    fun importSelect(onSuccess: () -> Unit, onError: (Throwable) -> Unit, onFinally: () -> Unit) {
        val selected = selectStatus.indices.filter { selectStatus[it] }
            .map { entries[it] to checkSources[it] }
        execute {
            val (newIds, updatedSources) = appDb.runInTransaction(Callable {
                val dao = appDb.httpTTSDao
                val explicitIds = selected.mapNotNull { it.first.explicitId }
                val reservedIds = explicitIds.toMutableSet()
                require(explicitIds.size == reservedIds.size) { "选中的音源有重复 ID，请只保留一条" }
                val createdIds = ArrayList<Long>()
                val updates = selected.map { (entry, expected) ->
                    val id = entry.explicitId ?: HttpTTS.nextId { it in reservedIds || dao.get(it) != null }
                    reservedIds.add(id)
                    val previous = dao.get(id)
                    require(previous == expected) { "音源已在别处修改，请重新打开导入预览" }
                    val update = entry.mergeWith(previous).copy(id = id)
                    requireSafeHttpTtsUpdate(previous, update)
                    if (previous == null) createdIds.add(id)
                    update
                }
                dao.insert(*updates.toTypedArray())
                createdIds to updates
            })
            if (newIds.isNotEmpty()) {
                TtsEngineMetadataStore.onHttpTtsNewlyCreated(newIds)
            }
            updatedSources.filter { it.id !in newIds }.forEach {
                TtsEngineMetadataStore.markHttpProbeStaleIfConfigChanged(it)
            }
            notifyHttpTtsSaved(updatedSources)
        }.onSuccess { onSuccess() }
            .onError { onError(it) }
            .onFinally { onFinally() }
    }

    fun importSource(text: String) {
        execute {
            val parsed = importSourceAwait(text.trim())
            val existing = parsed.map { entry ->
                entry.explicitId?.let { id -> appDb.httpTTSDao.get(id) }
            }
            parsed to existing
        }.onError {
            errorLiveData.postValue("ImportError:${it.localizedMessage}")
            AppLog.put("ImportError:${it.localizedMessage}", it)
        }.onSuccess { (parsed, existing) ->
            entries.clear()
            entries.addAll(parsed)
            checkSources.clear()
            checkSources.addAll(existing)
            allSources.clear()
            allSources.addAll(entries.map { it.source })
            selectStatus.clear()
            selectStatus.addAll(existing.map { it == null })
            successLiveData.postValue(allSources.size)
        }
    }

    private suspend fun importSourceAwait(text: String): List<HttpTTS.ImportEntry> =
        when {
            text.isJsonObject() -> {
                listOf(HttpTTS.parseImport(text).getOrThrow())
            }

            text.isJsonArray() -> HttpTTS.parseImportArray(text).getOrThrow()

            text.isAbsUrl() -> {
                importSourceUrl(text)
            }

            text.isUri() -> {
                importSourceAwait(text.toUri().readText(appCtx))
            }

            else -> throw NoStackTraceException(context.getString(R.string.wrong_format))
        }

    private suspend fun importSourceUrl(url: String): List<HttpTTS.ImportEntry> =
        okHttpClient.newCallResponseBody {
            if (url.endsWith("#requestWithoutUA")) {
                url(url.substringBeforeLast("#requestWithoutUA"))
                header(AppConst.UA_NAME, "null")
            } else {
                url(url)
            }
        }.readLimitedImportText().let {
            importSourceAwait(it)
        }

}
