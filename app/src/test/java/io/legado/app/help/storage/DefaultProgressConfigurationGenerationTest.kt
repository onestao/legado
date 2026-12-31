package io.legado.app.help.storage

import io.legado.app.constant.PreferKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class DefaultProgressConfigurationGenerationTest {
    @Test fun accountAbaRevokesBothGenerations() {
        val backup = BackupConfigurationOwner.current()
        val progress = BackupConfigurationOwner.currentProgressGeneration()
        var target = "A"
        BackupConfigurationOwner.editSetting(PreferKey.cloudStorageType) { target = "B" }
        BackupConfigurationOwner.editSetting(PreferKey.cloudStorageType) { target = "A" }
        assertEquals("A", target)
        assertNotEquals(backup, BackupConfigurationOwner.current())
        assertNotEquals(progress, BackupConfigurationOwner.currentProgressGeneration())
    }

    @Test fun syncToggleAbaOnlyRevokesProgress() {
        for (key in listOf(PreferKey.syncBookProgress, PreferKey.syncBookProgressPlus)) {
            val backup = BackupConfigurationOwner.current()
            val progress = BackupConfigurationOwner.currentProgressGeneration()
            var enabled = true
            BackupConfigurationOwner.editSetting(key) { enabled = false }
            BackupConfigurationOwner.editSetting(key) { enabled = true }
            assertEquals(true, enabled)
            assertEquals(backup, BackupConfigurationOwner.current())
            assertNotEquals(progress, BackupConfigurationOwner.currentProgressGeneration())
        }
    }

    @Test fun implicitSelectionAccountingOnlyRevokesProgress() {
        val backup = BackupConfigurationOwner.current()
        val progress = BackupConfigurationOwner.currentProgressGeneration()
        BackupConfigurationOwner.withLock { BackupConfigurationOwner.invalidateProgress() }
        assertEquals(backup, BackupConfigurationOwner.current())
        assertNotEquals(progress, BackupConfigurationOwner.currentProgressGeneration())
    }

    @Test fun unrelatedSettingLeavesBothAuthoritiesUnchanged() {
        val backup = BackupConfigurationOwner.current()
        val progress = BackupConfigurationOwner.currentProgressGeneration()
        BackupConfigurationOwner.editSetting(PreferKey.language) {}
        assertEquals(backup, BackupConfigurationOwner.current())
        assertEquals(progress, BackupConfigurationOwner.currentProgressGeneration())
    }

    @Test fun explicitRestoreOrCredentialInvalidationRevokesBoth() {
        val backup = BackupConfigurationOwner.current()
        val progress = BackupConfigurationOwner.currentProgressGeneration()
        BackupConfigurationOwner.withLock { BackupConfigurationOwner.invalidate() }
        assertNotEquals(backup, BackupConfigurationOwner.current())
        assertNotEquals(progress, BackupConfigurationOwner.currentProgressGeneration())
    }
}
