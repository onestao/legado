package io.legado.app.ui.book.read

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCharacter
import io.legado.app.help.book.BookIdentity
import io.legado.app.help.readaloud.ReadAloudPlaybackState
import io.legado.app.help.readaloud.ReadAloudRoleIdentity
import io.legado.app.model.ReadBook
import io.legado.app.service.AudioPlayService
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.config.AudioResourceManagementActivity
import io.legado.app.ui.book.read.config.ReaderSheetStyle
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import java.io.File
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Actual production CharactersSheet in a real Activity window, real independent Room
 * rows. Injected current-chapter occurrence receipt, not a live cache/service/audio proof.
 * No real provider, no synthesis, no playback, no actual card/business mutation. */
@RunWith(AndroidJUnit4::class)
class PlayerRoleSheetDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext

    private fun <T> bounded(label: String, block: () -> T): T {
        val task = FutureTask(Callable { block() })
        Thread(task, "role-sheet-fixture").apply { isDaemon = true; start() }
        try { return task.get(8, TimeUnit.SECONDS) }
        catch (e: java.util.concurrent.ExecutionException) { throw (e.cause ?: e) }
        catch (e: java.util.concurrent.TimeoutException) {
            task.cancel(true); throw AssertionError("ROLE_SHEET deadline: $label", e)
        }
    }

    private fun requireOffline() {
        assertEquals("io.legado.app.tts.test", ctx.packageName)
        assertEquals(android.os.Process.myUid(), ctx.applicationInfo.uid)
        assertEquals("disposable-emulator-only", InstrumentationRegistry.getArguments().getString("legadoPlayerRoleSheetFixture"))
        assertEquals(36, Build.VERSION.SDK_INT)
        assertTrue(Build.FINGERPRINT.lowercase().contains("generic") || Build.MODEL.lowercase().contains("sdk"))
        assertNull(ReadBook.book)
        assertFalse(BaseReadAloudService.isRun)
        assertFalse(AudioPlayService.isRun)
        val pipes = inst.uiAutomation.executeShellCommandRw("/system/bin/sh")
        try {
            assertTrue(bounded("offline") {
                val script = "set -eu\n" +
                    "test \"\$(settings get global airplane_mode_on)\" = 1\n" +
                    "test -z \"\$(ip -4 route show default)\"\n" +
                    "test -z \"\$(ip -6 route show default)\"\n" +
                    "printf 'ROLE_SHEET_OFFLINE_OK\\n'\n"
                ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use { it.write(script.toByteArray(Charsets.UTF_8)) }
                ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use {
                    val bytes = ByteArray(64); var n = 0
                    while (n < bytes.size) {
                        val count = it.read(bytes, n, bytes.size - n)
                        if (count < 0) break
                        if (count > 0) n += count
                    }
                    n < bytes.size && String(bytes, 0, n, Charsets.UTF_8) == "ROLE_SHEET_OFFLINE_OK\n"
                }
            })
        } finally { pipes.forEach { runCatching { it.close() } } }
    }

    private fun await(label: String, predicate: () -> Boolean) {
        val stop = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < stop) {
            if (predicate()) return
            SystemClock.sleep(80)
        }
        fail("ROLE_SHEET actual state missing: $label")
    }

    private fun roots(view: View): List<ViewRootForTest> = buildList {
        if (view is ViewRootForTest) add(view)
        else if (view is ViewGroup) for (i in 0 until view.childCount) addAll(roots(view.getChildAt(i)))
    }
    private data class Hit(val top: View, val owner: ViewRootForTest, val node: SemanticsNode, val rect: Rect)
    private fun hits(activity: AudioResourceManagementActivity): List<Hit> {
        val top = activity.window.decorView
        if (!top.hasWindowFocus() || activity.isFinishing || activity.isDestroyed) return emptyList()
        return roots(top).flatMap { owner ->
            val view = owner.view
            val clip = Rect()
            if (!view.isAttachedToWindow || !view.isShown || !view.getLocalVisibleRect(clip) || clip.isEmpty) emptyList()
            else {
                val window = IntArray(2); view.getLocationInWindow(window)
                val screen = IntArray(2); view.getLocationOnScreen(screen)
                owner.semanticsOwner.getAllSemanticsNodes(false).mapNotNull { node ->
                    val b = node.boundsInWindow
                    if (!b.left.isFinite() || !b.top.isFinite() || b.width <= 0 || b.height <= 0) return@mapNotNull null
                    val r = Rect(kotlin.math.ceil(b.left.toDouble()).toInt(), kotlin.math.ceil(b.top.toDouble()).toInt(),
                        kotlin.math.floor(b.right.toDouble()).toInt(), kotlin.math.floor(b.bottom.toDouble()).toInt())
                    if (!r.intersect(Rect(clip).apply { offset(window[0], window[1]) }) || r.isEmpty) null
                    else Hit(top, owner, node, r.apply { offset(screen[0] - window[0], screen[1] - window[1]) })
                }
            }
        }
    }
    private fun Hit.tag() = node.config.getOrNull(SemanticsProperties.TestTag)
    private fun Hit.texts() = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

    private fun <T> observe(s: ActivityScenario<AudioResourceManagementActivity>, block: (List<Hit>) -> T): T {
        var value: Result<T>? = null
        s.onActivity { a -> value = runCatching { block(hits(a)) } }
        return checkNotNull(value).getOrThrow()
    }
    private fun visible(s: ActivityScenario<AudioResourceManagementActivity>, tag: String) =
        observe(s) { xs ->
            val hit = xs.singleOrNull { it.tag() == tag } ?: return@observe false
            if (!tag.startsWith("chapter-role:")) true else {
                val list = xs.singleOrNull { it.tag() == "chapter-role-list" } ?: return@observe false
                val clipped = Rect(hit.rect)
                clipped.intersect(list.rect) && clipped.height() >= 12 && clipped.width() >= 24
            }
        }
    private fun text(s: ActivityScenario<AudioResourceManagementActivity>, target: String) =
        observe(s) { xs -> xs.any { target in it.texts() } }

    private data class Touch(val top: View, val token: android.os.IBinder, val owner: ViewRootForTest, val id: Int, val rect: Rect)
    private fun target(s: ActivityScenario<AudioResourceManagementActivity>, tag: String, click: Boolean): Touch? =
        observe(s) { xs ->
            val hit = xs.singleOrNull { it.tag() == tag } ?: return@observe null
            if (click && (hit.node.config.getOrNull(SemanticsActions.OnClick)?.action == null ||
                    hit.node.config.getOrNull(SemanticsProperties.Disabled) != null)) return@observe null
            Touch(hit.top, hit.top.windowToken ?: return@observe null, hit.owner, hit.node.id, Rect(hit.rect))
        }
    private fun stableTarget(s: ActivityScenario<AudioResourceManagementActivity>, tag: String, click: Boolean): Touch {
        var previous: Touch? = null; var result: Touch? = null
        await("stable real target $tag") {
            val now = target(s, tag, click)
            val ok = now != null && now == previous
            previous = now
            if (ok) result = now
            ok
        }
        return checkNotNull(result).also { assertEquals(it, target(s, tag, click)) }
    }
    private fun touch(s: ActivityScenario<AudioResourceManagementActivity>, tag: String, scroll: Boolean = false) {
        val target = stableTarget(s, tag, !scroll)
        val r = target.rect
        assertTrue(r.width() > 20 && r.height() > 20)
        if (scroll) assertTrue(r.height() > 80)
        val x = r.exactCenterX()
        val y0 = if (scroll) r.top + r.height() * .80f else r.exactCenterY()
        val y1 = if (scroll) r.top + r.height() * .20f else y0
        bounded("physical $tag") {
            val down = SystemClock.uptimeMillis()
            fun send(action: Int, y: Float): Boolean {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                return try { inst.uiAutomation.injectInputEvent(event, true) } finally { event.recycle() }
            }
            check(send(MotionEvent.ACTION_DOWN, y0))
            var terminal = false
            try {
                if (scroll) for (i in 1..10) { SystemClock.sleep(24); check(send(MotionEvent.ACTION_MOVE, y0 + (y1 - y0) * i / 10)) }
                else SystemClock.sleep(60)
                check(send(MotionEvent.ACTION_UP, y1)); terminal = true
            } finally { if (!terminal) runCatching { send(MotionEvent.ACTION_CANCEL, y1) } }
        }
    }
    private fun scrollUntil(s: ActivityScenario<AudioResourceManagementActivity>, tag: String) {
        for (i in 0..20) {
            if (visible(s, tag)) return
            check(i < 20)
            touch(s, "chapter-role-list", scroll = true)
            SystemClock.sleep(350)
        }
    }
    private fun setSearch(s: ActivityScenario<AudioResourceManagementActivity>, value: String) {
        // Use the actual editable-field semantics; no platform keyboard needed for
        // this isolated filtering test, no synthetic backend query.
        await("actual search editor") {
            observe(s) { xs -> xs.any { it.tag() == "role-search" &&
                it.node.config.getOrNull(SemanticsActions.SetText)?.action != null } }
        }
        assertTrue(observe(s) { xs ->
            xs.single { it.tag() == "role-search" }.node.config
                .getOrNull(SemanticsActions.SetText)?.action?.invoke(AnnotatedString(value)) == true
        })
        await("actual query state") {
            observe(s) { xs -> xs.any { it.tag() == "role-search" &&
                it.node.config.getOrNull(SemanticsProperties.EditableText)?.text == value } }
        }
    }
    private fun capture(out: File, name: String) {
        val bitmap = bounded("capture $name") { inst.uiAutomation.takeScreenshot() } ?: error("no screenshot")
        try {
            assertTrue(bitmap.width > 0 && bitmap.height > 0)
            File(out, "$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
    }

    @Test fun actualChapterAllRoleSheetIndependentQueryScrollAndExactOwner() {
        requireOffline()
        val token = UUID.randomUUID().toString()
        val book = Book(bookUrl = "role-sheet-fixture:$token", name = "Role Sheet Fixture $token", author = "fixture")
        val other = Book(bookUrl = "role-sheet-other:$token", name = "Other Sheet Fixture $token", author = "fixture")
        val canonical = BookIdentity.key(book); val foreign = BookIdentity.key(other)
        check(canonical.isNotBlank() && foreign.isNotBlank() && canonical != foreign)
        val dao = appDb.bookCharacterDao; val books = appDb.bookDao
        check(books.getBook(book.bookUrl) == null && books.getBook(other.bookUrl) == null &&
            dao.characters(canonical).isEmpty() && dao.characters(foreign).isEmpty() &&
            dao.relations(canonical).isEmpty() && dao.relations(foreign).isEmpty())
        val out = File(ctx.filesDir, "visual-device-instrumentation/player-role-sheet").apply { check(!exists() && mkdirs()) }
        val owned = linkedMapOf<Long, Pair<String, String>>()
        var insertedBook = false; var insertedOther = false
        val metrics = mutableListOf("ROLE_SHEET_UI_DAO_INJECTED_CURRENT_OCCURRENCE_V1")
        try {
            books.insert(book); insertedBook = true
            books.insert(other); insertedOther = true
            fun seed(key: String, name: String): BookCharacter {
                val uuid = BookCharacter.newEntityUuid()
                val id = dao.insertCharacter(BookCharacter(bookUrl = key, entityUuid = uuid, name = name,
                    createdAt = 1L, updatedAt = 2L))
                check(id > 0); owned[id] = key to uuid
                return checkNotNull(dao.getCharacter(id))
            }
            val seeded = (1..14).map { seed(canonical, "Fixture Role " + it.toString().padStart(2, '0')) }
            val rows = dao.characters(canonical)
            assertEquals(seeded.map { it.id }.toSet(), rows.map { it.id }.toSet())
            val allFilter = rows.last().name.substringAfterLast(' ')
            val chapterFilter = rows[1].name.substringAfterLast(' ')
            val foreignRow = seed(foreign, "Other Fixture Role")
            val before = owned.keys.associateWith { checkNotNull(dao.getCharacter(it)) }
            val beforeBook = checkNotNull(books.getBook(book.bookUrl))
            val beforeOtherBook = checkNotNull(books.getBook(other.bookUrl))
            fun unchanged() {
                assertEquals(beforeBook, books.getBook(book.bookUrl))
                assertEquals(beforeOtherBook, books.getBook(other.bookUrl))
                assertEquals(before, owned.keys.associateWith { checkNotNull(dao.getCharacter(it)) })
                assertEquals(rows.map { it.id }.toSet(), dao.characters(canonical).map { it.id }.toSet())
                assertEquals(listOf(foreignRow), dao.characters(foreign))
                assertTrue(dao.relations(canonical).isEmpty() && dao.relations(foreign).isEmpty())
            }
            val owner = PlayerRoleSheetOwner(book.bookUrl, canonical, 2, "chapter-two", "${book.bookUrl}:2")
            val otherOwner = PlayerRoleSheetOwner(other.bookUrl, foreign, 2, "other-chapter-two", "${other.bookUrl}:2")
            val occurrences = rows.take(7).map { ReadAloudRoleIdentity(canonical, it.id, it.entityUuid) }
            val init = ReadAloudPlayerPanel.PlayerUiState(voiceBookUrl = book.bookUrl, chapterIndex = 2,
                chapterKey = owner.chapterKey, roleSheetOwner = owner, characterChapterConfirmed = false,
                multiRoleEnabled = true)
            val state = mutableStateOf(init)
            val mount = mutableStateOf(0)
            val location = mutableStateOf<RolePopupLocation?>(null)
            fun tag(role: BookCharacter) = "chapter-role:character:${role.id}"
            ActivityScenario.launch<AudioResourceManagementActivity>(Intent(ctx, AudioResourceManagementActivity::class.java)).use { scenario ->
                scenario.onActivity { activity ->
                    val colors = playerColorsForPalette(ReaderSheetStyle.resolve(activity))
                    val host = ComposeView(activity)
                    activity.setContentView(host)
                    host.setContent {
                        LegadoComposeTheme {
                            Box(Modifier.fillMaxSize().background(colors.background)) {
                                key(mount.value) {
                                    CharactersSheet(state.value, colors, onOpenCharacters = { error("unexpected library launch") },
                                        onOpenRoleCard = { error("unexpected card launch") },
                                        onOpenRoleVoice = { error("unexpected voice launch") },
                                        initialLocation = location.value)
                                }
                            }
                        }
                    }
                }
                await("unconfirmed chapter") { text(scenario, "本章暂未识别") && visible(scenario, "role-scope-all") }
                assertFalse(visible(scenario, tag(rows.first())))
                capture(out, "01-unrecognized")
                touch(scenario, "role-scope-all")
                await("real full canonical DAO list") { text(scenario, "全书 14") && visible(scenario, "chapter-role-list") }
                scrollUntil(scenario, tag(rows.last()))
                await("last of fourteen rows visible") { visible(scenario, tag(rows.last())) }
                capture(out, "02-all-fourteen")
                touch(scenario, "role-scope-chapter")
                await("chapter empty again") { text(scenario, "本章暂未识别") }
                touch(scenario, "role-scope-all")
                await("all retained last-row scroll") { visible(scenario, tag(rows.last())) }
                metrics += "FOURTEEN_FULL_ROWS_AND_INDEPENDENT_ALL_SCROLL=PASS"
                // Same exact owner, simulated verified occurrence input; no real role-cache generation.
                scenario.onActivity { state.value = init.copy(characterChapterConfirmed = true,
                    roleSheetOccurrences = occurrences, playing = true, playbackPhase = ReadAloudPlaybackState.PHASE_PLAYING,
                    currentCueIndex = 0) }
                touch(scenario, "role-scope-chapter")
                await("seven exact synthetic occurrences") { text(scenario, "本章 7") && visible(scenario, tag(rows.first())) }
                assertFalse(visible(scenario, tag(rows.last())))
                assertFalse(visible(scenario, "chapter-role-speaking:character:${rows.first().id}"))
                scrollUntil(scenario, tag(rows[6]))
                capture(out, "03-chapter-seven")
                touch(scenario, "role-scope-all")
                await("all still last row after independent chapter scroll") { visible(scenario, tag(rows.last())) }
                touch(scenario, "role-search-toggle")
                setSearch(scenario, allFilter)
                await("all unique match") { visible(scenario, tag(rows.last())) && !visible(scenario, tag(rows.first())) }
                touch(scenario, "role-scope-chapter")
                await("chapter retained own last-row position") { visible(scenario, tag(rows[6])) }
                touch(scenario, "role-search-toggle")
                setSearch(scenario, chapterFilter)
                await("chapter unique match") { visible(scenario, tag(rows[1])) && !visible(scenario, tag(rows.last())) }
                capture(out, "04-chapter-query")
                touch(scenario, "role-scope-all")
                await("all retained query") { visible(scenario, tag(rows.last())) &&
                    observe(scenario) { xs -> xs.any { it.tag() == "role-search" &&
                        it.node.config.getOrNull(SemanticsProperties.EditableText)?.text == allFilter } } }
                capture(out, "05-all-query")
                metrics += "CHAPTER_OCCURRENCES_AND_INDEPENDENT_QUERIES=PASS"
                // Real composition remount with an all-selected retained location.
                scenario.onActivity {
                    location.value = RolePopupLocation(book.bookUrl, 2, owner.chapterKey, owner.chapterUrl, chapterFilter, 0, 0,
                        PlayerRoleSheetScope.ALL, "", 13, 0)
                    mount.value++
                }
                await("restored all-selected last row") { visible(scenario, tag(rows.last())) }
                capture(out, "06-all-restored")
                touch(scenario, "role-scope-chapter")
                await("restored separate chapter query") { visible(scenario, tag(rows[1])) &&
                    observe(scenario) { xs -> xs.any { it.tag() == "role-search" &&
                        it.node.config.getOrNull(SemanticsProperties.EditableText)?.text == chapterFilter } } }
                metrics += "ALL_SELECTED_REMOUNT_INDEPENDENT_RESTORE=PASS"
                // Same index, different original+canonical book. Keep old occurrence list
                // deliberately stale: exact membership must not surface old roles.
                scenario.onActivity { state.value = init.copy(voiceBookUrl = other.bookUrl,
                    chapterKey = otherOwner.chapterKey, roleSheetOwner = otherOwner,
                    characterChapterConfirmed = true, roleSheetOccurrences = occurrences) }
                await("new owner empty chapter despite old occurrences") { text(scenario, "本章 0") &&
                    text(scenario, "本章没有已确认的角色对白") }
                touch(scenario, "role-scope-all")
                await("only exact other canonical role") { text(scenario, "全书 1") && visible(scenario, tag(foreignRow)) }
                assertFalse(visible(scenario, tag(rows.first())))
                assertFalse(visible(scenario, tag(rows.last())))
                capture(out, "07-other-owner")
                unchanged()
                metrics += "SAME_INDEX_FOREIGN_OWNER_REJECTED_OWNED_ROWS_UNCHANGED=PASS"
            }
            metrics += "LIVE_SERVICE_SPEAKING_MARKER_NOT_EVALUATED"
            metrics += "REAL_PROVIDER_AUDIO_NOT_EVALUATED"
            File(out, "metrics.txt").writeText(metrics.joinToString("\n", postfix = "\n"))
        } finally {
            for ((id, expected) in owned) {
                dao.getCharacter(id)?.let {
                    check(it.bookUrl == expected.first && it.entityUuid == expected.second)
                    dao.deleteCharacter(it)
                }
                assertNull(dao.getCharacter(id))
            }
            fun remove(ownedBook: Book, key: String, inserted: Boolean) {
                if (inserted) books.getBook(ownedBook.bookUrl)?.let {
                    check(BookIdentity.key(it) == key); books.delete(it)
                }
                assertNull(books.getBook(ownedBook.bookUrl))
                assertTrue(dao.characters(key).isEmpty() && dao.relations(key).isEmpty())
            }
            remove(book, canonical, insertedBook); remove(other, foreign, insertedOther)
            requireOffline()
            File(out, "cleanup.txt").writeText("owned_rows_removed=1\nowned_books_removed=1\nno_live_playback=1\n")
        }
    }

    /** Supplemental remount witness only, not a rerun of the prior 14-row
     * filter/foreign-book gate. Explicit new composition token and visible
     * unfiltered all scope distinguish it from the old filtered pixels. */
    @Test fun actualFreshAllSelectedRoleSheetRemountWitnessOnly() {
        requireOffline()
        val token = UUID.randomUUID().toString()
        val book = Book(bookUrl = "role-sheet-remount:$token", name = "Role Sheet Remount Fixture $token", author = "fixture")
        val canonical = BookIdentity.key(book)
        check(canonical.isNotBlank())
        val dao = appDb.bookCharacterDao; val books = appDb.bookDao
        check(books.getBook(book.bookUrl) == null && dao.characters(canonical).isEmpty() && dao.relations(canonical).isEmpty())
        val out = File(ctx.filesDir, "visual-device-instrumentation/player-role-sheet-remount").apply { check(!exists() && mkdirs()) }
        val owned = linkedMapOf<Long, String>()
        var inserted = false
        try {
            books.insert(book); inserted = true
            val seeded = (1..14).map {
                val uuid = BookCharacter.newEntityUuid()
                val id = dao.insertCharacter(BookCharacter(bookUrl = canonical, entityUuid = uuid,
                    name = "Remount Role " + it.toString().padStart(2, '0'), createdAt = 1L, updatedAt = 2L))
                check(id > 0); owned[id] = uuid; id
            }
            val rows = dao.characters(canonical)
            assertEquals(seeded.toSet(), rows.map { it.id }.toSet())
            val before = rows.associateBy { it.id }
            val savedBook = checkNotNull(books.getBook(book.bookUrl))
            val owner = PlayerRoleSheetOwner(book.bookUrl, canonical, 2, "chapter-two", "${book.bookUrl}:2")
            val chapterFilter = rows[1].name.substringAfterLast(' ')
            val allFilter = rows.last().name.substringAfterLast(' ')
            val occurrences = rows.take(7).map { ReadAloudRoleIdentity(canonical, it.id, it.entityUuid) }
            val state = ReadAloudPlayerPanel.PlayerUiState(voiceBookUrl = book.bookUrl, chapterIndex = 2,
                chapterKey = owner.chapterKey, roleSheetOwner = owner, characterChapterConfirmed = true,
                multiRoleEnabled = true, roleSheetOccurrences = occurrences)
            val mount = mutableStateOf(0)
            val location = mutableStateOf(RolePopupLocation(book.bookUrl, 2, owner.chapterKey, owner.chapterUrl,
                chapterFilter, 0, 0, PlayerRoleSheetScope.ALL, allFilter, 0, 0))
            fun tag(role: BookCharacter) = "chapter-role:character:${role.id}"
            fun voiceTag(role: BookCharacter) = "chapter-role-voice:character:${role.id}"
            data class StableDraw(val stage: Int, val top: View, val token: android.os.IBinder,
                                  val owner: ViewRootForTest, val rects: List<Rect>)
            ActivityScenario.launch<AudioResourceManagementActivity>(Intent(ctx, AudioResourceManagementActivity::class.java)).use { scenario ->
                scenario.onActivity { activity ->
                    val colors = playerColorsForPalette(ReaderSheetStyle.resolve(activity))
                    val host = ComposeView(activity)
                    activity.setContentView(host)
                    host.setContent {
                        LegadoComposeTheme {
                            key(mount.value) {
                                Box(Modifier.fillMaxSize().background(colors.background)
                                    .testTag("role-sheet-remount-fixture-${mount.value}")) {
                                    CharactersSheet(state, colors, onOpenCharacters = { error("unexpected library launch") },
                                        onOpenRoleCard = { error("unexpected card launch") },
                                        onOpenRoleVoice = { error("unexpected voice launch") },
                                        initialLocation = location.value)
                                }
                            }
                        }
                    }
                }
                fun nextFrame() {
                    val latch = java.util.concurrent.CountDownLatch(1)
                    val callback = android.view.Choreographer.FrameCallback { latch.countDown() }
                    scenario.onActivity { android.view.Choreographer.getInstance().postFrameCallback(callback) }
                    check(latch.await(3, TimeUnit.SECONDS)) { "ROLE_SHEET_REMOUNT frame deadline" }
                }
                fun observeStage(stage: Int, chapter: Boolean, query: String?): StableDraw? = observe(scenario) { xs ->
                    val fresh = xs.singleOrNull { it.tag() == "role-sheet-remount-fixture-$stage" } ?: return@observe null
                    if (xs.any { it.tag() == "role-sheet-remount-fixture-${1-stage}" }) return@observe null
                    val token = fresh.top.windowToken ?: return@observe null
                    val scopeTitle = if (chapter) "本章角色" else "全书角色"
                    if (xs.none { scopeTitle in it.texts() } ||
                        xs.none { "本章 7" in it.texts() } || xs.none { "全书 14" in it.texts() }) return@observe null
                    val editors = xs.filter { it.tag() == "role-search" }
                    if (query == null) {
                        if (editors.isNotEmpty() || xs.any { "收起" in it.texts() } || xs.none { "搜索" in it.texts() }) return@observe null
                    } else {
                        if (editors.singleOrNull()?.node?.config?.getOrNull(SemanticsProperties.EditableText)?.text != query ||
                            xs.none { "收起" in it.texts() }) return@observe null
                    }
                    val role = if (chapter) rows[1] else rows.last()
                    val list = xs.singleOrNull { it.tag() == "chapter-role-list" } ?: return@observe null
                    val row = xs.singleOrNull { it.tag() == tag(role) } ?: return@observe null
                    val button = xs.singleOrNull { it.tag() == voiceTag(role) } ?: return@observe null
                    if (!list.rect.contains(button.rect) || !row.rect.contains(button.rect) ||
                        button.rect.height() < (48 * ctx.resources.displayMetrics.density - 1).toInt()) return@observe null
                    // Extra neighbor distinguishes the unfiltered remount from a
                    // stale single-hit query, even if the old role14 remains visible.
                    val neighbor = if (query == null) xs.singleOrNull { it.tag() == tag(rows[12]) } else null
                    if (query == null && (neighbor == null || !Rect(neighbor.rect).intersect(list.rect))) return@observe null
                    if (query != null && xs.any { it.tag() == tag(if (chapter) rows.last() else rows[12]) &&
                            Rect(it.rect).intersect(list.rect) }) return@observe null
                    StableDraw(stage, fresh.top, token, fresh.owner,
                        listOf(Rect(fresh.rect), Rect(list.rect), Rect(row.rect), Rect(button.rect)) +
                            listOfNotNull(neighbor?.rect?.let(::Rect)))
                }
                fun settled(stage: Int, chapter: Boolean, query: String?, shot: String) {
                    var prior: StableDraw? = null; var stable = 0; var exact: StableDraw? = null
                    await("fresh mount $stage, chapter=$chapter, query=$query stable geometry") {
                        nextFrame()
                        val current = observeStage(stage, chapter, query)
                        stable = if (current != null && current == prior) stable + 1 else if (current != null) 1 else 0
                        prior = current
                        if (stable >= 3) exact = current
                        stable >= 3
                    }
                    nextFrame()
                    assertEquals(checkNotNull(exact), observeStage(stage, chapter, query))
                    capture(out, shot)
                    assertEquals(exact, observeStage(stage, chapter, query))
                }
                settled(0, false, allFilter, "01-old-filtered")
                scenario.onActivity {
                    location.value = location.value.copy(allQuery = "", allFirstVisibleIndex = 13, allFirstVisibleOffset = 0)
                    mount.value++
                }
                settled(1, false, null, "02-new-unfiltered-position")
                touch(scenario, "role-scope-chapter")
                settled(1, true, chapterFilter, "03-new-chapter-query")
            }
            assertEquals(before, dao.characters(canonical).associateBy { it.id })
            assertEquals(savedBook, books.getBook(book.bookUrl))
            assertTrue(dao.relations(canonical).isEmpty())
            File(out, "metrics.txt").writeText("ROLE_SHEET_FRESH_REMOUNT_WITNESS_ONLY_V1\n" +
                "OLD_MOUNT_FILTERED_ALL_SINGLE_HIT_STABLE=PASS\n" +
                "NEW_MOUNT_ALL_UNFILTERED_LAST_ROW_AND_NEIGHBOR_FULL_ACTION_STABLE=PASS\n" +
                "NEW_MOUNT_CHAPTER_INDEPENDENT_QUERY_STABLE=PASS\n" +
                "OWNED_RECORDS_UNCHANGED=PASS\n" +
                "LIVE_SERVICE_MARKER_NOT_EVALUATED\n")
        } finally {
            for ((id, uuid) in owned) {
                dao.getCharacter(id)?.let {
                    check(it.bookUrl == canonical && it.entityUuid == uuid); dao.deleteCharacter(it)
                }
                assertNull(dao.getCharacter(id))
            }
            if (inserted) books.getBook(book.bookUrl)?.let {
                check(BookIdentity.key(it) == canonical); books.delete(it)
            }
            assertNull(books.getBook(book.bookUrl))
            assertTrue(dao.characters(canonical).isEmpty() && dao.relations(canonical).isEmpty())
            requireOffline()
            File(out, "cleanup.txt").writeText("owned_rows_removed=1\nowned_books_removed=1\nno_live_playback=1\n")
        }
    }
}
