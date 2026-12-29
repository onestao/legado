package io.legado.app.ui.rss.article

import android.content.Intent
import android.database.Cursor
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.ImageButton
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SearchView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager.widget.ViewPager
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.help.DefaultData
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.data.appDb
import io.legado.app.data.entities.RssArticle
import io.legado.app.data.entities.RssReadRecord
import io.legado.app.data.entities.RssSource
import io.legado.app.ui.main.MainActivity
import io.legado.app.ui.main.rss.RssFragment
import io.legado.app.ui.widget.TitleBar
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Real ordinary Back and protected RSS scope. No valid positive/delete action, real RSS,
 * external provider, login, native predictive gesture or production mutation. */
@RunWith(AndroidJUnit4::class)
class RssProtectedReturnDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val pkg = "io.legado.app.tts.test"
    private val nonce get() = checkNotNull(args.getString("legadoRssR3Owner"))
    private val a get() = "data:text/plain,r3-a-$nonce"
    private val b get() = "data:text/plain,r3-b-$nonce"
    private val a1 get() = "data:text/plain,r3-a1-$nonce"
    private val a2 get() = "data:text/plain,r3-a2-$nonce"
    private val b1 get() = "data:text/plain,r3-b1-$nonce"
    private val recordA get() = RssReadRecord("data:text/plain,record-a-$nonce", "R3 A record", 101L, origin = a, sort = "A1")
    private val recordB get() = RssReadRecord("data:text/plain,record-b-$nonce", "R3 B canary", 102L, origin = b, sort = "B1")
    private val sourceA get() = RssSource(sourceUrl = a, sourceName = "R3 A", enabled = false,
        sortUrl = "A1::$a1&&A2::$a2", searchUrl = a1, preload = false, enabledCookieJar = false)
    private val sourceB get() = RssSource(sourceUrl = b, sourceName = "R3 B", enabled = false,
        sortUrl = "B1::$b1", searchUrl = b1, preload = false, enabledCookieJar = false)
    private val articles get() = listOf(
        RssArticle(origin = a, sort = "A1", link = a1, title = "R3 A1", order = 11),
        RssArticle(origin = a, sort = "A2", link = a2, title = "R3 A2", order = 12),
        RssArticle(origin = b, sort = "B1", link = b1, title = "R3 B1", order = 13)
    )
    private fun <T> main(block: () -> T): T {
        val task = FutureTask(Callable { block() })
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        check(handler.post(task))
        try { return task.get(8, TimeUnit.SECONDS) }
        finally { handler.removeCallbacks(task); task.cancel(false) }
    }
    private fun await(label: String, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (check()) return
            SystemClock.sleep(80)
        }
        fail("RSS R3 gate: $label")
    }
    private fun owner() {
        assertEquals(pkg, ctx.packageName)
        assertEquals("$pkg.test", inst.context.packageName)
        assertEquals(36, Build.VERSION.SDK_INT)
        assertTrue(Build.FINGERPRINT.endsWith(":userdebug/dev-keys"))
        assertTrue(Build.FINGERPRINT.contains("generic") || Build.MODEL.lowercase().contains("sdk"))
        assertEquals(ctx.applicationInfo.uid, android.os.Process.myUid())
        assertTrue(ctx.applicationInfo.uid in 10000..19999)
        assertEquals("disposable-emulator-only", args.getString("legadoRssR3Fixture"))
        assertTrue(nonce.matches(Regex("[a-f0-9]{48}")))
        val marker = File(ctx.dataDir, "rss-r3-fixture-owner")
        assertTrue(marker.isFile && !Files.isSymbolicLink(marker.toPath()) &&
            marker.canonicalFile.parentFile == ctx.dataDir.canonicalFile && marker.length() == 48L)
        assertEquals(nonce, marker.readText(Charsets.US_ASCII))
    }
    private fun offline() {
        owner()
        val pipe = inst.uiAutomation.executeShellCommandRw("/system/bin/sh")
        try {
            val script = "set -eu\ntest \"\$(settings get global airplane_mode_on)\" = 1\n" +
                "test -z \"\$(ip -4 route show default)\"\ntest -z \"\$(ip -6 route show default)\"\nprintf 'RSS_R3_OFFLINE_OK\\n'\n"
            ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { it.write(script.toByteArray()) }
            val task = FutureTask(Callable {
                ParcelFileDescriptor.AutoCloseInputStream(pipe[0]).use { input ->
                    val buf = ByteArray(64); var n = 0
                    while (n < buf.size) {
                        val k = input.read(buf, n, buf.size - n)
                        if (k < 0) break
                        if (k > 0) n += k
                    }
                    n < buf.size && String(buf, 0, n, Charsets.UTF_8) == "RSS_R3_OFFLINE_OK\n"
                }
            })
            Thread(task, "rss-r3-offline").apply { isDaemon = true; start() }
            assertTrue(task.get(8, TimeUnit.SECONDS))
        } finally { pipe.forEach { runCatching { it.close() } } }
    }
    private fun count(table: String): Long {
        require(table in setOf("rssArticles", "rssSources", "rssReadRecords"))
        return appDb.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use {
            check(it.moveToFirst()); it.getLong(0)
        }
    }
    private fun initializedGuest(): Long {
        // Real app initialization only; do not call the mutating version getter
        // or change appVersionCode, rssSourceVersion, or privacy consent.
        val prefs = ctx.getSharedPreferences("local", android.content.Context.MODE_PRIVATE)
        val version = ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode
        assertTrue("preinitialized fixture app version required", prefs.getLong("appVersionCode", 0L) == version)
        assertTrue("default RSS version marker required", prefs.getInt("rssSourceVersion", 0) == 6)
        assertTrue("normal local onboarding required", prefs.getBoolean("privacyPolicyOk", false))
        assertEquals("initialized-bundled-rss-only", args.getString("legadoRssR3Prepared"))
        return version
    }
    private val prefKeys = listOf(PreferKey.modernRssPage, PreferKey.mergeDiscoveryRss)
    private fun rawModePrefs(): Map<String, Boolean?> {
        val prefs = ctx.defaultSharedPreferences
        return prefKeys.associateWith { key ->
            if (prefs.contains(key)) prefs.getBoolean(key, false) else null
        }
    }
    private fun setClassicMode() {
        offline()
        // Only scoped UI mode flags in this verified disposable fixture.
        assertTrue(ctx.defaultSharedPreferences.edit()
            .putBoolean(PreferKey.modernRssPage, false)
            .putBoolean(PreferKey.mergeDiscoveryRss, false).commit())
        assertFalse(io.legado.app.help.config.AppConfig.modernRssPage)
        assertFalse(io.legado.app.help.config.AppConfig.mergeDiscoveryRss)
    }
    private fun restoreMode(saved: Map<String, Boolean?>) {
        offline()
        val edit = ctx.defaultSharedPreferences.edit()
        saved.forEach { (key, value) ->
            if (value == null) edit.remove(key) else edit.putBoolean(key, value)
        }
        assertTrue(edit.commit())
        assertEquals(saved, rawModePrefs())
    }
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
    private fun hash(text: String) = digest(text.toByteArray(Charsets.UTF_8))

    private val expectedStockAssetHash = "9c9b13b43b68e139fded720c8a7c16ca1e46d3f7aca954131d9f1b72dd581537"
    private val stock: List<RssSource> by lazy {
        assertTrue("exact bundled RSS asset required", digest(ctx.assets.open("defaultData/rssSources.json").use { it.readBytes() }) == expectedStockAssetHash)
        DefaultData.rssSources.sortedBy { it.sourceUrl }.also {
            assertEquals(4, it.size)
            assertEquals(4, it.map { source -> source.sourceUrl }.toSet().size)
        }
    }
    // Explicit constructor field values, including null, types, and exact strings.
    // Never use equals(), equal(), toString() or normalized/null-coalesced strings.
    private fun exactSourceFields(source: RssSource): Map<String, Any?> = linkedMapOf(
        "sourceUrl" to source.sourceUrl,
        "sourceName" to source.sourceName,
        "sourceIcon" to source.sourceIcon,
        "sourceGroup" to source.sourceGroup,
        "sourceComment" to source.sourceComment,
        "enabled" to source.enabled,
        "variableComment" to source.variableComment,
        "jsLib" to source.jsLib,
        "enabledCookieJar" to source.enabledCookieJar,
        "concurrentRate" to source.concurrentRate,
        "header" to source.header,
        "loginUrl" to source.loginUrl,
        "loginUi" to source.loginUi,
        "loginCheckJs" to source.loginCheckJs,
        "coverDecodeJs" to source.coverDecodeJs,
        "sortUrl" to source.sortUrl,
        "singleUrl" to source.singleUrl,
        "articleStyle" to source.articleStyle,
        "ruleArticles" to source.ruleArticles,
        "ruleNextPage" to source.ruleNextPage,
        "ruleTitle" to source.ruleTitle,
        "rulePubDate" to source.rulePubDate,
        "ruleDescription" to source.ruleDescription,
        "ruleImage" to source.ruleImage,
        "ruleLink" to source.ruleLink,
        "ruleContent" to source.ruleContent,
        "contentWhitelist" to source.contentWhitelist,
        "contentBlacklist" to source.contentBlacklist,
        "shouldOverrideUrlLoading" to source.shouldOverrideUrlLoading,
        "style" to source.style,
        "enableJs" to source.enableJs,
        "loadWithBaseUrl" to source.loadWithBaseUrl,
        "injectJs" to source.injectJs,
        "preloadJs" to source.preloadJs,
        "startHtml" to source.startHtml,
        "startStyle" to source.startStyle,
        "startJs" to source.startJs,
        "showWebLog" to source.showWebLog,
        "lastUpdateTime" to source.lastUpdateTime,
        "customOrder" to source.customOrder,
        "type" to source.type,
        "preload" to source.preload,
        "cacheFirst" to source.cacheFirst,
        "searchUrl" to source.searchUrl
    )
    // Match storage types as well as values: Room's Boolean mapper would
    // otherwise accept e.g. INTEGER 2 as true. No raw values escape.
    private fun exactStockRows(): Boolean {
        val expected = stock.map(::exactSourceFields)
        return appDb.openHelper.readableDatabase.query("SELECT * FROM rssSources ORDER BY sourceUrl").use { cursor ->
            if (cursor.count != 4 || cursor.columnNames.toSet() != expected.first().keys ||
                cursor.columnCount != expected.first().size) return@use false
            for (row in expected) {
                if (!cursor.moveToNext()) return@use false
                for (i in 0 until cursor.columnCount) {
                    val value = row[cursor.getColumnName(i)]
                    val same = when (value) {
                        null -> cursor.getType(i) == Cursor.FIELD_TYPE_NULL
                        is Boolean -> cursor.getType(i) == Cursor.FIELD_TYPE_INTEGER &&
                            cursor.getLong(i) == if (value) 1L else 0L
                        is Int -> cursor.getType(i) == Cursor.FIELD_TYPE_INTEGER && cursor.getLong(i) == value.toLong()
                        is Long -> cursor.getType(i) == Cursor.FIELD_TYPE_INTEGER && cursor.getLong(i) == value
                        is String -> cursor.getType(i) == Cursor.FIELD_TYPE_STRING && cursor.getString(i) == value
                        else -> false
                    }
                    if (!same) return@use false
                }
            }
            !cursor.moveToNext()
        }
    }
    private fun stockOnlyReady(): Boolean = exactStockRows() &&
        count("rssArticles") == 0L && count("rssReadRecords") == 0L
    // Raw SQLite typed and length-framed rows; no stock fields leave the guest.
    // Compare the admitted actual raw inventory against itself (not object equality,
    // which for RSS source/article ignores all non-key fields).
    private fun rawInventory(): String {
        val md = MessageDigest.getInstance("SHA-256")
        fun put(bytes: ByteArray) {
            md.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
            md.update(bytes)
        }
        fun label(value: String) = put(value.toByteArray(Charsets.UTF_8))
        val specs = listOf(
            "rssSources" to "sourceUrl",
            "rssArticles" to "origin,link,sort",
            "rssReadRecords" to "origin,record"
        )
        for ((table, order) in specs) {
            label(table)
            appDb.openHelper.readableDatabase.query("SELECT * FROM $table ORDER BY $order").use { cursor ->
                label(cursor.columnCount.toString())
                cursor.columnNames.forEach { label(it) }
                label(cursor.count.toString())
                while (cursor.moveToNext()) for (i in 0 until cursor.columnCount) {
                    val type = cursor.getType(i)
                    label(type.toString())
                    when (type) {
                        Cursor.FIELD_TYPE_NULL -> Unit
                        Cursor.FIELD_TYPE_INTEGER -> label(cursor.getLong(i).toString())
                        Cursor.FIELD_TYPE_FLOAT -> put(ByteBuffer.allocate(8).putLong(cursor.getDouble(i).toRawBits()).array())
                        Cursor.FIELD_TYPE_STRING -> label(cursor.getString(i))
                        Cursor.FIELD_TYPE_BLOB -> put(cursor.getBlob(i))
                        else -> error("unsupported RSS SQLite field type")
                    }
                }
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
    private fun inventory(): String {
        assertEquals(6L, count("rssSources")); assertEquals(3L, count("rssArticles")); assertEquals(2L, count("rssReadRecords"))
        val expected = (stock + sourceA + sourceB).sortedBy { it.sourceUrl }
        val actualSources = appDb.rssSourceDao.all.sortedBy { it.sourceUrl }
        assertTrue("source full fields differ", expected.map(::exactSourceFields) == actualSources.map(::exactSourceFields))
        val records = listOf(recordA, recordB)
        val actual = records.map { checkNotNull(appDb.rssReadRecordDao.getRecord(it.record, it.origin)) }
        assertTrue("record full fields differ", records == actual)
        val rows = articles.map { checkNotNull(appDb.rssArticleDao.get(it.origin, it.link, it.sort)) }
        assertTrue("article full fields differ", rows.map { it.toString() } == articles.map { it.toString() })
        return rawInventory()
    }
    private fun readReadySnapshot(): String {
        // Logical read-only transaction: exact stock rows and raw hash describe
        // the same SQLite snapshot. Partial/late initialization is not rescued.
        initializedGuest()
        return appDb.runInTransaction(java.util.concurrent.Callable {
            assertTrue("exact initialized bundled stock RSS required", stockOnlyReady())
            rawInventory()
        })
    }
    private fun seed(stockBefore: String): String {
        offline(); initializedGuest()
        return appDb.runInTransaction(java.util.concurrent.Callable {
            assertTrue("stock baseline changed", stockOnlyReady())
            val seedSnapshot = rawInventory()
            assertEquals("stock snapshot changed before seed", stockBefore, seedSnapshot)
            // ABORT on any source key collision; no REPLACE for stock rows.
            appDb.rssSourceDao.insertRestoredSource(sourceA)
            appDb.rssSourceDao.insertRestoredSource(sourceB)
            appDb.rssArticleDao.insert(*articles.toTypedArray())
            appDb.rssReadRecordDao.insertRecord(recordA, recordB)
            seedSnapshot
        })
    }
    private fun cleanup(expected: String, stockBefore: String) {
        offline()
        appDb.runInTransaction {
            assertTrue("full fixture inventory changed", expected == inventory())
            for (origin in listOf(a, b)) {
                appDb.rssArticleDao.delete(origin)
                appDb.rssReadRecordDao.deleteRecordsByOrigin(origin)
                appDb.rssSourceDao.delete(origin)
            }
            assertTrue("raw stock baseline not restored", stockOnlyReady() && rawInventory() == stockBefore)
        }
    }
    private fun back() {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            assertTrue(inst.uiAutomation.injectInputEvent(KeyEvent(down, SystemClock.uptimeMillis(), action,
                KeyEvent.KEYCODE_BACK, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD), true))
        }
    }
    private fun tap(v: View) {
        val center = main {
            assertTrue(v.isShown && v.isEnabled && v.isAttachedToWindow && v.hasWindowFocus())
            val xy = IntArray(2); v.getLocationOnScreen(xy)
            floatArrayOf(xy[0] + v.width / 2f, xy[1] + v.height / 2f)
        }
        tapPoint(center[0], center[1])
    }
    private fun tapPoint(x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue(inst.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
        }
    }
    private fun intent(origin: String, query: String? = null, pure: Boolean = false) =
        Intent(ctx, RssSortActivity::class.java).putExtra("sourceUrl", origin)
            .putExtra("key", query).putExtra("pureSearch", pure)
    private fun hostReady(card: RssSortActivity, origin: String, size: Int) = main {
        !card.isFinishing && card.hasWindowFocus() && card.intent.getStringExtra("sourceUrl") == origin &&
            card.findViewById<ViewPager>(R.id.view_pager).adapter?.count == size &&
            card.onBackPressedDispatcher.hasEnabledCallbacks()
    }
    private fun dialog(manager: androidx.fragment.app.FragmentManager): ReadRecordDialog? =
        manager.fragments.filterIsInstance<ReadRecordDialog>().singleOrNull { it.dialog?.isShowing == true }
    private fun dialog(card: androidx.fragment.app.FragmentActivity) = dialog(card.supportFragmentManager)
    private fun records(manager: androidx.fragment.app.FragmentManager, expected: List<RssReadRecord>): ReadRecordDialog {
        await("actual record modal inventory") { main {
            val d = dialog(manager) ?: return@main false
            val rv = d.requireView().findViewById<RecyclerView>(R.id.recycler_view)
            val adapter = rv.adapter as? ReadRecordDialog.ReadRecordAdapter ?: return@main false
            adapter.getItems().toSet() == expected.toSet() &&
                (0 until rv.childCount).mapNotNull { rv.getChildAt(it).findViewById<android.widget.TextView>(R.id.text_title)?.text?.toString() }
                    .containsAll(expected.map { checkNotNull(it.title) })
        } }
        return main { checkNotNull(dialog(manager)) }
    }
    private fun records(card: androidx.fragment.app.FragmentActivity, expected: List<RssReadRecord>)  = records(card.supportFragmentManager, expected)
    private fun openRecord(card: RssSortActivity) {
        await("record entry visible") { main {
            card.findViewById<TitleBar>(R.id.title_bar).toolbar.menu.findItem(R.id.menu_read_record)?.isVisible == true
        } }
        val title = main {
            val bar = card.findViewById<TitleBar>(R.id.title_bar).toolbar
            val item = checkNotNull(bar.menu.findItem(R.id.menu_read_record))
            assertTrue(item.isVisible)
            assertTrue(bar.showOverflowMenu())
            item.title.toString()
        }
        var point: android.graphics.Rect? = null
        await("actual origin overflow item") {
            val root = inst.uiAutomation.rootInActiveWindow ?: return@await false
            val candidates = root.findAccessibilityNodeInfosByText(title).filter {
                it.text?.toString() == title && it.isVisibleToUser
            }
            val item = candidates.singleOrNull() ?: return@await false
            point = android.graphics.Rect().also { item.getBoundsInScreen(it) }
            point?.isEmpty == false
        }
        val rect = checkNotNull(point)
        tapPoint(rect.exactCenterX(), rect.exactCenterY())
    }
    private fun field(instance: Any, name: String): Any? =
        instance.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(instance)
    @Test fun actualProtectedRssReturn() {
        offline()
        val initializedVersion = initializedGuest()
        val stockBefore = readReadySnapshot()
        val modeBefore = rawModePrefs()
        val modeBeforeHash = hash(prefKeys.joinToString("\n") { key -> "$key:${modeBefore[key]?.toString() ?: "absent"}" })
        val dir = File(ctx.filesDir, "rss-r3-evidence")
        assertTrue(!dir.exists() && !Files.isSymbolicLink(dir.toPath()))
        assertTrue(dir.mkdir())
        var before: String? = null
        var validatedReceipt: String? = null
        try {
            setClassicMode()
            val seedSnapshot = seed(stockBefore)
            before = inventory()
            val admitted = checkNotNull(before)
            ActivityScenario.launch<MainActivity>(Intent(ctx, MainActivity::class.java)).use { scenario ->
                lateinit var mainCard: MainActivity
                scenario.onActivity { mainCard = it }
                initializedGuest()
                assertEquals(admitted, inventory())
                // Use the actual configured Main navigation item. If RSS is hidden or
                // merged away, fail closed; do not change persistent navigation settings.
                main {
                    val nav = mainCard.findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(R.id.bottom_navigation_view)
                    val item = checkNotNull(nav.menu.findItem(R.id.menu_rss))
                    assertTrue(item.isVisible)
                    mainCard.onNavigationItemSelected(item)
                }
                await("actual Main RSS tab") { main {
                    mainCard.hasWindowFocus() && mainCard.supportFragmentManager.fragments.filterIsInstance<RssFragment>().any { it.isResumed }
                } }
                val rss = main { mainCard.supportFragmentManager.fragments.filterIsInstance<RssFragment>().single { it.isResumed } }
                val globalButton = main {
                    val bar = rss.requireView().findViewById<TitleBar>(R.id.title_bar).toolbar
                    assertTrue(checkNotNull(bar.menu.findItem(R.id.menu_read_record)).isVisible)
                    checkNotNull(bar.findViewById<View>(R.id.menu_read_record))
                }
                tap(globalButton)
                records(rss.childFragmentManager, listOf(recordA, recordB))
                back()
                await("global modal Back") { main { dialog(rss.childFragmentManager) == null && mainCard.hasWindowFocus() } }
            }
            assertEquals(admitted, inventory())
            ActivityScenario.launch<RssSortActivity>(intent(a)).use { scenario ->
                lateinit var card: RssSortActivity
                scenario.onActivity { card = it }
                await("A routes") { hostReady(card, a, 2) }
                main { card.findViewById<ViewPager>(R.id.view_pager).currentItem = 1 }
                await("A2 selected") { main { card.findViewById<ViewPager>(R.id.view_pager).currentItem == 1 } }
                await("A2 seeded cache article visible") { main {
                    card.supportFragmentManager.fragments.filterIsInstance<RssArticlesFragment>().any { fragment ->
                        fragment.isResumed && (fragment.view?.findViewById<RecyclerView>(R.id.recycler_view)?.adapter as? BaseRssArticlesAdapter<*>)
                            ?.getItems()?.any { it.origin == a && it.sort == "A2" && it.title == "R3 A2" } == true
                    }
                } }
                openRecord(card)
                val modal = records(card, listOf(recordA))
                tap(main { checkNotNull(modal.requireView().findViewById<androidx.appcompat.widget.Toolbar>(R.id.tool_bar)
                    .findViewById<View>(R.id.menu_clear)) })
                await("nested real confirmation") { main { (field(modal, "confirmation") as? AlertDialog)?.isShowing == true } }
                val oldPositive = main { checkNotNull((field(modal, "confirmation") as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE)) }
                back()
                await("nested Back retains modal") { main { field(modal, "confirmation") == null && dialog(card) === modal } }
                // Observe only. Never invoke a positive, even a stale detached button.
                await("old positive detached") { main { field(modal, "confirmOwner") == null && !oldPositive.isAttachedToWindow } }
                assertEquals(admitted, inventory())
                back()
                await("record Back retains source") { hostReady(card, a, 2) && main { dialog(card) == null } }
                openRecord(card)
                val replacedModal = records(card, listOf(recordA))
                tap(main { checkNotNull(replacedModal.requireView().findViewById<androidx.appcompat.widget.Toolbar>(R.id.tool_bar)
                    .findViewById<View>(R.id.menu_clear)) })
                await("nested confirmation before route replacement") { main { (field(replacedModal, "confirmation") as? AlertDialog)?.isShowing == true } }
                main { card.startActivity(intent(b)) }
                await("new B closes old confirmation") { hostReady(card, b, 1) && main {
                    field(replacedModal, "confirmation") == null && field(replacedModal, "confirmOwner") == null && dialog(card) == null
                } }
                assertEquals(admitted, inventory())
                main { card.startActivity(intent(a)) }
                await("new A after modal replacement") { hostReady(card, a, 2) }
                main { card.findViewById<ViewPager>(R.id.view_pager).currentItem = 1 }
                for (invalid in listOf(null, Bundle().apply { putString("record_scope", "origin") }, Bundle().apply {
                    putString("record_scope", "global"); putInt("record_origin", 7)
                })) {
                    main { ReadRecordDialog().apply { arguments = invalid }.showNow(card.supportFragmentManager, "r3_invalid") }
                    await("invalid reconstruction dismissed") { main { card.supportFragmentManager.findFragmentByTag("r3_invalid") == null } }
                }
                val search = main { card.findViewById<TitleBar>(R.id.title_bar).toolbar.menu.findItem(R.id.menu_search).actionView as SearchView }
                main {
                    search.isIconified = false
                    search.requestFocus()
                    search.setQuery("R3 draft", false)
                    val focus = checkNotNull(search.findFocus())
                    (card.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                        .showSoftInput(focus, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                }
                await("visible IME") { main { ViewCompat.getRootWindowInsets(card.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true } }
                back()
                await("IME closes, draft retained") { main {
                    ViewCompat.getRootWindowInsets(card.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == false &&
                        search.query.toString() == "R3 draft" && !card.isFinishing
                } }
                back()
                await("draft closed, A2 retained") { main { search.isIconified && card.findViewById<ViewPager>(R.id.view_pager).currentItem == 1 } }
                main { search.isIconified = false; search.setQuery("R3 submitted", true) }
                await("submitted route") { hostReady(card, a, 1) && main { card.intent.getStringExtra("key") == "R3 submitted" } }
                if (main { ViewCompat.getRootWindowInsets(card.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true }) {
                    back()
                    await("submitted IME closes without query loss") { main {
                        ViewCompat.getRootWindowInsets(card.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == false &&
                            card.intent.getStringExtra("key") == "R3 submitted"
                    } }
                }
                back()
                await("exact A2 return") { hostReady(card, a, 2) && main {
                    card.intent.getStringExtra("key") == null && card.findViewById<ViewPager>(R.id.view_pager).currentItem == 1
                } }
                val oldOwner = main { checkNotNull(field(card, "routeLease")) }
                main { card.startActivity(intent(b)) }
                await("same host B") { hostReady(card, b, 1) }
                main { card.startActivity(intent(a)) }
                await("same host new A") { hostReady(card, a, 2) }
                main { assertNotSame(oldOwner, field(card, "routeLease")) }
                assertEquals(admitted, inventory())
                val nav = main {
                    val toolbar = card.findViewById<TitleBar>(R.id.title_bar).toolbar
                    val icon = checkNotNull(toolbar.navigationIcon)
                    (0 until toolbar.childCount).map { toolbar.getChildAt(it) }.filterIsInstance<ImageButton>()
                        .single { it.drawable === icon && it.isClickable }
                }
                tap(nav)
                await("toolbar finishes quiet root") { main { card.isFinishing || card.isDestroyed } }
            }
            ActivityScenario.launch<RssSortActivity>(intent(a, "R3 pure", true)).use { scenario ->
                lateinit var card: RssSortActivity
                scenario.onActivity { card = it }
                await("pure actual query") { hostReady(card, a, 1) }
                back()
                await("pure Back finishes") { main { card.isFinishing || card.isDestroyed } }
            }
            offline()
            inst.waitForIdleSync()
            SystemClock.sleep(500)
            val after = inventory()
            assertEquals(admitted, after)
            cleanup(admitted, stockBefore)
            val stockAfter = rawInventory()
            assertEquals(stockBefore, stockAfter)
            before = null
            validatedReceipt = (
                "RSS_R3=PASS\nGLOBAL_RECORDS=2\nORIGIN_A_RECORDS=1\nA2_CACHED_ROW=1\nB_CANARY=1\n" +
                "OWNER_SHA256=${hash(nonce)}\nBEFORE_SHA256=$admitted\nAFTER_SHA256=$after\nCLEANUP_COUNTS=4,0,0\n" +
                "STOCK_BEFORE_SHA256=$stockBefore\nSTOCK_AFTER_SHA256=$stockAfter\nSTOCK_CANONICAL_ROWS=4\n" +
                "INIT_ASSET_SHA256=$expectedStockAssetHash\nINIT_APP_VERSION=$initializedVersion\nINIT_RSS_VERSION=6\n" +
                "INIT_READY_SHA256=$stockBefore\nINIT_SEED_SHA256=$seedSnapshot\n" +
                "ORDINARY_BACK=PASS\nTOOLBAR_TOUCH=PASS\nIME_DRAFT_RETURN=PASS\nABA_ROUTE_IDENTITY=PASS\n" +
                "INVALID_RECONSTRUCTION=PASS\nOLD_CONFIRMATION_BACK_AND_ROUTE_REPLACEMENT=PASS\n" +
                "STALE_POSITIVE_VALID_POSITIVE_NETWORK_PAGING_NATIVE_PROCESS_RESTORE=NOT_EVALUATED\n"
            )
        } catch (error: Throwable) {
            // Fail closed: only remove exact unchanged synthetic inventory in this guest.
            before?.let { runCatching { cleanup(it, stockBefore) } }
            throw error
        } finally {
            restoreMode(modeBefore)
        }
        // Never emit a successful receipt until the exact raw flags are restored.
        val modeAfter = rawModePrefs()
        assertEquals(modeBefore, modeAfter)
        val modeAfterHash = hash(prefKeys.joinToString("\n") { key -> "$key:${modeAfter[key]?.toString() ?: "absent"}" })
        File(dir, "receipt.txt").writeText(checkNotNull(validatedReceipt) +
            "MODE_PREFS_RESTORED=1\nMODE_BEFORE_SHA256=$modeBeforeHash\nMODE_AFTER_SHA256=$modeAfterHash\n")
    }
}
