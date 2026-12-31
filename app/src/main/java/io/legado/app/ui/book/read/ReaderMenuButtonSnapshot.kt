package io.legado.app.ui.book.read

import io.legado.app.data.entities.ReadMenuCustomButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Only one attachment owns a reader's current layout/metadata request. Main-thread use. */
internal class ReaderMenuButtonSnapshotOwner {
    class Ticket internal constructor()

    private var attached = false
    private var latest: Ticket? = null

    fun attach() {
        attached = true
        latest = null
    }

    fun begin(): Ticket? {
        if (!attached) return null
        return Ticket().also { latest = it }
    }

    fun accepts(ticket: Ticket?): Boolean = attached && ticket != null && latest === ticket

    fun allows(
        snapshot: ReaderMenuButtonSnapshot?,
        ticket: Ticket?,
        ref: ReadMenuButtonConfig.ButtonRef,
    ): Boolean {
        if (!attached || snapshot?.contains(ref) != true) return false
        // A known built-in route may remain during an async refresh; a custom
        // executable ID must belong to the latest published UI generation.
        return ref.type != ReadMenuButtonConfig.TYPE_CUSTOM || accepts(ticket)
    }

    fun detach() {
        attached = false
        latest = null
    }
}

/** Layout and its configured custom identities are published together, never from Compose. */
internal data class ReaderMenuButtonSnapshot(
    val layout: ReadMenuButtonConfig.ButtonLayout,
    val customButtons: Map<Long, ReadMenuCustomButton>,
    val metadataAvailable: Boolean,
) {
    fun contains(ref: ReadMenuButtonConfig.ButtonRef): Boolean =
        ref in layout.firstRow || ref in layout.secondRow
}

/**
 * A reader only needs metadata for configured custom buttons. No Room call for
 * builtin-only layouts, malformed IDs or normal open/close. The full existing
 * DAO result is read on IO and only matching records are retained by this route.
 */
internal suspend fun readReaderMenuButtonSnapshot(
    readLayout: () -> ReadMenuButtonConfig.ButtonLayout,
    readCustomButtons: () -> List<ReadMenuCustomButton>,
    io: CoroutineDispatcher = Dispatchers.IO,
    onMetadataFailure: (Exception) -> Unit = {},
): ReaderMenuButtonSnapshot = withContext(io) {
    val layout = readLayout()
    val customIds = (layout.firstRow + layout.secondRow).asSequence()
        .filter { it.type == ReadMenuButtonConfig.TYPE_CUSTOM }
        .mapNotNull { it.id.toLongOrNull() }
        .toSet()
    if (customIds.isEmpty()) return@withContext ReaderMenuButtonSnapshot(layout, emptyMap(), true)

    try {
        val metadata = readCustomButtons().asSequence()
            .filter { it.id in customIds }
            .associate { it.id to it.copy() }
        ReaderMenuButtonSnapshot(layout, metadata, true)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        // Preserve the real saved layout and its ID-based execution route.
        // Missing metadata uses the established ID/stock-icon fallback.
        onMetadataFailure(error)
        ReaderMenuButtonSnapshot(layout, emptyMap(), false)
    }
}
