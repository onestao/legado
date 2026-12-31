package io.legado.app.ui.widget.dialog

import io.legado.app.R
import io.legado.app.ui.widget.compose.RouteHeaderPlacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InlineOwnerActionPolicyTest {
    @Test
    fun webSourceVisibilityAndLogToggleAreTheOnlyDynamicItems() {
        val noSource = webViewMenuActions(false, false)
        val source = webViewMenuActions(true, true)
        assertEquals(listOf(R.id.menu_web_refresh, R.id.menu_ok, R.id.menu_open_in_browser,
            R.id.menu_copy_url, R.id.menu_full_screen, R.id.menu_show_web_log,
            R.id.menu_disable_source, R.id.menu_delete_source), source.map { it.id })
        assertEquals(listOf(R.drawable.ic_refresh_black_24dp, R.drawable.ic_check), source.mapNotNull { it.glyph })
        assertTrue(source.take(2).all { it.placement == RouteHeaderPlacement.ALWAYS })
        assertTrue(source.drop(2).all { it.placement == RouteHeaderPlacement.NEVER && it.glyph == null })
        assertFalse(noSource.single { it.id == R.id.menu_disable_source }.visible)
        assertFalse(noSource.single { it.id == R.id.menu_delete_source }.visible)
        assertTrue(source.single { it.id == R.id.menu_disable_source }.visible)
        assertTrue(source.single { it.id == R.id.menu_delete_source }.visible)
        assertEquals(false, noSource.single { it.id == R.id.menu_show_web_log }.checked)
        assertEquals(true, source.single { it.id == R.id.menu_show_web_log }.checked)
        assertTrue(source.filterNot { it.id == R.id.menu_show_web_log }.all { it.checked == null })
        assertEquals(noSource.take(5), source.take(5))
    }

    @Test
    fun singleInlineDialogButtonsKeepTheirExactLabelAndGlyph() {
        assertEquals(InlineOwnerAction(R.id.menu_add, R.string.create, R.drawable.ic_add,
            RouteHeaderPlacement.ALWAYS), serverDialogActions().single())
        assertEquals(InlineOwnerAction(R.id.menu_create, R.string.create_folder, R.drawable.ic_create_folder_outline,
            RouteHeaderPlacement.ALWAYS), filePickerActions().single())
        assertEquals(InlineOwnerAction(R.id.menu_add, R.string.add, R.drawable.ic_add,
            RouteHeaderPlacement.ALWAYS), keyboardDialogActions().single())
        assertTrue((serverDialogActions() + filePickerActions() + keyboardDialogActions()).all { it.visible })
    }

    @Test
    fun readOnlyCodeDialogHasNoSaveAction() {
        assertTrue(codeDialogActions(true).isEmpty())
        val save = codeDialogActions(false).single()
        assertEquals(R.id.menu_save, save.id)
        assertEquals(R.string.action_save, save.label)
        assertEquals(R.drawable.ic_save, save.glyph)
        assertEquals(RouteHeaderPlacement.ALWAYS, save.placement)
        assertTrue(save.visible)
        assertNull(save.checked)
    }
}
