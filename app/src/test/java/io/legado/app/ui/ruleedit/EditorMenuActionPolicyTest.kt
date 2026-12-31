package io.legado.app.ui.ruleedit

import io.legado.app.R
import io.legado.app.ui.widget.compose.RouteHeaderPlacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorMenuActionPolicyTest {
    @Test
    fun replaceAndCustomButtonPreserveRealActionOrderGlyphsAndPlacement() {
        val replace = replaceEditorActions()
        val custom = customButtonEditorActions()
        assertEquals(listOf(R.id.menu_fullscreen_edit, R.id.menu_save, R.id.menu_copy_rule,
            R.id.menu_paste_rule), replace.map { it.id })
        assertEquals(RouteHeaderPlacement.IF_ROOM, replace.first().placement)
        assertEquals(RouteHeaderPlacement.ALWAYS, custom.first().placement)
        assertEquals(listOf(R.id.menu_fullscreen_edit, R.id.menu_save, R.id.menu_copy_rule,
            R.id.menu_paste_rule, R.id.menu_help), custom.map { it.id })
        assertEquals(listOf(R.drawable.ic_code, R.drawable.ic_save), replace.mapNotNull { it.glyph })
        assertEquals(listOf(R.drawable.ic_code, R.drawable.ic_save), custom.mapNotNull { it.glyph })
        assertTrue((replace.drop(2) + custom.drop(2)).all { it.placement == RouteHeaderPlacement.NEVER })
        assertFalse(custom.any { it.id == R.id.menu_debug_rule })
    }

    @Test
    fun debugScanIsResponsiveAndSourceCommandsRemainTextOnly() {
        val debug = sourceDebugActions()
        assertEquals(listOf(R.id.menu_scan, R.id.menu_search_src, R.id.menu_book_src,
            R.id.menu_toc_src, R.id.menu_content_src, R.id.menu_refresh_explore,
            R.id.menu_help), debug.map { it.id })
        assertEquals(R.drawable.ic_scan, debug.first().glyph)
        assertEquals(R.string.scan_qr_code, debug.first().label)
        assertEquals(RouteHeaderPlacement.IF_ROOM, debug.first().placement)
        assertTrue(debug.drop(1).all { it.placement == RouteHeaderPlacement.NEVER && it.glyph == null })
    }

    @Test
    fun codeEditorReadOnlyAndWrapStateDoNotAffectUnrelatedActions() {
        val readonly = codeEditorActions(false, false)
        val writable = codeEditorActions(true, true)
        assertEquals(listOf(R.id.menu_search, R.id.menu_save, R.id.menu_change_theme,
            R.id.menu_format_code, R.id.menu_config_settings, R.id.menu_auto_wrap,
            R.id.menu_log), writable.map { it.id })
        assertFalse(readonly.single { it.id == R.id.menu_save }.visible)
        assertTrue(writable.single { it.id == R.id.menu_save }.visible)
        assertEquals(false, readonly.single { it.id == R.id.menu_auto_wrap }.checked)
        assertEquals(true, writable.single { it.id == R.id.menu_auto_wrap }.checked)
        assertEquals(listOf(R.drawable.ic_search, R.drawable.ic_save), writable.mapNotNull { it.glyph })
        assertEquals(readonly.filterNot { it.id in listOf(R.id.menu_save, R.id.menu_auto_wrap) },
            writable.filterNot { it.id in listOf(R.id.menu_save, R.id.menu_auto_wrap) })
        assertTrue(writable.filterNot { it.id == R.id.menu_auto_wrap }.all { it.checked == null })
        assertNull(writable.single { it.id == R.id.menu_auto_wrap }.glyph)
    }
}
