package io.legado.app.ui.rss.article

import io.legado.app.data.entities.RssSource

/** Non-serialized owner capability. An Android-restored opted-in child has no capability. */
internal class RssOwnedRoute(
    val lease: RssOwnerLease,
    val request: RssSortRequest,
    val index: Int,
    val label: String,
    val link: String,
    source: RssSource?
) {
    private val snapshot = source?.copy()
    fun source() = snapshot?.copy()
}
