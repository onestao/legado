package io.legado.app.ui.widget.compose

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx
import java.io.File

/**
 * Actual AppChromeOverflow with its real popup window in legacy ComposeView and
 * nested reader-style Compose Dialog hosts. No injected/fake navigation owner.
 * API 28 exercises real PopupLayout KEYCODE_BACK; Android 16 hardware verification
 * is a separate acceptance gate.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeAppChromeOverflowTest {
    @Before fun nativeOnly() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
    }

    @Test fun miuixLegacyViewOverflow() = verify(UiDesignEngine.MIUIX, false)
    @Test fun miuixNestedDialogOverflow() = verify(UiDesignEngine.MIUIX, true)
    @Test fun materialLegacyViewOverflow() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE, false)

    private fun verify(engine: UiDesignEngine, nested: Boolean) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val prefs = activity.defaultSharedPreferences
        val keys = UiDesignPreferences.keys + PreferKey.themeMode
        val saved = prefs.all.filterKeys { it in keys }
        val oldMode = AppConfig.themeMode
        val oldInk = AppConfig.isEInkMode
        val density = activity.resources.displayMetrics.density
        val width = (360 * density).toInt()
        val height = (480 * density).toInt()
        val host = ComposeView(activity)
        val frame = FrameLayout(activity)
        val enabled = mutableStateOf(true)
        val dialogVisible = mutableStateOf(true)
        var parentDismisses = 0
        var providerReads = 0
        var observedNoOwner = false
        val callbacks = mutableListOf<String>()
        val invokedWithPopup = mutableListOf<Boolean>()

        fun record(name: String) {
            invokedWithPopup += popupView() != null
            callbacks += name
        }

        try {
            prefs.edit().putString(PreferKey.themeMode, "1").commit()
            AppConfig.themeMode = "1"
            AppConfig.isEInkMode = false
            UiDesignPreferences.write(activity, UiDesignPreferences.read(activity).copy(
                engine = engine, colorMode = UiDesignColorMode.SEED, glass = false
            ))
            frame.addView(host, FrameLayout.LayoutParams(width, height))
            activity.setContentView(frame)
            val actualOverflow: @Composable () -> Unit = {
                // Miuix declares navigationevent-compose on its runtime variant only.
                // Read the real pinned library's local and view-tree fallback, without
                // adding a production or test compile dependency that could alter resolution.
                observedMissingNavigationOwner { missing -> observedNoOwner = missing }
                val palette = rememberAppManagementPalette()
                Box(Modifier.fillMaxSize().background(palette.settings.page), contentAlignment = Alignment.TopEnd) {
                    AppChromeOverflow(
                        actionsProvider = {
                            providerReads++
                            listOf(
                                AppManagementMenuAction("删除", danger = true, onClick = { record("danger") }),
                                AppManagementMenuAction("已选中", checked = true, onClick = { record("checked") }),
                                AppManagementMenuAction("不可操作", enabled = false, onClick = { record("disabled") }),
                                AppManagementMenuAction("普通操作", onClick = { record("normal") })
                            )
                        },
                        palette = palette, label = "测试溢出菜单", enabled = enabled.value
                    )
                }
            }
            host.setContent {
                CompositionLocalProvider(LocalDensity provides Density(density, 1f)) {
                    LegadoComposeTheme {
                        if (nested) {
                            if (dialogVisible.value) Dialog(onDismissRequest = {
                                parentDismisses++; dialogVisible.value = false
                            }) {
                                Box(Modifier.size(300.dp, 400.dp)) { actualOverflow() }
                            }
                        } else actualOverflow()
                    }
                }
            }

            fun pump() {
                Snapshot.sendApplyNotifications()
                frame.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                frame.layout(0, 0, width, height)
                // Avoid idleFor, which can hang on recurring popup position callbacks.
                shadowOf(Looper.getMainLooper()).runOneTask()
            }

            fun await(what: String, ready: () -> Boolean) {
                repeat(400) { pump(); if (ready()) return }
                fail("Timed out waiting for $what")
            }

            fun anchor(): SemanticsNode? = allNodes().firstOrNull {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("测试溢出菜单") == true &&
                    SemanticsActions.OnClick in it.config
            }

            fun item(label: String): SemanticsNode? = allNodes().firstOrNull {
                it.config.getOrNull(SemanticsProperties.Text)?.any { value -> value.text == label } == true &&
                    SemanticsActions.OnClick in it.config
            }

            fun open(expectedReads: Int) {
                await("enabled overflow anchor") {
                    anchor()?.let { SemanticsProperties.Disabled !in it.config } == true
                }
                click(checkNotNull(anchor()))
                await("anchored popup placement") { popupView() != null && item("删除") != null && item("已选中") != null }
                assertEquals(expectedReads, providerReads)
            }

            await("legacy owner and real anchor") { observedNoOwner && anchor() != null }
            open(1)
            val checked = checkNotNull(item("已选中"))
            val disabled = checkNotNull(item("不可操作"))
            val danger = checkNotNull(item("删除"))
            assertEquals(true, checked.config.getOrNull(SemanticsProperties.Selected))
            assertTrue(SemanticsProperties.Disabled in disabled.config)
            assertTrue("Danger group must be last", danger.boundsInRoot.top > checked.boundsInRoot.top)
            // Disabled UI must not dispatch even if its stale semantic action is invoked.
            disabled.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
            assertTrue(callbacks.isEmpty())
            capturePopup("overflow-${engine.name}-${if (nested) "nested" else "legacy"}")
            // Real focusable PopupLayout consumes Back rather than the nested reader Dialog.
            val popup = checkNotNull(popupView())
            assertTrue(popup.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
            assertTrue(popup.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
            await("popup dismissed by Back") { popupView() == null }
            assertEquals(0, parentDismisses)
            assertTrue(callbacks.isEmpty())

            open(2)
            val reopenedPopup = checkNotNull(popupView())
            assertNotSame("Reopened menu must own a fresh popup window", popup, reopenedPopup)
            assertTrue("Back/reopen must not dispatch any prior action", callbacks.isEmpty())
            assertNotNull(item("删除"))
            // Two immediate actions against the CURRENT attached menu, before any
            // layout/frame pump. Calling a stored SemanticsAction from a removed
            // popup is not a user gesture: Compose throws on its detached node
            // before it can even reach the application's generation guard.
            click(checkNotNull(item("已选中")))
            assertSame("First tap has not yet pumped/disposed the popup", reopenedPopup, popupView())
            assertTrue("A real second action targets an attached popup", reopenedPopup.isAttachedToWindow)
            click(checkNotNull(item("已选中")))
            await("checked dispatched once after dismissal") { callbacks.size == 1 && popupView() == null }
            assertEquals(listOf("checked"), callbacks)
            assertEquals(listOf(false), invokedWithPopup)

            open(3)
            click(checkNotNull(item("删除")))
            await("danger dispatched once after dismissal") { callbacks.size == 2 && popupView() == null }
            assertEquals(listOf("checked", "danger"), callbacks)
            assertEquals(listOf(false, false), invokedWithPopup)

            open(4)
            enabled.value = false
            await("disabled host dismisses popup") { popupView() == null }
            assertEquals(listOf("checked", "danger"), callbacks)
            assertEquals(4, providerReads)
            assertEquals(0, parentDismisses)
        } finally {
            dialogVisible.value = false
            host.disposeComposition()
            controller.pause().stop().destroy()
            AppConfig.themeMode = oldMode
            AppConfig.isEInkMode = oldInk
            prefs.edit().also { edit ->
                keys.forEach { edit.remove(it) }
                saved.forEach { (k, v) -> when(v) {
                    is String -> edit.putString(k, v); is Int -> edit.putInt(k, v)
                    is Boolean -> edit.putBoolean(k, v); is Long -> edit.putLong(k, v)
                    is Float -> edit.putFloat(k, v)
                    is Set<*> -> edit.putStringSet(k, v.filterIsInstance<String>().toSet())
                    else -> Unit
                } }
            }.commit()
        }
    }

    /**
     * Exact 1.0.2 NavigationEvent owner lookup: a supplied CompositionLocal takes
     * precedence; otherwise get the local View's owner from ViewTree. Both must
     * actually be null. Missing/renamed runtime classes fail this test, never skip it.
     */
    @Suppress("UNCHECKED_CAST")
    @Composable
    private fun observedMissingNavigationOwner(onObserved: (Boolean) -> Unit) {
        val ownerLocal = remember {
            val ownerClass = Class.forName("androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner")
            ownerClass.getDeclaredField("LocalNavigationEventDispatcherOwner")
                .apply { isAccessible = true }.get(null) as CompositionLocal<Any?>
        }
        val localOwner = ownerLocal.current
        val view = LocalView.current
        val viewTreeLookup = remember {
            Class.forName("androidx.navigationevent.ViewTreeNavigationEventDispatcherOwner")
                .getMethod("get", View::class.java)
        }
        SideEffect {
            val treeOwner = viewTreeLookup.invoke(null, view)
            onObserved(localOwner == null && treeOwner == null)
        }
    }

    private fun click(node: SemanticsNode) =
        assertTrue(checkNotNull(node.config.getOrNull(SemanticsActions.OnClick)?.action)())

    private fun windowViews(): List<View> {
        val type = Class.forName("android.view.WindowManagerGlobal")
        val global = type.getMethod("getInstance").invoke(null)
        val views = type.getDeclaredField("mViews").apply { isAccessible = true }.get(global) as List<*>
        return views.filterIsInstance<View>()
    }

    private fun popupView(): View? = windowViews().firstOrNull {
        it.javaClass.name == "androidx.compose.ui.window.PopupLayout"
    }

    private fun findRoot(view: View): ViewRootForTest? {
        if (view is ViewRootForTest) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) {
            findRoot(view.getChildAt(index))?.let { return it }
        }
        return null
    }

    private fun allNodes(): List<SemanticsNode> = windowViews().mapNotNull(::findRoot)
        .flatMap { it.semanticsOwner.getAllSemanticsNodes(true) }

    private fun capturePopup(name: String) {
        val dir = System.getProperty("native.qa.preview.dir") ?: return
        val popup = popupView() ?: return
        if (popup.width <= 0 || popup.height <= 0) return
        val image = Bitmap.createBitmap(popup.width, popup.height, Bitmap.Config.ARGB_8888)
        try {
            popup.draw(Canvas(image))
            File(File(dir).apply { mkdirs() }, "$name.png").outputStream().use {
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { image.recycle() }
    }
}
