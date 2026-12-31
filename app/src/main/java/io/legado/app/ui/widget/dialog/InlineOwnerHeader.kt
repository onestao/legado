package io.legado.app.ui.widget.dialog

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.lib.theme.primaryColor
import io.legado.app.lib.theme.titleTextColor
import io.legado.app.ui.widget.compose.RouteHeader
import io.legado.app.ui.widget.compose.RouteHeaderAction
import io.legado.app.ui.widget.compose.RouteHeaderPlacement

internal data class InlineOwnerAction(
    val id: Int,
    @StringRes val label: Int,
    @DrawableRes val glyph: Int? = null,
    val placement: RouteHeaderPlacement = RouteHeaderPlacement.NEVER,
    val visible: Boolean = true,
    val checked: Boolean? = null,
)

internal fun webViewMenuActions(source: Boolean, log: Boolean) = listOf(
    InlineOwnerAction(R.id.menu_web_refresh, R.string.refresh, R.drawable.ic_refresh_black_24dp, RouteHeaderPlacement.ALWAYS),
    InlineOwnerAction(R.id.menu_ok, R.string.ok, R.drawable.ic_check, RouteHeaderPlacement.ALWAYS),
    InlineOwnerAction(R.id.menu_open_in_browser, R.string.open_in_browser),
    InlineOwnerAction(R.id.menu_copy_url, R.string.copy_url),
    InlineOwnerAction(R.id.menu_full_screen, R.string.full_screen),
    InlineOwnerAction(R.id.menu_show_web_log, R.string.show_web_log, checked = log),
    InlineOwnerAction(R.id.menu_disable_source, R.string.disable_source, visible = source),
    InlineOwnerAction(R.id.menu_delete_source, R.string.delete_source, visible = source),
)

internal fun serverDialogActions() = listOf(
    InlineOwnerAction(R.id.menu_add, R.string.create, R.drawable.ic_add, RouteHeaderPlacement.ALWAYS),
)

internal fun filePickerActions() = listOf(
    InlineOwnerAction(R.id.menu_create, R.string.create_folder, R.drawable.ic_create_folder_outline, RouteHeaderPlacement.ALWAYS),
)

internal fun keyboardDialogActions() = listOf(
    InlineOwnerAction(R.id.menu_add, R.string.add, R.drawable.ic_add, RouteHeaderPlacement.ALWAYS),
)

internal fun codeDialogActions(readOnly: Boolean) = if (readOnly) emptyList() else listOf(
    InlineOwnerAction(R.id.menu_save, R.string.action_save, R.drawable.ic_save, RouteHeaderPlacement.ALWAYS),
)

/** Actual menu metadata only. Shared RouteHeader owns every glyph and action.
 * Native content and dialog Back/window policy stay with the original owner. */
@Composable
internal fun InlineOwnerHeader(
    title: String,
    actions: List<InlineOwnerAction>,
    onBack: () -> Unit,
    onAction: (Int) -> Unit,
    dialog: Boolean = false,
    subtitle: String? = null,
    onTitleClick: (() -> Unit)? = null,
    onOverflowOpening: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val foreground = Color(context.titleTextColor)
    val titleSlot: (@Composable () -> Unit)? = if (subtitle != null || onTitleClick != null) {
        {
            Column(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .then(if (onTitleClick != null) Modifier.clickable(role = Role.Button, onClick = onTitleClick) else Modifier)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                if (title.isNotEmpty()) Text(title, color = foreground,
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!subtitle.isNullOrEmpty()) Text(subtitle, color = foreground,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    } else null
    RouteHeader(
        title = title, onBack = onBack, forceOpaque = true,
        showBack = !dialog, includeStatusBarInsets = !dialog,
        backgroundOverride = if (dialog) Color(context.primaryColor) else null,
        titleContentOverride = titleSlot, onOverflowOpening = onOverflowOpening,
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
