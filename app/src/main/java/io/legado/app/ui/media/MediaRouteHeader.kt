package io.legado.app.ui.media

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import io.legado.app.R
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.ui.widget.compose.RouteHeader
import io.legado.app.ui.widget.compose.RouteHeaderAction
import io.legado.app.ui.widget.compose.RouteHeaderPlacement

internal data class MediaMenuAction(
    val id: Int,
    @StringRes val label: Int,
    @DrawableRes val glyph: Int? = null,
    val placement: RouteHeaderPlacement = RouteHeaderPlacement.NEVER,
    val visible: Boolean = true,
    val primaryTint: Boolean = false,
)

internal fun mangaHeaderActions() = listOf(
    MediaMenuAction(R.id.menu_change_source, R.string.change_origin, R.drawable.ic_exchange, RouteHeaderPlacement.ALWAYS),
    MediaMenuAction(R.id.menu_refresh, R.string.refresh, R.drawable.ic_refresh_black_24dp, RouteHeaderPlacement.ALWAYS),
    MediaMenuAction(R.id.menu_catalog, R.string.chapter_list, R.drawable.ic_toc, RouteHeaderPlacement.ALWAYS),
    MediaMenuAction(R.id.menu_manga_config, R.string.manga_config, R.drawable.ic_more_vert, RouteHeaderPlacement.ALWAYS),
)

internal fun videoHeaderActions(custom: Boolean, inFavorites: Boolean, hasRecord: Boolean, login: Boolean) = listOf(
    MediaMenuAction(R.id.menu_custom_btn, R.string.custom_button, R.drawable.ic_custom, RouteHeaderPlacement.IF_ROOM, custom),
    MediaMenuAction(R.id.menu_rss_star, if (inFavorites) R.string.in_favorites else R.string.out_favorites,
        if (inFavorites) R.drawable.ic_star else R.drawable.ic_star_border, RouteHeaderPlacement.ALWAYS,
        inFavorites || hasRecord, primaryTint = true),
    MediaMenuAction(R.id.menu_float_window, R.string.float_window, R.drawable.ic_float_window, RouteHeaderPlacement.ALWAYS),
    MediaMenuAction(R.id.menu_config_settings, R.string.config_settings),
    MediaMenuAction(R.id.menu_login, R.string.login, visible = login),
    MediaMenuAction(R.id.menu_copy_video_url, R.string.copy_play_url),
    MediaMenuAction(R.id.menu_open_other_video_player, R.string.open_other_video_player),
    MediaMenuAction(R.id.menu_edit_source, R.string.edit_book_source),
    MediaMenuAction(R.id.menu_log, R.string.log),
)

internal fun rssHeaderActions(hasArticle: Boolean, inFavorites: Boolean, playing: Boolean, login: Boolean) = listOf(
    MediaMenuAction(R.id.menu_rss_refresh, R.string.refresh, R.drawable.ic_refresh_black_24dp, RouteHeaderPlacement.ALWAYS),
    MediaMenuAction(R.id.menu_rss_star, if (inFavorites) R.string.in_favorites else R.string.out_favorites,
        if (inFavorites) R.drawable.ic_star else R.drawable.ic_star_border, RouteHeaderPlacement.ALWAYS,
        hasArticle, primaryTint = true),
    MediaMenuAction(R.id.menu_share_it, R.string.share, R.drawable.ic_share, RouteHeaderPlacement.IF_ROOM),
    MediaMenuAction(R.id.menu_aloud, if (playing) R.string.aloud_stop else R.string.read_aloud,
        if (playing) R.drawable.ic_stop_black_24dp else R.drawable.ic_volume_up, RouteHeaderPlacement.IF_ROOM,
        primaryTint = true),
    MediaMenuAction(R.id.menu_login, R.string.login, visible = login),
    MediaMenuAction(R.id.menu_browser_open, R.string.open_in_browser),
    MediaMenuAction(R.id.menu_read_record, R.string.read_record),
    MediaMenuAction(R.id.menu_edit_source, R.string.edit_source),
    MediaMenuAction(R.id.menu_log, R.string.log),
)

/** Map the media route's actual action metadata into the sole shared header.
 * Playback, web content, menu callbacks and reader presentation remain owned by their route. */
@Composable
internal fun MediaRouteHeader(
    title: String,
    actions: List<MediaMenuAction>,
    onBack: () -> Unit,
    onAction: (Int) -> Unit,
    forceOpaque: Boolean = false,
    onTitleClick: (() -> Unit)? = null,
) {
    val primary = Color(LocalContext.current.primaryTextColor)
    RouteHeader(
        title = title, onBack = onBack, forceOpaque = forceOpaque, onTitleClick = onTitleClick,
        actions = actions.map { item ->
            RouteHeaderAction(
                id = item.id, label = stringResource(item.label),
                icon = item.glyph?.let { painterResource(it) },
                placement = item.placement, visible = item.visible,
                iconTint = if (item.primaryTint) primary else null,
                onClick = { onAction(item.id) },
            )
        },
    )
}
