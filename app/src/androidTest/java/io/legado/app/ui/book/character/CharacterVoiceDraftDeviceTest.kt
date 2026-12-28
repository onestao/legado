package io.legado.app.ui.book.character

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.book.BookIdentity
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.model.ReadBook
import io.legado.app.service.AudioPlayService
import io.legado.app.service.BaseReadAloudService
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

/**
 * Actual scoped role-card UI and Room readback, on an explicitly disposable
 * offline emulator only. No provider/account, login, synthesis, audition,
 * global voice mutation, backup, bulk casting or physical-phone claim.
 */
@RunWith(AndroidJUnit4::class)
class CharacterVoiceDraftDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val resumed = AtomicReference<Activity?>()
    private val handler = Handler(Looper.getMainLooper())

    private fun <T> main(label: String, block: () -> T): T {
        check(Looper.myLooper() != Looper.getMainLooper())
        val task = FutureTask(Callable { block() })
        check(handler.post(task))
        try { return task.get(6, TimeUnit.SECONDS) }
        catch (e: ExecutionException) { throw (e.cause ?: e) }
        catch (e: TimeoutException) {
            handler.removeCallbacks(task); task.cancel(false)
            throw AssertionError("ROLE_DRAFT main deadline: $label", e)
        }
    }

    private fun <T> bounded(label: String, block: () -> T): T {
        val task = FutureTask(Callable { block() })
        Thread(task, "role-draft-bounded").apply { isDaemon = true; start() }
        try { return task.get(8, TimeUnit.SECONDS) }
        catch (e: ExecutionException) { throw (e.cause ?: e) }
        catch (e: TimeoutException) { task.cancel(true); throw AssertionError("ROLE_DRAFT deadline: $label", e) }
    }

    private fun await(label: String, predicate: () -> Boolean) {
        val stop = SystemClock.uptimeMillis() + 15_000L
        while (SystemClock.uptimeMillis() < stop) {
            if (predicate()) return
            SystemClock.sleep(80)
        }
        fail("ROLE_DRAFT actual state missing: $label")
    }

    private fun requireOffline() {
        val pipes = inst.uiAutomation.executeShellCommandRw("/system/bin/sh")
        try {
            assertTrue(bounded("offline") {
                val script = "set -eu\n" +
                    "test \"\$(settings get global airplane_mode_on)\" = 1\n" +
                    "test -z \"\$(ip -4 route show default)\"\n" +
                    "test -z \"\$(ip -6 route show default)\"\n" +
                    "printf 'ROLE_DRAFT_OFFLINE_OK\\n'\n"
                ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use {
                    it.write(script.toByteArray(Charsets.UTF_8))
                }
                ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use {
                    val bytes = ByteArray(64)
                    var n = 0
                    while (n < bytes.size) {
                        val read = it.read(bytes, n, bytes.size - n)
                        if (read < 0) break
                        if (read > 0) n += read
                    }
                    n < bytes.size && String(bytes, 0, n, Charsets.UTF_8) == "ROLE_DRAFT_OFFLINE_OK\n"
                }
            })
        } finally { pipes.forEach { runCatching { it.close() } } }
        assertNull(ReadBook.book)
        assertFalse(BaseReadAloudService.isRun)
        assertFalse(AudioPlayService.isRun)
    }

    private fun roots(view: View): List<ViewRootForTest> = buildList {
        if (view is ViewRootForTest) add(view)
        else if (view is ViewGroup) for (i in 0 until view.childCount) addAll(roots(view.getChildAt(i)))
    }

    private data class NodeRef(val top: View, val owner: ViewRootForTest, val node: SemanticsNode)
    private data class VisibleRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width get() = right - left
        val height get() = bottom - top
        val centerX get() = (left + right) / 2f
        val centerY get() = (top + bottom) / 2f
    }

    /** Dialog and nested discard dialog have separate real app windows.
     * Never read a background Activity tree as if it were the active dialog.
     * WindowInspector is the public API29+ current-process window inventory.
     */
    private fun focusedNodes(card: BookCharacterCardActivity): List<NodeRef> {
        if (resumed.get() !== card || card.isFinishing || card.isDestroyed) return emptyList()
        val top = WindowInspector.getGlobalWindowViews().filter {
            it.hasWindowFocus() && it.isShown && it.isAttachedToWindow
        }.singleOrNull() ?: return emptyList()
        return roots(top).flatMap { owner ->
            if (!owner.view.isAttachedToWindow || !owner.view.isShown) emptyList()
            else owner.semanticsOwner.getAllSemanticsNodes(false).map { NodeRef(top, owner, it) }
        }
    }

    /** Exact Compose layout clipped to the owning View, translated into
     * screen coordinates. Non-placed or offscreen semantics never pass.
     */
    private fun rect(ref: NodeRef): VisibleRect? {
        val owner = ref.owner.view
        if (!owner.isAttachedToWindow || !owner.isShown || owner.alpha <= 0f) return null
        val clip = Rect()
        if (!owner.getLocalVisibleRect(clip) || clip.isEmpty) return null
        val placement = IntArray(2)
        owner.getLocationInWindow(placement)
        val bounds = ref.node.boundsInWindow
        if (bounds.width <= 0f || bounds.height <= 0f ||
            !bounds.left.isFinite() || !bounds.top.isFinite() ||
            !bounds.right.isFinite() || !bounds.bottom.isFinite()) return null
        val left = maxOf(bounds.left, clip.left + placement[0].toFloat())
        val top = maxOf(bounds.top, clip.top + placement[1].toFloat())
        val right = minOf(bounds.right, clip.right + placement[0].toFloat())
        val bottom = minOf(bounds.bottom, clip.bottom + placement[1].toFloat())
        if (right <= left || bottom <= top) return null
        val screen = IntArray(2); val window = IntArray(2)
        ref.top.getLocationOnScreen(screen); ref.top.getLocationInWindow(window)
        val dx = screen[0] - window[0]; val dy = screen[1] - window[1]
        return VisibleRect(left + dx, top + dy, right + dx, bottom + dy)
    }

    private fun NodeRef.tag(value: String) = node.config.getOrNull(SemanticsProperties.TestTag) == value
    private fun NodeRef.text(value: String) = node.config.getOrNull(SemanticsProperties.Text)
        .orEmpty().any { it.text == value }
    private fun NodeRef.enabled() = node.config.getOrNull(SemanticsProperties.Disabled) == null

    private fun visibleTag(card: BookCharacterCardActivity, value: String) = main("visible tag $value") {
        focusedNodes(card).any { it.tag(value) && rect(it) != null }
    }
    private fun visibleText(card: BookCharacterCardActivity, value: String) = main("visible fixture text") {
        focusedNodes(card).any { it.text(value) && rect(it) != null }
    }
    private fun pickerControlsVisible(card: BookCharacterCardActivity) = main("same-window search/list/footer geometry") {
        val nodes = focusedNodes(card)
        fun one(tag: String) = nodes.singleOrNull { it.tag(tag) && rect(it) != null }?.let { rect(it) }
        val search = one("character-voice-search") ?: return@main false
        val list = one("character-voice-list") ?: return@main false
        val cancel = one("character-voice-cancel") ?: return@main false
        val confirm = one("character-voice-confirm") ?: return@main false
        one("character-voice-draft") != null &&
            search.bottom <= list.top && list.bottom <= minOf(cancel.top, confirm.top) &&
            cancel.width > 0f && confirm.width > 0f
    }
    private fun draftLabel(card: BookCharacterCardActivity, speaker: String) = main("visible draft summary") {
        focusedNodes(card).any { ref ->
            rect(ref) != null && ref.node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.startsWith("待确认：") && it.text.contains(speaker)
            }
        }
    }

    private fun click(card: BookCharacterCardActivity, label: String, isTag: Boolean,
                      requireTouchTarget: Boolean = isTag) {
        data class ClickTarget(val top: View, val token: android.os.IBinder,
                               val owner: ViewRootForTest, val nodeId: Int, val point: VisibleRect)
        fun currentTarget(): ClickTarget? = main("real click target and focused window identity") {
            val hits = focusedNodes(card).filter {
                (if (isTag) it.tag(label) else it.text(label)) && rect(it) != null
            }.mapNotNull { ref ->
                generateSequence(ref.node) { it.parent }.firstOrNull {
                    it.config.getOrNull(SemanticsActions.OnClick)?.action != null &&
                        it.config.getOrNull(SemanticsProperties.Disabled) == null
                }?.let { ref.copy(node = it) }
            }.distinctBy { it.owner to it.node.id }
            val found = hits.singleOrNull() ?: return@main null
            val token = found.top.windowToken ?: return@main null
            val point = rect(found) ?: return@main null
            ClickTarget(found.top, token, found.owner, found.node.id, point)
        }
        var target: ClickTarget? = null
        var previous: ClickTarget? = null
        await("stable click $label") {
            val sample = currentTarget()
            val same = sample != null && sample == previous
            previous = sample
            if (same) target = sample
            same
        }
        val exact = checkNotNull(target)
        val point = exact.point
        val min = 48f * ctx.resources.displayMetrics.density - 1f
        if (requireTouchTarget) {
            assertTrue("visible independent click width", point.width >= min)
            assertTrue("visible independent click height", point.height >= min)
        }
        // Re-read the same focused real owner, window token, node and
        // clipped geometry immediately before sending the physical pointer.
        assertEquals(exact, currentTarget())
        bounded("actual role click") {
            val down = SystemClock.uptimeMillis()
            fun send(action: Int): Boolean {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    point.centerX, point.centerY, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                return try { inst.uiAutomation.injectInputEvent(event, true) } finally { event.recycle() }
            }
            assertTrue(send(MotionEvent.ACTION_DOWN))
            var released = false
            try {
                SystemClock.sleep(40)
                assertTrue(send(MotionEvent.ACTION_UP))
                released = true
            } finally { if (!released) send(MotionEvent.ACTION_CANCEL) }
        }
    }

    private fun setSearch(card: BookCharacterCardActivity, query: String) {
        await("actual dialog search field") {
            main("search field readiness") {
                val nodes = focusedNodes(card)
                nodes.any { it.tag("character-voice-search") && rect(it) != null } &&
                    nodes.count { rect(it) != null && it.node.config.getOrNull(SemanticsActions.SetText)?.action != null } == 1
            }
        }
        main("change real dialog search") {
            val f = focusedNodes(card).single {
                rect(it) != null && it.node.config.getOrNull(SemanticsActions.SetText)?.action != null
            }
            assertTrue(checkNotNull(f.node.config.getOrNull(SemanticsActions.SetText)?.action)
                .invoke(AnnotatedString(query)))
        }
        await("exact search readback") {
            main("real search state") {
                focusedNodes(card).any { rect(it) != null &&
                    it.node.config.getOrNull(SemanticsProperties.EditableText)?.text == query }
            }
        }
    }

    private fun back() = bounded("actual Back input") {
        val down = SystemClock.uptimeMillis()
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            assertTrue(inst.uiAutomation.injectInputEvent(KeyEvent(down, SystemClock.uptimeMillis(), action,
                KeyEvent.KEYCODE_BACK, 0), true))
        }
    }

    private fun guarded(card: ComponentActivity) = main("actual role Back owner") {
        card.onBackPressedDispatcher.hasEnabledCallbacks()
    }

    private fun awaitCard(card: BookCharacterCardActivity) {
        await("same focused quiet role card") {
            main("card identity") { resumed.get() === card && card.hasWindowFocus() &&
                !card.isFinishing && !card.isDestroyed } &&
                visibleTag(card, "role-profile-voice") && !guarded(card)
        }
    }

    private fun capture(dir: File, name: String) = bounded("fixture screenshot") {
        val bitmap = checkNotNull(inst.uiAutomation.takeScreenshot())
        try {
            val file = File(dir, "$name.png")
            check(!file.exists())
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
    }

    @Test fun actualRoleDraftCancelConfirmStaleAndMissingBookScope() {
        require(ctx.packageName == "io.legado.app.tts.test" && ctx.applicationInfo.uid == android.os.Process.myUid())
        require(InstrumentationRegistry.getArguments().getString("legadoRoleDraftFixture") == "disposable-emulator-only")
        require(Build.VERSION.SDK_INT == 36 && (Build.FINGERPRINT.lowercase().contains("generic") ||
            Build.MODEL.lowercase().contains("sdk")))
        requireOffline()

        val evidence = File(ctx.filesDir, "visual-device-instrumentation/role-voice-draft")
        check(!evidence.exists() && evidence.mkdirs())
        val metrics = File(evidence, "metrics.txt")
        metrics.writeText("sdk=36 scope=SYNTHETIC_ROLE_DRAFT_ONLY engine=MATERIAL_EXPRESSIVE\n")
        val token = UUID.randomUUID().toString()
        val short = token.take(8)
        val book = Book(bookUrl = "role-draft-fixture:$token", name = "Role Draft Book $short", author = "fixture")
        val otherBook = Book(bookUrl = "role-draft-other:$token", name = "Role Draft Other $short", author = "fixture")
        val key = BookIdentity.key(book); val otherKey = BookIdentity.key(otherBook)
        check(key.isNotBlank() && otherKey.isNotBlank() && key != otherKey)
        val dao = appDb.bookCharacterDao; val books = appDb.bookDao; val http = appDb.httpTTSDao
        check(books.getBook(book.bookUrl) == null && books.getBook(otherBook.bookUrl) == null &&
            dao.characters(key).isEmpty() && dao.characters(otherKey).isEmpty() &&
            dao.relations(key).isEmpty() && dao.relations(otherKey).isEmpty())
        val speakerA = "Fixture Tone Alpha"; val speakerB = "Fixture Tone Beta"
        val toneA = "role-fixture-A"; val toneB = "role-fixture-B"
        val groupId = "role-fixture"; val groupName = "Fixture group"
        fun speakers(both: Boolean): String =
            """[{"groupId":"$groupId","groupName":"$groupName","items":[{"speakerName":"$speakerA","toneID":"$toneA"}${if (both) ",{\"speakerName\":\"$speakerB\",\"toneID\":\"$toneB\"}" else ""}]}]"""
        val source = HttpTTS(id = HttpTTS.nextId { http.get(it) != null },
            name = "ROLE-DRAFT-$short", url = "http://127.0.0.1:9/role-draft", speakersJson = speakers(true))
        val routeA = SpeechRoute(engineType = SpeechRoute.ENGINE_HTTP, engineValue = source.id.toString(),
            speakerName = speakerA, toneID = toneA, groupId = groupId, groupName = groupName,
            source = SpeechRoute.SOURCE_MANUAL)
        check(http.get(source.id) == null)
        val created = linkedMapOf<Long, Pair<String, String>>()
        var insertedBook = false; var insertedOther = false; var insertedSource = false
        val prefs = ctx.defaultSharedPreferences
        val savedDesign = prefs.all.filterKeys { it in UiDesignPreferences.keys }
        val oldEink = AppConfig.isEInkMode
        val app = ctx.applicationContext as Application
        val tracker = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityResumed(a: Activity) { resumed.set(a) }
            override fun onActivityPaused(a: Activity) { resumed.compareAndSet(a, null) }
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) { resumed.compareAndSet(a, null) }
        }
        main("register fixture") { app.registerActivityLifecycleCallbacks(tracker) }
        try {
            AppConfig.isEInkMode = false
            UiDesignPreferences.write(ctx, UiDesignPreferences.read(ctx).copy(
                engine = UiDesignEngine.MATERIAL_EXPRESSIVE, glass = false))
            books.insert(book); insertedBook = true
            books.insert(otherBook); insertedOther = true
            http.insertRestoredSource(source); insertedSource = true
            fun seed(bookKey: String, name: String, defaultLocked: Boolean = false): BookCharacter {
                val uuid = BookCharacter.newEntityUuid()
                val id = dao.insertCharacter(BookCharacter(bookUrl = bookKey, name = name, entityUuid = uuid,
                    biography = "Fixture biography", createdAt = 1L, updatedAt = 2L,
                    voiceBindingPolicy = if (defaultLocked) BookCharacter.VOICE_BINDING_MANUAL_DEFAULT
                        else BookCharacter.VOICE_BINDING_LEGACY))
                check(id > 0); created[id] = bookKey to uuid
                return checkNotNull(dao.getCharacter(id))
            }
            val target = seed(key, "Fixture target", true)
            val neighbor = seed(key, "Fixture neighbor")
            val other = seed(otherKey, "Fixture target")
            fun unchangedOthers() {
                assertEquals(neighbor, dao.getCharacter(neighbor.id))
                assertEquals(other, dao.getCharacter(other.id))
                assertEquals(setOf(target.id, neighbor.id), dao.characters(key).map { it.id }.toSet())
                assertEquals(listOf(other), dao.characters(otherKey))
                assertTrue(dao.relations(key).isEmpty() && dao.relations(otherKey).isEmpty())
            }
            fun row() = checkNotNull(dao.getCharacter(target.id))
            val entry = Intent(ctx, BookCharacterCardActivity::class.java)
                .putExtra(BookCharacterManageActivity.EXTRA_BOOK_URL, book.bookUrl)
                .putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_BOOK_KEY, key)
                .putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_ID, target.id)
                .putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_UUID, target.entityUuid)
            ActivityScenario.launch<BookCharacterCardActivity>(entry).use { scenario ->
                lateinit var card: BookCharacterCardActivity
                await("actual resumed card") {
                    val candidate = resumed.get() as? BookCharacterCardActivity
                    if (candidate == null) false else { card = candidate; true }
                }
                awaitCard(card)
                assertEquals(target, row()); unchangedOthers()
                capture(evidence, "role-card-before")

                fun openPicker() {
                    click(card, "role-profile-voice-picker", true)
                    await("actual separately focused draft window") {
                        guarded(card) && main("card loses focus") { !card.hasWindowFocus() } &&
                            pickerControlsVisible(card)
                    }
                    assertTrue(visibleText(card, target.name))
                    assertTrue(visibleText(card, "书籍：${book.name}"))
                    assertTrue(main("empty confirmation disabled") {
                        focusedNodes(card).singleOrNull { it.tag("character-voice-confirm") && rect(it) != null }
                            ?.let { !it.enabled() } == true
                    })
                    setSearch(card, short)
                    click(card, source.name, false, requireTouchTarget = true)
                    await("actual fixture speaker list") {
                        visibleText(card, speakerA)
                    }
                }
                fun choose(name: String, query: String) {
                    setSearch(card, query)
                    click(card, name, false, requireTouchTarget = true)
                    await("visible staged candidate and enabled confirmation") {
                        draftLabel(card, name) && main("staged confirm enabled") {
                            focusedNodes(card).singleOrNull { it.tag("character-voice-confirm") && rect(it) != null }
                                ?.enabled() == true
                        }
                    }
                }
                openPicker(); choose(speakerA, "Alpha")
                assertEquals(target, row()); unchangedOthers()
                capture(evidence, "role-draft-selected")
                click(card, "character-voice-cancel", true)
                await("actual discard alert") { visibleText(card, "放弃音色更改？") }
                assertEquals(target, row())
                capture(evidence, "role-discard-confirm")
                click(card, "继续选择", false)
                await("continue preserves actual candidate") { draftLabel(card, speakerA) }
                assertEquals(target, row()); unchangedOthers()
                back()
                await("speaker Back returns to engine search with draft retained") {
                    visibleText(card, source.name) && draftLabel(card, speakerA)
                }
                assertEquals(target, row())
                back()
                await("engine Back asks before discarding") { visibleText(card, "放弃音色更改？") }
                click(card, "放弃", false)
                awaitCard(card)
                assertEquals(target, row()); unchangedOthers()
                capture(evidence, "role-card-after-cancel")
                metrics.appendText("OPEN_SEARCH_STAGE_CANCEL_BACK_DISCARD_ZERO_WRITES=PASS\n")

                openPicker(); choose(speakerA, "Alpha")
                assertEquals(target, row())
                click(card, "character-voice-confirm", true)
                await("exact committed route") {
                    SpeechRoute.fromJson(row().speechRouteJson) == routeA
                }
                awaitCard(card)
                val committed = row()
                assertTrue(committed.updatedAt > target.updatedAt)
                assertEquals(target.copy(speechRouteJson = routeA.toJson(),
                    voiceBindingPolicy = BookCharacter.VOICE_BINDING_LEGACY, updatedAt = committed.updatedAt), committed)
                unchangedOthers()
                capture(evidence, "role-card-after-confirm")
                metrics.appendText("EXPLICIT_CONFIRM_EXACT_ROLE_ROUTE_POLICY_OTHER_ROLES_UNCHANGED=PASS\n")

                // Real dialog-open proof versus a separate exact fixture row edit.
                // The legitimate local catalog is unchanged; the final role write
                // must reject the stale opening full row in the actual save path.
                openPicker(); choose(speakerB, "Beta")
                assertEquals(committed, row())
                val external = committed.copy(biography = "Fixture independently edited biography",
                    updatedAt = committed.updatedAt + 1L)
                dao.updateCharacter(external)
                assertEquals(external, row())
                click(card, "character-voice-confirm", true)
                awaitCard(card)
                assertEquals(external, row()); unchangedOthers()
                // Require the authoritative reloaded row to be visible before
                // opening another draft, not merely the guard lease release.
                click(card, "role-profile-expand", true)
                await("reloaded exact external biography") { visibleText(card, external.biography) }
                capture(evidence, "role-card-after-stale")
                click(card, "role-profile-expand", true)
                await("reloaded profile collapsed") { !visibleTag(card, "role-profile-details") }
                assertEquals(external, row()); unchangedOthers()
                metrics.appendText("STALE_OPENING_ROLE_REJECTED_ACTUAL_DB_UNCHANGED=PASS\n")

                // A selected draft becomes unavailable before confirmation.
                // The old dialog's local list intentionally remains loaded;
                // the actual save must re-read the local catalog before writing.
                openPicker(); choose(speakerB, "Beta")
                assertEquals(external, row())
                val reduced = source.copy(speakersJson = speakers(false))
                http.update(reduced); assertEquals(reduced, http.get(source.id))
                click(card, "character-voice-confirm", true)
                awaitCard(card)
                assertEquals(external, row()); unchangedOthers()
                capture(evidence, "role-card-after-removed")
                metrics.appendText("REMOVED_LOCAL_VOICE_REJECTED_ACTUAL_DB_UNCHANGED=PASS\n")

                click(card, "role-profile-voice-reset", true)
                await("actual reset confirmation") { visibleText(card, "恢复角色默认音色？") }
                back(); awaitCard(card)
                assertEquals(external, row())
                click(card, "role-profile-voice-reset", true)
                await("actual reset confirmation again") { visibleText(card, "恢复角色默认音色？") }
                click(card, "恢复默认", false)
                await("explicit manual default persisted") {
                    row().voiceBindingPolicy == BookCharacter.VOICE_BINDING_MANUAL_DEFAULT &&
                        row().speechRouteJson.isBlank()
                }
                awaitCard(card)
                val reset = row()
                assertTrue(reset.updatedAt > external.updatedAt)
                assertEquals(external.copy(speechRouteJson = "",
                    voiceBindingPolicy = BookCharacter.VOICE_BINDING_MANUAL_DEFAULT, updatedAt = reset.updatedAt), reset)
                assertFalse(reset.mayAutoAssignVoice()); unchangedOthers()
                capture(evidence, "role-card-after-reset")
                metrics.appendText("DEFAULT_RESET_CANCEL_THEN_EXACT_MANUAL_DEFAULT=PASS\n")

                // Remove only the exact owned saved Book; the actual role row
                // is retained. On a real stop/resume the card must remain
                // view-only, with no voice/reset action and no edit permission.
                val savedBook = checkNotNull(books.getBook(book.bookUrl))
                assertEquals(key, BookIdentity.key(savedBook))
                books.delete(savedBook); insertedBook = false
                assertNull(books.getBook(book.bookUrl)); assertEquals(reset, row())
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                awaitCard(card)
                await("actual missing Book view-only") { visibleTag(card, "role-profile-read-only") }
                assertTrue(visibleText(card, "书籍记录已不存在，角色资料仅供查看。"))
                assertTrue(main("read-only edit disabled and voice actions absent") {
                    val nodes = focusedNodes(card)
                    val editNodes = nodes.filter { it.text("编辑") && rect(it) != null }
                    editNodes.size == 1 && generateSequence(editNodes.single().node) { it.parent }.none {
                        it.config.getOrNull(SemanticsActions.OnClick)?.action != null &&
                            it.config.getOrNull(SemanticsProperties.Disabled) == null
                    } && nodes.none { it.tag("role-profile-voice-picker") || it.tag("role-profile-voice-reset") }
                })
                click(card, "role-profile-expand", true)
                await("retained read-only biography") { visibleText(card, reset.biography) }
                assertEquals(reset, row()); unchangedOthers()
                capture(evidence, "role-card-missing-book")
                metrics.appendText("MISSING_SAVED_BOOK_EXACT_ROLE_READ_ONLY=PASS\n")
                requireOffline()
            }
        } finally {
            main("unregister fixture") {
                resumed.get()?.takeIf { it is BookCharacterCardActivity &&
                    it.intent.getStringExtra(BookCharacterManageActivity.EXTRA_BOOK_URL) == book.bookUrl }?.finish()
                app.unregisterActivityLifecycleCallbacks(tracker)
            }
            try {
                for ((id, identity) in created) {
                    dao.getCharacter(id)?.let { current ->
                        check(current.bookUrl == identity.first && current.entityUuid == identity.second)
                        dao.deleteCharacter(current)
                    }
                    assertNull(dao.getCharacter(id))
                }
                if (insertedSource) {
                    http.get(source.id)?.let {
                        check(it.name == source.name && it.url == source.url)
                        http.delete(it)
                    }
                    assertNull(http.get(source.id))
                }
                fun removeBook(owned: Book) {
                    books.getBook(owned.bookUrl)?.let {
                        check(BookIdentity.key(it) == BookIdentity.key(owned))
                        books.delete(it)
                    }
                    assertNull(books.getBook(owned.bookUrl))
                }
                if (insertedBook) removeBook(book)
                if (insertedOther) removeBook(otherBook)
                assertTrue(dao.characters(key).isEmpty() && dao.characters(otherKey).isEmpty())
            } finally {
                AppConfig.isEInkMode = oldEink
                assertTrue(prefs.edit().also { editor ->
                    UiDesignPreferences.keys.forEach { editor.remove(it) }
                    savedDesign.forEach { (k, v) -> when (v) {
                        is Boolean -> editor.putBoolean(k, v)
                        is String -> editor.putString(k, v)
                        is Int -> editor.putInt(k, v)
                        is Long -> editor.putLong(k, v)
                        is Float -> editor.putFloat(k, v)
                        is Set<*> -> editor.putStringSet(k, v.filterIsInstance<String>().toSet())
                        else -> error("unsupported fixture design preference")
                    } }
                }.commit())
                assertEquals(savedDesign, prefs.all.filterKeys { it in UiDesignPreferences.keys })
            }
        }
        requireOffline()
        metrics.appendText("EXACT_SYNTHETIC_FIXTURE_REMOVED_OFFLINE_NO_ACTIVE_SERVICE=PASS\n")
    }

    /** One private loopback listener; no remote service, credentials or real audio content. */
    private class AuditionLoopback(private val path: String, private val tone: String) : java.io.Closeable {
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val connections = java.util.concurrent.atomic.AtomicInteger()
        val held = java.util.concurrent.CountDownLatch(1)
        val releaseHeld = java.util.concurrent.CountDownLatch(1)
        private val closed = java.util.concurrent.atomic.AtomicBoolean()
        private val failure = AtomicReference<Throwable?>()
        private val server = java.net.ServerSocket(0, 2,
            java.net.InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        val port get() = server.localPort
        private val wav = java.nio.ByteBuffer.allocate(44 + 16_000 * 2 * 16)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII)); putInt(capacity() - 8)
                put("WAVEfmt ".toByteArray(Charsets.US_ASCII)); putInt(16)
                putShort(1); putShort(1); putInt(16_000); putInt(32_000); putShort(2); putShort(16)
                put("data".toByteArray(Charsets.US_ASCII)); putInt(capacity() - 44)
            }.array()
        private val worker = Thread({
            try {
                while (!closed.get()) {
                    val socket = try { server.accept() } catch (e: java.net.SocketException) {
                        if (closed.get()) break else throw e
                    }
                    socket.use { peer ->
                        check(connections.incrementAndGet() in 1..4)
                        peer.soTimeout = 3_000
                        check(peer.inetAddress.isLoopbackAddress)
                        val input = peer.getInputStream()
                        val header = java.io.ByteArrayOutputStream()
                        var tail = 0
                        while (tail != 0x0d0a0d0a) {
                            val b = input.read()
                            check(b >= 0 && header.size() < 8192)
                            header.write(b); tail = (tail shl 8) or b
                        }
                        val lines = String(header.toByteArray(), Charsets.US_ASCII).split("\r\n")
                        check(lines.first() == "GET $path?voice=$tone HTTP/1.1")
                        check(lines.none { line -> listOf("Authorization:", "Cookie:", "Proxy-Authorization:")
                            .any { line.startsWith(it, ignoreCase = true) } })
                        val n = requests.incrementAndGet()
                        check(n in 1..4)
                        if (n == 3) {
                            held.countDown()
                            check(releaseHeld.await(12, TimeUnit.SECONDS))
                        }
                        try {
                            val output = peer.getOutputStream()
                            output.write(("HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\n" +
                                "Content-Length: ${wav.size}\r\nConnection: close\r\n\r\n")
                                .toByteArray(Charsets.US_ASCII))
                            output.write(wav); output.flush()
                        } catch (e: java.io.IOException) {
                            // The explicitly disposed third request may have been cancelled.
                            if (n != 3) throw e
                        }
                    }
                }
            } catch (t: Throwable) { if (!closed.get()) failure.set(t) }
        }, "role-audition-loopback").apply { isDaemon = true; start() }

        fun assertHealthy() { check(failure.get() == null) { "synthetic loopback protocol failure" } }

        override fun close() {
            closed.set(true)
            releaseHeld.countDown()
            server.close()
            worker.join(3_000)
            check(!worker.isAlive)
            assertHealthy()
        }
    }

    @Test fun actualRoleAuditionExplicitLoopbackStopDisposeAndPreemptHook() {
        require(ctx.packageName == "io.legado.app.tts.test" && ctx.applicationInfo.uid == android.os.Process.myUid())
        require(InstrumentationRegistry.getArguments().getString("legadoRoleAuditionFixture") == "disposable-emulator-only")
        require(Build.VERSION.SDK_INT == 36 && (Build.FINGERPRINT.lowercase().contains("generic") ||
            Build.MODEL.lowercase().contains("sdk")))
        requireOffline()
        val evidence = File(ctx.filesDir, "visual-device-instrumentation/role-voice-audition")
        check(!evidence.exists() && evidence.mkdirs())
        val metrics = File(evidence, "metrics.txt")
        metrics.writeText("sdk=36 scope=SYNTHETIC_ROLE_AUDITION_LOOPBACK_ONLY service_start=NOT_EVALUATED\n")
        val token = UUID.randomUUID().toString()
        val short = token.take(8)
        val book = Book(bookUrl = "role-audition-fixture:$token", name = "Role Audition Book $short", author = "fixture")
        val key = BookIdentity.key(book)
        val dao = appDb.bookCharacterDao; val books = appDb.bookDao; val http = appDb.httpTTSDao
        check(key.isNotBlank() && books.getBook(book.bookUrl) == null &&
            dao.characters(key).isEmpty() && dao.relations(key).isEmpty())
        val tone = "role-audition-alpha"
        val speaker = "Fixture Audition Alpha"
        val groupId = "role-audition-fixture"
        val groupName = "Fixture audition group"
        val path = "/role-audition-$token"
        val cacheBefore = ctx.cacheDir.listFiles().orEmpty().filter {
            it.name.startsWith("legado-role-audition-")
        }.map { it.name }.toSet()
        check(cacheBefore.isEmpty())
        fun idle(): Boolean {
            val marker = Any()
            return main("exact audition reservation idle") {
                if (!io.legado.app.ui.book.read.config.VoiceSamplePlayer.reserveRoleAudition(marker)) false
                else {
                    io.legado.app.ui.book.read.config.VoiceSamplePlayer.releaseRoleAudition(marker); true
                }
            }
        }
        fun cleanIdle() {
            await("audition cleanup") {
                idle() && ctx.cacheDir.listFiles().orEmpty().none { it.name.startsWith("legado-role-audition-") }
            }
        }
        check(idle())
        fun starts(): Long = main("actual role player admission counter") {
            io.legado.app.ui.book.read.config.RoleVoiceAudition.playerStartCountForTest()
        }
        val baselineStarts = starts()
        val actualRequests = AuditionLoopback(path, tone).use { loop ->
            check(loop.port in 1024..65535)
            val source = HttpTTS(id = HttpTTS.nextId { http.get(it) != null },
                name = "ROLE-AUDITION-$short",
                url = "http://127.0.0.1:${loop.port}$path?voice={{currentToneID}}", contentType = "audio/wav",
                speakersJson = """[{"groupId":"$groupId","groupName":"$groupName","items":[{"speakerName":"$speaker","toneID":"$tone"}]}]""")
            val route = SpeechRoute(engineType = SpeechRoute.ENGINE_HTTP, engineValue = source.id.toString(),
                speakerName = speaker, toneID = tone, groupId = groupId, groupName = groupName,
                source = SpeechRoute.SOURCE_MANUAL)
            val auditionTag = "character-voice-audition:http:${source.id}:$groupId:$tone"
            val identity = BookCharacter.newEntityUuid()
            var id = 0L
            var insertedBook = false; var insertedSource = false
            val prefs = ctx.defaultSharedPreferences
            val savedDesign = prefs.all.filterKeys { it in UiDesignPreferences.keys }
            val oldEink = AppConfig.isEInkMode
            val app = ctx.applicationContext as Application
            val tracker = object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(a: Activity, b: Bundle?) {}
                override fun onActivityStarted(a: Activity) {}
                override fun onActivityResumed(a: Activity) { resumed.set(a) }
                override fun onActivityPaused(a: Activity) { resumed.compareAndSet(a, null) }
                override fun onActivityStopped(a: Activity) {}
                override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
                override fun onActivityDestroyed(a: Activity) { resumed.compareAndSet(a, null) }
            }
            main("register audition fixture") { app.registerActivityLifecycleCallbacks(tracker) }
            try {
                AppConfig.isEInkMode = false
                UiDesignPreferences.write(ctx, UiDesignPreferences.read(ctx).copy(
                    engine = UiDesignEngine.MATERIAL_EXPRESSIVE, glass = false))
                books.insert(book); insertedBook = true
                check(http.get(source.id) == null)
                http.insertRestoredSource(source); insertedSource = true
                id = dao.insertCharacter(BookCharacter(bookUrl = key, name = "Fixture audition role",
                    entityUuid = identity, biography = "Owned audition fixture", createdAt = 1L, updatedAt = 2L,
                    voiceBindingPolicy = BookCharacter.VOICE_BINDING_MANUAL_DEFAULT))
                val role = checkNotNull(dao.getCharacter(id))
                fun unchanged() {
                    assertEquals(role, dao.getCharacter(id)); assertEquals(listOf(role), dao.characters(key))
                    assertTrue(dao.relations(key).isEmpty())
                    assertEquals(source, http.get(source.id))
                    assertNull(io.legado.app.help.readaloud.speech.TtsEngineMetadataStore.probeRecordFor(source))
                    assertFalse(io.legado.app.help.readaloud.speech.TtsEngineMetadataStore.isHttpArchived(source.id))
                }
                // Broken initial UI callback must release its actual reservation without a wire request.
                var callback = 0
                main("throwing synthetic audition callback") {
                    io.legado.app.ui.book.read.config.RoleVoiceAudition.toggle(ctx, Any(), route) { _, _ ->
                        callback++; error("synthetic UI owner already gone")
                    }
                }
                assertEquals(1, callback); cleanIdle(); assertEquals(0, loop.requests.get())
                var preemptCallbacks = 0
                main("reentrant preempt with throwing terminal UI callback") {
                    io.legado.app.ui.book.read.config.RoleVoiceAudition.toggle(ctx, Any(), route) { _, busy ->
                        preemptCallbacks++
                        if (busy) io.legado.app.ui.book.read.config.RoleVoiceAudition.onReadingServiceStarting()
                        else error("synthetic disappearing UI on preempt")
                    }
                }
                assertEquals(2, preemptCallbacks); cleanIdle(); assertEquals(0, loop.requests.get())
                assertEquals(baselineStarts, starts())
                unchanged()
                val entry = Intent(ctx, BookCharacterCardActivity::class.java)
                    .putExtra(BookCharacterManageActivity.EXTRA_BOOK_URL, book.bookUrl)
                    .putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_BOOK_KEY, key)
                    .putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_ID, role.id)
                    .putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_UUID, role.entityUuid)
                ActivityScenario.launch<BookCharacterCardActivity>(entry).use {
                    lateinit var card: BookCharacterCardActivity
                    await("actual resumed audition card") {
                        val a = resumed.get() as? BookCharacterCardActivity
                        if (a == null) false else { card = a; true }
                    }
                    awaitCard(card)
                    fun openPicker() {
                        click(card, "role-profile-voice-picker", true)
                        await("actual role audition window") { guarded(card) && pickerControlsVisible(card) }
                        setSearch(card, short)
                        click(card, source.name, false, requireTouchTarget = true)
                        await("actual exact audition speaker") { visibleText(card, speaker) }
                        setSearch(card, "Alpha")
                        await("actual independent audition button") { visibleTag(card, auditionTag) }
                    }
                    fun awaitPlaying(n: Int) {
                        await("actual local WAV playback $n") {
                            loop.assertHealthy()
                            loop.requests.get() == n && visibleText(card, "正在试听") &&
                                visibleText(card, "停止试听")
                        }
                    }
                    openPicker()
                    click(card, speaker, false, requireTouchTarget = true)
                    await("staged role draft not persisted") { draftLabel(card, speaker) }
                    assertEquals(0, loop.requests.get()); assertEquals(baselineStarts, starts()); unchanged()
                    metrics.appendText("OPEN_SEARCH_DRAFT_AND_THROWING_OWNER_ZERO_REQUESTS=PASS\n")
                    click(card, auditionTag, true)
                    awaitPlaying(1); assertEquals(baselineStarts + 1, starts()); capture(evidence, "role-audition-playing")
                    click(card, auditionTag, true)
                    await("actual owner stop") { visibleText(card, "试听已停止") }
                    cleanIdle(); assertEquals(1, loop.requests.get()); assertEquals(baselineStarts + 1, starts()); unchanged()
                    capture(evidence, "role-audition-stopped")
                    metrics.appendText("EXPLICIT_TAP_ACTUAL_WAV_ONE_REQUEST_OWNER_STOP_TEMP_REMOVED=PASS\n")

                    click(card, auditionTag, true)
                    awaitPlaying(2)
                    assertEquals(baselineStarts + 2, starts())
                    main("foreign owner cannot stop actual audition") {
                        io.legado.app.ui.book.read.config.RoleVoiceAudition.stop(Any())
                    }
                    assertTrue(visibleText(card, "正在试听"))
                    assertEquals(2, loop.requests.get())
                    main("production service-start hook only; no actual service") {
                        io.legado.app.ui.book.read.config.RoleVoiceAudition.onReadingServiceStarting()
                    }
                    await("actual role-only preempt message") { visibleText(card, "请先结束朗读/播放后试听") }
                    cleanIdle(); assertEquals(2, loop.requests.get()); assertEquals(baselineStarts + 2, starts()); unchanged()
                    capture(evidence, "role-audition-preempt")
                    metrics.appendText("FOREIGN_OWNER_NO_STOP_DIRECT_SERVICE_HOOK_STOP_NO_SERVICE_START=PASS\n")

                    click(card, auditionTag, true)
                    assertTrue(loop.held.await(10, TimeUnit.SECONDS))
                    assertEquals(3, loop.requests.get())
                    click(card, "character-voice-cancel", true)
                    await("actual discard alert while synth held") { visibleText(card, "放弃音色更改？") }
                    click(card, "放弃", false)
                    awaitCard(card)
                    loop.releaseHeld.countDown()
                    cleanIdle(); assertEquals(3, loop.requests.get()); assertEquals(baselineStarts + 2, starts()); unchanged()
                    capture(evidence, "role-audition-disposed")
                    metrics.appendText("DISPOSE_HELD_REQUEST_LATE_RESPONSE_NO_NEW_PLAYER_CREATION_OR_REQUEST=PASS\n")

                    openPicker()
                    assertEquals(3, loop.requests.get())
                    click(card, auditionTag, true)
                    awaitPlaying(4)
                    assertEquals(baselineStarts + 3, starts())
                    capture(evidence, "role-audition-reopened")
                    click(card, auditionTag, true)
                    cleanIdle()
                    click(card, "character-voice-cancel", true)
                    awaitCard(card); unchanged()
                    requireOffline()
                    assertEquals(4, loop.requests.get()); assertEquals(baselineStarts + 3, starts()); loop.assertHealthy()
                    metrics.appendText("FRESH_OWNER_ACTUAL_WAV_EXACT_FOUR_TOTAL_REQUESTS_NO_ROLE_OR_PROBE_WRITES=PASS\n")
                }
            } finally {
                loop.releaseHeld.countDown()
                try {
                    main("finish exact audition fixture") {
                        resumed.get()?.takeIf { it is BookCharacterCardActivity &&
                            it.intent.getStringExtra(BookCharacterManageActivity.EXTRA_BOOK_URL) == book.bookUrl }?.finish()
                        app.unregisterActivityLifecycleCallbacks(tracker)
                    }
                    cleanIdle()
                } finally {
                    try {
                        if (id > 0) dao.getCharacter(id)?.let {
                            check(it.bookUrl == key && it.entityUuid == identity); dao.deleteCharacter(it)
                        }
                        if (id > 0) assertNull(dao.getCharacter(id))
                        if (insertedSource) {
                            http.get(source.id)?.let { check(it == source); http.delete(it) }
                            assertNull(http.get(source.id))
                        }
                        if (insertedBook) {
                            books.getBook(book.bookUrl)?.let { check(BookIdentity.key(it) == key); books.delete(it) }
                            assertNull(books.getBook(book.bookUrl))
                        }
                        assertTrue(dao.characters(key).isEmpty() && dao.relations(key).isEmpty())
                    } finally {
                        AppConfig.isEInkMode = oldEink
                        assertTrue(prefs.edit().also { editor ->
                            UiDesignPreferences.keys.forEach { editor.remove(it) }
                            savedDesign.forEach { (k, v) -> when (v) {
                                is Boolean -> editor.putBoolean(k, v)
                                is String -> editor.putString(k, v)
                                is Int -> editor.putInt(k, v)
                                is Long -> editor.putLong(k, v)
                                is Float -> editor.putFloat(k, v)
                                is Set<*> -> editor.putStringSet(k, v.filterIsInstance<String>().toSet())
                                else -> error("unsupported fixture design preference")
                            } }
                        }.commit())
                        assertEquals(savedDesign, prefs.all.filterKeys { it in UiDesignPreferences.keys })
                    }
                }
            }
            loop.requests to loop.connections
        }
        requireOffline()
        cleanIdle()
        assertEquals(4, actualRequests.first.get())
        assertEquals(4, actualRequests.second.get())
        assertEquals(baselineStarts + 3, starts())
        metrics.appendText("EXACT_FIXTURE_REMOVED_OFFLINE_NO_SERVICE_TEMP_FILES=PASS\n")
    }
}
