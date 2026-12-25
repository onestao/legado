package io.legado.app.ui.book.read.config

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import io.legado.app.constant.PreferKey
import io.legado.app.help.book.highlight.HighlightRule
import io.legado.app.help.book.highlight.HighlightRules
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
import java.time.Duration

/** Real Activity, Compose rows, private in-process rule store. No external imports or user data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "zh-rCN-w390dp-h820dp-mdpi", application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeHighlightRuleManageComposeTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun nativeOnly() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val fixture = checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if (fixture.signatures.isNullOrEmpty()) fixture.signatures = arrayOf(Signature(byteArrayOf(11, 12, 13)))
    }

    @Test fun materialManagement() = exercise(UiDesignEngine.MATERIAL_EXPRESSIVE, false, 390, 820)
    @Test fun miuixManagement() = exercise(UiDesignEngine.MIUIX, true, 390, 820)
    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun narrowMaterialManagement() = exercise(UiDesignEngine.MATERIAL_EXPRESSIVE, false, 320, 640)
    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun narrowMiuixManagement() = exercise(UiDesignEngine.MIUIX, true, 320, 640)

    @Test fun materialFilteredDrag() = exercise(UiDesignEngine.MATERIAL_EXPRESSIVE, false, 390, 820, gesture = true)
    @Test fun miuixFilteredDrag() = exercise(UiDesignEngine.MIUIX, true, 390, 820, gesture = true)
    @Test fun materialRecreatedQuery() = exercise(UiDesignEngine.MATERIAL_EXPRESSIVE, false, 390, 820, recreate = true)

    private fun exercise(engine: UiDesignEngine, dark: Boolean, width: Int, height: Int, gesture: Boolean = false, recreate: Boolean = false) {
        val mode = if (dark) "2" else "1"
        app.defaultSharedPreferences.edit().putString(PreferKey.themeMode, mode).commit()
        AppConfig.themeMode = mode
        AppConfig.isEInkMode = false
        UiDesignPreferences.write(app, UiDesignPreferences.read(app).copy(engine = engine,
            colorMode = UiDesignColorMode.SEED, seedArgb = 0xff983b42.toInt(), uiFontScale = 10, glass = false))
        val bookUrl = "fixture://book"
        val first = HighlightRule(id = "native-first", name = "同组甲", keyword = "甲", groupName = "同组", enabled = false)
        val hidden = HighlightRule(id = "native-hidden", name = "其他", keyword = "乙", global = true)
        val second = HighlightRule(id = "native-second", name = "同组乙", keyword = "丙", groupName = "同组",
            global = false, bookUrl = bookUrl)
        val store = HighlightRules.store
        assertTrue("Fixture must not open real user rules", store.directory.absolutePath.startsWith(app.filesDir.absolutePath))
        listOf(first, hidden, second).forEach(store::put)
        val owner = Robolectric.buildActivity(HighlightRuleManageActivity::class.java,
            Intent(app, HighlightRuleManageActivity::class.java).putExtra("bookUrl", bookUrl)).setup()
        var activity = owner.get()
        var root = activity.findViewById<ViewGroup>(android.R.id.content)
        fun views(view: View): List<ViewRootForTest> {
            val result = mutableListOf<ViewRootForTest>()
            if (view is ViewRootForTest) result += view
            if (view is ViewGroup) for (i in 0 until view.childCount) result += views(view.getChildAt(i))
            return result
        }
        fun nodes() = views(root).flatMap { it.semanticsOwner.getAllSemanticsNodes(false) }
        fun tag(tag: String) = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
        var frameBitmap: Bitmap? = null
        fun drawFrame(view: View, w: Int, h: Int) {
            val bitmap = frameBitmap?.takeIf { it.width == w && it.height == h }
                ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                    frameBitmap?.recycle()
                    frameBitmap = it
                }
            bitmap.eraseColor(0)
            // A real View traversal ends in draw. On Robolectric, measure/layout
            // alone can leave Compose placement layers undrawn until screenshots.
            view.draw(Canvas(bitmap))
        }
        fun settle() {
            repeat(4) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, width, height)
                drawFrame(root, width, height)
            }
        }
        fun screenshot(name: String) {
            System.getProperty("native.qa.preview.dir")?.let { path ->
                val bitmap = Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
                try {
                    root.draw(Canvas(bitmap))
                    File(path).mkdirs()
                    File(File(path),"$name-$engine-$width.png").outputStream().use {
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))
                    }
                } finally { bitmap.recycle() }
            }
        }
        fun diagnose(label: String) {
            val model = runCatching {
                val method = activity.javaClass.getDeclaredMethod("getVisibleRules").apply { isAccessible = true }
                @Suppress("UNCHECKED_CAST")
                (method.invoke(activity) as List<HighlightRule>).map { it.id }
            }.fold(onSuccess = { it.toString() }, onFailure = { "unavailable: ${it.javaClass.simpleName}" })
            val activityState = listOf("getLoaded", "getLoading", "getBusy", "getDragging").associateWith { name ->
                runCatching {
                    activity.javaClass.getDeclaredMethod(name).apply { isAccessible = true }.invoke(activity)
                }.getOrNull()
            }
            val tagged = nodes().mapNotNull { node ->
                val tag = node.config.getOrNull(SemanticsProperties.TestTag) ?: return@mapNotNull null
                if (!tag.startsWith("highlight-")) return@mapNotNull null
                "$tag bounds=${node.boundsInRoot} disabled=${SemanticsProperties.Disabled in node.config}" +
                    " click=${SemanticsActions.OnClick in node.config}" +
                    " customActions=${node.config.getOrNull(SemanticsActions.CustomActions)?.size}"
            }
            println("ACTUAL failure $label activity=${System.identityHashCode(activity)} root=${System.identityHashCode(root)}" +
                " attached=${root.isAttachedToWindow} dimensions=${root.width}x${root.height} model=$model state=$activityState rows=$tagged")
            screenshot("failure-" + label.replace(Regex("[^a-zA-Z0-9]+"), "-"))
        }
        fun await(label: String, check: () -> Boolean) {
            repeat(100) {
                settle()
                if (check()) return
                Thread.sleep(20)
            }
            diagnose(label)
            fail("Missing actual $label: ${nodes().map { it.config.getOrNull(SemanticsProperties.Text) }}")
        }
        try {
            await("first rule") { root.isAttachedToWindow && tag("highlight-rule:${first.id}") != null }
            screenshot("actual-highlight-management")
            val field = nodes().first { SemanticsActions.SetText in it.config }
            field.config.getOrNull(SemanticsActions.RequestFocus)?.action?.invoke()
            assertTrue(checkNotNull(field.config.getOrNull(SemanticsActions.SetText)?.action)(AnnotatedString("同组")))
            await("filtered list") { tag("highlight-rule:${second.id}") != null && tag("highlight-rule:${hidden.id}") == null }
            screenshot("actual-highlight-search")
            // All inline actions are still reachable, even at 320dp.
            await("first drag handle ready after actual placement") {
                tag("highlight-drag:${first.id}")?.config?.getOrNull(SemanticsActions.CustomActions)?.isNotEmpty() == true
            }
            val drag = checkNotNull(tag("highlight-drag:${first.id}"))
            assertTrue("Actual drag target width", drag.boundsInRoot.width >= 47)
            assertTrue("Actual drag target height", drag.boundsInRoot.height >= 47)
            if (gesture) {
                val target = checkNotNull(tag("highlight-drag:${second.id}")).boundsInRoot.center
                val source = drag.boundsInRoot.center
                val view = views(root).first().view
                val down = SystemClock.uptimeMillis()
                fun dispatch(action: Int, x: Float, y: Float) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                    try { view.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                dispatch(MotionEvent.ACTION_DOWN, source.x, source.y)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(650))
                await("actual long press started drag") {
                    tag("highlight-drag:${first.id}")?.config?.getOrNull(SemanticsActions.CustomActions)?.isEmpty() == true
                }
                repeat(12) { i ->
                    val fraction = (i + 1) / 12f
                    dispatch(MotionEvent.ACTION_MOVE, source.x, source.y + (target.y - source.y + 12f) * fraction)
                    settle()
                }
                dispatch(MotionEvent.ACTION_UP, target.x, target.y + 12f)
                // A real rapid tap immediately after release must never route to a
                // stale card while the reordered model is being written/placed.
                val quick = SystemClock.uptimeMillis()
                listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEachIndexed { i, action ->
                    val event = MotionEvent.obtain(quick, quick + i * 25L, action,
                        target.x + 55f, target.y, 0)
                    try { view.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                settle()
                assertNull("Immediate post-drop tap must be blocked", shadowOf(activity).nextStartedActivity)
                println("ACTUAL immediate post-drop tap safely blocked")
            } else {
                // The actual TalkBack action also exercises the same persisted filtered-order path.
                val movement = checkNotNull(drag.config.getOrNull(SemanticsActions.CustomActions))
                assertEquals(1, movement.size)
                assertTrue(movement.single().action())
            }
            await("filtered order persisted without moving hidden slot") {
                store.all().map { it.id } == listOf(second.id, hidden.id, first.id)
            }
            // Store completion is not the same as the end of placement animation.
            assertNull("Reordering must not accidentally open a rule", shadowOf(activity).nextStartedActivity)
            val visibleMethod = HighlightRuleManageActivity::class.java.getDeclaredMethod("getVisibleRules").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            fun actualVisibleIds() = (visibleMethod.invoke(activity) as List<HighlightRule>).map { it.id }
            await("actual Activity emitted new visible list") { actualVisibleIds() == listOf(second.id, first.id) }
            repeat(12) { settle() }
            println("ACTUAL visible model=${actualVisibleIds()}; first=${tag("highlight-rule:${first.id}")?.boundsInRoot}; second=${tag("highlight-rule:${second.id}")?.boundsInRoot}")
            screenshot("actual-highlight-order-diagnostic")
            val a0 = tag("highlight-rule:${first.id}")?.boundsInRoot
            val b0 = tag("highlight-rule:${second.id}")?.boundsInRoot
            if (a0 != null && b0 != null && b0.bottom > a0.top + 1f) {
                // Real visual positions still wrong or overlap: test a rapid real tap
                // before the placement guard has reopened row actions.
                assertTrue(SemanticsProperties.Disabled in checkNotNull(tag("highlight-rule:${second.id}")).config)
                val d = views(root).first().view
                val t0 = SystemClock.uptimeMillis()
                listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEachIndexed { i, action ->
                    val event = MotionEvent.obtain(t0, t0 + i * 35L, action, b0.left + 90f, b0.center.y, 0)
                    try { d.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                settle()
                assertNull("Rapid drop tap during overlapping placement must be blocked", shadowOf(activity).nextStartedActivity)
                println("ACTUAL rapid-drop tap safely blocked")
            }
            await("actual updated list ordering") {
                val a = tag("highlight-rule:${first.id}")?.boundsInRoot
                val b = tag("highlight-rule:${second.id}")?.boundsInRoot
                a != null && b != null && b.center.y < a.center.y
            }
            repeat(12) { settle() }
            screenshot("actual-highlight-reordered")
            await("first toggle available") {
                tag("highlight-drag:${first.id}")?.config?.getOrNull(SemanticsActions.CustomActions)?.isNotEmpty() == true &&
                    tag("highlight-toggle:${first.id}")?.config?.getOrNull(SemanticsActions.OnClick) != null
            }
            val switch = checkNotNull(tag("highlight-toggle:${first.id}"))
            assertTrue(checkNotNull(switch.config.getOrNull(SemanticsActions.OnClick)?.action)())
            await("toggle written to actual store") { store.all().first { it.id == first.id }.enabled }
            await("actual work complete") {
                tag("highlight-drag:${second.id}")?.config?.getOrNull(SemanticsActions.CustomActions)?.isNotEmpty() == true
            }
            if (recreate) {
                val previousActivity = activity
                val previousRoot = root
                owner.recreate()
                activity = owner.get()
                root = activity.findViewById(android.R.id.content)
                assertNotSame(previousActivity, activity)
                assertNotSame(previousRoot, root)
                assertNotNull(activity.findViewById<View>(io.legado.app.R.id.compose_root))
                await("recreated query and ordered rules") {
                    root.isAttachedToWindow && tag("highlight-rule:${second.id}") != null && tag("highlight-rule:${first.id}") != null &&
                        tag("highlight-rule:${hidden.id}") == null &&
                        tag("highlight-drag:${second.id}")?.config?.getOrNull(SemanticsActions.CustomActions)?.isNotEmpty() == true
                }
                screenshot("actual-highlight-recreated")
            }
            // Tap the actual title inside the native card, not a framework-specific
            // parent semantics assumption (Miuix puts OnClick on the nested native Card).
            repeat(12) { settle() }
            val stableText = nodes().first { n ->
                n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == second.name } == true
            }
            val center = stableText.boundsInRoot.center
            println("ACTUAL edit target=$center; first=${tag("highlight-rule:${first.id}")?.boundsInRoot}; second=${tag("highlight-rule:${second.id}")?.boundsInRoot}")
            screenshot("actual-highlight-before-edit")
            val dispatchView = views(root).first().view
            val t = SystemClock.uptimeMillis()
            listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP).forEachIndexed { i, action ->
                val event = MotionEvent.obtain(t,t + i * 50L,action,center.x,center.y,0)
                try { dispatchView.dispatchTouchEvent(event) } finally { event.recycle() }
                settle()
            }
            var intent: Intent? = null
            await("actual editor launched") {
                intent = intent ?: shadowOf(activity).nextStartedActivity
                intent != null
            }
            val actualIntent = checkNotNull(intent)
            assertEquals(HighlightRuleEditActivity::class.java.name, actualIntent.component?.className)
            assertEquals(second.id, actualIntent.getStringExtra("id"))
            assertEquals(bookUrl, actualIntent.getStringExtra("bookUrl"))
        } finally {
            frameBitmap?.recycle()
            owner.pause().stop().destroy()
            listOf(first, hidden, second).forEach { store.delete(it.id) }
        }
    }
}
