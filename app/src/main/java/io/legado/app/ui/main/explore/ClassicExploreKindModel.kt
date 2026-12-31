package io.legado.app.ui.main.explore

/** Main-thread canonical data owner. Render leases deliberately do not
 * participate in source/request identity: an admitted data result may finish
 * hidden, but a renderer must separately acquire a current page lease. */
internal data class ClassicExploreSourceRevision(val url: String, val lastUpdateTime: Long)

internal class ClassicExploreKindModel<T> {
    class Request internal constructor(val source: ClassicExploreSourceRevision)

    private val requests = mutableMapOf<String, Request>()
    private val data = mutableMapOf<String, Pair<ClassicExploreSourceRevision, T>>()

    fun snapshot(source: ClassicExploreSourceRevision): T? =
        data[source.url]?.takeIf { it.first == source }?.second

    fun isLoading(source: ClassicExploreSourceRevision): Boolean =
        requests[source.url]?.source == source

    /** A repeated bind joins the real request. An explicit refresh or a
     * changed source revision supersedes the old request identity. */
    fun begin(source: ClassicExploreSourceRevision, force: Boolean): Request? {
        if (!force && isLoading(source)) return null
        return Request(source).also { requests[source.url] = it }
    }

    fun publish(request: Request, value: T): Boolean {
        if (requests[request.source.url] !== request) return false
        requests.remove(request.source.url)
        data[request.source.url] = request.source to value
        return true
    }

    fun cancel(request: Request) {
        if (requests[request.source.url] === request) requests.remove(request.source.url)
    }

    fun clear() {
        requests.clear()
        data.clear()
    }
}

/** Actual adapter commit boundary. Source revision and recyclable holder
 * identity are independent of the current direct-page render lease. */
internal fun classicExploreCanPublish(
    current: Any?, expected: Any?,
    source: ClassicExploreSourceRevision, latestSource: ClassicExploreSourceRevision?,
    expandedSource: String?, expandedOnly: Boolean,
    leaseCurrent: Boolean,
): Boolean = expected != null && current === expected && leaseCurrent &&
    source == latestSource && (!expandedOnly || expandedSource == source.url)
