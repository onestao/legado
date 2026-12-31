package io.legado.app.ui.media

import io.legado.app.R
import io.legado.app.ui.widget.compose.RouteHeaderPlacement
import org.junit.Assert.*
import org.junit.Test

class MediaMenuActionPolicyTest {
    @Test fun mangaOnlyFourActualHeaderActionsAndAllStayInline() {
        val actions = mangaHeaderActions()
        assertEquals(listOf(R.id.menu_change_source, R.id.menu_refresh, R.id.menu_catalog,
            R.id.menu_manga_config), actions.map { it.id })
        assertEquals(listOf(R.drawable.ic_exchange, R.drawable.ic_refresh_black_24dp,
            R.drawable.ic_toc, R.drawable.ic_more_vert), actions.map { it.glyph })
        assertEquals(listOf(R.string.change_origin, R.string.refresh, R.string.chapter_list,
            R.string.manga_config), actions.map { it.label })
        assertTrue(actions.all { it.visible && it.placement == RouteHeaderPlacement.ALWAYS })
    }

    @Test fun videoOriginalMenuOrderAndDynamicSourceFavoriteVisibility() {
        val empty = videoHeaderActions(false, false, false, false)
        assertEquals(listOf(R.id.menu_custom_btn, R.id.menu_rss_star, R.id.menu_float_window,
            R.id.menu_config_settings, R.id.menu_login, R.id.menu_copy_video_url,
            R.id.menu_open_other_video_player, R.id.menu_edit_source, R.id.menu_log), empty.map { it.id })
        assertEquals(listOf(R.id.menu_custom_btn, R.id.menu_rss_star, R.id.menu_login),
            empty.filterNot { it.visible }.map { it.id })
        val record = videoHeaderActions(true, false, true, true)
        assertTrue(record.all { it.visible })
        val star = record.single { it.id == R.id.menu_rss_star }
        assertEquals(R.string.out_favorites, star.label)
        assertEquals(R.drawable.ic_star_border, star.glyph)
        assertTrue(star.primaryTint)
        val favorite = videoHeaderActions(true, true, false, true).single { it.id == R.id.menu_rss_star }
        assertTrue(favorite.visible)
        assertEquals(R.drawable.ic_star, favorite.glyph)
        assertEquals(R.string.in_favorites, favorite.label)
        assertEquals(RouteHeaderPlacement.IF_ROOM, record.first().placement)
        assertTrue(record.drop(3).all { it.glyph == null && it.placement == RouteHeaderPlacement.NEVER })
    }

    @Test fun rssRetainsVisibleActionsAndFavoriteSpeechStateWithOriginalGlyphTint() {
        val idle = rssHeaderActions(false, false, false, false)
        assertEquals(listOf(R.id.menu_rss_refresh, R.id.menu_rss_star, R.id.menu_share_it,
            R.id.menu_aloud, R.id.menu_login, R.id.menu_browser_open, R.id.menu_read_record,
            R.id.menu_edit_source, R.id.menu_log), idle.map { it.id })
        assertEquals(listOf(R.id.menu_rss_star, R.id.menu_login), idle.filterNot { it.visible }.map { it.id })
        assertEquals(R.string.read_aloud, idle.single { it.id == R.id.menu_aloud }.label)
        val active = rssHeaderActions(true, true, true, true)
        assertTrue(active.all { it.visible })
        assertEquals(R.drawable.ic_star, active.single { it.id == R.id.menu_rss_star }.glyph)
        val speech = active.single { it.id == R.id.menu_aloud }
        assertEquals(R.string.aloud_stop, speech.label)
        assertEquals(R.drawable.ic_stop_black_24dp, speech.glyph)
        assertEquals(RouteHeaderPlacement.IF_ROOM, speech.placement)
        assertEquals(listOf(R.id.menu_rss_star, R.id.menu_aloud), active.filter { it.primaryTint }.map { it.id })
        assertTrue(active.drop(4).all { it.glyph == null && it.placement == RouteHeaderPlacement.NEVER })
    }
}
