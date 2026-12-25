package io.legado.app.ui.book.read.config

import android.app.Application
import android.content.Intent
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
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.BookParagraphRule
import io.legado.app.data.entities.ParagraphRule
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.model.ReadBook
import io.legado.app.ui.login.SourceLoginActivity
import io.legado.app.ui.widget.compose.ComposeChoiceListDialog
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
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Actual management Activity and private Room fixtures. Login only inspects the launched Intent;
 * no user source, remote login, script execution, import upload or network is performed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "zh-rCN-w390dp-h820dp-mdpi", application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeParagraphRuleManageComposeTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun nativeOnly() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val fixture = checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if (fixture.signatures.isNullOrEmpty()) fixture.signatures = arrayOf(Signature(byteArrayOf(11, 12, 13)))
    }

    @Test fun materialWideGestureAndBookOrder() =
        exercise(UiDesignEngine.MATERIAL_EXPRESSIVE, false, 390, 820, gesture = true)

    @Test fun miuixWideGestureAndBookOrder() =
        exercise(UiDesignEngine.MIUIX, true, 390, 820, gesture = true)

    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun materialCompactLoginInMore() = exercise(UiDesignEngine.MATERIAL_EXPRESSIVE, false, 320, 640)

    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun miuixCompactLoginInMore() = exercise(UiDesignEngine.MIUIX, true, 320, 640)

    @Test fun materialRecreateKeepsBookScope() =
        exercise(UiDesignEngine.MATERIAL_EXPRESSIVE, false, 390, 820, recreate = true)

    private fun <T> io(block: () -> T): T {
        val task = FutureTask(Callable { block() })
        Thread(task).start()
        return task.get(20, TimeUnit.SECONDS)
    }

    private fun exercise(engine: UiDesignEngine, dark: Boolean, width: Int, height: Int,
        gesture: Boolean = false, recreate: Boolean = false) {
        val mode = if (dark) "2" else "1"
        app.defaultSharedPreferences.edit().putString(PreferKey.themeMode, mode).commit()
        AppConfig.themeMode = mode
        AppConfig.isEInkMode = false
        UiDesignPreferences.write(app, UiDesignPreferences.read(app).copy(engine = engine,
            colorMode = UiDesignColorMode.SEED, seedArgb = 0xff983b42.toInt(), uiFontScale = 10, glass = false))
        val bookUrl = "fixture://paragraph-current"
        val otherBook = "fixture://paragraph-other"
        val firstName = "段落测试甲"
        val secondName = "段落测试乙"
        val ids = io {
            val dao = appDb.paragraphRuleDao
            assertTrue("Native fixture requires a clean private Room store", dao.all().isEmpty())
            val firstId = dao.insert(ParagraphRule(name = firstName, script = "fixture-a", order = 0))
            val secondId = dao.insert(ParagraphRule(name = secondName, script = "fixture-b", order = 1))
            dao.insertBookRule(BookParagraphRule(bookUrl, secondId, true, 1))
            // A different book has its own independent order, opposite to the
            // upcoming global/current-book reorder.
            dao.insertBookRule(BookParagraphRule(otherBook, firstId, true, 3))
            dao.insertBookRule(BookParagraphRule(otherBook, secondId, true, 17))
            firstId to secondId
        }
        val (first, second) = ids
        val owner = Robolectric.buildActivity(ParagraphRuleManageActivity::class.java,
            Intent(app, ParagraphRuleManageActivity::class.java).putExtra("bookUrl", bookUrl)).setup()
        var activity = owner.get()
        var root = activity.findViewById<ViewGroup>(android.R.id.content)
        fun views(view: View): List<ViewRootForTest> {
            val result = mutableListOf<ViewRootForTest>()
            if (view is ViewRootForTest) result += view
            if (view is ViewGroup) for (i in 0 until view.childCount) result += views(view.getChildAt(i))
            return result
        }
        fun nodes(view: View = root) = views(view).flatMap { it.semanticsOwner.getAllSemanticsNodes(false) }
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
        fun settle(view: View = root, w: Int = width, h: Int = height) {
            repeat(4) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, w, h)
                drawFrame(view, w, h)
            }
            activity.supportFragmentManager.executePendingTransactions()
        }
        fun screenshot(name: String, view: View = root, w: Int = width, h: Int = height) {
            System.getProperty("native.qa.preview.dir")?.let { path ->
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                try {
                    view.draw(Canvas(bitmap))
                    File(path).mkdirs()
                    File(File(path), "$name-$engine-$width.png").outputStream().use {
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                } finally { bitmap.recycle() }
            }
        }
        fun diagnose(label: String) {
            val model = runCatching {
                val method = activity.javaClass.getDeclaredMethod("getRules").apply { isAccessible = true }
                @Suppress("UNCHECKED_CAST")
                (method.invoke(activity) as List<ParagraphRule>).map { it.id }
            }.fold(onSuccess = { it.toString() }, onFailure = { "unavailable: ${it.javaClass.simpleName}" })
            val activityState = listOf("getLoaded", "getLoading", "getBusy", "getDragging").associateWith { name ->
                runCatching {
                    activity.javaClass.getDeclaredMethod(name).apply { isAccessible = true }.invoke(activity)
                }.getOrNull()
            }
            val tagged = nodes().mapNotNull { node ->
                val tag = node.config.getOrNull(SemanticsProperties.TestTag) ?: return@mapNotNull null
                if (!tag.startsWith("paragraph-")) return@mapNotNull null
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
        fun tap(view: View, x: Float, y: Float, quick: Boolean = false) {
            val dispatch = views(view).first().view
            val t = SystemClock.uptimeMillis()
            listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEachIndexed { i, action ->
                val event = MotionEvent.obtain(t, t + i * 30L, action, x, y, 0)
                try { dispatch.dispatchTouchEvent(event) } finally { event.recycle() }
                if (!quick && view === root) settle()
                else if (!quick && view.isAttachedToWindow) settle(view, view.width.coerceAtLeast(1), view.height.coerceAtLeast(1))
            }
            settle()
        }
        try {
            await("actual current-book rows ready") {
                root.isAttachedToWindow && tag("paragraph-rule:$first") != null && tag("paragraph-rule:$second") != null &&
                    tag("paragraph-drag:$first")?.config?.getOrNull(SemanticsActions.CustomActions)?.isNotEmpty() == true
            }
            screenshot("actual-paragraph-management")
            val switch = checkNotNull(tag("paragraph-toggle:$first"))
            assertTrue(checkNotNull(switch.config.getOrNull(SemanticsActions.OnClick)?.action)())
            await("first rule enabled for this book") {
                io { appDb.paragraphRuleDao.enabledRuleIdsForBook(bookUrl).toSet() == setOf(first, second) }
            }
            await("row controls available after write") {
                tag("paragraph-drag:$first")?.config?.getOrNull(SemanticsActions.CustomActions)?.isNotEmpty() == true
            }
            val drag = checkNotNull(tag("paragraph-drag:$first"))
            assertTrue(drag.boundsInRoot.width >= 47 && drag.boundsInRoot.height >= 47)
            if (gesture) {
                val target = checkNotNull(tag("paragraph-drag:$second")).boundsInRoot.center
                val source = drag.boundsInRoot.center
                val view = views(root).first().view
                val down = SystemClock.uptimeMillis()
                fun dispatch(action: Int, x: Float, y: Float) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                    try { view.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                dispatch(MotionEvent.ACTION_DOWN, source.x, source.y)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(650))
                await("actual long press began") {
                    tag("paragraph-drag:$first")?.config?.getOrNull(SemanticsActions.CustomActions)?.isEmpty() == true
                }
                repeat(12) { i ->
                    val fraction = (i + 1) / 12f
                    dispatch(MotionEvent.ACTION_MOVE, source.x, source.y + (target.y - source.y + 12f) * fraction)
                    settle()
                }
                dispatch(MotionEvent.ACTION_UP, target.x, target.y + 12f)
                tap(root, target.x + 55f, target.y, quick = true)
                assertTrue("Immediate drop tap must not open a stale rule dialog",
                    activity.supportFragmentManager.fragments.none { it is ComposeChoiceListDialog })
                assertNull(shadowOf(activity).nextStartedActivity)
            } else {
                val actions = checkNotNull(drag.config.getOrNull(SemanticsActions.CustomActions))
                assertEquals(1, actions.size)
                assertTrue(actions.single().action())
            }
            await("atomic global and scoped order") {
                io {
                    val dao = appDb.paragraphRuleDao
                    dao.all().map { it.id } == listOf(second, first) &&
                        dao.enabledRulesForBook(bookUrl).map { it.id } == listOf(second, first) &&
                        dao.bookRules(otherBook).map { it.ruleId to it.order } == listOf(first to 3, second to 17) &&
                        dao.enabledRulesForBook(otherBook).map { it.id } == listOf(first, second)
                }
            }
            await("real placed order and active row actions") {
                val a = tag("paragraph-rule:$first")?.boundsInRoot
                val b = tag("paragraph-rule:$second")?.boundsInRoot
                a != null && b != null && b.bottom <= a.top + 1f &&
                    tag("paragraph-drag:$second")?.config?.getOrNull(SemanticsActions.CustomActions)?.isNotEmpty() == true
            }
            repeat(12) { settle() }
            screenshot("actual-paragraph-reordered")
            assertNull("Sorting must never route to login", shadowOf(activity).nextStartedActivity)

            if (recreate) {
                val previousActivity = activity
                val previousRoot = root
                owner.recreate()
                activity = owner.get()
                root = activity.findViewById(android.R.id.content)
                assertNotSame(previousActivity, activity)
                assertNotSame(previousRoot, root)
                assertNotNull(activity.findViewById<View>(R.id.compose_root))
                await("recreated rule list and persisted order") {
                    val a = tag("paragraph-rule:$first")?.boundsInRoot
                    val b = tag("paragraph-rule:$second")?.boundsInRoot
                    root.isAttachedToWindow && a != null && b != null && b.bottom <= a.top + 1f &&
                        tag("paragraph-drag:$second")?.config?.getOrNull(SemanticsActions.CustomActions)?.isNotEmpty() == true
                }
                screenshot("actual-paragraph-recreated")
            }
            val expectedChapter = ReadBook.durChapterIndex
            if (width >= 380) {
                val login = checkNotNull(tag("paragraph-login:$second"))
                assertTrue("Inline login retains 48dp touch target", login.boundsInRoot.height >= 47)
                tap(root, login.boundsInRoot.center.x, login.boundsInRoot.center.y)
            } else {
                assertNull("Compact layout should not cram another icon into the name column", tag("paragraph-login:$second"))
                val name = nodes().first { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == secondName } == true }
                tap(root, name.boundsInRoot.center.x, name.boundsInRoot.center.y)
                var dialog: ComposeChoiceListDialog? = null
                await("native compact actions dialog") {
                    dialog = activity.supportFragmentManager.fragments.filterIsInstance<ComposeChoiceListDialog>().lastOrNull()
                    dialog?.view != null
                }
                val dialogRoot = checkNotNull(dialog).requireView()
                val loginLabel = activity.getString(R.string.login)
                assertTrue(checkNotNull(dialog).requireArguments().getStringArrayList("labels")!!.contains(loginLabel))
                repeat(12) { settle(dialogRoot, width, 520) }
                screenshot("actual-paragraph-compact-actions", dialogRoot, width, 520)
                val login = nodes(dialogRoot).first {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == loginLabel } == true
                }
                tap(dialogRoot, login.boundsInRoot.center.x, login.boundsInRoot.center.y)
            }
            var intent: Intent? = null
            await("exact real SourceLogin intent") {
                intent = intent ?: shadowOf(activity).nextStartedActivity
                intent != null
            }
            val actual = checkNotNull(intent)
            assertEquals(SourceLoginActivity::class.java.name, actual.component?.className)
            assertEquals(second.toString(), actual.getStringExtra("key"))
            assertEquals("paragraphRule", actual.getStringExtra("type"))
            assertEquals(bookUrl, actual.getStringExtra("bookUrl"))
            assertEquals(-1, actual.getIntExtra("bookType", 0))
            assertEquals(expectedChapter, actual.getIntExtra("chapterIndex", -1000))
        } finally {
            frameBitmap?.recycle()
            owner.pause().stop().destroy()
            io {
                val dao = appDb.paragraphRuleDao
                listOf(first, second).forEach { id -> dao.get(id)?.let(dao::deleteWithRelations) }
            }
        }
    }
}
