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
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.view.Choreographer
import android.provider.Settings
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.activity.ComponentActivity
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
import io.legado.app.help.config.AppConfig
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

/** Actual outer role edit only; synthetic offline disposable emulator. */
@RunWith(AndroidJUnit4::class)
class CharacterEditBackDeviceTest {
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
            throw AssertionError("ROLE_EDIT main deadline: $label", e)
        }
    }

    private fun <T> bounded(label: String, block: () -> T): T {
        val task = FutureTask(Callable { block() })
        Thread(task, "role-edit-bounded").apply { isDaemon = true; start() }
        try { return task.get(8, TimeUnit.SECONDS) }
        catch (e: ExecutionException) { throw (e.cause ?: e) }
        catch (e: TimeoutException) { task.cancel(true); throw AssertionError("ROLE_EDIT deadline: $label", e) }
    }

    private fun await(label: String, predicate: () -> Boolean) {
        val stop = SystemClock.uptimeMillis() + 15_000L
        while (SystemClock.uptimeMillis() < stop) {
            if (predicate()) return
            SystemClock.sleep(80)
        }
        fail("ROLE_EDIT actual state missing: $label")
    }

    private fun requireOffline() {
        val pipes = inst.uiAutomation.executeShellCommandRw("/system/bin/sh")
        try {
            assertTrue(bounded("offline") {
                val script = "set -eu\n" +
                    "test \"\$(settings get global airplane_mode_on)\" = 1\n" +
                    "test -z \"\$(ip -4 route show default)\"\n" +
                    "test -z \"\$(ip -6 route show default)\"\n" +
                    "printf 'ROLE_EDIT_OFFLINE_OK\\n'\n"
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
                    n < bytes.size && String(bytes, 0, n, Charsets.UTF_8) == "ROLE_EDIT_OFFLINE_OK\n"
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
    private fun focusedNodes(card: Activity): List<NodeRef> {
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

    private fun visibleTag(card: Activity, value: String) = main("visible tag $value") {
        focusedNodes(card).any { it.tag(value) && rect(it) != null }
    }
    private fun visibleText(card: Activity, value: String) = main("visible fixture text") {
        focusedNodes(card).any { it.text(value) && rect(it) != null }
    }
    private fun click(card: Activity, label: String, isTag: Boolean,
                      requireTouchTarget: Boolean = isTag, matchDescription: Boolean = false) {
        data class ClickTarget(val top: View, val token: android.os.IBinder,
                               val owner: ViewRootForTest, val nodeId: Int, val point: VisibleRect)
        fun currentTarget(): ClickTarget? = main("real click target and focused window identity") {
            val hits = focusedNodes(card).filter {
                (if (isTag) it.tag(label) else if (matchDescription)
                    it.node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains(label)
                else it.text(label)) && rect(it) != null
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

    private fun guarded(card: ComponentActivity) = main("actual role Back owner") {
        card.onBackPressedDispatcher.hasEnabledCallbacks()
    }

    private fun capture(dir: File, name: String) = bounded("fixture screenshot") {
        val bitmap = checkNotNull(inst.uiAutomation.takeScreenshot())
        try {
            val file = File(dir, "$name.png")
            check(!file.exists())
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
    }


    private fun requireFixture() {
        require(ctx.packageName == "io.legado.app.tts.test" && ctx.applicationInfo.uid == android.os.Process.myUid())
        require(InstrumentationRegistry.getArguments().getString("legadoRoleEditFixture") == "disposable-emulator-only")
        require(Build.VERSION.SDK_INT == 36 && (Build.FINGERPRINT.lowercase().contains("generic") ||
            Build.MODEL.lowercase().contains("sdk")))
        require(Settings.Secure.getInt(ctx.contentResolver, "navigation_mode", -1) == 2)
        require(android.animation.ValueAnimator.areAnimatorsEnabled())
        requireOffline()
    }

    private fun <T : Activity> page(type: Class<T>): T {
        var found: T? = null
        await("actual resumed focused " + type.simpleName) {
            found = main("exact owned page") {
                resumed.get()?.takeIf { type.isInstance(it) && it.hasWindowFocus() &&
                    !it.isFinishing && !it.isDestroyed }?.let(type::cast)
            }
            found != null
        }
        return checkNotNull(found)
    }

    private fun nextFrame() {
        val latch = CountDownLatch(1)
        val callback = Choreographer.FrameCallback { latch.countDown() }
        main("register actual frame") { Choreographer.getInstance().postFrameCallback(callback) }
        if (!latch.await(3, TimeUnit.SECONDS)) {
            main("remove timed-out frame") { Choreographer.getInstance().removeFrameCallback(callback) }
            error("ROLE_EDIT frame deadline")
        }
    }

    private data class EditorState(
        val sameChild: Boolean, val focusedWindow: Boolean, val fieldFocused: Boolean,
        val field: VisibleRect?, val imeVisible: Int, val imeBottom: Int,
        val width: Int, val height: Int, val safeTop: Int, val safeBottom: Int,
        val leftGesture: Int, val backOwned: Boolean, val saveVisible: Boolean
    )

    private fun editor(child: BookCharacterEditActivity, parentTask: Int, expectedName: String): EditorState =
        main("same owned editor, exact fixture field") {
            val same = resumed.get() === child && !child.isFinishing && !child.isDestroyed &&
                child.taskId == parentTask && !child.isTaskRoot
            val focus = same && child.hasWindowFocus()
            val refs = if (focus) focusedNodes(child) else emptyList()
            val field = refs.singleOrNull { ref ->
                rect(ref) != null && ref.node.config.getOrNull(SemanticsProperties.EditableText)?.text == expectedName &&
                    ref.node.config.getOrNull(SemanticsActions.SetText)?.action != null
            }
            val place = field?.let(::rect)
            val insets = ViewCompat.getRootWindowInsets(child.window.decorView)
            val visible = when (insets?.isVisible(WindowInsetsCompat.Type.ime())) {
                true -> 1; false -> 0; null -> -1
            }
            val bottom = insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: -1
            val system = insets?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val display = child.windowManager.currentWindowMetrics.bounds
            val valid = display.left == 0 && display.top == 0 && display.height() > display.width()
            // Actual gesture lane below the editable field and above the
            // current keyboard/system bars, not a fixed y percentage.
            val safeTop = if (valid && system != null && place != null)
                maxOf(system.top, kotlin.math.ceil(place.bottom).toInt()) else -1
            val safeBottom = if (valid && system != null && bottom >= 0)
                display.bottom - maxOf(system.bottom, bottom) else -1
            EditorState(same, focus, field?.node?.config?.getOrNull(SemanticsProperties.Focused) == true,
                place, visible, bottom, if (valid) display.width() else -1,
                if (valid) display.height() else -1, safeTop, safeBottom,
                insets?.getInsets(WindowInsetsCompat.Type.systemGestures())?.left ?: -1,
                same && child.onBackPressedDispatcher.hasEnabledCallbacks(),
                refs.any { it.text("保存") && rect(it) != null && generateSequence(it.node) { n -> n.parent }.any { n ->
                    n.config.getOrNull(SemanticsActions.OnClick)?.action != null &&
                        n.config.getOrNull(SemanticsProperties.Disabled) == null
                } })
        }

    private fun stableEditor(child: BookCharacterEditActivity, parentTask: Int, expectedName: String,
                             label: String, predicate: (EditorState) -> Boolean): EditorState {
        val end = SystemClock.uptimeMillis() + 15_000L
        var previous: EditorState? = null
        var count = 0
        while (SystemClock.uptimeMillis() < end) {
            nextFrame()
            val now = editor(child, parentTask, expectedName)
            val valid = now.sameChild && now.focusedWindow && now.field != null && now.saveVisible && predicate(now)
            count = if (valid && now == previous) count + 1 else if (valid) 1 else 0
            previous = now
            if (count >= 3) return now
            SystemClock.sleep(60)
        }
        error("ROLE_EDIT unstable actual $label: $previous")
    }

    private fun quietEditor(child: BookCharacterEditActivity, parentTask: Int, name: String): EditorState =
        stableEditor(child, parentTask, name, "clean root") {
            it.imeVisible == 0 && it.imeBottom == 0 && !it.backOwned
        }

    private fun tapField(child: BookCharacterEditActivity, parentTask: Int, name: String, before: EditorState) {
        val place = checkNotNull(before.field)
        assertEquals(before, editor(child, parentTask, name))
        bounded("actual field pointer") {
            val down = SystemClock.uptimeMillis()
            fun send(action: Int): Boolean {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    place.centerX, place.centerY, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                return try { inst.uiAutomation.injectInputEvent(event, true) } finally { event.recycle() }
            }
            assertTrue(send(MotionEvent.ACTION_DOWN))
            var released = false
            try { SystemClock.sleep(40); assertTrue(send(MotionEvent.ACTION_UP)); released = true }
            finally { if (!released) send(MotionEvent.ACTION_CANCEL) }
        }
    }

    private fun editName(child: BookCharacterEditActivity, parentTask: Int, original: String, changed: String): EditorState {
        val start = quietEditor(child,parentTask,original)
        tapField(child,parentTask,original,start)
        stableEditor(child,parentTask,original,"focus and actual visible IME") {
            it.fieldFocused && it.imeVisible == 1 && it.imeBottom > 0
        }
        main("exact actual focused outer edit field") {
            val ref = focusedNodes(child).single {
                rect(it) != null &&
                it.node.config.getOrNull(SemanticsProperties.EditableText)?.text == original &&
                it.node.config.getOrNull(SemanticsProperties.Focused) == true &&
                it.node.config.getOrNull(SemanticsActions.SetText)?.action != null
            }
            // User-entered synthetic name through the actual editable control;
            // Back, save, discard and cancel are physical pointers only.
            assertTrue(checkNotNull(ref.node.config.getOrNull(SemanticsActions.SetText)?.action)
                .invoke(AnnotatedString(changed)))
        }
        return stableEditor(child,parentTask,changed,"actual dirty name and IME") {
            it.fieldFocused && it.imeVisible == 1 && it.imeBottom > 0 && it.backOwned
        }
    }

    private fun dump(dir: File, phase: String, suffix: String, command: String, limit: Int) =
        bounded("typed $suffix $phase") {
            val path = File(dir,"$phase-$suffix.pb")
            check(!path.exists())
            ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(command)).use { input ->
                path.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var count = 0
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        count += n
                        check(count <= limit)
                        output.write(buffer,0,n)
                    }
                    check(count > 0)
                }
            }
        }

    private fun snapshot(dir: File, phase: String, window: Boolean = false, ime: Boolean = false) {
        capture(dir,phase)
        if (window) dump(dir,phase,"window","dumpsys window --proto",16 * 1024 * 1024)
        if (ime) dump(dir,phase,"ime","dumpsys input_method --proto",1024 * 1024)
    }

    private data class GesturePlan(val width: Int, val height: Int, val safeTop: Int, val safeBottom: Int,
        val imeBottom: Int, val edge: Int, val x: Int, val y: Int, val endX: Int)

    private fun plan(state: EditorState): GesturePlan {
        check(state.sameChild && state.focusedWindow && state.field != null && state.width > 0 &&
            state.height > state.width && state.safeTop >= 0 && state.safeBottom > state.safeTop &&
            state.imeBottom >= 0 && state.leftGesture > 1)
        val y = state.safeTop + (state.safeBottom - state.safeTop) / 2
        val endX = state.width * 4 / 5
        check(y > state.safeTop && y < state.safeBottom && endX > state.leftGesture)
        return GesturePlan(state.width,state.height,state.safeTop,state.safeBottom,
            state.imeBottom,state.leftGesture,1,y,endX)
    }

    /** Global physical edge Back. A reverse is a real reverse movement
     * followed by CANCEL; completing uses UP only. No key Back or direct callback. */
    private fun gesture(label: String, state: EditorState, receipt: File, cancel: Boolean = false,
                        reverseHeld: (() -> Unit)? = null, held: () -> Unit = {}) {
        val p = plan(state)
        val downTime = SystemClock.uptimeMillis()
        var x = p.x
        var down = 0; var forwards = 0; var reverse = 0; var up = 0; var cancelled = 0
        fun send(action: Int) {
            assertTrue("ROLE_EDIT physical input rejected", bounded("physical global edge") {
                val event = MotionEvent.obtain(downTime,SystemClock.uptimeMillis(),action,x.toFloat(),p.y.toFloat(),0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { inst.uiAutomation.injectInputEvent(event,true) } finally { event.recycle() }
            })
        }
        send(MotionEvent.ACTION_DOWN); down++
        try {
            repeat(10) { i ->
                SystemClock.sleep(32); x = p.x + (p.endX-p.x)*(i+1)/10
                send(MotionEvent.ACTION_MOVE); forwards++
            }
            SystemClock.sleep(220); held()
            if (cancel) {
                repeat(10) { i ->
                    SystemClock.sleep(32); x = p.endX-(p.endX-p.x)*(i+1)/10
                    send(MotionEvent.ACTION_MOVE); reverse++
                }
                SystemClock.sleep(160); reverseHeld?.invoke()
                send(MotionEvent.ACTION_CANCEL); cancelled++
            } else {
                send(MotionEvent.ACTION_UP); up++
            }
        } finally {
            if (up == 0 && cancelled == 0) runCatching { send(MotionEvent.ACTION_CANCEL) }
        }
        receipt.appendText(listOf(label,p.width,p.height,p.safeTop,p.safeBottom,p.imeBottom,p.edge,
            p.x,p.y,p.endX,down,forwards,reverse,up,cancelled).joinToString("\t")+"\n")
        assertEquals(if (cancel) listOf(1,10,10,0,1) else listOf(1,10,0,1,0),
            listOf(down,forwards,reverse,up,cancelled))
    }

    private fun stateReceipt(file: File, phase: String, state: EditorState, nameKind: String, stable: Boolean) {
        fun bit(b: Boolean) = if (b) 1 else 0
        file.appendText(listOf(phase,SystemClock.uptimeMillis(),bit(state.sameChild),bit(state.focusedWindow),
            bit(state.fieldFocused),nameKind,state.imeVisible,state.imeBottom,bit(state.backOwned),
            bit(state.saveVisible),if (stable) 3 else 0).joinToString("\t")+"\n")
    }

    private data class Fixture(
        val book: Book, val otherBook: Book, val key: String, val otherKey: String,
        val target: BookCharacter, val neighbor: BookCharacter, val other: BookCharacter,
        val card: BookCharacterCardActivity, val task: Int, val dir: File,
        val metrics: File, val gestures: File, val states: File
    ) {
        fun row(): BookCharacter = checkNotNull(appDb.bookCharacterDao.getCharacter(target.id))
        fun unchangedOthers() {
            val dao = appDb.bookCharacterDao
            assertEquals(neighbor,dao.getCharacter(neighbor.id))
            assertEquals(other,dao.getCharacter(other.id))
            assertEquals(setOf(target.id,neighbor.id),dao.characters(key).map { it.id }.toSet())
            assertEquals(listOf(other),dao.characters(otherKey))
            assertTrue(dao.relations(key).isEmpty() && dao.relations(otherKey).isEmpty())
            assertFalse(BaseReadAloudService.isRun); assertFalse(AudioPlayService.isRun)
        }
        fun unchanged() { assertEquals(target,row()); unchangedOthers() }
    }

    private fun awaitCard(f: Fixture, expected: String) {
        assertSame(f.card,page(BookCharacterCardActivity::class.java))
        var previous: Pair<VisibleRect,VisibleRect>? = null
        var stable = 0
        await("actual same settled profile parent, authoritative fixture name") {
            nextFrame()
            val current = main("same owned parent placement") {
                if (resumed.get() !== f.card || !f.card.hasWindowFocus() ||
                    f.card.isFinishing || f.card.isDestroyed ||
                    f.card.onBackPressedDispatcher.hasEnabledCallbacks()) return@main null
                val nodes=focusedNodes(f.card)
                val name=nodes.firstOrNull { it.text(expected) && rect(it)!=null }?.let(::rect)
                val voice=nodes.singleOrNull { it.tag("role-profile-voice") && rect(it)!=null }?.let(::rect)
                if (name!=null && voice!=null) name to voice else null
            }
            stable = if (current!=null && current==previous) stable+1 else if (current!=null) 1 else 0
            previous=current
            stable>=3
        }
    }

    private fun openEdit(f: Fixture, name: String): BookCharacterEditActivity {
        awaitCard(f,name)
        click(f.card,"编辑",false)
        return page(BookCharacterEditActivity::class.java).also { child ->
            assertEquals(f.task,child.taskId); assertFalse(child.isTaskRoot)
            quietEditor(child,f.task,name)
        }
    }

    private fun withFixture(scope: String, block: (Fixture) -> Unit) {
        requireFixture()
        val dir = File(ctx.filesDir,"visual-device-instrumentation/$scope")
        check(!dir.exists() && dir.mkdirs())
        val metrics = File(dir,"metrics.txt")
        metrics.writeText("sdk=36 scope=$scope parent=ACTUAL_ROLE_CARD source=GLOBAL_TOUCHSCREEN\n")
        val gestures = File(dir,"gestures.tsv")
        gestures.writeText("gesture\twidth\theight\tsafeTop\tsafeBottom\timeBottom\tleftGesture\tx\ty\tendX\tdown\tforwards\treverse\tup\tcancel\n")
        val states = File(dir,"states.tsv")
        states.writeText("phase\tuptimeMs\tsameChild\twindowFocus\tfieldFocus\tnameKind\timeVisible\timeBottom\tbackOwned\tsaveVisible\tstableFrames\n")
        val token = UUID.randomUUID().toString()
        val book = Book(bookUrl="role-edit-fixture:$token",name="Role Edit Book ${token.take(8)}",author="fixture")
        val otherBook = Book(bookUrl="role-edit-other:$token",name="Role Edit Other ${token.take(8)}",author="fixture")
        val key = BookIdentity.key(book); val otherKey = BookIdentity.key(otherBook)
        check(key.isNotBlank() && otherKey.isNotBlank() && key != otherKey)
        val dao = appDb.bookCharacterDao; val books = appDb.bookDao
        check(books.getBook(book.bookUrl)==null && books.getBook(otherBook.bookUrl)==null &&
            dao.characters(key).isEmpty() && dao.characters(otherKey).isEmpty() &&
            dao.relations(key).isEmpty() && dao.relations(otherKey).isEmpty())
        val created = linkedMapOf<Long,Pair<String,String>>()
        var insertedBook = false; var insertedOther = false
        val prefs = ctx.defaultSharedPreferences
        val savedDesign = prefs.all.filterKeys { it in UiDesignPreferences.keys }
        val oldEink = AppConfig.isEInkMode
        val app = ctx.applicationContext as Application
        val tracker = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a: Activity,b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityResumed(a: Activity) { resumed.set(a) }
            override fun onActivityPaused(a: Activity) { resumed.compareAndSet(a,null) }
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity,b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) { resumed.compareAndSet(a,null) }
        }
        main("register fixture") { app.registerActivityLifecycleCallbacks(tracker) }
        try {
            AppConfig.isEInkMode=false
            UiDesignPreferences.write(ctx,UiDesignPreferences.read(ctx).copy(
                engine=UiDesignEngine.MATERIAL_EXPRESSIVE,glass=false))
            books.insert(book); insertedBook=true
            books.insert(otherBook); insertedOther=true
            fun seed(bookKey: String,name: String,order: Int): BookCharacter {
                val uuid = BookCharacter.newEntityUuid()
                val id = dao.insertCharacter(BookCharacter(bookUrl=bookKey,name=name,entityUuid=uuid,
                    biography="Original fixture biography",sortOrder=order,createdAt=1L,updatedAt=2L,
                    voiceBindingPolicy=BookCharacter.VOICE_BINDING_MANUAL_DEFAULT))
                check(id>0); created[id]=bookKey to uuid
                return checkNotNull(dao.getCharacter(id))
            }
            val target=seed(key,"Fixture edit target",4)
            val neighbor=seed(key,"Fixture edit neighbor",5)
            val other=seed(otherKey,"Fixture edit target",4)
            val entry=Intent(ctx,BookCharacterCardActivity::class.java)
                .putExtra(BookCharacterManageActivity.EXTRA_BOOK_URL,book.bookUrl)
                .putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_BOOK_KEY,key)
                .putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_ID,target.id)
                .putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_UUID,target.entityUuid)
            ActivityScenario.launch<BookCharacterCardActivity>(entry).use {
                val card=page(BookCharacterCardActivity::class.java)
                val f=Fixture(book,otherBook,key,otherKey,target,neighbor,other,card,card.taskId,
                    dir,metrics,gestures,states)
                try {
                    awaitCard(f,target.name); f.unchanged()
                    block(f)
                    requireOffline()
                } finally {
                    // Teardown only: finish an exact owned fixture child if
                    // a stage failed. Do not call any production save or Back.
                    main("close fixture edit child") {
                        val child=resumed.get() as? BookCharacterEditActivity
                        val ownerUrl=child?.intent?.getStringExtra(BookCharacterManageActivity.EXTRA_BOOK_URL)
                        if (child!=null && child.taskId==f.task &&
                            (ownerUrl==f.book.bookUrl || ownerUrl==f.otherBook.bookUrl)) child.finish()
                    }
                }
            }
        } finally {
            main("unregister fixture") { app.unregisterActivityLifecycleCallbacks(tracker) }
            try {
                for ((id,identity) in created) {
                    dao.getCharacter(id)?.let { current ->
                        check(current.bookUrl==identity.first && current.entityUuid==identity.second)
                        dao.deleteCharacter(current)
                    }
                    assertNull(dao.getCharacter(id))
                }
                fun removeBook(owned: Book) {
                    books.getBook(owned.bookUrl)?.let {
                        check(BookIdentity.key(it)==BookIdentity.key(owned))
                        books.delete(it)
                    }
                    assertNull(books.getBook(owned.bookUrl))
                }
                if (insertedBook) removeBook(book)
                if (insertedOther) removeBook(otherBook)
                assertTrue(dao.characters(key).isEmpty() && dao.characters(otherKey).isEmpty())
            } finally {
                AppConfig.isEInkMode=oldEink
                assertTrue(prefs.edit().also { editor ->
                    UiDesignPreferences.keys.forEach { editor.remove(it) }
                    savedDesign.forEach { (k,v) -> when(v) {
                        is Boolean -> editor.putBoolean(k,v)
                        is String -> editor.putString(k,v)
                        is Int -> editor.putInt(k,v)
                        is Long -> editor.putLong(k,v)
                        is Float -> editor.putFloat(k,v)
                        is Set<*> -> editor.putStringSet(k,v.filterIsInstance<String>().toSet())
                        else -> error("unsupported fixture design preference")
                    } }
                }.commit())
                assertEquals(savedDesign,prefs.all.filterKeys { it in UiDesignPreferences.keys })
            }
        }
        requireOffline()
        metrics.appendText("EXACT_SYNTHETIC_FIXTURE_REMOVED_OFFLINE_NO_ACTIVE_SERVICE=PASS\n")
    }

    @Test fun actualOuterEditCleanNativeBackCancelAndCommit() = withFixture("outer-role-edit-clean") { f ->
        val child=openEdit(f,f.target.name)
        val before=quietEditor(child,f.task,f.target.name)
        f.unchanged()
        stateReceipt(f.states,"clean-before",before,"ORIGINAL",true)
        snapshot(f.dir,"clean-before",window=true)
        assertEquals(before,editor(child,f.task,f.target.name))
        gesture("clean-cancel",before,f.gestures,cancel=true,reverseHeld={
            val r=editor(child,f.task,f.target.name)
            assertTrue(r.sameChild && r.focusedWindow && r.field!=null && r.saveVisible && !r.backOwned); f.unchanged()
            stateReceipt(f.states,"clean-cancel-reversed",r,"ORIGINAL",false)
            snapshot(f.dir,"clean-cancel-reversed",window=true)
        }) {
            val r=editor(child,f.task,f.target.name)
            assertTrue(r.sameChild && r.focusedWindow && r.field!=null && r.saveVisible && !r.backOwned); f.unchanged()
            stateReceipt(f.states,"clean-cancel-held",r,"ORIGINAL",false)
            snapshot(f.dir,"clean-cancel-held",window=true)
        }
        assertSame(child,page(BookCharacterEditActivity::class.java))
        val afterCancel=quietEditor(child,f.task,f.target.name)
        f.unchanged()
        stateReceipt(f.states,"clean-after-cancel",afterCancel,"ORIGINAL",true)
        snapshot(f.dir,"clean-after-cancel",window=true)
        assertEquals(afterCancel,editor(child,f.task,f.target.name))
        gesture("clean-commit",afterCancel,f.gestures) {
            val r=editor(child,f.task,f.target.name)
            assertTrue(r.sameChild && r.focusedWindow && r.field!=null && r.saveVisible && !r.backOwned); f.unchanged()
            stateReceipt(f.states,"clean-commit-held",r,"ORIGINAL",false)
            snapshot(f.dir,"clean-commit-held",window=true)
        }
        awaitCard(f,f.target.name)
        assertTrue(main("exact child committed exit") { child.isFinishing || child.isDestroyed })
        f.unchanged()
        snapshot(f.dir,"clean-parent-return",window=true)
        f.metrics.appendText("CLEAN_NATIVE_ROOT_PHYSICAL_CANCEL_SAME_CHILD_COMMIT_EXACT_ROLE_CARD=PASS\n")
        f.metrics.appendText("EXACT_ROLE_AND_OTHER_ROWS_UNCHANGED=PASS\n")
    }

    private fun awaitDiscard(child: BookCharacterEditActivity) {
        await("actual independent discard window") {
            main("focused discard modal owner") {
                val refs=focusedNodes(child)
                val top=refs.firstOrNull()?.top
                top!=null && top !== child.window.decorView && !child.hasWindowFocus() &&
                    refs.count { it.text("放弃未保存的角色修改？") && rect(it)!=null }==1 &&
                    refs.count { it.text("继续编辑") && rect(it)!=null }==1 &&
                    refs.count { it.text("放弃") && rect(it)!=null }==1
            }
        }
        assertTrue(guarded(child))
    }

    @Test fun actualOuterEditDirtyImeDiscardAndSaveScope() = withFixture("outer-role-edit-draft") { f ->
        var child=openEdit(f,f.target.name)
        val changed="Fixture unsaved edit"
        val before=editName(child,f.task,f.target.name,changed)
        f.unchanged()
        stateReceipt(f.states,"dirty-ime-before",before,"CHANGED",true)
        snapshot(f.dir,"dirty-ime-before",window=true,ime=true)
        assertEquals(before,editor(child,f.task,changed))
        try {
            gesture("dirty-ime",before,f.gestures) {
                val held=editor(child,f.task,changed)
                assertTrue(held.sameChild && held.focusedWindow && held.field!=null && held.saveVisible && held.backOwned)
                stateReceipt(f.states,"dirty-ime-held",held,"CHANGED",false)
                snapshot(f.dir,"dirty-ime-held",window=true,ime=true)
            }
            val hidden=stableEditor(child,f.task,changed,"IME consumes first physical Back preserving draft") {
                it.imeVisible==0 && it.imeBottom==0 && it.backOwned
            }
            stateReceipt(f.states,"dirty-ime-after",hidden,"CHANGED",true)
            snapshot(f.dir,"dirty-ime-after",window=true,ime=true)
            assertEquals(hidden,editor(child,f.task,changed)); f.unchanged()
            f.metrics.appendText("FIRST_PHYSICAL_BACK_HIDES_IME_PRESERVES_DIRTY_TEXT_NO_WRITE=PASS\n")
            gesture("dirty-discard",hidden,f.gestures)
            awaitDiscard(child); f.unchanged()
            capture(f.dir,"dirty-discard-confirm")
            click(child,"继续编辑",false)
            val retained=stableEditor(child,f.task,changed,"discard cancellation retains dirty form") {
                it.imeVisible==0 && it.imeBottom==0 && it.backOwned
            }
            stateReceipt(f.states,"dirty-cancel-retained",retained,"CHANGED",true)
            capture(f.dir,"dirty-cancel-retained"); f.unchanged()
            assertEquals(retained,editor(child,f.task,changed))
            gesture("dirty-discard-confirmed",retained,f.gestures)
            awaitDiscard(child); f.unchanged()
            capture(f.dir,"dirty-discard-confirmed")
            click(child,"放弃",false)
            awaitCard(f,f.target.name)
            assertTrue(main("discard terminates exact child") { child.isFinishing || child.isDestroyed })
            f.unchanged(); capture(f.dir,"dirty-parent-after-discard")
            f.metrics.appendText("DIRTY_PHYSICAL_BACK_PROMPT_CANCEL_DRAFT_RETAINED_CONFIRM_DISCARD_ZERO_WRITES=PASS\n")
        } catch (t: Throwable) {
            // Preserve a bounded actual terminal sample on failure if the
            // intended fixture window is still current; no PASS metric.
            runCatching {
                if (!File(f.dir,"dirty-ime-after.png").exists() &&
                    (resumed.get()===child || resumed.get()===f.card))
                    snapshot(f.dir,"dirty-ime-after",window=true,ime=true)
            }
            throw t
        }

        child=openEdit(f,f.target.name)
        val savedName="Fixture saved edit"
        val saveDraft=editName(child,f.task,f.target.name,savedName)
        f.unchanged()
        gesture("save-ime",saveDraft,f.gestures)
        val saveReady=stableEditor(child,f.task,savedName,"actual save draft ready") {
            it.imeVisible==0 && it.imeBottom==0 && it.backOwned && it.saveVisible
        }
        stateReceipt(f.states,"save-draft-before",saveReady,"SAVED",true)
        capture(f.dir,"save-draft-before")
        f.unchanged()
        click(child,"保存",false)
        awaitCard(f,savedName)
        assertTrue(main("save terminates exact child") { child.isFinishing || child.isDestroyed })
        val saved=f.row()
        assertTrue(saved.updatedAt>f.target.updatedAt)
        assertEquals(f.target.copy(name=savedName,updatedAt=saved.updatedAt),saved)
        f.unchangedOthers()
        capture(f.dir,"save-parent-after")
        f.metrics.appendText("EXPLICIT_SAVE_EXACT_ROW_MANUAL_DEFAULT_AND_OTHER_ROWS_UNCHANGED=PASS\n")

        // Deliberately invalid internal entry, NOT an ordinary UI action:
        // exercise the real load guard with a wrong positive-role scope,
        // wrong caller UUID, missing positive id or UUID on a new role.
        // Each positive case supplies a syntactically valid caller UUID so
        // wrong-book/missing-id cannot pass merely because UUID was omitted.
        fun malformed(book: Book,key: String,id: Long,uuid: String,phase: String) {
            awaitCard(f,savedName)
            main("actual malformed edit entry") {
                f.card.startActivity(Intent(f.card,BookCharacterEditActivity::class.java)
                    .putExtra(BookCharacterManageActivity.EXTRA_BOOK_URL,book.bookUrl)
                    .putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_BOOK_KEY,key)
                    .putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_ID,id)
                    .putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_UUID,uuid))
            }
            val invalid=page(BookCharacterEditActivity::class.java)
            assertEquals(f.task,invalid.taskId); assertFalse(invalid.isTaskRoot)
            await("actual unavailable read-only status") {
                visibleText(invalid,"角色或书籍资料不可用，请返回后重试") &&
                    main("no editable or save control") {
                        val refs=focusedNodes(invalid)
                        refs.isNotEmpty() && refs.none {
                            rect(it)!=null && (it.text("保存") ||
                                it.node.config.getOrNull(SemanticsActions.SetText)?.action!=null)
                        }
                    } && !guarded(invalid)
            }
            assertEquals(saved,f.row()); f.unchangedOthers()
            capture(f.dir,phase)
            // Actual toolbar Back, not a synthetic direct callback. Locate
            // its real clickable accessibility description, same owner.
            click(invalid,ctx.getString(io.legado.app.R.string.back),false,
                requireTouchTarget=true,matchDescription=true)
            awaitCard(f,savedName)
            assertTrue(main("invalid child terminal") { invalid.isFinishing || invalid.isDestroyed })
            assertEquals(saved,f.row()); f.unchangedOthers()
        }
        malformed(f.otherBook,f.otherKey,f.target.id,f.target.entityUuid,"wrong-book-error")
        check(appDb.bookCharacterDao.getCharacter(Long.MAX_VALUE)==null)
        val unrelatedUuid=BookCharacter.newEntityUuid()
        check(unrelatedUuid!=f.target.entityUuid)
        malformed(f.book,f.key,Long.MAX_VALUE,unrelatedUuid,"missing-id-error")
        malformed(f.book,f.key,f.target.id,unrelatedUuid,"wrong-uuid-error")
        malformed(f.book,f.key,0L,f.target.entityUuid,"new-role-uuid-error")
        f.metrics.appendText("WRONG_BOOK_MISSING_ID_WRONG_UUID_NEW_ROLE_UUID_FAIL_CLOSED_NO_WRITE=PASS\n")
    }

}
