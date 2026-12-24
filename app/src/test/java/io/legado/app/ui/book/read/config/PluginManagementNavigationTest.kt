package io.legado.app.ui.book.read.config

import org.junit.Assert.assertEquals
import org.junit.Test

class PluginManagementNavigationTest {
    @Test fun backPopsExactlyOnePage() {
        assertEquals(PluginManagerBackAction.CLOSE_PLUGIN_DETAIL, pluginManagerBackAction(false, true, false))
        assertEquals(PluginManagerBackAction.CLOSE_PACK_DETAIL, pluginManagerBackAction(false, false, true))
        assertEquals(PluginManagerBackAction.CLOSE_MANAGER, pluginManagerBackAction(false, false, false))
    }
    @Test fun busyImportCannotBeAccidentallyDismissed() {
        assertEquals(PluginManagerBackAction.STAY, pluginManagerBackAction(true, true, false))
        assertEquals(PluginManagerBackAction.STAY, pluginManagerBackAction(true, false, false))
    }
    @Test fun editsRequireExplicitDiscardAndSavingCannotBeInterrupted() {
        assertEquals(PluginEditBackAction.CONFIRM_DISCARD, pluginEditBackAction(false, true))
        assertEquals(PluginEditBackAction.CLOSE, pluginEditBackAction(false, false))
        assertEquals(PluginEditBackAction.STAY, pluginEditBackAction(true, true))
    }
}
