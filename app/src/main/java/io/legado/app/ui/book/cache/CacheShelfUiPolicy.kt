package io.legado.app.ui.book.cache

internal data class CacheExportTarget(val requestCode: Int, val bookUrls: List<String>)
/** No authentication tokens are stored or logged. This identity lives only in memory. */
internal data class CacheStorageIdentity(val storageKey: String, val endpoint: String? = null,
    val bucket: String? = null, val prefix: String? = null)
internal data class CacheUiIdentity(val mode: String, val groupKey: String, val sourceKey: String, val cacheKey: String)

internal object CacheShelfUiPolicy {
    /** All display lifecycle calls are serialized on the Android main thread. */
    class DisplayGeneration {
        private var current = 0L
        fun next(): Long = ++current
        fun accepts(generation: Long): Boolean = generation == current
    }

    fun isSameStorage(expected: CacheStorageIdentity?, actual: CacheStorageIdentity): Boolean =
        expected != null && expected == actual

    /** HandleFileActivity echoes value for standard/shortcut directory results, even across recreation. */
    fun matchesFolderResult(expectedToken: String?, returnedToken: String?): Boolean =
        !expectedToken.isNullOrEmpty() && expectedToken == returnedToken

    /** Never replace a lost target by the entry currently occupying its old index. */
    fun resolveExportUrls(targets: List<String>, currentUrls: List<String>): List<String>? {
        val current = currentUrls.toHashSet()
        if (targets.isEmpty() || targets.any { it !in current }) return null
        return targets.distinct()
    }

    fun isVisibleCacheIdentity(mode: String, target: CacheUiIdentity, visible: List<CacheUiIdentity>): Boolean =
        target.mode == mode && target in visible
}
