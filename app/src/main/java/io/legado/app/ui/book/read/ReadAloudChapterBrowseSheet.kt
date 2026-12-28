package io.legado.app.ui.book.read

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.data.appDb
import io.legado.app.ui.widget.compose.useMiuixChrome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button as MiuixButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults as MiuixButtonDefaults

private suspend fun loadActualChapterPage(request: ReadAloudChapterPageRequest): List<ReadAloudChapterBrowseRow> =
    withContext(Dispatchers.IO) {
        if (request.range.isEmpty()) return@withContext emptyList()
        appDb.bookChapterDao.getChapterList(request.bookUrl, request.range.first, request.range.last)
            .map { ReadAloudChapterBrowseRow(it.bookUrl, it.index, it.title, it.isVolume) }
    }

private data class ChapterBrowseResult(
    val request: ReadAloudChapterPageRequest,
    val rows: List<ReadAloudChapterBrowseRow>,
    val failed: Boolean = false
)

/** The sheet only browses the existing chapter index. The only callback capable
 * of changing playback is an explicitly selected real non-volume chapter. */
@Composable
internal fun ReadAloudChapterBrowseSheet(
    bookUrl: String?,
    chapterCount: Int,
    currentIndex: Int,
    currentTitle: String,
    visible: Boolean,
    openToken: Int,
    colors: PlayerColors,
    onOpenChapterList: () -> Unit,
    onChapterSelect: (String, Int) -> Unit,
    loadPage: suspend (ReadAloudChapterPageRequest) -> List<ReadAloudChapterBrowseRow> = ::loadActualChapterPage,
    onChapterRowSelect: ((ReadAloudChapterBrowseRow) -> Unit)? = null,
    embeddedPopup: Boolean = false,
    reserveViewport: Boolean = embeddedPopup
) {
    val book = bookUrl.orEmpty()
    // Reopen (even during an exit animation) creates a new browse session. A
    // playing chapter advancing within this book does not reset the page.
    var page by remember(book, openToken) {
        mutableIntStateOf(ReadAloudChapterPages.pageFor(currentIndex, chapterCount))
    }
    var generation by remember(book, openToken) { mutableIntStateOf(0) }
    var initialLocation by remember(book, openToken) { mutableStateOf(true) }
    var dispatched by remember(book, openToken) { mutableStateOf(false) }
    var result by remember(book, openToken) { mutableStateOf<ChapterBrowseResult?>(null) }
    val pageCount = ReadAloudChapterPages.count(chapterCount)
    val initialIndex = remember(book, openToken) { currentIndex }
    var countReady by remember(book, openToken) { mutableStateOf(chapterCount > 0) }
    val clampedPage = if (!countReady) ReadAloudChapterPages.pageFor(initialIndex, chapterCount)
        else ReadAloudChapterPages.clamp(page, chapterCount)
    val request = ReadAloudChapterPageRequest(book, clampedPage, chapterCount, openToken, generation)
    val latestRequest by rememberUpdatedState(request)
    val latestVisible by rememberUpdatedState(visible)
    val latestIndex by rememberUpdatedState(currentIndex)
    val loader by rememberUpdatedState(loadPage)
    LaunchedEffect(request, visible) {
        if (!visible || book.isBlank() || request.range.isEmpty()) return@LaunchedEffect
        val loaded = try {
            ChapterBrowseResult(request, validatedChapterPage(request, loader(request)))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ChapterBrowseResult(request, emptyList(), failed = true)
        }
        if (latestVisible && latestRequest == request && generation == request.generation) {
            page = request.page
            countReady = true
            result = loaded
        }
    }
    // AnimatedVisibility retains the outgoing sheet during its exit. Keep the
    // last matching result for rendering, but never load or accept input while
    // hidden. A fresh open token still resets the complete browse session.
    val currentResult = result?.takeIf { it.request == request }
    fun browse(delta: Int) {
        val currentPage = clampedPage
        val next = ReadAloudChapterPages.clamp(currentPage + delta, chapterCount)
        if (next != currentPage && latestVisible) {
            page = next
            generation++
            countReady = true
            initialLocation = false
        }
    }
    val listState = rememberLazyListState()
    // An inline modal must not shrink while an asynchronous page is loading,
    // on a short last page, or on an error. The same real bounded viewport is
    // present for the whole open session, including its backdrop geometry.
    val viewport = if (reserveViewport) Modifier.height(380.dp) else Modifier.heightIn(max = 380.dp)
    BoxWithConstraints(Modifier.fillMaxWidth().then(viewport).testTag("player-catalog-viewport")) {
        // Keep navigation pinned in normal space; allow the whole list/header
        // to scroll in short landscapes or extreme accessibility sizes.
        val sticky = maxHeight >= 270.dp && LocalDensity.current.fontScale <= 1.35f
        LaunchedEffect(currentResult, visible, sticky) {
            if (currentResult == null || currentResult.failed || !visible || generation != request.generation) return@LaunchedEffect
            if (initialLocation) {
                initialLocation = false
                val index = currentResult.rows.indexOfFirst { it.index == latestIndex }
                if (index >= 0) {
                    withFrameNanos {}
                    listState.scrollToItem(index + if (sticky) 0 else 1)
                } else listState.scrollToItem(0)
            } else {
                listState.scrollToItem(0)
            }
        }
        val header: @Composable () -> Unit = {
            // The surrounding player modal owns the only material. A pinned
            // header is a sibling of the list rather than an overlay on it,
            // so no opaque rectangle is needed to conceal scrolling rows.
            Column(Modifier.fillMaxWidth().testTag("player-catalog-header")
                .padding(horizontal = 4.dp, vertical = 2.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        if (!embeddedPopup) Text(stringResource(R.string.chapter_list), color = colors.primaryText,
                            fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        if (currentTitle.isNotBlank() || chapterCount <= 0)
                            Text(currentTitle.ifBlank { "—" }, color = colors.secondaryText,
                                fontSize = 12.sp, maxLines = 2)
                        if (chapterCount > 0) Text("${currentIndex.coerceIn(0, chapterCount - 1) + 1}/$chapterCount",
                            color = colors.secondaryText, fontSize = 12.sp)
                    }
                    ReadAloudChapterAction(stringResource(R.string.read_aloud_full_catalog), colors,
                        enabled = visible, modifier = Modifier.testTag("player-catalog-full"), action = onOpenChapterList)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    ReadAloudChapterAction(stringResource(R.string.prev_page), colors,
                        enabled = visible && clampedPage > 0, modifier = Modifier.weight(1f).testTag("player-catalog-prev")) { browse(-1) }
                    Text(stringResource(R.string.read_aloud_catalog_page, if (pageCount > 0) clampedPage + 1 else 0, pageCount),
                        color = colors.primaryText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("player-catalog-page"))
                    ReadAloudChapterAction(stringResource(R.string.next_page), colors,
                        enabled = visible && clampedPage + 1 < pageCount, modifier = Modifier.weight(1f).testTag("player-catalog-next")) { browse(1) }
                }
            }
        }
        Column(Modifier.fillMaxWidth()) {
        if (sticky) androidx.compose.foundation.layout.Box(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) { header() }
        LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().weight(1f, fill = reserveViewport)
            .testTag("player-catalog-list"),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (!sticky) item(key = "catalog-header") { header() }
            when {
                book.isBlank() || pageCount == 0 -> item(key = "catalog-empty") {
                    Text(stringResource(R.string.read_aloud_catalog_empty), Modifier.padding(12.dp), color = colors.secondaryText)
                }
                currentResult == null -> item(key = "catalog-loading") {
                    Text(stringResource(R.string.data_loading), Modifier.padding(12.dp).testTag("player-catalog-loading"), color = colors.secondaryText)
                }
                currentResult.failed -> item(key = "catalog-error") {
                    ReadAloudChapterAction(stringResource(R.string.load_error_retry), colors,
                        enabled = visible, modifier = Modifier.fillMaxWidth()) { generation++ }
                }
                currentResult.rows.isEmpty() -> item(key = "catalog-empty-page") {
                    Text(stringResource(R.string.read_aloud_catalog_empty), Modifier.padding(12.dp), color = colors.secondaryText)
                }
                else -> items(currentResult.rows, key = { it.key }) { row ->
                    val current = row.index == currentIndex
                    val enabled = !row.volume && visible && !dispatched
                    val background = if (current) colors.selectedSurface else Color.Transparent
                    val ink = if (current) Color(PlayerControlTones.ink(colors.accent.toArgb(), background.toArgb())) else colors.primaryText
                    val chapterTitle = row.title.ifBlank { stringResource(R.string.read_aloud_catalog_untitled) }
                    val title = if (row.volume) chapterTitle else "${row.index + 1}   $chapterTitle"
                    val modifier = Modifier.fillMaxWidth().testTag("player-catalog-row:${row.index}")
                        .semantics { selected = current }
                    // Volume headings remain genuine noninteractive rows.
                    if (row.volume) {
                        Text(title, color = colors.secondaryText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                            modifier = modifier.heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 10.dp))
                    } else {
                        ReadAloudChapterAction(title, colors, enabled, modifier, background, ink, startAligned = true) {
                            if (!dispatched && latestVisible && latestRequest == request && generation == request.generation &&
                                row.bookUrl == request.bookUrl && row.index in request.range) {
                                dispatched = true
                                if (onChapterRowSelect != null) onChapterRowSelect(row) else onChapterSelect(row.bookUrl, row.index)
                            }
                        }
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun ReadAloudChapterAction(text: String, colors: PlayerColors, enabled: Boolean,
    modifier: Modifier = Modifier, fill: Color = Color.Transparent, ink: Color = colors.primaryText, startAligned: Boolean = false, action: () -> Unit) {
    val body: @Composable () -> Unit = {
        Text(text, color = if (enabled) ink else colors.subtleText, fontSize = 13.sp, maxLines = 2,
            modifier = if (startAligned) Modifier.fillMaxWidth() else Modifier,
            fontWeight = if (fill != Color.Transparent) FontWeight.SemiBold else FontWeight.Normal)
    }
    val target = modifier.heightIn(min = 48.dp).widthIn(min = 48.dp)
    if (useMiuixChrome()) {
        MiuixButton(onClick = action, enabled = enabled, modifier = target,
            minWidth = 0.dp, minHeight = 48.dp, cornerRadius = 12.dp,
            insideMargin = PaddingValues(horizontal = 8.dp, vertical = 5.dp),
            colors = MiuixButtonDefaults.buttonColors(color = fill, disabledColor = Color.Transparent,
                contentColor = ink, disabledContentColor = colors.subtleText)) { body() }
    } else {
        TextButton(onClick = action, enabled = enabled, modifier = target, shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.textButtonColors(containerColor = fill, contentColor = ink,
                disabledContentColor = colors.subtleText),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 5.dp)) { body() }
    }
}
