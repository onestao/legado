package io.legado.app.ui.ruleedit

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import io.legado.app.R
import io.legado.app.ui.widget.compose.RouteHeader
import io.legado.app.ui.widget.compose.RouteHeaderAction
import io.legado.app.ui.widget.compose.RouteHeaderPlacement

internal data class EditorMenuAction(
    val id: Int,
    @StringRes val label: Int,
    @DrawableRes val glyph: Int? = null,
    val placement: RouteHeaderPlacement = RouteHeaderPlacement.NEVER,
    val visible: Boolean = true,
    val checked: Boolean? = null,
)

internal fun replaceEditorActions() = listOf(
    // The actual legacy onCompatCreateOptionsMenu overrode this to IF_ROOM.
    EditorMenuAction(R.id.menu_fullscreen_edit, R.string.edit_content, R.drawable.ic_code, RouteHeaderPlacement.IF_ROOM),
    EditorMenuAction(R.id.menu_save, R.string.action_save, R.drawable.ic_save, RouteHeaderPlacement.ALWAYS),
    EditorMenuAction(R.id.menu_copy_rule, R.string.copy_rule),
    EditorMenuAction(R.id.menu_paste_rule, R.string.paste_rule),
)

internal fun customButtonEditorActions() = listOf(
    EditorMenuAction(R.id.menu_fullscreen_edit, R.string.edit_content, R.drawable.ic_code, RouteHeaderPlacement.ALWAYS),
    EditorMenuAction(R.id.menu_save, R.string.action_save, R.drawable.ic_save, RouteHeaderPlacement.ALWAYS),
    // The original route explicitly hid the shared paragraph-rule debug action.
    EditorMenuAction(R.id.menu_copy_rule, R.string.copy_rule),
    EditorMenuAction(R.id.menu_paste_rule, R.string.paste_rule),
    EditorMenuAction(R.id.menu_help, R.string.help),
)

internal fun sourceDebugActions() = listOf(
    EditorMenuAction(R.id.menu_scan, R.string.scan_qr_code, R.drawable.ic_scan, RouteHeaderPlacement.IF_ROOM),
    EditorMenuAction(R.id.menu_search_src, R.string.search_src),
    EditorMenuAction(R.id.menu_book_src, R.string.boo_src),
    EditorMenuAction(R.id.menu_toc_src, R.string.toc_src),
    EditorMenuAction(R.id.menu_content_src, R.string.content_src),
    EditorMenuAction(R.id.menu_refresh_explore, R.string.refresh_explore),
    EditorMenuAction(R.id.menu_help, R.string.help),
)

internal fun codeEditorActions(writable: Boolean, wrap: Boolean) = listOf(
    EditorMenuAction(R.id.menu_search, R.string.search, R.drawable.ic_search, RouteHeaderPlacement.ALWAYS),
    EditorMenuAction(R.id.menu_save, R.string.action_save, R.drawable.ic_save, RouteHeaderPlacement.ALWAYS, writable),
    EditorMenuAction(R.id.menu_change_theme, R.string.change_theme),
    EditorMenuAction(R.id.menu_format_code, R.string.format_code),
    EditorMenuAction(R.id.menu_config_settings, R.string.config_settings),
    EditorMenuAction(R.id.menu_auto_wrap, R.string.auto_wrap, checked = wrap),
    EditorMenuAction(R.id.menu_log, R.string.log),
)

/** Only maps the existing editor header metadata to the common glyph owner.
 * The real input, editing, launcher, result and Back callbacks remain native. */
@Composable
internal fun EditorRouteHeader(
    title: String,
    actions: List<EditorMenuAction>,
    onBack: () -> Unit,
    onAction: (Int) -> Unit,
    forceOpaque: Boolean = false,
    onOverflowOpening: (() -> Unit)? = null,
    titleContent: @Composable (() -> Unit)? = null,
) {
    RouteHeader(
        title = title, onBack = onBack, forceOpaque = forceOpaque,
        titleContentOverride = titleContent, onOverflowOpening = onOverflowOpening,
        actions = actions.map { item ->
            RouteHeaderAction(
                id = item.id, label = stringResource(item.label),
                icon = item.glyph?.let { painterResource(it) },
                placement = item.placement, visible = item.visible, checked = item.checked,
                onClick = { onAction(item.id) },
            )
        },
    )
}
