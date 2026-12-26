package io.legado.app.ui.book.read

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import io.legado.app.data.entities.BookCharacter
import io.legado.app.help.character.CharacterVoicePresentation
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.testing.captureVerifiedNativeView
import io.legado.app.ui.book.character.compose.CharacterManageScreen
import io.legado.app.ui.book.read.config.ReaderSheetStyle
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx
import java.time.Duration

/** Real role UI and local test rows, without opening external activities or synthesizing audio. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35], application=Application::class, manifest=Config.NONE, qualifiers="zh-rCN-w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeCharacterRoleUxTest {
    @Test fun materialLightChapterPopupAndLibrary() = exercise(UiDesignEngine.MATERIAL_EXPRESSIVE, false)
    @Test fun miuixDarkLargeFontChapterPopupAndLibrary() = exercise(UiDesignEngine.MIUIX, true)

    @Test fun roleReturnLeaseRequiresExactLiveChapterAndIsOneShot() {
        val owner = RolePopupReturnOwner()
        val location = RolePopupLocation("book-a", 2, "book-a:2", "chapter-a", "海风", 4, 12)
        owner.retain(location)
        assertNull(owner.consume("book-b", 2, "book-b:2", "chapter-b", true))
        assertNull(owner.consume("book-a", 2, "book-a:2", "chapter-a", true))
        owner.retain(location)
        assertNull(owner.consume("book-a", 3, "book-a:3", "chapter-c", true))
        owner.retain(location)
        assertNull(owner.consume("book-a", 2, "book-a:2", "chapter-a", false))
        owner.retain(location)
        assertNull(owner.consume("book-a", 2, "book-a:2", "replaced-chapter", true))
        owner.retain(location)
        owner.discard()
        assertNull(owner.consume("book-a", 2, "book-a:2", "chapter-a", true))
        owner.retain(location)
        assertEquals(location, owner.consume("book-a", 2, "book-a:2", "chapter-a", true))
        assertNull(owner.consume("book-a", 2, "book-a:2", "chapter-a", true))
    }

    private fun exercise(engine: UiDesignEngine, dark: Boolean) {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val old = UiDesignPreferences.read(activity)
        val oldTheme = AppConfig.themeMode
        val host = ComposeView(activity)
        val uuid = "a".repeat(32)
        val voice = CharacterVoicePresentation("海风", "本机音源", "手动绑定", false, true)
        val pending = CharacterVoicePresentation("跟随默认朗读", status = "未单独绑定", attention = true)
        val popupRows = listOf(
            ReadAloudPlayerPanel.CharacterPreviewUi(8, "角色乙", "重要角色", "身份", "character:8",
                voice, 2, "book", uuid),
            ReadAloudPlayerPanel.CharacterPreviewUi(0, "未知发言人", "未匹配", "", "unmatched:0:",
                pending.copy(status = "未匹配角色"), 1)
        )
        val library = listOf(BookCharacter(id=1, name="其他角色", roleLevel=BookCharacter.ROLE_MAIN),
            BookCharacter(id=8, name="角色乙", roleLevel=BookCharacter.ROLE_IMPORTANT))
        var shownCard = -1L
        var shownVoice = -1L
        var detail = 0
        var retry = 0
        var full = 0
        var add = 0
        fun findRoot(view: View): ViewRootForTest? {
            if (view is ViewRootForTest) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) findRoot(view.getChildAt(i))?.let { return it }
            return null
        }
        fun nodes() = checkNotNull(findRoot(host)).semanticsOwner.getAllSemanticsNodes(true)
        fun tagged(tag: String) = checkNotNull(nodes().firstOrNull {
            it.config.getOrNull(SemanticsProperties.TestTag) == tag
        }) { "missing tag: $tag" }
        fun click(tag: String) {
            assertTrue(checkNotNull(tagged(tag).config.getOrNull(SemanticsActions.OnClick)?.action).invoke())
            settleRoleView(host)
        }
        fun screenText() = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.joinToString(" ") { it.text }
        try {
            AppConfig.themeMode = if (dark) "2" else "1"
            UiDesignPreferences.write(activity, old.copy(engine = engine, glass = false))
            val colors = playerColorsForPalette(ReaderSheetStyle.resolve(activity))
            activity.setContentView(host)
            host.setContent {
                LegadoComposeTheme {
                    val d = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(d.density, if (dark) 1.25f else 1f)) {
                        Box(Modifier.fillMaxSize().background(colors.background)) {
                            CharactersSheet(ReadAloudPlayerPanel.PlayerUiState(characterPreview = popupRows,
                                characterChapterConfirmed = true, multiRoleEnabled = true), colors,
                                onOpenCharacters = { full++ }, onRetryRoleAssignment = { retry++ },
                                onOpenRoleDetail = { detail++ }, onOpenRoleCard = { shownCard = it.id }, onOpenRoleVoice = { shownVoice = it.id })
                        }
                    }
                }
            }
            settleRoleView(host)
            assertTrue(screenText().contains("本章角色"))
            assertTrue(screenText().contains("海风"))
            assertTrue(screenText().contains("本机音源"))
            assertTrue(screenText().contains("手动绑定"))
            assertTrue(screenText().contains("本章同音色"))
            assertNull(tagged("chapter-role:unmatched:0:").config.getOrNull(SemanticsActions.OnClick))
            click("chapter-role:character:8")
            assertEquals(8L, shownCard)
            click("chapter-role-voice:character:8")
            assertEquals(8L, shownVoice)
            assertFalse(nodes().any { it.config.getOrNull(SemanticsProperties.TestTag) == "chapter-role-voice:unmatched:0:" })
            click("role-open-library")
            click("role-assignment-detail")
            click("role-reidentify")
            assertEquals(listOf(1,1,1), listOf(full,detail,retry))
            captureVerifiedNativeView(host,"role-popup-${engine.name}-$dark")
            click("role-search-toggle")
            val popupEdit = nodes().firstOrNull { it.config.getOrNull(SemanticsActions.SetText)?.action != null }
            assertNotNull("actual popup search field", popupEdit)
            assertTrue(checkNotNull(popupEdit?.config?.getOrNull(SemanticsActions.SetText)?.action)
                .invoke(AnnotatedString("海风")))
            settleRoleView(host)
            assertFalse(nodes().any { it.config.getOrNull(SemanticsProperties.TestTag) == "chapter-role:unmatched:0:" })
            click("chapter-role:character:8")
            assertEquals(8L, shownCard)
            host.setContent {
                LegadoComposeTheme {
                    val d = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(d.density, if (dark) 1.25f else 1f)) {
                        CharacterManageScreen("测试书", library, onBack={}, onAdd={add++},
                            onOpenCard={shownCard=it.id}, onEdit={}, onDelete={}, onOpenRelations={},
                            voiceInfo=mapOf(1L to pending, 8L to voice), chapterCounts=mapOf(8L to 2))
                    }
                }
            }
            settleRoleView(host)
            assertTrue(screenText().contains("角色乙"))
            val prioritized = tagged("role-library-row:8").boundsInRoot
            assertTrue(prioritized.top < tagged("role-library-row:1").boundsInRoot.top)
            assertTrue(screenText().contains("海风"))
            click("role-library-row:8")
            assertEquals(8L, shownCard)
            click("role-library-add")
            assertEquals(1,add)
            val edit = nodes().firstOrNull { it.config.getOrNull(SemanticsActions.SetText)?.action != null }
            assertNotNull("actual search field", edit)
            assertTrue(checkNotNull(edit?.config?.getOrNull(SemanticsActions.SetText)?.action).invoke(AnnotatedString("海风")))
            settleRoleView(host)
            assertTrue(screenText().contains("角色乙"))
            assertFalse(nodes().any { it.config.getOrNull(SemanticsProperties.TestTag) == "role-library-row:1" })
            captureVerifiedNativeView(host,"role-library-${engine.name}-$dark")
        } finally {
            UiDesignPreferences.write(activity,old)
            AppConfig.themeMode = oldTheme
            controller.pause().stop().destroy()
        }
    }

    private fun settleRoleView(host: ComposeView) {
        repeat(20) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            host.measure(View.MeasureSpec.makeMeasureSpec(390,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(844,View.MeasureSpec.EXACTLY))
            host.layout(0,0,390,844)
        }
    }
}
