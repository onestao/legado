package io.legado.app.ui.book.search

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import io.legado.app.base.BaseViewModel
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.SearchBook
import io.legado.app.data.entities.SearchKeyword
import io.legado.app.help.config.AppConfig
import io.legado.app.model.webBook.SearchModel
import io.legado.app.ui.video.VideoBookPreloader
import io.legado.app.utils.ConflateLiveData
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.mapLatest
import java.util.concurrent.ConcurrentHashMap

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModel(application: Application) : BaseViewModel(application) {
    val handler = Handler(Looper.getMainLooper())
    val bookshelf: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val upAdapterLiveData = MutableLiveData<String>()
    private val resultDelivery = SearchResultBackDelivery<List<SearchBook>>()
    private val finishDelivery = SearchResultBackDelivery<Boolean>()
    internal val searchBookLiveData = ConflateLiveData<SearchResultBackPublication<List<SearchBook>>>(1000)
    val searchScope: SearchScope = SearchScope(AppConfig.searchScope)
    internal val searchFinishLiveData = MutableLiveData<SearchResultBackPublication<Boolean>>()
    var isSearchLiveData = MutableLiveData<Boolean>()
    var searchKey: String = ""
    var hasMore = true
    private var searchID = 0L
    private val searchModel = SearchModel(viewModelScope, object : SearchModel.CallBack {

        override fun getSearchScope(): SearchScope {
            return searchScope
        }

        override fun onSearchStart() {
            isSearchLiveData.postValue(true)
        }

        override fun onSearchSuccess(searchBooks: List<SearchBook>) {
            VideoBookPreloader.preloadSearchBooks(viewModelScope, searchBooks)
            resultDelivery.publish(searchBooks, searchBookLiveData::postValue)
        }

        override fun onSearchFinish(isEmpty: Boolean, hasMore: Boolean) {
            this@SearchViewModel.hasMore = hasMore
            isSearchLiveData.postValue(false)
            finishDelivery.publish(isEmpty, searchFinishLiveData::postValue)
        }

        override fun onSearchCancel(exception: Throwable?) {
            isSearchLiveData.postValue(false)
            exception?.let {
                context.toastOnUi(it.localizedMessage)
            }
        }

    })

    private val resultBackWork = SearchResultBackWork()
    internal val resultBackWorkChanges = merge<Number>(resultBackWork.changes, searchModel.resultBackWorkChanges,
        resultDelivery.changes, finishDelivery.changes)
    internal val hasResultBackWork get() = resultBackWork.busy || searchModel.hasResultBackWork ||
        resultDelivery.busy || finishDelivery.busy

    internal fun resultsDelivered(publication: SearchResultBackPublication<List<SearchBook>>) =
        resultDelivery.delivered(publication)

    internal fun finishDelivered(publication: SearchResultBackPublication<Boolean>) =
        finishDelivery.delivered(publication)

    private fun <T> trackedResultWork(block: suspend CoroutineScope.() -> T): io.legado.app.help.coroutine.Coroutine<T> {
        val done = resultBackWork.admit()
        return try { execute(block = block).also { it.invokeOnCompletion { done() } } }
        catch (t:Throwable) { done(); throw t }
    }

    init {
        execute {
            appDb.bookDao.flowShelfIdentities().mapLatest { books ->
                val keys = arrayListOf<String>()
                books.filterNot { it.isNotShelf }
                    .forEach {
                        keys.add("${it.name}-${it.author}")
                        keys.add(it.name)
                        keys.add(it.bookUrl)
                    }
                keys
            }.catch {
                AppLog.put("搜索界面获取书籍列表失败\n${it.localizedMessage}", it)
            }.collect {
                bookshelf.clear()
                bookshelf.addAll(it)
                upAdapterLiveData.postValue("isInBookshelf")
            }
        }.onError {
            AppLog.put("加载书架数据失败", it)
        }
    }

    fun isInBookShelf(book: SearchBook): Boolean {
        val name = book.name
        val author = book.author
        val bookUrl = book.bookUrl
        val key = if (author.isNotBlank()) "$name-$author" else name
        return bookshelf.contains(key) || bookshelf.contains(bookUrl)
    }

    /**
     * 开始搜索
     */
    fun search(key: String) {
        trackedResultWork {
            if (key.isNotEmpty()) {
                searchModel.cancelSearch()
                searchID = System.currentTimeMillis()
                resultDelivery.publish(emptyList(), searchBookLiveData::postValue)
                searchKey = key
                hasMore = true
            }
            if (searchKey.isEmpty()) {
                return@trackedResultWork
            }
            searchModel.search(searchID, searchKey)
        }
    }

    /**
     * 停止搜索
     */
    fun stop() {
        searchModel.cancelSearch()
    }

    fun pause() {
        searchModel.pause()
    }

    fun resume() {
        searchModel.resume()
    }

    /**
     * 保存搜索关键字
     */
    fun saveSearchKey(key: String) {
        trackedResultWork {
            appDb.searchKeywordDao.get(key)?.let {
                it.usage += 1
                it.lastUseTime = System.currentTimeMillis()
                appDb.searchKeywordDao.update(it)
            } ?: appDb.searchKeywordDao.insert(SearchKeyword(key, 1))
        }
    }

    /**
     * 清楚搜索关键字
     */
    fun clearHistory() {
        trackedResultWork {
            appDb.searchKeywordDao.deleteAll()
        }
    }

    fun deleteHistory(searchKeyword: SearchKeyword) {
        trackedResultWork {
            appDb.searchKeywordDao.delete(searchKeyword)
        }
    }

    override fun onCleared() {
        super.onCleared()
        searchModel.close()
    }

}
