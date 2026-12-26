package io.legado.app.ui.main.bookshelf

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
import android.widget.FrameLayout
import androidx.appcompat.widget.SearchView
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager.widget.ViewPager
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookGroup
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.TopBarConfig
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.ui.book.group.GroupSelectDialog
import io.legado.app.ui.book.manage.BookAdapter
import io.legado.app.ui.book.manage.BookshelfManageActivity
import io.legado.app.ui.main.bookshelf.style1.BookshelfFragment1
import io.legado.app.ui.main.bookshelf.style2.BookshelfFragment2
import io.legado.app.ui.widget.recycler.ItemTouchCallback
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
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Real Activity, real fragments and Room rows. No user files, launches or network requests.
 * Run isolated: each test owns its own fresh Robolectric app and private fixture DB. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "zh-rCN-w390dp-h820dp-mdpi", application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeBookshelfManagePhase6Test {
    private val app get() = RuntimeEnvironment.getApplication()
    private val alpha = "fixture://phase6-shelf-alpha"
    private val beta = "fixture://phase6-shelf-beta"
    private val gamma = "fixture://phase6-shelf-gamma"

    @Before fun nativeOnly() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val pkg = checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if (pkg.signatures.isNullOrEmpty()) pkg.signatures = arrayOf(Signature(byteArrayOf(11, 12, 13)))
    }

    @Test fun materialManageActualRowsSearchSelectionAndGroupWrite() =
        manage(UiDesignEngine.MATERIAL_EXPRESSIVE, false, 390, 820)
    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun miuixDarkManageActualRowsSearchSelectionAndRecreate() =
        manage(UiDesignEngine.MIUIX, true, 320, 640, recreate = true)
    @Test fun materialStyle1RealPagerAndGroupRailScope() = host(UiDesignEngine.MATERIAL_EXPRESSIVE, false, false)
    @Test fun miuixDarkStyle2RealFolderAndBackScope() = host(UiDesignEngine.MIUIX, true, true)
    @Test fun miuixDarkStyle1RealPagerAndGroupRailScope() = host(UiDesignEngine.MIUIX, true, false)
    @Test fun materialStyle2RealFolderAndBackScope() = host(UiDesignEngine.MATERIAL_EXPRESSIVE, false, true)

    private fun <T> io(block: () -> T): T {
        val task = FutureTask<T> { block() }
        Thread(task).start()
        return task.get(20, TimeUnit.SECONDS)
    }

    private fun setupFixture(engine: UiDesignEngine, dark: Boolean) {
        val mode = if (dark) "2" else "1"
        app.defaultSharedPreferences.edit().putString(PreferKey.themeMode, mode)
            .putString(PreferKey.defaultTopBarStyle, TopBarConfig.STYLE_REGULAR).commit()
        AppConfig.themeMode = mode
        AppConfig.isEInkMode = false
        AppConfig.bookshelfLayout = 0
        AppConfig.bookshelfSort = 3
        AppConfig.saveTabPosition = 0
        UiDesignPreferences.write(app, UiDesignPreferences.read(app).copy(engine = engine,
            colorMode = UiDesignColorMode.SEED, seedArgb = 0xff983b42.toInt(), uiFontScale = 10, glass = false))
        io {
            assertTrue(appDb.bookDao.all.isEmpty())
            appDb.bookGroupDao.insert(BookGroup(BookGroup.IdAll, "全部", order = 0),
                BookGroup(1L, "QA 分组甲", order = 1), BookGroup(2L, "QA 分组乙", order = 2))
            appDb.bookDao.insertRaw(
                Book(bookUrl = alpha, name = "QA Alpha", author = "测试甲", group = 1L, order = 1),
                Book(bookUrl = beta, name = "QA Beta", author = "测试乙", group = 1L, order = 2),
                Book(bookUrl = gamma, name = "QA Gamma", author = "测试丙", group = 2L, order = 3))
        }
    }

    private fun roots(view: View): List<ViewRootForTest> = buildList {
        if (view is ViewRootForTest) add(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) addAll(roots(view.getChildAt(i)))
    }

    private fun nodes(view: View) = roots(view).flatMap { it.semanticsOwner.getAllSemanticsNodes(true) }
    private fun tag(view: View, name: String) = nodes(view).firstOrNull {
        it.config.getOrNull(SemanticsProperties.TestTag) == name
    }
    private fun texts(view: View) = nodes(view).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    private fun settle(view: View, width: Int, height: Int) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            repeat(4) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, width, height)
                view.draw(Canvas(bitmap))
            }
        } finally { bitmap.recycle() }
    }

    private fun await(view: View, width: Int, height: Int, label: String, condition: () -> Boolean) {
        repeat(80) {
            settle(view, width, height)
            if (condition()) return
            Thread.sleep(15)
        }
        fail("Missing actual $label; Compose text=${texts(view)}")
    }

    private fun click(view: View, name: String) {
        val action = checkNotNull(tag(view, name)?.config?.getOrNull(SemanticsActions.OnClick)?.action) {
            "Missing actual action: $name"
        }
        assertTrue(action())
    }

    private fun screenshot(view: View, filename: String, width: Int, height: Int) {
        val dir = System.getProperty("native.qa.preview.dir") ?: return
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            view.draw(Canvas(bitmap))
            File(dir).mkdirs()
            File(dir, filename).outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
    }

    private fun manage(engine: UiDesignEngine, dark: Boolean, width: Int, height: Int, recreate: Boolean = false) {
        setupFixture(engine, dark)
        val owner = Robolectric.buildActivity(BookshelfManageActivity::class.java,
            Intent(app, BookshelfManageActivity::class.java).putExtra("groupId", 1L)).setup()
        try {
            fun activity() = owner.get()
            fun root() = activity().findViewById<ViewGroup>(android.R.id.content)
            fun recycler() = activity().findViewById<RecyclerView>(R.id.recycler_view)
            fun adapter() = recycler().adapter as BookAdapter
            fun urls() = adapter().getItems().map(Book::bookUrl)
            fun selected() = adapter().selection.map(Book::bookUrl)
            await(root(), width, height, "group 1 actual list and enabled initial selection") {
                urls() == listOf(alpha, beta) && tag(root(), "shelf-manage-select-all") != null
            }
            assertTrue(selected().isEmpty())
            if (!recreate) {
                // Exercise the retained production reorder callback on real attached holders.
                // This proves callback -> Room, not the physical long-press gesture detector.
                val callbackField = activity().javaClass.getDeclaredMethod("getItemTouchCallback").apply { isAccessible = true }
                val callback = callbackField.invoke(activity()) as ItemTouchCallback
                assertTrue(callback.isLongPressDragEnabled())
                await(root(), width, height, "two actual row holders for reorder") {
                    recycler().findViewHolderForAdapterPosition(0) != null &&
                        recycler().findViewHolderForAdapterPosition(1) != null
                }
                fun swapFirstTwo() {
                    val first = checkNotNull(recycler().findViewHolderForAdapterPosition(0))
                    val second = checkNotNull(recycler().findViewHolderForAdapterPosition(1))
                    assertTrue(callback.onMove(recycler(), first, second))
                    callback.clearView(recycler(), first)
                }
                swapFirstTwo()
                await(root(), width, height, "actual reversed order recorded") {
                    urls() == listOf(beta, alpha) &&
                        io { appDb.bookDao.getBook(beta)?.order } == 1
                }
                swapFirstTwo()
                await(root(), width, height, "restored initial order recorded") {
                    urls() == listOf(alpha, beta) &&
                        io { appDb.bookDao.getBook(alpha)?.order } == 1
                }
            }
            click(root(), "shelf-manage-select-all")
            assertEquals(listOf(alpha, beta), selected())
            await(root(), width, height, "new selection state") { tag(root(), "shelf-manage-invert") != null }
            click(root(), "shelf-manage-invert")
            assertTrue(selected().isEmpty())
            await(root(), width, height, "actual first holder") {
                recycler().findViewHolderForAdapterPosition(0) != null
            }
            assertTrue(checkNotNull(recycler().findViewHolderForAdapterPosition(0)).itemView.performClick())
            assertEquals(listOf(alpha), selected())
            val search = activity().findViewById<SearchView>(R.id.search_view)
            search.setQuery("Beta", false)
            await(root(), width, height, "search Beta scope") { urls() == listOf(beta) }
            assertTrue(selected().isEmpty())
            search.setQuery("Alpha", false)
            await(root(), width, height, "search Alpha restores original selected identity") {
                urls() == listOf(alpha) && selected() == listOf(alpha)
            }
            if (recreate) {
                owner.recreate()
                await(root(), width, height, "recreated same group and query with selection") {
                    urls() == listOf(alpha) && selected() == listOf(alpha)
                }
                assertEquals("Alpha", activity().findViewById<SearchView>(R.id.search_view).query.toString())
            }
            screenshot(root(), "bookshelf-manage-$engine-$width.png", width, height)
            await(root(), width, height, "move action") { tag(root(), "shelf-manage-move") != null }
            click(root(), "shelf-manage-move")
            activity().supportFragmentManager.executePendingTransactions()
            val dialog = activity().supportFragmentManager.fragments.filterIsInstance<GroupSelectDialog>().single()
            val dialogRoot = checkNotNull(dialog.dialog?.window?.decorView)
            await(dialogRoot, width, height, "actual group selection dialog") { texts(dialogRoot).contains("QA 分组乙") }
            val groupAction = nodes(dialogRoot).firstOrNull {
                it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { t -> t.text == "QA 分组乙" } &&
                    it.config.getOrNull(SemanticsActions.OnClick)?.action != null
            }
            assertTrue(checkNotNull(groupAction?.config?.getOrNull(SemanticsActions.OnClick)?.action)())
            settle(dialogRoot, width, height)
            val ok = nodes(dialogRoot).firstOrNull {
                it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { t -> t.text == app.getString(R.string.ok) } &&
                    it.config.getOrNull(SemanticsActions.OnClick)?.action != null
            }
            assertTrue(checkNotNull(ok?.config?.getOrNull(SemanticsActions.OnClick)?.action)())
            await(root(), width, height, "moved exact filtered row and no matches") {
                io { appDb.bookDao.getBook(alpha)?.group } == 2L && urls().isEmpty()
            }
            assertEquals(1L, io { checkNotNull(appDb.bookDao.getBook(beta)).group })
            assertEquals(2L, io { checkNotNull(appDb.bookDao.getBook(gamma)).group })
        } finally { owner.pause().stop().destroy() }
    }

    // Existing Miuix TabRowWithContour exposes Role.Tab and text rather than the
    // Material-only testTag. Hit the actual Compose node in its own view root.
    private fun railTarget(view: View, engine: UiDesignEngine, id: Long, title: String) =
        roots(view).flatMap { root ->
            root.semanticsOwner.getAllSemanticsNodes(true).filter { node ->
                if (engine == UiDesignEngine.MATERIAL_EXPRESSIVE) {
                    node.config.getOrNull(SemanticsProperties.TestTag) == "shelf-group-$id"
                } else {
                    node.config.getOrNull(SemanticsProperties.Role) == Role.Tab &&
                        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == title } == true
                }
            }.map { root to it }
        }.singleOrNull()

    private fun folderTarget(view: View, title: String) =
        roots(view).flatMap { root ->
            root.semanticsOwner.getAllSemanticsNodes(true).filter { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == title } == true &&
                    node.config.getOrNull(SemanticsActions.OnClick)?.action != null
            }.map { root to it }
        }.singleOrNull()

    private fun tap(root: ViewRootForTest, node: androidx.compose.ui.semantics.SemanticsNode) {
        val bounds = node.boundsInRoot
        assertTrue("actual target must be visible: $bounds", bounds.width > 0 && bounds.height > 0)
        val time = SystemClock.uptimeMillis()
        for ((action, offset) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 50L)) {
            val event = MotionEvent.obtain(time, time + offset, action, bounds.center.x, bounds.center.y, 0)
            try { root.view.dispatchTouchEvent(event) } finally { event.recycle() }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
        }
    }

    private fun host(engine: UiDesignEngine, dark: Boolean, folders: Boolean) {
        setupFixture(engine, dark)
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).create()
        val activity = owner.get()
        activity.setTheme(if (dark) R.style.AppTheme_Dark else R.style.AppTheme_Light)
        owner.start().resume().visible()
        try {
            val root = FrameLayout(activity).apply { id = View.generateViewId() }
            activity.setContentView(root)
            if (folders) {
                val fragment = BookshelfFragment2()
                activity.supportFragmentManager.beginTransaction().add(root.id, fragment).commitNow()
                await(root, 390, 820, "style2 folder root") {
                    fragment.groupId == BookGroup.IdRoot && folderTarget(root, "QA 分组甲") != null &&
                        texts(root).contains("QA 分组乙")
                }
                // Both root folders must appear despite all three books having a group.
                val (_, folderNode) = checkNotNull(folderTarget(root, "QA 分组甲"))
                assertTrue(checkNotNull(folderNode.config.getOrNull(SemanticsActions.OnClick)?.action)())
                await(root, 390, 820, "style2 group content") {
                    fragment.groupId == 1L && texts(root).contains("QA Alpha") && texts(root).contains("QA Beta")
                }
                assertFalse(texts(root).contains("QA Gamma"))
                screenshot(root, "bookshelf-style2-$engine-390.png", 390, 820)
                assertTrue(fragment.back())
                await(root, 390, 820, "style2 returns to root") {
                    fragment.groupId == BookGroup.IdRoot && texts(root).contains("QA 分组甲")
                }
            } else {
                val fragment = BookshelfFragment1()
                activity.supportFragmentManager.beginTransaction().add(root.id, fragment).commitNow()
                val pager = fragment.requireView().findViewById<ViewPager>(R.id.view_pager_bookshelf)
                await(root, 390, 820, "style1 real group rail and pager") {
                    railTarget(root, engine, 1L, "QA 分组甲") != null
                }
                val (firstRoot, firstNode) = checkNotNull(railTarget(root, engine, 1L, "QA 分组甲"))
                if (engine == UiDesignEngine.MATERIAL_EXPRESSIVE) click(root, "shelf-group-1")
                else tap(firstRoot, firstNode)
                await(root, 390, 820, "style1 group 1 content") {
                    fragment.groupId == 1L && texts(root).contains("QA Alpha")
                }
                val first = pager.currentItem
                await(root, 390, 820, "style1 second rail choice") { railTarget(root, engine, 2L, "QA 分组乙") != null }
                val (secondRoot, secondNode) = checkNotNull(railTarget(root, engine, 2L, "QA 分组乙"))
                if (engine == UiDesignEngine.MATERIAL_EXPRESSIVE) click(root, "shelf-group-2")
                else tap(secondRoot, secondNode)
                await(root, 390, 820, "style1 group 2 content") {
                    fragment.groupId == 2L && pager.currentItem != first && texts(root).contains("QA Gamma")
                }
                screenshot(root, "bookshelf-style1-$engine-390.png", 390, 820)
            }
        } finally { owner.pause().stop().destroy() }
    }
}
