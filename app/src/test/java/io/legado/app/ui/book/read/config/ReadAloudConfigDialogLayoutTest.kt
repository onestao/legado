package io.legado.app.ui.book.read.config

import androidx.compose.ui.graphics.Color
import io.legado.app.constant.PreferKey
import io.legado.app.ui.config.compose.SettingActionSpec
import io.legado.app.ui.config.compose.SettingPageSpec
import io.legado.app.ui.config.compose.SettingSectionSpec
import io.legado.app.ui.config.compose.SettingSwitchSpec
import io.legado.app.ui.config.compose.compactSettingEntries
import io.legado.app.ui.config.compose.compactRowPosition
import io.legado.app.ui.config.compose.CompactRowPosition
import io.legado.app.ui.config.compose.readableSettingColor
import io.legado.app.ui.config.compose.settingContrastRatio
import org.junit.Assert.*
import org.junit.Test

class ReadAloudConfigDialogLayoutTest {
    @Test fun groupCornersKeepHeadingsAndHiddenRowsOutOfConnectedCards() {
        val a = SettingActionSpec("a", "a", onClick = {})
        val b = SettingActionSpec("b", "b", onClick = {})
        val hidden = SettingActionSpec("hidden", "hidden", onClick = {}, visible = false)
        val entries = compactSettingEntries(SettingPageSpec(0, listOf(
            SettingSectionSpec("One", listOf(a, hidden, b)),
            SettingSectionSpec("Two", listOf(hidden)),
            SettingSectionSpec("Three", listOf(a))
        )))
        assertEquals(CompactRowPosition(true, false), compactRowPosition(entries, 1))
        assertEquals(CompactRowPosition(false, true), compactRowPosition(entries, 2))
        assertEquals(CompactRowPosition(true, true), compactRowPosition(entries, 4))
    }

    @Test fun navigationDepthSupportsForwardAndBackMotion() {
        assertEquals(1, ReadAloudSettingsSubpage.ModelRouting.depth)
        assertEquals(1, ReadAloudSettingsSubpage.Preprocess.depth)
        assertEquals(2, ReadAloudSettingsSubpage.Threshold.depth)
        assertEquals(2, ReadAloudSettingsSubpage.SoundEffect.depth)
    }

    @Test fun subpagesReturnToTheirOriginalSettingsHierarchy() {
        assertNull(ReadAloudSettingsSubpage.ModelRouting.parent())
        assertNull(ReadAloudSettingsSubpage.Preprocess.parent())
        assertEquals(ReadAloudSettingsSubpage.Preprocess, ReadAloudSettingsSubpage.Threshold.parent())
        assertEquals(ReadAloudSettingsSubpage.Preprocess, ReadAloudSettingsSubpage.SoundEffect.parent())
    }

    @Test
    fun selectedAndDisabledLabelsKeepContrastOnLightDarkAndCustomSurfaces() {
        val backgrounds = listOf(Color.White, Color.Black, Color(0xfff4f5f7), Color(0xff222329),
            Color(0xff777777), Color(0xff8298b0))
        backgrounds.forEach { background ->
            listOf(
                Color.White.copy(alpha = .15f),
                Color(0xfff0f0f0),
                Color(0xff151515),
                Color(0xff777777).copy(alpha = .48f),
                Color(0xff488bc2)
            ).forEach { preferred ->
                assertTrue(
                    "foreground $preferred on $background",
                    settingContrastRatio(readableSettingColor(preferred, background), background) >= 4.5f
                )
            }
        }
    }

    @Test
    fun selectedLabelKeepsAlreadyReadablePair() {
        assertEquals(Color.White, readableSettingColor(Color.White, Color(0xff224d7f)))
        assertEquals(Color.Black, readableSettingColor(Color.Black, Color(0xfff1f4fa)))
    }

    @Test
    fun allGroupsKeepExactItemOrderAndOriginalCallbackInstances() {
        ReadAloudConfigGroup.entries.forEach { group ->
            val items = group.preferenceKeys.map { key -> SettingActionSpec(key, key, onClick = {}) }
            val sections = readAloudConfigSections(group, items)
            val result = sections.flatMap { it.items }
            assertEquals(items.map { it.key }, result.map { it.key })
            items.zip(result).forEach { (before, after) -> assertSame(before, after) }
        }
    }

    @Test
    fun compactRowsRetainDisabledPermissionExplanationAndSwitchCallback() {
        var switched = false
        val disabled = SettingSwitchSpec(
            key = PreferKey.pauseReadAloudWhilePhoneCalls,
            title = "来电期间暂停朗读",
            checked = false,
            onCheckedChange = { switched = it },
            summary = "在通话期间暂停朗读，需要读取手机状态权限",
            enabled = false
        )
        val hidden = SettingActionSpec("hidden", "隐藏", onClick = {}, visible = false)
        val action = SettingActionSpec("next", "其他设置", onClick = {})
        val page = SettingPageSpec(0, listOf(
            SettingSectionSpec("无可见项", listOf(hidden)),
            SettingSectionSpec("音频与通话", listOf(disabled, action))
        ))
        val entries = compactSettingEntries(page)
        assertEquals(3, entries.size)
        assertEquals("音频与通话", entries[0].title)
        assertSame(disabled, entries[1].setting)
        assertFalse(entries[1].setting!!.enabled)
        assertEquals(disabled.summary, entries[1].setting!!.summary)
        assertSame(disabled.onCheckedChange, (entries[1].setting as SettingSwitchSpec).onCheckedChange)
        assertSame(action, entries[2].setting)
        assertFalse(switched)
    }
}
