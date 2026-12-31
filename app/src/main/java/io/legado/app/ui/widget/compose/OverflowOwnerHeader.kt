package io.legado.app.ui.widget.compose

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import io.legado.app.R

internal data class OverflowOwnerAction(
    val id: Int,
    @StringRes val label: Int? = null,
    val literalLabel: String? = null,
    val placement: RouteHeaderPlacement = RouteHeaderPlacement.NEVER,
)

internal fun readerAssetHeaderActions() = listOf(
    OverflowOwnerAction(10, R.string.reader_assets_import_folder),
    OverflowOwnerAction(11, literalLabel = "刷新"),
    OverflowOwnerAction(12, R.string.help),
)

internal fun appearanceKitHeaderActions() = listOf(
    OverflowOwnerAction(1, R.string.appearance_kit_create),
    OverflowOwnerAction(2, R.string.appearance_kit_import),
    OverflowOwnerAction(3, R.string.appearance_kit_export),
    OverflowOwnerAction(4, R.string.package_sync_task_title),
)

internal fun openUrlHeaderActions() = listOf(
    OverflowOwnerAction(R.id.menu_disable_source, R.string.disable_source),
    OverflowOwnerAction(R.id.menu_delete_source, R.string.delete_source),
)

internal fun fontHeaderActions() = listOf(
    OverflowOwnerAction(R.id.menu_default, R.string.default_font, placement = RouteHeaderPlacement.IF_ROOM),
    OverflowOwnerAction(R.id.menu_other, R.string.other_folder),
)

internal fun coverDetailHeaderActions() = listOf(
    // The original Menu.add(title) used Menu.NONE, and its action was text-only.
    OverflowOwnerAction(0, R.string.cover_collection_import_images, placement = RouteHeaderPlacement.ALWAYS),
)

internal fun qrHeaderActions() = listOf(
    OverflowOwnerAction(R.id.action_choose_from_gallery, R.string.gallery, placement = RouteHeaderPlacement.ALWAYS),
)

/** These actual native menus had text-only items. Make no new item artwork;
 * the common RouteHeader owns the existing Up and overflow affordances. */
@Composable
internal fun OverflowOwnerHeader(
    title: String,
    actions: List<OverflowOwnerAction>,
    onBack: () -> Unit,
    onAction: (Int) -> Unit,
    dialog: Boolean = false,
    subtitle: String? = null,
    background: Color? = null,
) {
    RouteHeader(
        title = title, subtitle = subtitle, onBack = onBack,
        showBack = !dialog, includeStatusBarInsets = !dialog,
        backgroundOverride = background,
        actions = actions.map { item ->
            RouteHeaderAction(
                id = item.id,
                label = item.label?.let { stringResource(it) } ?: item.literalLabel.orEmpty(),
                placement = item.placement,
                onClick = { onAction(item.id) },
            )
        },
    )
}
