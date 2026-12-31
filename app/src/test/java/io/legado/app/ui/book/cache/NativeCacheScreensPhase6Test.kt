package io.legado.app.ui.book.cache

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SearchView
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.recyclerview.widget.RecyclerView
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.Lifecycle
import io.legado.app.R
import io.legado.app.constant.BookType
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookGroup
import io.legado.app.help.AppCloudStorage
import io.legado.app.help.book.BookHelp
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.webdav.DefaultWebDavAuthority
import io.legado.app.ui.file.HandleFileActivity
import io.legado.app.service.ExportBookService
import io.legado.app.ui.widget.TitleBar
import io.legado.app.utils.ACache
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.After
import org.junit.runners.model.MultipleFailureException
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.android.controller.ActivityController
import splitties.init.injectAsAppCtx
import java.io.File
import java.time.Duration
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Comparator
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Actual resource-backed cache screens, Room and private local cache files.
 * No actual cloud, network source, export service, user files or media. The
 * picker result is dispatched through the real ActivityResultRegistry. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "zh-rCN-w390dp-h820dp-mdpi", application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeCacheScreensPhase6Test {
    private val app get() = RuntimeEnvironment.getApplication()
    private val alpha = Book(bookUrl = "https://fixture.invalid/a", origin = "fixture://source",
        originName = "QA source", name = "QA Alpha", author = "QA Writer A", type = BookType.text,
        group = 1L, totalChapterNum = 2, order = 1, durChapterTime = 100L)
    private val beta = Book(bookUrl = "https://fixture.invalid/b", origin = "fixture://source",
        originName = "QA source", name = "QA Beta", author = "QA Writer B", type = BookType.text,
        group = 2L, totalChapterNum = 2, order = 2, durChapterTime = 200L)

    private val fixtureGroups = listOf(BookGroup(1L, "QA group A"), BookGroup(2L, "QA group B"))
    private val ownedDirectories = mutableListOf<File>()
    private var ownsRows = false
    private var nativeStarted = false
    private val prefKeys = setOf(PreferKey.themeMode, PreferKey.cloudStorageType,
        PreferKey.webDavUrl, PreferKey.webDavDir, PreferKey.webDavAccount, PreferKey.webDavPassword,
        PreferKey.bookshelfSort, PreferKey.exportType, PreferKey.enableCustomExport) + UiDesignPreferences.keys
    private var previousPreferences: Map<String, *>? = null
    private var previousTheme: Pair<String?, Boolean>? = null
    private data class ExportPathSnapshot(val bytes: ByteArray?, val lastModified: Long)
    private var previousExportPath: ExportPathSnapshot? = null
    private var restoreNetwork: (() -> Unit)? = null
    private var restoreSignature: (() -> Unit)? = null
    // One private worker per test: timeout/partial setup and cleanup cannot race
    // two independently created fixture threads against the shared Room singleton.
    private val fixtureExecutor = Executors.newSingleThreadExecutor { work ->
        Thread(work, "phase6-private-fixture").apply { isDaemon = true }
    }

    @Before fun nativeOnly() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        nativeStarted = true
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val pkg = checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if (pkg.signatures.isNullOrEmpty()) {
            val previous = pkg.signatures
            restoreSignature = { pkg.signatures = previous }
            pkg.signatures = arrayOf(Signature(byteArrayOf(11, 12, 13)))
        }
        val manager = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        @Suppress("DEPRECATION")
        val priorNetwork = manager.activeNetworkInfo
        val network = shadowOf(manager)
        restoreNetwork = { network.setActiveNetworkInfo(priorNetwork) }
        network.setActiveNetworkInfo(null)
        assertFalse("Fixture must be offline", NetworkUtils.isAvailable())
    }

    @Test fun materialOfflineCachePickerRecreationAndExactCancellation() =
        picker(UiDesignEngine.MATERIAL_EXPRESSIVE, false, 390, 820, true)
    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun miuixDarkOfflineCacheRejectsWrongPickerToken() =
        picker(UiDesignEngine.MIUIX, true, 320, 640, false)
    @Test fun materialCacheManageFilteredBatchCancelAndDeleteExactLocalOwner() =
        manage(UiDesignEngine.MATERIAL_EXPRESSIVE, false, 390, 820)
    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun miuixDarkCacheManageModeSearchAndRecreateKeepExactScope() =
        manage(UiDesignEngine.MIUIX, true, 320, 640, recreate = true)
    @Test fun sameIdentityAfterModeRoundtripAndChangedRouteCannotReuseConfirmation() = staleConfirmation()

    private fun <T> io(block: () -> T): T {
        val task = fixtureExecutor.submit<T> { block() }
        // Do not abandon an active setup write and race it with teardown.
        // The same serial worker runs teardown even if this wait times out.
        return task.get(20, TimeUnit.SECONDS)
    }

    private fun fixture(engine: UiDesignEngine, dark: Boolean, withFiles: Boolean) {
        assertFalse("One fixture per test", ownsRows)
        // appDb is a process-wide lazy Room singleton. Never reset or close it,
        // truncate all tables, overwrite unknown groups, or delete its DB file.
        io {
            appDb.runInTransaction {
                assertTrue("Private clean Room fixture required", appDb.bookDao.all.isEmpty())
                fixtureGroups.forEach { group ->
                    assertNull("Private clean group fixture required", appDb.bookGroupDao.getByID(group.groupId))
                }
                // AppDatabase.onOpen already owns/seeds the special All group.
                assertNotNull(appDb.bookGroupDao.getByID(BookGroup.IdAll))
                appDb.bookGroupDao.insert(*fixtureGroups.toTypedArray())
                appDb.bookDao.insertRaw(alpha, beta)
            }
            ownsRows = true
        }
        previousPreferences = app.defaultSharedPreferences.all.filterKeys { it in prefKeys }
        previousTheme = AppConfig.themeMode to AppConfig.isEInkMode
        io {
            val previous = ACache.get().peekFile("exportBookPath")
            previousExportPath = if (previous != null && previous.exists()) {
                assertTrue("Private export preference must be small", previous.length() <= 64 * 1024L)
                ExportPathSnapshot(previous.readBytes(), previous.lastModified())
            } else ExportPathSnapshot(null, 0L)
            ACache.get().remove("exportBookPath")
        }
        val mode = if (dark) "2" else "1"
        app.defaultSharedPreferences.edit().putString(PreferKey.themeMode, mode)
            .putString(PreferKey.cloudStorageType, "webdav").commit()
        // Synthetic configuration only; network is disabled before any Activity is started.
        DefaultWebDavAuthority.setAccount("http://127.0.0.1:9/dav/", "fixture", "fixture")
        DefaultWebDavAuthority.setDirectory("cache-phase6-a")
        AppConfig.themeMode = mode
        AppConfig.isEInkMode = false
        AppConfig.bookshelfSort = 3
        AppConfig.exportType = 1
        AppConfig.enableCustomExport = true
        UiDesignPreferences.write(app, UiDesignPreferences.read(app).copy(engine = engine,
            colorMode = UiDesignColorMode.SEED, seedArgb = 0xff983b42.toInt(), uiFontScale = 10, glass = false))
        io {
            val books = listOf(alpha, beta)
            val paths = books.map { BookHelp.getCacheDir(it) }
            assertEquals("Distinct synthetic book cache paths", books.size, paths.map { it.canonicalFile }.toSet().size)
            books.zip(paths).forEach { (book, dir) ->
                assertFalse("Private unique cache fixture required", Files.exists(dir.toPath(), LinkOption.NOFOLLOW_LINKS))
                if (withFiles) assertTrue(dir.mkdirs())
                // Reserve even the empty-cache picker paths: the test owns
                // these exact synthetic books and proved the paths absent
                // before Activity setup, so any later created trees are ours.
                ownedDirectories.add(dir.canonicalFile)
                if (withFiles) File(dir, "00001.nb").writeText("Synthetic cache bytes for ${book.name}")
            }
        }
        assertFalse(NetworkUtils.isAvailable())
    }

    private fun cleanOwnedRows() {
        if (!ownsRows) return
        appDb.runInTransaction {
            listOf(alpha, beta).forEach { expected ->
                appDb.bookDao.getBook(expected.bookUrl)?.let { actual ->
                    // Book.equals only compares bookUrl. Verify the full
                    // synthetic identity, never delete an unexpected occupant.
                    assertTrue("Only this fixture's synthetic book can be removed",
                        actual.bookUrl == expected.bookUrl && actual.origin == expected.origin &&
                            actual.originName == expected.originName && actual.name == expected.name &&
                            actual.author == expected.author && actual.type == expected.type)
                    appDb.bookDao.delete(actual)
                }
            }
            fixtureGroups.forEach { expected ->
                appDb.bookGroupDao.getByID(expected.groupId)?.let { actual ->
                    assertEquals("Only this fixture's exact group can be removed", expected, actual)
                    appDb.bookGroupDao.delete(actual)
                }
            }
        }
        // The following assertions do not authorize deletion of any other data.
        assertTrue("Private clean Room fixture required after teardown", appDb.bookDao.all.isEmpty())
        fixtureGroups.forEach { group ->
            assertNull("Private clean group fixture required after teardown", appDb.bookGroupDao.getByID(group.groupId))
        }
        assertNotNull("Built-in All group must survive", appDb.bookGroupDao.getByID(BookGroup.IdAll))
        ownsRows = false
    }

    private fun deleteOwnedDirectory(directory: File) {
        val path = directory.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
        // The test created this exact absent path itself. Never follow a
        // replacement symlink or descend into a foreign directory.
        assertFalse(Files.isSymbolicLink(path))
        assertEquals(directory, directory.canonicalFile)
        Files.walk(path).use { entries ->
            entries.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) }
        }
        assertFalse("Owned fixture directory must be gone", Files.exists(path, LinkOption.NOFOLLOW_LINKS))
    }

    private fun restoreFixtureSettings() {
        previousPreferences?.let { before ->
            DefaultWebDavAuthority.withAccountWriteLock {
                // Revoke all synthetic account leases even if a path is
                // restored to exactly the same text. No network call.
                DefaultWebDavAuthority.setDirectory("cache-phase6-restore-fence")
                val editor = app.defaultSharedPreferences.edit()
                prefKeys.forEach { key ->
                    when (val value = before[key]) {
                        null -> editor.remove(key)
                        is String -> editor.putString(key, value)
                        is Boolean -> editor.putBoolean(key, value)
                        is Int -> editor.putInt(key, value)
                        is Long -> editor.putLong(key, value)
                        is Float -> editor.putFloat(key, value)
                        else -> error("Unexpected private fixture preference type")
                    }
                }
                assertTrue(editor.commit())
            }
            assertTrue("Exact private fixture preference restore",
                before == app.defaultSharedPreferences.all.filterKeys { it in prefKeys })
        }
        previousTheme?.let { (mode, eInk) ->
            AppConfig.themeMode = mode
            AppConfig.isEInkMode = eInk
        }
    }

    @After fun cleanupPrivateFixture() {
        if (!nativeStarted) {
            fixtureExecutor.shutdown()
            return
        }
        val failures = Collections.synchronizedList(mutableListOf<Throwable>())
        fun cleanup(block: () -> Unit) {
            try { block() } catch (failure: Throwable) { failures.add(failure) }
        }
        // Screen controllers are retired in each test's finally before any
        // fixture data is deleted. Drain only currently due main callbacks.
        cleanup { shadowOf(Looper.getMainLooper()).idle() }
        cleanup {
            // Partial setup may still be completing after a timed-out wait;
            // queue all owned IO cleanup on the same serial worker.
            io {
                cleanup { cleanOwnedRows() }
                ownedDirectories.toList().forEach { directory ->
                    cleanup { deleteOwnedDirectory(directory) }
                }
                cleanup {
                    previousExportPath?.let { before ->
                        val cache = ACache.get()
                        cache.remove("exportBookPath")
                        before.bytes?.let { bytes ->
                            cache.put("exportBookPath", bytes)
                            val restored = checkNotNull(cache.peekFile("exportBookPath"))
                            assertTrue("Exact private export preference bytes restored",
                                bytes.contentEquals(restored.readBytes()))
                            assertTrue(restored.setLastModified(before.lastModified))
                        } ?: assertFalse(cache.peekFile("exportBookPath")?.exists() == true)
                    }
                }
            }
        }
        fixtureExecutor.shutdown()
        cleanup {
            if (!fixtureExecutor.awaitTermination(20, TimeUnit.SECONDS)) {
                fixtureExecutor.shutdownNow()
                assertTrue("No stale fixture worker", fixtureExecutor.awaitTermination(20, TimeUnit.SECONDS))
            }
        }
        // Never race settings/network restoration with an unfinished fixture
        // write. A timeout fails this test instead of claiming a clean reset.
        if (fixtureExecutor.isTerminated) {
            cleanup { restoreFixtureSettings() }
            cleanup { restoreSignature?.invoke() }
            cleanup { restoreNetwork?.invoke() }
        }
        MultipleFailureException.assertEmpty(failures.toList())
    }

    private fun <T : androidx.activity.ComponentActivity> destroy(owner: ActivityController<T>) {
        // Setup may fail partway through onCreate/start/resume. Retire the
        // exact controller that was created, not any other fixture Activity.
        val activity = owner.get()
        if (activity.lifecycle.currentState == Lifecycle.State.RESUMED) owner.pause()
        if (activity.lifecycle.currentState == Lifecycle.State.STARTED) owner.stop()
        if (!activity.isDestroyed) owner.destroy()
    }

    private fun roots(view: View): List<ViewRootForTest> = buildList {
        if (view is ViewRootForTest) add(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) addAll(roots(view.getChildAt(i)))
    }
    private fun nodes(view: View) = roots(view).flatMap { it.semanticsOwner.getAllSemanticsNodes(true) }
    private fun tag(view: View, name: String) = nodes(view).firstOrNull {
        it.config.getOrNull(SemanticsProperties.TestTag) == name
    }
    private fun enabledAction(view: View, name: String): Boolean =
        tag(view, name)?.config?.let {
            it.getOrNull(SemanticsProperties.Disabled) == null &&
                it.getOrNull(SemanticsActions.OnClick)?.action != null
        } == true
    private fun click(view: View, name: String) {
        assertTrue(checkNotNull(tag(view, name)?.config?.getOrNull(SemanticsActions.OnClick)?.action)())
    }
    private fun clickLabel(view: View, label: String) {
        val action = nodes(view).firstOrNull {
            it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { t -> t.text == label } &&
                it.config.getOrNull(SemanticsActions.OnClick)?.action != null
        }
        assertTrue(checkNotNull(action?.config?.getOrNull(SemanticsActions.OnClick)?.action)())
    }

    private fun headerAction(header: View, label: String) = nodes(header).singleOrNull {
        it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains(label) &&
            it.config.getOrNull(SemanticsProperties.Disabled) == null &&
            it.config.getOrNull(SemanticsActions.OnClick)?.action != null
    }

    private fun clickHeaderAction(header: View, label: String) {
        val action = checkNotNull(headerAction(header, label)) { "Missing actual visible header action: $label" }
        assertTrue(checkNotNull(action.config.getOrNull(SemanticsActions.OnClick)?.action)())
    }

    private fun nativeSearches(view: View): List<SearchView> = buildList {
        if (view is SearchView && view.isShown && view.isAttachedToWindow) add(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) addAll(nativeSearches(view.getChildAt(i)))
    }

    private fun settle(view: View, width: Int, height: Int) {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            repeat(4) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, width, height)
                view.draw(Canvas(bmp))
            }
        } finally { bmp.recycle() }
    }
    private fun await(view: View, width: Int, height: Int, label: String, condition: () -> Boolean) {
        repeat(80) {
            settle(view, width, height)
            if (condition()) return
            Thread.sleep(15)
        }
        fail("Missing actual $label")
    }
    private fun screenshot(view: View, filename: String, width: Int, height: Int) {
        val dir = System.getProperty("native.qa.preview.dir") ?: return
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            view.draw(Canvas(bmp))
            File(dir).mkdirs()
            File(dir, filename).outputStream().use { assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bmp.recycle() }
    }

    private fun picker(engine: UiDesignEngine, dark: Boolean, width: Int, height: Int, recreate: Boolean) {
        fixture(engine, dark, false)
        val owner = Robolectric.buildActivity(CacheActivity::class.java,
            Intent(app, CacheActivity::class.java).putExtra("groupId", 1L))
        try {
            owner.setup()
            fun activity() = owner.get()
            fun root() = activity().findViewById<ViewGroup>(android.R.id.content)
            fun recycler() = activity().findViewById<RecyclerView>(R.id.recycler_view)
            fun rows() = (recycler().adapter as CacheAdapter).getItems().map(Book::bookUrl)
            await(root(), width, height, "actual offline cache group") {
                rows() == listOf(alpha.bookUrl) && recycler().findViewHolderForAdapterPosition(0) != null &&
                    tag(root(), "cache-summary") != null
            }
            screenshot(root(), "offline-cache-$engine-$width.png", width, height)
            fun launchPicker(): org.robolectric.shadows.ShadowActivity.IntentForResult {
                assertTrue(checkNotNull(recycler().findViewHolderForAdapterPosition(0))
                    .itemView.findViewById<View>(R.id.tv_export).performClick())
                await(root(), width, height, "actual folder picker launch") {
                    shadowOf(activity()).peekNextStartedActivityForResult() != null
                }
                return checkNotNull(shadowOf(activity()).nextStartedActivityForResult).also {
                    assertEquals(HandleFileActivity::class.java.name, it.intent.component?.className)
                    assertFalse(it.intent.getStringExtra("value").isNullOrBlank())
                }
            }
            val launched = launchPicker()
            val token = launched.intent.getStringExtra("value")
            if (recreate) owner.recreate()
            val destination = Files.createTempDirectory(app.cacheDir.toPath(), "private-export-destination-")
                .toFile().canonicalFile.also(ownedDirectories::add)
            assertTrue(activity().activityResultRegistry.dispatchResult(launched.requestCode, Activity.RESULT_OK,
                Intent().setData(Uri.fromFile(destination)).putExtra("value", if (recreate) token else "wrong-token")))
            if (recreate) {
                await(root(), width, height, "actual exact custom export form after recreated picker") {
                    (ShadowDialog.getLatestDialog() as? AlertDialog)?.isShowing == true &&
                        rows() == listOf(alpha.bookUrl)
                }
                val dialog = ShadowDialog.getLatestDialog() as AlertDialog
                assertNotNull(dialog.findViewById<View>(R.id.et_input_scope))
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            } else {
                settle(root(), width, height)
                assertFalse(ShadowDialog.getLatestDialog()?.isShowing == true)
                assertNull(ACache.get().getAsString("exportBookPath"))
                val again = launchPicker()
                assertNotEquals(token, again.intent.getStringExtra("value"))
                assertTrue(activity().activityResultRegistry.dispatchResult(again.requestCode, Activity.RESULT_CANCELED, null))
            }
            settle(root(), width, height)
            generateSequence { shadowOf(app).nextStartedService }.forEach {
                assertNotEquals("No export service may start on cancel/wrong token",
                    ExportBookService::class.java.name, it.component?.className)
            }
            assertTrue(destination.list().orEmpty().isEmpty())
            assertEquals(1L, io { checkNotNull(appDb.bookDao.getBook(alpha.bookUrl)).group })
            assertEquals(2L, io { checkNotNull(appDb.bookDao.getBook(beta.bookUrl)).group })
        } finally { destroy(owner) }
    }

    private fun manage(engine: UiDesignEngine, dark: Boolean, width: Int, height: Int, recreate: Boolean = false) {
        fixture(engine, dark, true)
        val owner = Robolectric.buildActivity(CacheManageActivity::class.java,
            Intent(app, CacheManageActivity::class.java))
        try {
            owner.setup()
            fun activity() = owner.get()
            fun root() = activity().findViewById<ViewGroup>(android.R.id.content)
            fun orderedRows() = (activity().findViewById<RecyclerView>(R.id.recycler_view).adapter as CacheManageAdapter)
                .getItems().map { it.book.bookUrl }
            fun rows() = orderedRows().toSet()
            fun header() = checkNotNull(activity().findViewById<View>(R.id.compose_header))
            fun search() = nativeSearches(header()).single()
            val searchLabel = app.getString(R.string.cache_manage_search_book)
            val sortLabel = app.getString(R.string.cache_manage_sort_current,
                app.getString(CacheManageSortMode.RECENT.titleRes))
            val expected = setOf(alpha.bookUrl, beta.bookUrl)
            await(root(), width, height, "actual local cached rows and Compose header actions") {
                rows() == expected && enabledAction(root(), "cache-delete-all") &&
                    headerAction(header(), searchLabel) != null && headerAction(header(), sortLabel) != null
            }
            assertNull("No hidden native TitleBar action owner", activity().findViewById<TitleBar>(R.id.title_bar))
            clickHeaderAction(header(), sortLabel)
            val sortDialog = checkNotNull(ShadowDialog.getLatestDialog() as? AlertDialog)
            assertTrue(sortDialog.isShowing)
            val sortList = checkNotNull(sortDialog.listView)
            val sortIndex = CacheManageSortMode.LAST_READ.ordinal
            assertEquals(app.getString(R.string.cache_manage_sort_last_read), sortList.adapter.getItem(sortIndex).toString())
            settle(checkNotNull(sortDialog.window?.decorView), width, height)
            assertTrue(sortList.performItemClick(sortList.getChildAt(sortIndex), sortIndex, sortList.adapter.getItemId(sortIndex)))
            await(root(), width, height, "actual Last-read sort") { orderedRows() == listOf(beta.bookUrl, alpha.bookUrl) }
            if (recreate) {
                clickLabel(root(), app.getString(R.string.cache_manage_audio))
                await(root(), width, height, "actual audio empty scope") {
                    rows().isEmpty() && tag(root(), "cache-status") != null && tag(root(), "cache-loading") == null &&
                        ViewModelProvider(activity())[CacheManageViewModel::class.java].mode == CacheManageMode.AUDIO
                }
                owner.recreate()
                await(root(), width, height, "recreated audio scope") {
                    rows().isEmpty() && tag(root(), "cache-status") != null && tag(root(), "cache-loading") == null &&
                        ViewModelProvider(activity())[CacheManageViewModel::class.java].mode == CacheManageMode.AUDIO
                }
                clickLabel(root(), app.getString(R.string.cache_manage_books))
                await(root(), width, height, "actual book cache after mode roundtrip") {
                    orderedRows() == listOf(beta.bookUrl, alpha.bookUrl) && enabledAction(root(), "cache-delete-all")
                }
            }
            await(root(), width, height, "actual search action after sort/mode change") {
                headerAction(header(), searchLabel) != null
            }
            clickHeaderAction(header(), searchLabel)
            await(root(), width, height, "one attached visible native SearchView in Compose title slot") {
                nativeSearches(header()).singleOrNull()?.isIconified == false
            }
            search().setQuery("QA Alpha", false)
            await(root(), width, height, "filtered exact owner") {
                rows() == setOf(alpha.bookUrl) && enabledAction(root(), "cache-delete-all") &&
                    nativeSearches(header()).singleOrNull()?.query?.toString() == "QA Alpha"
            }
            if (recreate) {
                val oldSearch = search()
                owner.recreate()
                await(root(), width, height, "actual expanded search retained across recreation") {
                    rows() == setOf(alpha.bookUrl) && enabledAction(root(), "cache-delete-all") &&
                        nativeSearches(header()).singleOrNull()?.let {
                            !it.isIconified && it.query.toString() == "QA Alpha"
                        } == true
                }
                assertNotSame(oldSearch, search())
                assertFalse(oldSearch.isAttachedToWindow)
            }
            screenshot(root(), "cache-manage-$engine-$width.png", width, height)
            click(root(), "cache-delete-all")
            val cancel = checkNotNull(ShadowDialog.getLatestDialog() as? AlertDialog)
            assertTrue(cancel.isShowing)
            assertTrue(cancel.getButton(AlertDialog.BUTTON_NEGATIVE).performClick())
            assertTrue(File(BookHelp.getCacheDir(alpha), "00001.nb").exists())
            assertTrue(File(BookHelp.getCacheDir(beta), "00001.nb").exists())
            click(root(), "cache-delete-all")
            val confirm = checkNotNull(ShadowDialog.getLatestDialog() as? AlertDialog)
            assertTrue(confirm.isShowing)
            assertTrue(confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
            await(root(), width, height, "exact local clear and reload") {
                !File(BookHelp.getCacheDir(alpha), "00001.nb").exists() && rows().isEmpty()
            }
            assertTrue(File(BookHelp.getCacheDir(beta), "00001.nb").exists())
            assertNotNull(io { appDb.bookDao.getBook(alpha.bookUrl) })
            assertNotNull(io { appDb.bookDao.getBook(beta.bookUrl) })
        } finally { destroy(owner) }
    }

    private fun staleConfirmation() {
        fixture(UiDesignEngine.MATERIAL_EXPRESSIVE, false, true)
        val owner = Robolectric.buildActivity(CacheManageActivity::class.java)
        try {
            owner.setup()
            val activity = owner.get()
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            fun rows() = (activity.findViewById<RecyclerView>(R.id.recycler_view).adapter as CacheManageAdapter)
                .getItems().map { it.book.bookUrl }.toSet()
            val expected = setOf(alpha.bookUrl, beta.bookUrl)
            await(root, 390, 820, "two actual rows") { rows() == expected && enabledAction(root, "cache-delete-all") }
            click(root, "cache-delete-all")
            val stale = ShadowDialog.getLatestDialog() as AlertDialog
            assertTrue(stale.isShowing)
            // Simulate a delayed confirmation while a real tab callback retires
            // and republishes the same identities. This is not a physical gesture.
            clickLabel(root, app.getString(R.string.cache_manage_audio))
            await(root, 390, 820, "audio empty list") { rows().isEmpty() }
            clickLabel(root, app.getString(R.string.cache_manage_books))
            await(root, 390, 820, "same actual identities in new mode generation") { rows() == expected && enabledAction(root, "cache-delete-all") }
            assertTrue(stale.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
            repeat(12) {
                settle(root, 390, 820)
                Thread.sleep(20)
                assertTrue(File(BookHelp.getCacheDir(alpha), "00001.nb").exists())
                assertTrue(File(BookHelp.getCacheDir(beta), "00001.nb").exists())
            }
            click(root, "cache-delete-all")
            val routeDialog = ShadowDialog.getLatestDialog() as AlertDialog
            val key = AppCloudStorage.cacheStorageKey()
            DefaultWebDavAuthority.setDirectory("cache-phase6-b")
            assertNotEquals(key, AppCloudStorage.cacheStorageKey())
            assertTrue(routeDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
            repeat(12) {
                settle(root, 390, 820)
                Thread.sleep(20)
                assertTrue(File(BookHelp.getCacheDir(alpha), "00001.nb").exists())
                assertTrue(File(BookHelp.getCacheDir(beta), "00001.nb").exists())
            }
            assertFalse(NetworkUtils.isAvailable())
        } finally { destroy(owner) }
    }
}
