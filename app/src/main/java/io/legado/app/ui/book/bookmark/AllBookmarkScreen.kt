package io.legado.app.ui.book.bookmark

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import io.legado.app.R
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.data.entities.Bookmark
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.ui.widget.compose.rememberAppSettingPalette

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AllBookmarkScreen(
    bookmarks: List<Bookmark>,
    onItemClick: (Bookmark, Int) -> Unit,
    onItemLongClick: (Bookmark, Int) -> Unit
) {
    LegadoComposeTheme {
    val palette = rememberAppSettingPalette()
    val headerBg = Color(palette.row)
    val headerTextColor = palette.primaryText

    val grouped = remember(bookmarks) {
        bookmarks.withIndex().groupBy { "${it.value.bookName}\u0000${it.value.bookAuthor}" }
    }

    Box(Modifier.fillMaxSize().background(palette.page), contentAlignment = Alignment.TopCenter) {
    if (bookmarks.isEmpty()) {
        Text(stringResource(R.string.p4_bookmarks_empty), color = palette.secondaryText,
            modifier = Modifier.align(Alignment.Center).padding(24.dp))
    } else LazyColumn(
        modifier = Modifier.widthIn(max = 840.dp)
            .fillMaxSize()
            .background(palette.page)
            .windowInsetsPadding(WindowInsets.navigationBars),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        grouped.forEach { (_, items) ->
            val headerText = items.firstOrNull()
                ?.value?.let { "${it.bookName}(${it.bookAuthor})" }
                .orEmpty()
            val groupKey = items.firstOrNull()
                ?.value?.let { "${it.bookName}\u0000${it.bookAuthor}" }
                .orEmpty()

            stickyHeader(key = "header_$groupKey") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(headerBg)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "$headerText · ${items.size}",
                        color = headerTextColor,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            itemsIndexed(items, key = { _, item ->
                "${item.index}_${item.value.time}_${item.value.bookName}_${item.value.chapterIndex}_${item.value.chapterPos}"
            }) { _, indexedBookmark ->
                val bookmark = indexedBookmark.value
                BookmarkItemRow(
                    bookmark = bookmark,
                    onClick = { onItemClick(bookmark, indexedBookmark.index) },
                    onLongClick = { onItemLongClick(bookmark, indexedBookmark.index) }
                )
            }
        }
    }
    }
    }
}

@Composable
private fun BookmarkItemRow(
    bookmark: Bookmark,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val palette = rememberAppSettingPalette()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .background(Color(palette.row))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Text(
            text = bookmark.chapterName,
            color = palette.primaryText,
            fontSize = 15.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (bookmark.bookText.isNotBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = bookmark.bookText,
                color = palette.secondaryText,
                fontSize = 13.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (bookmark.content.isNotBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = bookmark.content,
                color = palette.secondaryText,
                fontSize = 13.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
