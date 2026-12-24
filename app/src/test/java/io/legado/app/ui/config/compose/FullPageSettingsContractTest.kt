package io.legado.app.ui.config.compose

import io.legado.app.constant.PreferKey
import io.legado.app.ui.config.ConfigTag
import io.legado.app.ui.config.AppearanceSettingsRoutes
import io.legado.app.ui.config.configMenuHostWidthDp
import org.junit.Assert.*
import org.junit.Test

class FullPageSettingsContractTest {
    @Test fun targetFindsActualVisibleRowInsteadOfEstimatedHeight() {
        val hidden = SettingActionSpec("hidden", "Hidden", onClick = {}, visible = false)
        val long = SettingActionSpec("long", "Title", summary = "多行说明".repeat(30), onClick = {})
        val target = SettingChoiceSpec("target", "Target", listOf(SettingChoiceOption("a", "A")), "a", {}, searchKeys = listOf("alias"))
        val page = SettingPageSpec(0, listOf(SettingSectionSpec("First", listOf(hidden,long)), SettingSectionSpec("Second", listOf(target))))
        val entries = compactSettingEntries(page)
        val index = findSettingTargetIndex(entries, "alias")
        assertEquals(3, index)
        assertSame(target, entries[index].setting)
        assertEquals(-1, findSettingTargetIndex(entries, "hidden"))
    }
    @Test fun searchingSwitchOrDataActionNeverChangesSavedValue() {
        var checked = false; var backupCount = 0; var cleanCount = 0
        val toggle = SettingSwitchSpec("flag", "Flag", checked, { checked = it })
        val backup = SettingActionSpec("web_dav_backup", "Backup", onClick = { backupCount++ })
        val clean = SettingActionSpec(PreferKey.cleanCache, "Clear", onClick = { cleanCount++ })
        fun click(item: SettingItemSpec) { when (item) { is SettingSwitchSpec -> item.onCheckedChange(!item.checked); is SettingActionSpec -> item.onClick(); else -> Unit } }
        listOf(toggle, backup, clean).forEach { assertFalse(dispatchSettingSearchTarget(it, true, ::click)) }
        assertFalse(checked); assertEquals(0, backupCount); assertEquals(0, cleanCount)
        click(toggle); assertTrue(checked); click(backup); assertEquals(1, backupCount); click(clean); assertEquals(1, cleanCount)
    }
    @Test fun explicitChoiceAndKnownNavigationKeepTheirOpenWorkflow() {
        var navigated = 0; var chosen = "a"; var chooserShown = false
        val action = SettingActionSpec("theme_manage", "Theme", onClick = { navigated++ })
        val choice = SettingChoiceSpec("choice", "Choice", listOf(SettingChoiceOption("a","A"),SettingChoiceOption("b","B")), "a", { chosen = it })
        assertTrue(dispatchSettingSearchTarget(action, true) { (it as SettingActionSpec).onClick() })
        assertEquals(1, navigated)
        assertTrue(dispatchSettingSearchTarget(choice, true) { chooserShown = true })
        assertTrue(chooserShown); assertEquals("a", chosen)
        choice.onSelected("b"); assertEquals("b", chosen)
        assertFalse(dispatchSettingSearchTarget(action.copy(enabled = false), true) { fail("Disabled action must not open") })
        assertFalse(dispatchSettingSearchTarget(action, false) { fail("Auto open disabled") })
    }
    @Test fun networkAndFileActionsRequireExplicitClick() {
        var clicked = 0
        listOf("aiManageNativeTools", "aiWorkspace", PreferKey.uploadRule, "aiFreeSearchTest").forEach { key ->
            val action = SettingActionSpec(key, key, onClick = { clicked++ })
            assertFalse(dispatchSettingSearchTarget(action, true) { (it as SettingActionSpec).onClick() })
            action.onClick()
        }
        assertEquals(4, clicked)
    }
    @Test fun movedLegacyDisplayTargetsResolveBeforeFragmentInstallation() {
        AppearanceSettingsRoutes.movedFromOther.forEach { key ->
            assertEquals(ConfigTag.THEME_CONFIG, AppearanceSettingsRoutes.resolveConfigTag(ConfigTag.OTHER_CONFIG, key))
        }
        assertEquals(ConfigTag.OTHER_CONFIG, AppearanceSettingsRoutes.resolveConfigTag(ConfigTag.OTHER_CONFIG, PreferKey.userAgent))
        assertEquals(ConfigTag.OTHER_CONFIG, AppearanceSettingsRoutes.resolveConfigTag(ConfigTag.OTHER_CONFIG, null))
        assertEquals(ConfigTag.THEME_CONFIG, AppearanceSettingsRoutes.resolveConfigTag(ConfigTag.THEME_CONFIG, PreferKey.themeMode))
        assertEquals(ConfigTag.COVER_CONFIG, AppearanceSettingsRoutes.resolveConfigTag(ConfigTag.COVER_CONFIG, "cover_rule"))
        assertEquals(ConfigTag.WELCOME_CONFIG, AppearanceSettingsRoutes.resolveConfigTag(ConfigTag.WELCOME_CONFIG, PreferKey.welcomeImage))
        assertTrue(AppearanceSettingsRoutes.isLegacyCapsuleTarget(ConfigTag.THEME_CONFIG, "read_aloud_capsule_manage"))
        assertFalse(AppearanceSettingsRoutes.isLegacyCapsuleTarget(ConfigTag.OTHER_CONFIG, "read_aloud_capsule_manage"))
    }
    @Test fun reserveToolbarOnlyForActualMenuProviders() {
        assertTrue(configMenuHostWidthDp(ConfigTag.BACKUP_CONFIG) > configMenuHostWidthDp(ConfigTag.THEME_CONFIG))
        assertEquals(0, configMenuHostWidthDp(ConfigTag.THEME_CONFIG))
        assertEquals(0, configMenuHostWidthDp(ConfigTag.OTHER_CONFIG))
        assertEquals(0, configMenuHostWidthDp(null))
    }
}
