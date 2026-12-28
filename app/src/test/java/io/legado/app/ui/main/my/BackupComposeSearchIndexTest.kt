package io.legado.app.ui.main.my

import io.legado.app.R
import io.legado.app.ui.config.ConfigTag
import io.legado.app.ui.config.compose.SettingActionSpec
import io.legado.app.ui.config.compose.SettingChoiceOption
import io.legado.app.ui.config.compose.SettingChoiceSpec
import io.legado.app.ui.config.compose.SettingSwitchSpec
import io.legado.app.ui.config.compose.dispatchSettingSearchTarget
import org.junit.Assert.*
import org.junit.Test

class BackupComposeSearchIndexTest {
    private val strings = mapOf(
        R.string.backup_auto_switch to "Automatic backup",
        R.string.backup_auto_type to "Automatic backup type",
        R.string.backup_auto_type_full to "Full encrypted selected mode",
        R.string.backup_auto_type_basic to "Basic selected mode",
        R.string.backup_auto_credential to "Saved backup passphrase",
        R.string.backup_reveal_title to "Recover local passphrase",
        R.string.backup_protection_full to "Complete protected backup",
        R.string.backup_protection_basic to "Basic settings backup",
        R.string.p9b_restore_cloud to "Cloud restore",
        R.string.p9b_restore_local to "Local restore",
        R.string.backup_pending_title to "Pending restore archives"
    )
    private fun items() = backupComposeSearchItems { strings[it] ?: "summary-$it" }
    private fun legacy(key: String, owner: String = "web_dav_setting", tag: String = ConfigTag.BACKUP_CONFIG) =
        MySettingsSubSearchItem(owner, "Legacy $key", "", key, tag)
    private fun target(query: String, index: List<MySettingsSubSearchItem>): String? {
        val row = MySettingsRowModel("web_dav_setting", "Backup and restore")
        val inactive = MyWebServiceUiState(false, "")
        return buildVisibleSections(listOf(MySettingsSectionModel("Sync", listOf(row))),
            index, query, inactive, inactive, "").singleOrNull()?.rows?.singleOrNull()?.searchTarget?.key
    }

    @Test fun actualComposeKeysAreSearchableWithExactOwner() {
        val index = items()
        assertEquals(listOf("automaticBackupEnabled","automaticBackupType","protectedBackupMode",
            "web_dav_backup","basicBackup","web_dav_restore",
            "restoreLocalBackup","pendingRestoreArchives"), index.map { it.key })
        assertTrue(index.all { it.ownerKey == "web_dav_setting" && it.ownerConfigTag == ConfigTag.BACKUP_CONFIG })
        val expected = mapOf("Automatic backup" to "automaticBackupEnabled",
            "Automatic backup type" to "automaticBackupType",
            "Saved backup passphrase" to "protectedBackupMode",
            "Recover local passphrase" to "protectedBackupMode",
            "Complete protected backup" to "web_dav_backup",
            "Basic settings backup" to "basicBackup",
            "Cloud restore" to "web_dav_restore",
            "Local restore" to "restoreLocalBackup",
            "Pending restore archives" to "pendingRestoreArchives")
        expected.forEach { (query,key) -> assertEquals(query,key,target(query,index)) }
        assertNull(target("",index))
    }

    @Test fun composeWinsOnlyForBackupOwnerAndOtherOwnerRoutesArePreserved() {
        val other = legacy("web_dav_backup","theme_setting",ConfigTag.THEME_CONFIG)
        val retained = legacy("backupUri")
        val index = mergeBackupComposeSearchItems(listOf(legacy("web_dav_backup"),retained,
            retained,other),items())
        assertEquals(1,index.count { it.ownerKey=="web_dav_setting" && it.key=="web_dav_backup" })
        assertEquals("Complete protected backup",index.first { it.ownerKey=="web_dav_setting" && it.key=="web_dav_backup" }.title)
        assertEquals(1,index.count { it==retained })
        assertTrue(index.contains(other))
    }

    @Test fun settingsSearchNeverActivatesBackupSwitchSecretOrArchiveAction() {
        var mutations=0
        var opened=0
        val switch=SettingSwitchSpec("automaticBackupEnabled","Automatic backup",false,{ mutations++ })
        val choice=SettingChoiceSpec("automaticBackupType","Backup type",
            listOf(SettingChoiceOption("FULL","Full"),SettingChoiceOption("BASIC_ONLY","Basic")),
            "BASIC_ONLY",{ mutations++ })
        val actions=items().filter { it.key !in setOf(switch.key,choice.key) }.map {
            SettingActionSpec(it.key,it.title,{ mutations++ })
        }
        assertFalse(dispatchSettingSearchTarget(switch,true){opened++})
        for(action in actions) assertFalse(dispatchSettingSearchTarget(action,true){opened++})
        assertTrue(dispatchSettingSearchTarget(choice,true){opened++})
        assertEquals(1,opened)
        assertEquals(0,mutations)
        assertFalse(dispatchSettingSearchTarget(choice,false){opened++})
        assertFalse(dispatchSettingSearchTarget(choice.copy(enabled=false),true){opened++})
        assertEquals(1,opened)
        assertEquals(0,mutations)
    }
}
