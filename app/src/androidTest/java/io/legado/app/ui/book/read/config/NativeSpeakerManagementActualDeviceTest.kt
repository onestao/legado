package io.legado.app.ui.book.read.config

import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.speech.PluginSpeakerStatus
import io.legado.app.help.webView.WebViewDialogLifecycleTestActivity
import io.legado.app.lib.theme.LocalUiDesignSettings
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignSettings
import io.legado.app.model.ReadBook
import io.legado.app.service.AudioPlayService
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Physical input witness for the actual production speaker-management row in a
 * real debug Activity, independent of Robolectric. Synthetic local data and
 * callbacks ONLY: never loads a provider, synthesizes, writes Room/preferences,
 * edits a real speaker or calls the audio player. No actual sound/network claim.
 */
@RunWith(AndroidJUnit4::class)
class NativeSpeakerManagementActualDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val fixtureTag = "native-speaker-management-device-witness"

    private fun requireFixture() {
        assertEquals("io.legado.app.tts.test", ctx.packageName)
        assertEquals(ctx.applicationInfo.uid, android.os.Process.myUid())
        assertEquals("disposable-emulator-only", args.getString("legadoNativeSpeakerFixture"))
        assertEquals(35, Build.VERSION.SDK_INT)
        val expected = args.getString("legadoNativeSpeakerFingerprint")
        assertTrue(!expected.isNullOrBlank())
        assertEquals(expected, Build.FINGERPRINT)
        assertNull(ReadBook.book)
        assertFalse(BaseReadAloudService.isRun)
        assertFalse(AudioPlayService.isRun)
        // E-ink forces a different action implementation; do not mutate prefs to pass.
        assertFalse(AppConfig.isEInkMode)
    }

    private fun <T> bounded(label: String, work: () -> T): T {
        val task = FutureTask(Callable { work() })
        Thread(task, "native-speaker-physical-input").apply { isDaemon = true; start() }
        try { return task.get(8, TimeUnit.SECONDS) }
        catch (e: java.util.concurrent.ExecutionException) { throw (e.cause ?: e) }
        catch (e: java.util.concurrent.TimeoutException) {
            task.cancel(true)
            throw AssertionError("NATIVE_SPEAKER deadline: ${label}", e)
        }
    }

    private fun await(label: String, condition: () -> Boolean) {
        val stop = SystemClock.uptimeMillis() + 15_000L
        while (SystemClock.uptimeMillis() < stop) {
            if (condition()) return
            SystemClock.sleep(80)
        }
        fail("NATIVE_SPEAKER actual state missing: ${label}")
    }

    private fun roots(view: View): List<ViewRootForTest> = buildList {
        if (view is ViewRootForTest) add(view)
        else if (view is ViewGroup) for (i in 0 until view.childCount) addAll(roots(view.getChildAt(i)))
    }

    private data class Hit(val top: View, val owner: ViewRootForTest, val node: SemanticsNode, val rect: Rect)
    private data class Target(val top: View, val token: android.os.IBinder, val owner: ViewRootForTest,
                              val nodeId: Int, val rect: Rect, val disabled: Boolean)

    /** Public current-process window inventory. A popup must be a different
     * actual focused, attached window; never use the background row's semantics. */
    private fun hits(activity: WebViewDialogLifecycleTestActivity, popup: Boolean): List<Hit> {
        if (activity.isFinishing || activity.isDestroyed) return emptyList()
        val decor = activity.window.decorView
        val top = WindowInspector.getGlobalWindowViews().filter {
            it.isAttachedToWindow && it.isShown && it.hasWindowFocus() &&
                (if (popup) it !== decor else it === decor)
        }.singleOrNull() ?: return emptyList()
        return roots(top).flatMap { owner ->
            val view = owner.view
            val clip = Rect()
            if (!view.isAttachedToWindow || !view.isShown || view.alpha <= 0f ||
                !view.getLocalVisibleRect(clip) || clip.isEmpty) emptyList()
            else {
                val window = IntArray(2); view.getLocationInWindow(window)
                val screen = IntArray(2); view.getLocationOnScreen(screen)
                owner.semanticsOwner.getAllSemanticsNodes(true).mapNotNull { node ->
                    val b = node.boundsInWindow
                    if (!b.left.isFinite() || !b.top.isFinite() || !b.right.isFinite() ||
                        !b.bottom.isFinite() || b.width <= 0 || b.height <= 0) return@mapNotNull null
                    val r = Rect(kotlin.math.ceil(b.left.toDouble()).toInt(),
                        kotlin.math.ceil(b.top.toDouble()).toInt(), kotlin.math.floor(b.right.toDouble()).toInt(),
                        kotlin.math.floor(b.bottom.toDouble()).toInt())
                    if (!r.intersect(Rect(clip).apply { offset(window[0], window[1]) }) || r.isEmpty) null
                    else Hit(top, owner, node, r.apply { offset(screen[0] - window[0], screen[1] - window[1]) })
                }
            }
        }
    }

    private fun <T> observe(s: ActivityScenario<WebViewDialogLifecycleTestActivity>,
                            popup: Boolean = false, inspect: (List<Hit>) -> T): T {
        var result: Result<T>? = null
        s.onActivity { a -> result = runCatching { inspect(hits(a, popup)) } }
        return checkNotNull(result).getOrThrow()
    }

    private fun Hit.description(label: String): Boolean =
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true

    private fun Hit.text(label: String): Boolean =
        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true

    private fun target(s: ActivityScenario<WebViewDialogLifecycleTestActivity>, label: String,
                       popup: Boolean = false, disabled: Boolean = false): Target? =
        observe(s, popup) { list ->
            val h = list.singleOrNull {
                (if (popup) it.text(label) else it.description(label)) &&
                    SemanticsActions.OnClick in it.node.config
            } ?: return@observe null
            val actualDisabled = SemanticsProperties.Disabled in h.node.config
            if (actualDisabled != disabled) return@observe null
            Target(h.top, h.top.windowToken ?: return@observe null, h.owner,
                h.node.id, Rect(h.rect), actualDisabled)
        }

    private fun stable(s: ActivityScenario<WebViewDialogLifecycleTestActivity>, label: String,
                       popup: Boolean = false, disabled: Boolean = false): Target {
        var prior: Target? = null
        var selected: Target? = null
        await("stable visible ${label}") {
            val now = target(s, label, popup, disabled)
            val same = now != null && now == prior
            prior = now
            if (same) selected = now
            same
        }
        return checkNotNull(selected).also { assertEquals(it, target(s, label, popup, disabled)) }
    }

    private fun touch(s: ActivityScenario<WebViewDialogLifecycleTestActivity>, label: String,
                      popup: Boolean = false, disabled: Boolean = false) {
        val selected = stable(s, label, popup, disabled)
        assertTrue(selected.rect.width() > 20 && selected.rect.height() > 20)
        bounded("physical ${label}") {
            val down = SystemClock.uptimeMillis()
            fun send(action: Int): Boolean {
                val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    selected.rect.exactCenterX(), selected.rect.exactCenterY(), 0)
                e.source = InputDevice.SOURCE_TOUCHSCREEN
                return try { inst.uiAutomation.injectInputEvent(e, true) } finally { e.recycle() }
            }
            check(send(MotionEvent.ACTION_DOWN))
            var terminal = false
            try {
                SystemClock.sleep(60)
                check(send(MotionEvent.ACTION_UP))
                terminal = true
            } finally { if (!terminal) runCatching { send(MotionEvent.ACTION_CANCEL) } }
        }
    }

    private fun voice(code: String, name: String) =
        TtsVoicePackSpeaker("native-device-fixture:${code}", "synthetic_native_speaker_witness",
            code, name, groupName = "合成音色")

    private data class Variant(val engine: UiDesignEngine, val width: Int, val large: Boolean)

    private fun verifyVariant(variant: Variant) {
        requireFixture()
        val active = PluginSpeakerManagementItem("a", voice("a", "冰糖"), PluginSpeakerStatus.ENABLED)
        val disabled = PluginSpeakerManagementItem("b", voice("b", "白桦"), PluginSpeakerStatus.DISABLED)
        val vanished = PluginSpeakerManagementItem("gone", null, PluginSpeakerStatus.REMOVED)
        val pending = PluginSpeakerManagementItem("legacy", voice("legacy", "历史音色"), PluginSpeakerStatus.ENABLED)
        val callbacks = mutableListOf<String>() // written and read exclusively on Activity main thread
        ActivityScenario.launch<WebViewDialogLifecycleTestActivity>(
            Intent(ctx, WebViewDialogLifecycleTestActivity::class.java)
        ).use { s ->
            var density = 0f
            s.onActivity { a ->
                assertEquals(0, a.testRoot.childCount)
                density = a.resources.displayMetrics.density
                // No physical viewport widening, global theme/font preferences, or display override.
                assertTrue("Device viewport too narrow for requested ${variant.width}dp",
                    a.resources.displayMetrics.widthPixels + 1 >= variant.width * density)
                a.testRoot.addView(ComposeView(a).apply {
                    setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                    setContent {
                        CompositionLocalProvider(LocalUiDesignSettings provides UiDesignSettings(engine = variant.engine, glass = false)) {
                            LegadoComposeTheme {
                                val nativeDensity = LocalDensity.current.density
                                CompositionLocalProvider(LocalDensity provides Density(nativeDensity, if (variant.large) 1.5f else 1f)) {
                                    var playing by remember { mutableStateOf<String?>(null) }
                                    val colors = rememberTtsPluginColors()
                                    Column(Modifier.width(variant.width.dp).testTag(fixtureTag).background(colors.page)) {
                                        listOf(active, disabled, vanished, pending).forEach { item ->
                                            PluginSpeakerManagementRow(item, emptyList(), colors, busy = false,
                                                previewing = playing == item.code, pendingReview = item.code == "legacy",
                                                onPreview = { callbacks.add("preview:${item.code}"); playing = if (playing == item.code) null else item.code },
                                                onTune = { callbacks.add("tune:${item.code}") },
                                                onToggle = { callbacks.add("toggle:${item.code}") },
                                                onRemove = { callbacks.add("remove:${item.code}") })
                                        }
                                    }
                                }
                            }
                        }
                    }
                }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            val rowWidth = observe(s) { xs ->
                xs.singleOrNull { it.node.config.getOrNull(SemanticsProperties.TestTag) == fixtureTag }?.rect?.width()
            }
            if (rowWidth == null) await("actual fixture placement") {
                observe(s) { xs -> xs.any { it.node.config.getOrNull(SemanticsProperties.TestTag) == fixtureTag } }
            }
            val viewport = observe(s) { xs -> xs.single {
                it.node.config.getOrNull(SemanticsProperties.TestTag) == fixtureTag
            }.rect }
            assertTrue("Requested local width clipped: ${viewport.width()}",
                kotlin.math.abs(viewport.width() - variant.width * density) <= 2f)
            val play = stable(s, "试听 冰糖").rect
            val tune = stable(s, "调音 冰糖").rect
            val manage = stable(s, "管理 冰糖").rect
            val rail = listOf(play, tune, manage)
            rail.forEach {
                assertTrue("Action under 48dp: ${it}", it.width() >= 48f * density - 1f && it.height() >= 48f * density - 1f)
                assertTrue("Action outside actual visible row: ${it}", viewport.contains(it))
            }
            rail.zipWithNext().forEach { (a, b) -> assertFalse(Rect.intersects(a, b)) }
            assertTrue(rail.zipWithNext().all { (a, b) -> a.right <= b.left + 1 })
            assertTrue(rail.all { kotlin.math.abs(it.exactCenterY() - play.exactCenterY()) <= 1f })
            val name = observe(s) { xs -> xs.single { it.text("冰糖") }.rect }
            if (variant.large && variant.width <= 280)
                assertTrue("Large-font controls must wrap below name", play.top >= name.bottom - 1)
            else {
                assertTrue("Text must be left of controls", name.right <= play.left + 1)
                assertTrue("Normal width controls below title", play.top < name.bottom)
            }
            fun received(expected: List<String>) {
                await("actual callback sequence ${expected}") {
                    var copy = emptyList<String>(); s.onActivity { copy = callbacks.toList() }
                    copy == expected
                }
            }
            touch(s, "试听 冰糖")
            received(listOf("preview:a"))
            stable(s, "停止试听 冰糖")
            touch(s, "停止试听 冰糖")
            received(listOf("preview:a", "preview:a"))
            stable(s, "试听 冰糖")
            touch(s, "调音 冰糖")
            received(listOf("preview:a", "preview:a", "tune:a"))

            touch(s, "管理 冰糖")
            stable(s, "停用", popup = true)
            stable(s, "从本地目录移除", popup = true)
            touch(s, "停用", popup = true)
            received(listOf("preview:a", "preview:a", "tune:a", "toggle:a"))
            stable(s, "管理 白桦")
            touch(s, "管理 白桦")
            stable(s, "从本地目录移除", popup = true)
            assertFalse(observe(s, popup = true) { xs -> xs.any { it.text("停用") } })
            touch(s, "从本地目录移除", popup = true)
            received(listOf("preview:a", "preview:a", "tune:a", "toggle:a", "remove:b"))

            stable(s, "试听 白桦") // disabled policy may still permit explicit sample
            touch(s, "恢复 白桦")
            touch(s, "恢复 gone")
            val all = listOf("preview:a", "preview:a", "tune:a", "toggle:a", "remove:b", "toggle:b", "toggle:gone")
            received(all)
            assertFalse(observe(s) { xs -> xs.any { it.description("试听 gone") || it.description("管理 gone") } })

            stable(s, "试听 历史音色 · 来源未核对", disabled = true)
            assertFalse(observe(s) { xs -> xs.any { it.description("调音 历史音色") } })
            stable(s, "管理 历史音色")
            // Real tap of disabled row, not direct semantics invocation. No callback permitted.
            touch(s, "试听 历史音色 · 来源未核对", disabled = true)
            SystemClock.sleep(350)
            received(all)
            requireFixture()
            println("NATIVE_SPEAKER_PHYSICAL_WITNESS engine=${variant.engine.name} widthDp=${variant.width} large=${variant.large} PASS")
        }
    }

    /** One finite witness transaction covers actual menu/preview state in both engines
     * and narrow large text. No repeated CI/Robolectric or provider network. */
    @Test fun actualRowsPreviewStopPopupAndPendingSafety() {
        listOf(Variant(UiDesignEngine.MATERIAL_EXPRESSIVE, 360, false),
            Variant(UiDesignEngine.MIUIX, 360, false),
            Variant(UiDesignEngine.MIUIX, 280, true)).forEach(::verifyVariant)
    }
}
