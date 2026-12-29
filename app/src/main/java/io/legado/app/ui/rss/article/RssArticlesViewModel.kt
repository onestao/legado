package io.legado.app.ui.rss.article

import android.app.Application
import android.os.Bundle
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import io.legado.app.base.BaseViewModel
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.RssArticle
import io.legado.app.data.entities.RssSource
import io.legado.app.help.webView.WebViewPool
import io.legado.app.model.rss.Rss
import io.legado.app.utils.stackTraceStr
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


class RssArticlesViewModel(application: Application) : BaseViewModel(application) {
    val loadFinallyLiveData = MutableLiveData<Boolean>()
    val loadErrorLiveData = MutableLiveData<String>()
    var isLoading = true
    var order = System.currentTimeMillis()
    private var nextPageUrl: String? = null
    private var loadJob: Coroutine<Pair<MutableList<RssArticle>, String?>>? = null
    var sortName: String = ""
    var sortUrl: String = ""
    var searchKey: String? = null
    var page = 1

    fun init(bundle: Bundle?) {
        bundle?.let {
            sortName = it.getString("sortName") ?: ""
            sortUrl = it.getString("sortUrl") ?: ""
            searchKey = it.getString("searchKey")
        }
    }

    fun loadArticles(rssSource: RssSource) {
        isLoading = true
        page = 1
        order = System.currentTimeMillis()
        loadJob?.cancel()
        loadJob = Rss.getArticles(
            viewModelScope,
            sortName,
            sortUrl,
            rssSource,
            page,
            searchKey,
            webViewPoolScope = WebViewPool.Scope.RSS
        ).onSuccess(IO) {
            nextPageUrl = it.second
            val articles = it.first
            articles.forEach { rssArticle ->
                rssArticle.order = order--
            }
            appDb.rssArticleDao.insert(*articles.toTypedArray())
            if (!rssSource.ruleNextPage.isNullOrEmpty()) {
                appDb.rssArticleDao.clearOld(rssSource.sourceUrl, sortName, order)
            }
            val hasMore = articles.isNotEmpty() && !rssSource.ruleNextPage.isNullOrEmpty()
            loadFinallyLiveData.postValue(hasMore)
            isLoading = false
        }.onError {
            loadFinallyLiveData.postValue(false)
            AppLog.put("rss获取内容失败", it)
            loadErrorLiveData.postValue(it.stackTraceStr)
        }
    }

    fun loadMore(rssSource: RssSource) {
        isLoading = true
        page++
        val pageUrl = nextPageUrl
        if (pageUrl.isNullOrEmpty()) {
            loadFinallyLiveData.postValue(false)
            return
        }
        loadJob?.cancel()
        loadJob = Rss.getArticles(
            viewModelScope,
            sortName,
            pageUrl,
            rssSource,
            page,
            searchKey,
            webViewPoolScope = WebViewPool.Scope.RSS
        ).onSuccess(IO) {
            nextPageUrl = it.second
            loadMoreSuccess(it.first)
            isLoading = false
        }.onError {
            loadFinallyLiveData.postValue(false)
            AppLog.put("rss获取内容失败", it)
            loadErrorLiveData.postValue(it.stackTraceStr)
        }
    }

    private fun loadMoreSuccess(articles: MutableList<RssArticle>) {
        if (articles.isEmpty()) {
            loadFinallyLiveData.postValue(false)
            return
        }
        val firstArticle = articles.first()
        val dbFirstArticle = appDb.rssArticleDao.get(firstArticle.origin, firstArticle.link, firstArticle.sort)
        val lastArticle = articles.last()
        val dbLastArticle = appDb.rssArticleDao.get(lastArticle.origin, lastArticle.link, firstArticle.sort)
        if (dbFirstArticle != null && dbLastArticle != null) {
            loadFinallyLiveData.postValue(false)
        } else {
            articles.forEach {
                it.order = order--
            }
            appDb.rssArticleDao.append(*articles.toTypedArray())
        }
    }

    private var ownedOperation: RssOwnerLease? = null
    private var ownedJob: Job? = null
    private var ownedMode = false

    internal fun markOwnedMode() { ownedMode = true }

    /** Main-thread entry; all mutable pagination state is committed only on Main. */
    internal fun loadOwned(
        route: RssOwnedRoute, viewOwner: RssOwnerLease, more: Boolean,
        completed: (Boolean, String?) -> Unit
    ) {
        if (!viewOwner.isChildOf(route.lease) || !viewOwner.valid() || !route.lease.valid()) return
        val source = route.source() ?: return
        ownedMode = true
        ownedOperation?.revoke()
        ownedJob?.cancel()
        val operation = viewOwner.child()
        ownedOperation = operation
        val requestedPage = if (more) page + 1 else 1
        val requestedUrl = if (more) nextPageUrl.orEmpty() else route.link
        var localOrder = if (more) order else System.currentTimeMillis()
        isLoading = true
        if (!more) {
            nextPageUrl = null
            page = 1
            order = localOrder
        }
        if (more && requestedUrl.isEmpty()) {
            isLoading = false
            completed(false, null)
            return
        }
        ownedJob = viewModelScope.launch {
            try {
                val result = withContext(IO) {
                    if (!operation.admit()) return@withContext null
                    val (articles, next) = Rss.getArticlesAwait(
                        route.label, requestedUrl, source, requestedPage, route.request.query,
                        WebViewPool.Scope.RSS
                    )
                    if (!operation.valid()) return@withContext null
                    val dao = appDb.rssArticleDao
                    // Never admit writes for a foreign source or stale operation.
                    if (articles.any { it.origin != source.sourceUrl || it.sort != route.label }) return@withContext null
                    val hasMore = if (!more) {
                        articles.forEach { it.order = localOrder-- }
                        if (!operation.admit()) return@withContext null
                        dao.insert(*articles.toTypedArray())
                        if (!source.ruleNextPage.isNullOrEmpty()) {
                            if (!operation.admit()) return@withContext null
                            dao.clearOld(source.sourceUrl, route.label, localOrder)
                        }
                        articles.isNotEmpty() && !source.ruleNextPage.isNullOrEmpty()
                    } else if (articles.isEmpty()) false else {
                        val first = articles.first()
                        val last = articles.last()
                        if (!operation.admit()) return@withContext null
                        val dbFirst = dao.get(first.origin, first.link, first.sort)
                        if (!operation.admit()) return@withContext null
                        val dbLast = dao.get(last.origin, last.link, last.sort)
                        if (dbFirst != null && dbLast != null) false else {
                            articles.forEach { it.order = localOrder-- }
                            if (!operation.admit()) return@withContext null
                            dao.append(*articles.toTypedArray())
                            true
                        }
                    }
                    Triple(next, localOrder, hasMore)
                }
                if (!operation.valid() || ownedOperation !== operation) return@launch
                isLoading = false
                if (result == null) {
                    completed(false, null)
                    return@launch
                }
                nextPageUrl = result.first
                order = result.second
                page = requestedPage
                completed(result.third, null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (!operation.valid() || ownedOperation !== operation) return@launch
                isLoading = false
                completed(false, error.stackTraceStr)
            }
        }
    }

    fun cancelLoading() {
        ownedOperation?.revoke()
        ownedOperation = null
        ownedJob?.cancel()
        ownedJob = null
        loadJob?.cancel()
        loadJob = null
        isLoading = false
    }

    override fun onCleared() {
        cancelLoading()
        if (!ownedMode) WebViewPool.destroyScope(WebViewPool.Scope.RSS)
        super.onCleared()
    }

}
