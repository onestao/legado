package io.legado.app.ui.book.toc

/** UI-thread confined. These are local observed input leases, not DB/source generations. */
internal data class TocSearchBookInput(val bookUrl: String, val localRefresh: Int, val observedRefresh: Int)
internal class TocSearchBookTicket(val input: TocSearchBookInput)
internal enum class TocSearchPage { Chapters, Bookmarks }
internal class TocSearchRequest(
    val book: TocSearchBookTicket, val snapshot: Any, val query: String, val page: TocSearchPage
)
internal class TocSearchPublication(val request: TocSearchRequest)
internal class TocSearchUpdate(val publication: TocSearchPublication)

internal class TocSearchPublicationGate {
    private var book: TocSearchBookTicket? = null
    private var request: TocSearchRequest? = null
    private var publication: TocSearchPublication? = null
    private var pendingUpdate: TocSearchUpdate? = null

    fun observeBook(input: TocSearchBookInput): TocSearchBookTicket {
        val previous = book
        if (previous != null && previous.input == input) return previous
        refresh()
        return TocSearchBookTicket(input).also { book = it }
    }

    fun refresh() {
        book = null
        queryOrPageChanged()
    }

    fun queryOrPageChanged() {
        request = null
        publication = null
        pendingUpdate = null
    }

    fun bookMatches(ticket: TocSearchBookTicket, input: TocSearchBookInput): Boolean =
        book === ticket && ticket.input == input

    fun observeRequest(
        ticket: TocSearchBookTicket, snapshot: Any, query: String, page: TocSearchPage
    ): TocSearchRequest? {
        if (book !== ticket) return null
        val previous = request
        if (previous != null && previous.book === ticket && previous.snapshot === snapshot &&
            previous.query == query && previous.page == page
        ) return previous
        queryOrPageChanged()
        return TocSearchRequest(ticket, snapshot, query, page).also { request = it }
    }

    fun requestMatches(
        ticket: TocSearchRequest, input: TocSearchBookInput, snapshot: Any?, query: String, page: TocSearchPage
    ): Boolean = request === ticket && bookMatches(ticket.book, input) &&
        ticket.snapshot === snapshot && ticket.query == query && ticket.page == page

    fun publish(ticket: TocSearchRequest): TocSearchPublication? {
        if (request !== ticket) return null
        pendingUpdate = null
        return TocSearchPublication(ticket).also { publication = it }
    }

    fun publicationMatches(
        token: TocSearchPublication?, input: TocSearchBookInput, snapshot: Any?, query: String, page: TocSearchPage
    ): Boolean = token != null && publication === token &&
        requestMatches(token.request, input, snapshot, query, page)

    // A currently rendered same-query volume accepts a series of desired toggles.
    // Only the latest pending local projection may replace it; old row ownership ends on publish.
    fun beginUpdate(token: TocSearchPublication): TocSearchUpdate? {
        if (publication !== token || request !== token.request) return null
        return TocSearchUpdate(token).also { pendingUpdate = it }
    }

    fun publishUpdate(update: TocSearchUpdate): TocSearchPublication? {
        if (pendingUpdate !== update || publication !== update.publication) return null
        return publish(update.publication.request)
    }
}

/** A tab-only re-admission may reuse a completed chapter snapshot, not its old row token. */
internal fun tocSearchCanReuseChapters(
    previous: TocSearchPublication?, next: TocSearchRequest,
    previousQueryRevision: Int, nextQueryRevision: Int
): Boolean {
    val old = previous?.request ?: return false
    return old.page == TocSearchPage.Chapters && next.page == TocSearchPage.Chapters &&
        old.book === next.book && old.snapshot === next.snapshot && old.query == next.query &&
        previousQueryRevision == nextQueryRevision
}
