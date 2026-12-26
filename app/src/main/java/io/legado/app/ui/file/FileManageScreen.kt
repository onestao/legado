package io.legado.app.ui.file

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import io.legado.app.ui.widget.compose.toMiuixPalette
import io.legado.app.help.config.AppConfig
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.ui.widget.compose.AppSettingPalette
import io.legado.app.ui.widget.compose.rememberAppDialogStyle
import io.legado.app.ui.widget.compose.rememberAppSettingPalette
import java.io.File

@Composable
internal fun FileManageScreen(
    title: String,
    currentFiles: List<FileManageEntry>,
    loading: Boolean,
    loadError: String?,
    operationNotice: String?,
    onRetry: () -> Unit,
    subDocs: List<File>,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onFileClick: (FileManageEntry) -> Unit,
    onFileLongClick: (FileManageEntry) -> Unit,
    onBreadcrumbClick: (Int) -> Unit,
    onRootBreadcrumbClick: () -> Unit,
    onBackClick: () -> Unit
) {
    LegadoComposeTheme {
    val context = LocalContext.current
    val palette = rememberAppSettingPalette()
    val dialogStyle = rememberAppDialogStyle()
    val headerBg = Color(palette.row)
    val headerTextColor = palette.accent

    val filteredFiles = remember(currentFiles, searchQuery) {
        if (searchQuery.isNotEmpty()) {
            currentFiles.filter {
                it.file.name.contains(searchQuery, ignoreCase = true)
            }
        } else {
            currentFiles
        }
    }

    Box(Modifier.fillMaxSize().background(palette.page), contentAlignment = Alignment.TopCenter) {
    Column(
        modifier = Modifier.widthIn(max = 840.dp)
            .fillMaxSize()
            .background(palette.page).imePadding()
    ) {
        FileTopBar(
            title = title,
            palette = palette,
            onBackClick = onBackClick
        )

        // Breadcrumb bar
        BreadcrumbBar(
            subDocs = subDocs,
            headerBg = headerBg,
            headerTextColor = headerTextColor,
            palette = palette,
            onRootClick = onRootBreadcrumbClick,
            onBreadcrumbClick = onBreadcrumbClick
        )

        // Search field
        SearchBar(
            query = searchQuery,
            onQueryChange = onSearchQueryChange,
            palette = palette,
            dialogStyle = dialogStyle
        )

        // Operation failure is deliberately distinct from an empty / failed
        // directory listing. A false delete or stale confirmation remains visible.
        operationNotice?.let { message ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(message, color = palette.primaryText, modifier = Modifier.testTag("file-operation-notice"))
                if (!loading && loadError == null) {
                    LegadoMiuixActionButton(stringResource(R.string.p7b_file_retry), dialogStyle.toMiuixPalette(),
                        onRetry, modifier = Modifier.testTag("file-notice-refresh"), minHeight = 48.dp)
                }
            }
        }

        // File list
        val listState = rememberLazyListState()
        if (loading || loadError != null || filteredFiles.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (loading && !AppConfig.isEInkMode) CircularProgressIndicator(color = palette.accent, modifier = Modifier.size(28.dp))
                    Text(when {
                        loading -> stringResource(R.string.p7b_file_loading)
                        loadError != null -> stringResource(R.string.p7b_file_read_failed)
                        searchQuery.isNotBlank() -> stringResource(R.string.p7b_file_no_matches)
                        else -> stringResource(R.string.p7b_file_empty)
                    }, color = palette.primaryText, fontSize = 15.sp,
                        modifier = Modifier.testTag("file-picker-state"))
                    if (loadError != null && !loading) {
                        Text(loadError, color = palette.secondaryText, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        LegadoMiuixActionButton(stringResource(R.string.p7b_file_retry), dialogStyle.toMiuixPalette(), onRetry,
                            modifier = Modifier.testTag("file-retry"), minHeight = 48.dp, primary = true)
                    }
                }
            }
        } else {
            Text(stringResource(R.string.p7_visible_items, filteredFiles.size), color = palette.secondaryText,
                fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .windowInsetsPadding(WindowInsets.navigationBars),
                state = listState,
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                items(
                    items = filteredFiles,
                    key = { it.file.absolutePath }
                ) { entry ->
                    FileItemRow(
                        entry = entry,
                        palette = palette,
                        onClick = { onFileClick(entry) },
                        onLongClick = { onFileLongClick(entry) }
                    )
                }
            }
        }
    }
    }
    }
}

@Composable
private fun SearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    palette: AppSettingPalette,
    dialogStyle: io.legado.app.ui.widget.compose.AppDialogStyle
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("file-search"),
        placeholder = {
            Text(
                text = stringResource(R.string.search),
                color = palette.secondaryText,
                fontSize = 14.sp
            )
        },
        singleLine = true,
        leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null, tint = palette.secondaryText) },
        trailingIcon = if (query.isNotBlank()) ({ IconButton(onClick = { onQueryChange("") }) {
            Icon(painterResource(R.drawable.ic_clear), contentDescription = stringResource(R.string.clear), tint = palette.primaryText)
        } }) else null,
        shape = RoundedCornerShape(dialogStyle.actionRadius),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = palette.primaryText,
            unfocusedTextColor = palette.primaryText,
            focusedContainerColor = Color(palette.row),
            unfocusedContainerColor = Color(palette.row),
            focusedBorderColor = palette.accent.copy(alpha = 0.55f),
            unfocusedBorderColor = Color.Transparent,
            cursorColor = palette.accent,
            focusedPlaceholderColor = palette.secondaryText,
            unfocusedPlaceholderColor = palette.secondaryText
        ),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text)
    )
}

@Composable
private fun FileTopBar(
    title: String,
    palette: AppSettingPalette,
    onBackClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.page)
            .statusBarsPadding()
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(id = R.drawable.ic_arrow_back),
            contentDescription = stringResource(R.string.back),
            tint = palette.accent,
            modifier = Modifier
                .size(48.dp)
                .clickable(onClick = onBackClick)
                .padding(8.dp)
        )
        Text(
            text = title,
            color = palette.primaryText,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun BreadcrumbBar(
    subDocs: List<File>,
    headerBg: Color,
    headerTextColor: Color,
    palette: AppSettingPalette,
    onRootClick: () -> Unit,
    onBreadcrumbClick: (Int) -> Unit
) {
    val breadcrumbScroll = rememberScrollState()
    LaunchedEffect(subDocs.size, breadcrumbScroll.maxValue) { breadcrumbScroll.scrollTo(breadcrumbScroll.maxValue) }
    Row(
        modifier = Modifier.fillMaxWidth().background(headerBg)
            .horizontalScroll(breadcrumbScroll)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // Root "root" item
        BreadcrumbItem(
            text = stringResource(R.string.p7b_file_root),
            selected = subDocs.isEmpty(),
            palette = palette,
            headerTextColor = headerTextColor,
            onClick = onRootClick,
            tag = "file-breadcrumb:root"
        )

        subDocs.forEachIndexed { index, dir ->
            Text(
                text = ">",
                color = palette.secondaryText,
                fontSize = 13.sp
            )
            BreadcrumbItem(
                text = dir.name,
                selected = index == subDocs.lastIndex,
                palette = palette,
                headerTextColor = headerTextColor,
                onClick = { onBreadcrumbClick(index) },
                tag = "file-breadcrumb:$index"
            )
        }
    }
}

@Composable
private fun BreadcrumbItem(
    text: String,
    selected: Boolean,
    palette: AppSettingPalette,
    headerTextColor: Color,
    onClick: () -> Unit,
    tag: String
) {
    Box(Modifier.heightIn(min = 48.dp).testTag(tag).clickable(onClick = onClick).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
    Text(
        text = text,
        color = if (selected) headerTextColor else palette.secondaryText,
        fontSize = 13.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileItemRow(
    entry: FileManageEntry,
    palette: AppSettingPalette,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?
) {
    val file = entry.file
    val isUpDir = file.name == ".."
    val isDir = entry.directory

    val icon = when {
        isUpDir -> R.drawable.ic_arrow_drop_up
        isDir -> R.drawable.ic_folder_outline
        else -> R.drawable.ic_p7b_file_document
    }
    val displayName = if (isUpDir) stringResource(R.string.p7b_file_parent) else file.name
    val type = when {
        isUpDir -> stringResource(R.string.p7b_file_parent)
        isDir -> stringResource(R.string.p7b_file_folder)
        else -> file.extension.uppercase().takeIf { it.isNotBlank() } ?: stringResource(R.string.p7b_file_document)
    }
    val modifier = Modifier
        .fillMaxWidth()
        .heightIn(min = 64.dp)
        .testTag("file-row:${file.name}")
        .background(Color(palette.row))
        .then(
            if (onLongClick != null) {
                Modifier.combinedClickable(
                    onClick = onClick,
                    onLongClick = onLongClick
                )
            } else {
                Modifier.clickable(onClick = onClick)
            }
        )
        .padding(horizontal = 16.dp, vertical = 10.dp)

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(painterResource(icon), contentDescription = null,
            tint = if (isDir) palette.accent else palette.secondaryText, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(displayName, color = palette.primaryText, fontSize = 15.sp,
                fontWeight = if (isDir) FontWeight.Medium else FontWeight.Normal,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (!isUpDir) Text(type, color = palette.secondaryText, fontSize = 12.sp, maxLines = 2)
        }
        // The existing destructive action remains behind its original explicit confirmation.
        if (onLongClick != null) IconButton(onClick = onLongClick, modifier = Modifier.testTag("file-delete:${file.name}")) {
            Icon(painterResource(R.drawable.ic_more_vert), contentDescription = stringResource(R.string.p7b_file_actions), tint = palette.secondaryText)
        }
    }
}
