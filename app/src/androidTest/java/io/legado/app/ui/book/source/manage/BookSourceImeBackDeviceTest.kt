package io.legado.app.ui.book.source.manage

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
import android.provider.Settings
import android.view.Choreographer
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.R
import io.legado.app.data.appDb
import io.legado.app.data.entities.BookSource
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.model.ReadBook
import io.legado.app.service.AudioPlayService
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.about.AboutActivity
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

/**
 * Independent actual BookSource IME/query physical Back only. The ordinary
 * AboutActivity is a real in-task predecessor, avoiding MainActivity's
 * teardown work. This is NOT a replay or acceptance of the Me transition,
 * menu, quiet native root preview, backup, or real-service routes.
 */
@RunWith(AndroidJUnit4::class)
class BookSourceImeBackDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val automation = inst.uiAutomation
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
            throw AssertionError("A10_IME main deadline: $label", e)
        }
    }

    private fun <T> bounded(label: String, block: () -> T): T {
        val task = FutureTask(Callable { block() })
        Thread(task, "a10-ime-bounded").apply { isDaemon = true; start() }
        try { return task.get(6, TimeUnit.SECONDS) }
        catch (e: ExecutionException) { throw (e.cause ?: e) }
        catch (e: TimeoutException) { task.cancel(true); throw AssertionError("A10_IME deadline: $label", e) }
    }

    private fun requireOffline() {
        val pipes = automation.executeShellCommandRw("/system/bin/sh")
        try {
            assertTrue(bounded("offline owned fixture") {
                val script = "set -eu\n" +
                    "test \"\$(settings get global airplane_mode_on)\" = 1\n" +
                    "test -z \"\$(ip -4 route show default)\"\n" +
                    "test -z \"\$(ip -6 route show default)\"\n" +
                    "printf 'A10_IME_OFFLINE_OK\\n'\n"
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
                    n < bytes.size && String(bytes, 0, n, Charsets.UTF_8) == "A10_IME_OFFLINE_OK\n"
                }
            })
        } finally { pipes.forEach { runCatching { it.close() } } }
        assertNull(ReadBook.book)
        assertFalse(BaseReadAloudService.isRun)
        assertFalse(AudioPlayService.isRun)
    }

    private fun <T : Activity> page(type: Class<T>): T {
        val deadline = SystemClock.uptimeMillis() + 15_000L
        while (SystemClock.uptimeMillis() < deadline) {
            val actual = main("real owned activity") {
                resumed.get()?.takeIf { type.isInstance(it) && it.hasWindowFocus() &&
                    !it.isFinishing && !it.isDestroyed }?.let(type::cast)
            }
            if (actual != null) return actual
            SystemClock.sleep(80)
        }
        error("A10_IME actual focused activity not reached: ${type.simpleName}")
    }

    private fun nextFrame() {
        val latch = CountDownLatch(1)
        val callback = Choreographer.FrameCallback { latch.countDown() }
        main("register actual frame callback") { Choreographer.getInstance().postFrameCallback(callback) }
        if (!latch.await(3, TimeUnit.SECONDS)) {
            main("remove timed-out frame callback") { Choreographer.getInstance().removeFrameCallback(callback) }
            error("A10_IME no actual frame callback")
        }
    }

    private fun roots(view: View): List<ViewRootForTest> = when(view) {
        is ViewRootForTest -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { roots(view.getChildAt(it)) }
        else -> emptyList()
    }

    private data class NodeRef(val owner: ViewRootForTest, val node: SemanticsNode)
    private fun visibleRect(child: BookSourceActivity, ref: NodeRef): Rect? {
        val view = ref.owner.view
        val clip = Rect()
        if (!view.isAttachedToWindow || !view.isShown || view.alpha <= 0f ||
            !view.getLocalVisibleRect(clip) || clip.isEmpty) return null
        val offset = IntArray(2); view.getLocationInWindow(offset)
        val bounds = ref.node.boundsInWindow
        if (bounds.width <= 0f || bounds.height <= 0f || !bounds.left.isFinite() ||
            !bounds.top.isFinite() || !bounds.right.isFinite() || !bounds.bottom.isFinite()) return null
        val left = maxOf(bounds.left, clip.left + offset[0].toFloat())
        val top = maxOf(bounds.top, clip.top + offset[1].toFloat())
        val right = minOf(bounds.right, clip.right + offset[0].toFloat())
        val bottom = minOf(bounds.bottom, clip.bottom + offset[1].toFloat())
        if (right <= left || bottom <= top) return null
        val screen = IntArray(2); val window = IntArray(2)
        child.window.decorView.getLocationOnScreen(screen); child.window.decorView.getLocationInWindow(window)
        val dx = screen[0] - window[0]; val dy = screen[1] - window[1]
        return Rect(kotlin.math.ceil(left + dx).toInt(), kotlin.math.ceil(top + dy).toInt(),
            kotlin.math.floor(right + dx).toInt(), kotlin.math.floor(bottom + dy).toInt()).takeIf { !it.isEmpty }
    }

    private data class State(
        val sameChild: Boolean, val windowFocus: Boolean, val editorFocus: Boolean,
        val query: String, val imeVisible: Int, val imeBottom: Int,
        val clearCount: Int, val placeholderCount: Int, val backOwned: Boolean,
        val width: Int, val height: Int, val field: Rect?,
        val safeTop: Int, val safeBottom: Int, val leftGesture: Int
    )

    private fun sample(child: BookSourceActivity, parentTask: Int): State = main("typed owned child state") {
        val same = resumed.get() === child && !child.isFinishing && !child.isDestroyed &&
            child.taskId == parentTask && !child.isTaskRoot
        val focus = same && child.hasWindowFocus()
        // Only this child's actual attached/visible Compose owner. Do not
        // use an IME or a background window's accessibility text as query proof.
        val refs = if (same) roots(child.window.decorView).flatMap { owner ->
            if (!owner.view.isAttachedToWindow || !owner.view.isShown) emptyList()
            else owner.semanticsOwner.getAllSemanticsNodes(false).map { NodeRef(owner, it) }
        } else emptyList()
        val fields = refs.filter { it.node.config.getOrNull(SemanticsProperties.EditableText) != null &&
            it.node.config.getOrNull(SemanticsActions.SetText)?.action != null &&
            visibleRect(child, it) != null }
        val editor = fields.singleOrNull()
        val query = when (editor?.node?.config?.getOrNull(SemanticsProperties.EditableText)?.text) {
            "" -> "EMPTY"
            " " -> "SPACE"
            null -> "UNKNOWN"
            else -> "OTHER"
        }
        val clearLabel = ctx.getString(R.string.clear)
        val placeholder = ctx.getString(R.string.search_book_source)
        val clearCount = refs.count { visibleRect(child, it) != null &&
            it.node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { x -> x == clearLabel } }
        val placeholderCount = refs.count { visibleRect(child, it) != null &&
            it.node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { x -> x.text == placeholder } }
        val field = editor?.let { visibleRect(child, it) }
        val insets = ViewCompat.getRootWindowInsets(child.window.decorView)
        val ime = when(insets?.isVisible(WindowInsetsCompat.Type.ime())) {
            true -> 1
            false -> 0
            null -> -1
        }
        val bottom = insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: -1
        val system = insets?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val display = child.windowManager.currentWindowMetrics.bounds
        // This fixture is portrait, display 0 and full-screen coordinates.
        // Never invent a keyboard rectangle from a fixed screen percentage.
        val validDisplay = display.left == 0 && display.top == 0 && display.height() > display.width()
        val top = if (validDisplay && system != null && field != null) maxOf(system.top, field.bottom) else -1
        val safeBottom = if (validDisplay && system != null && ime >= 0 && bottom >= 0)
            display.bottom - maxOf(system.bottom, bottom) else -1
        State(same, focus, editor?.node?.config?.getOrNull(SemanticsProperties.Focused) == true,
            query, ime, bottom, clearCount, placeholderCount,
            same && child.onBackPressedDispatcher.hasEnabledCallbacks(),
            if (validDisplay) display.width() else -1, if (validDisplay) display.height() else -1,
            field, top, safeBottom, insets?.getInsets(WindowInsetsCompat.Type.systemGestures())?.left ?: -1)
    }

    private fun stable(child: BookSourceActivity, parentTask: Int, label: String,
                       predicate: (State) -> Boolean): State {
        val deadline = SystemClock.uptimeMillis() + 15_000L
        var previous: State? = null
        var consecutive = 0
        while (SystemClock.uptimeMillis() < deadline) {
            nextFrame()
            val current = sample(child, parentTask)
            consecutive = if (predicate(current) && current == previous) consecutive + 1
                else if (predicate(current)) 1 else 0
            previous = current
            if (consecutive >= 3) return current
            SystemClock.sleep(60)
        }
        error("A10_IME unstable actual $label: $previous")
    }

    private data class GesturePlan(val x: Int, val y: Int, val endX: Int)
    private class Delivery(var down: Int = 0, var moves: Int = 0, var up: Int = 0)
    private fun plan(state: State): GesturePlan {
        check(state.sameChild && state.windowFocus && state.width > 0 && state.height > 0 &&
            state.field != null && state.safeTop >= 0 && state.safeBottom > state.safeTop &&
            state.leftGesture > 1)
        val y = state.safeTop + (state.safeBottom - state.safeTop) / 2
        check(y > state.safeTop && y < state.safeBottom && y < state.height)
        val x = 1
        val endX = state.width * 4 / 5
        check(x < state.leftGesture && endX > state.leftGesture && endX < state.width)
        return GesturePlan(x, y, endX)
    }

    private fun tapField(rect: Rect) = bounded("physical field tap") {
        val down = SystemClock.uptimeMillis()
        fun send(action: Int): Boolean {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                rect.centerX().toFloat(), rect.centerY().toFloat(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            return try { automation.injectInputEvent(event, true) } finally { event.recycle() }
        }
        assertTrue(send(MotionEvent.ACTION_DOWN))
        var released = false
        try { SystemClock.sleep(40); assertTrue(send(MotionEvent.ACTION_UP)); released = true }
        finally { if (!released) send(MotionEvent.ACTION_CANCEL) }
    }

    private fun setExactSpace() = bounded("actual focused editable field") {
        val root = checkNotNull(automation.rootInActiveWindow)
        assertEquals(ctx.packageName, root.packageName?.toString())
        val all = mutableListOf(root)
        var index = 0
        while (index < all.size) {
            val n = all[index++]
            for (i in 0 until n.childCount) n.getChild(i)?.let { all.add(it) }
            check(all.size <= 2000)
        }
        val field = all.single { it.packageName?.toString() == ctx.packageName &&
            it.isVisibleToUser && it.isEditable && it.isFocused }
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, " ")
        }
        assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
    }

    /** Only physical global touchscreen events count. No key Back, su
     * event injection shortcut, hideSoftInput or app callback invocation. */
    private fun physicalBack(plan: GesturePlan, delivered: Delivery, held: () -> Unit) {
        val down = SystemClock.uptimeMillis()
        var x = plan.x
        fun send(action: Int) {
            assertTrue("A10_IME real input rejected action=$action", bounded("physical edge input") {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    x.toFloat(), plan.y.toFloat(), 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { automation.injectInputEvent(event, true) } finally { event.recycle() }
            })
        }
        send(MotionEvent.ACTION_DOWN); delivered.down = 1
        try {
            repeat(10) { i ->
                SystemClock.sleep(32)
                x = plan.x + (plan.endX - plan.x) * (i + 1) / 10
                send(MotionEvent.ACTION_MOVE); delivered.moves++
            }
            SystemClock.sleep(220)
            held()
            send(MotionEvent.ACTION_UP); delivered.up = 1
        } finally {
            if (delivered.up == 0) runCatching { send(MotionEvent.ACTION_CANCEL) }
        }
    }

    private fun dump(file: File, command: String, maxBytes: Int) = bounded("typed proto $command") {
        check(!file.exists())
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use { stream ->
            file.outputStream().use { out ->
                val buffer = ByteArray(8192)
                var size = 0
                while (true) {
                    val n = stream.read(buffer)
                    if (n < 0) break
                    size += n
                    check(size <= maxBytes) { "A10_IME typed proto exceeds fixture bound" }
                    out.write(buffer, 0, n)
                }
                check(size > 0)
            }
        }
    }

    private fun capture(dir: File, phase: String, state: State) = bounded("actual $phase display") {
        val bitmap = checkNotNull(automation.takeScreenshot())
        try {
            if (state.width > 0 && state.height > 0) {
                assertEquals(state.width, bitmap.width)
                assertEquals(state.height, bitmap.height)
            }
            val file = File(dir, "$phase.png")
            check(!file.exists())
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
    }

    private fun record(dir: File, states: File, phase: String, state: State, plan: GesturePlan,
                       delivered: Delivery, stableFrames: Int) {
        val field = state.field ?: Rect(-1,-1,-1,-1)
        fun bit(value: Boolean) = if (value) 1 else 0
        states.appendText(listOf(phase, SystemClock.uptimeMillis(), bit(state.sameChild), bit(state.windowFocus),
            bit(state.editorFocus), state.query, state.imeVisible, state.imeBottom, state.clearCount,
            state.placeholderCount, bit(state.backOwned), state.width, state.height,
            field.left, field.top, field.right, field.bottom, state.safeTop, state.safeBottom, state.leftGesture,
            plan.x, plan.y, plan.endX, delivered.down, delivered.moves, delivered.up, stableFrames).joinToString("\t") + "\n")
        capture(dir, phase, state)
        // API36 typed WMS Back/focus plus single-entry IMMS trace envelope.
        // Raw dumps only from this disposable synthetic context.
        dump(File(dir, "$phase-window.pb"), "dumpsys window --proto", 16 * 1024 * 1024)
        dump(File(dir, "$phase-ime.pb"), "dumpsys input_method --proto", 1024 * 1024)
    }

    @Test fun actualWhitespaceImeConsumesFirstPhysicalBackThenQuery() {
        require(ctx.packageName == "io.legado.app.tts.test" && ctx.applicationInfo.uid == android.os.Process.myUid())
        require(InstrumentationRegistry.getArguments().getString("legadoBookSourceImeFixture") == "disposable-emulator-only")
        require(Build.VERSION.SDK_INT == 36 && (Build.FINGERPRINT.lowercase().contains("generic") ||
            Build.MODEL.lowercase().contains("sdk")))
        require(Settings.Secure.getInt(ctx.contentResolver, "navigation_mode", -1) == 2)
        require(android.animation.ValueAnimator.areAnimatorsEnabled())
        requireOffline()

        val dir = File(ctx.filesDir, "visual-device-instrumentation/book-source-ime-back")
        check(!dir.exists() && dir.mkdirs())
        val metrics = File(dir, "metrics.txt")
        metrics.writeText("sdk=36 scope=BOOK_SOURCE_IME_ONLY parent=ABOUT_IN_TASK source=GLOBAL_TOUCHSCREEN\n")
        val states = File(dir, "states.tsv")
        states.writeText("phase\tuptimeMs\tsameChild\twindowFocus\teditorFocus\tquery\timeVisible\timeBottom\tclearCount\tplaceholderCount\tbackOwned\twidth\theight\tfieldLeft\tfieldTop\tfieldRight\tfieldBottom\tsafeTop\tsafeBottom\tleftGesture\tx\ty\tendX\tdown\tmoves\tup\tstableFrames\n")

        val dao = appDb.bookSourceDao
        assertEquals("disposable source database only", 0, dao.allCount())
        val source = BookSource(bookSourceUrl = "http://127.0.0.1:9/a10-ime-only",
            bookSourceName = "IME Fixture Alpha", enabled = false, enabledExplore = false)
        var inserted = false
        val prefs = ctx.defaultSharedPreferences
        val savedDesign = prefs.all.filterKeys { it in UiDesignPreferences.keys }
        val oldEink = AppConfig.isEInkMode
        val hadHelp = LocalConfig.contains("bookSourceHelpVersion")
        val oldHelp = LocalConfig.getInt("bookSourceHelpVersion",0)
        val app = ctx.applicationContext as Application
        val tracker = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityResumed(a: Activity) { resumed.set(a) }
            override fun onActivityPaused(a: Activity) { resumed.compareAndSet(a,null) }
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity,b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) { resumed.compareAndSet(a,null) }
        }
        main("register IME fixture") { app.registerActivityLifecycleCallbacks(tracker) }
        try {
            AppConfig.isEInkMode = false
            UiDesignPreferences.write(ctx, UiDesignPreferences.read(ctx).copy(
                engine = UiDesignEngine.MATERIAL_EXPRESSIVE, glass = false))
            assertTrue(LocalConfig.edit().putInt("bookSourceHelpVersion",1).commit())
            dao.insert(source); inserted = true
            fun unchanged() {
                assertEquals(1, dao.allCount())
                val actual = checkNotNull(dao.getBookSource(source.bookSourceUrl))
                assertTrue(source.equal(actual))
                assertEquals(source.enabled, actual.enabled)
                assertEquals(source.enabledExplore, actual.enabledExplore)
                assertEquals(source.customOrder, actual.customOrder)
                assertFalse(BaseReadAloudService.isRun)
                assertFalse(AudioPlayService.isRun)
            }
            ActivityScenario.launch<AboutActivity>(Intent(ctx,AboutActivity::class.java)).use {
                val parent = page(AboutActivity::class.java)
                val parentTask = main("real predecessor task") { parent.taskId }
                main("actual in-task BookSource entry") {
                    check(resumed.get() === parent && parent.hasWindowFocus())
                    parent.startActivity(Intent(parent,BookSourceActivity::class.java))
                }
                val child = page(BookSourceActivity::class.java)
                assertEquals(parentTask,child.taskId)
                assertFalse(child.isTaskRoot)
                try {
                    val empty = stable(child,parentTask,"initial unedited child field") {
                        it.sameChild && it.windowFocus && it.query=="EMPTY" && it.imeVisible==0 &&
                            it.field!=null && it.placeholderCount==1 && it.clearCount==0
                    }
                    tapField(checkNotNull(empty.field))
                    stable(child,parentTask,"actual focused visible IME") {
                        it.sameChild && it.windowFocus && it.editorFocus && it.query=="EMPTY" &&
                            it.imeVisible==1 && it.imeBottom>0 && it.backOwned
                    }
                    setExactSpace()
                    val before = stable(child,parentTask,"actual focused space and IME/clear layout") {
                        it.sameChild && it.windowFocus && it.editorFocus && it.query=="SPACE" &&
                            it.imeVisible==1 && it.imeBottom>0 && it.clearCount==1 &&
                            it.placeholderCount==0 && it.backOwned && it.field!=null
                    }
                    unchanged()
                    val first = plan(before)
                    val firstInput = Delivery()
                    record(dir,states,"ime-before",before,first,firstInput,3)
                    // Stable field/IME proof must still hold after the screenshot/proto acquisition.
                    assertEquals(before,sample(child,parentTask))
                    metrics.appendText("FOCUSED_SPACE_AND_VISIBLE_IME_STABLE=PASS\n")

                    fun terminalEvidenceOnFailure(phase: String, gesture: GesturePlan, delivery: Delivery) {
                        if (File(dir,"$phase.png").exists()) return
                        runCatching {
                            val active = resumed.get()
                            if (active===child || active===parent) {
                                record(dir,states,phase,sample(child,parentTask),gesture,delivery,0)
                            }
                        }
                    }
                    val afterFirst: State
                    try {
                        physicalBack(first,firstInput) {
                            val held = sample(child,parentTask)
                            record(dir,states,"ime-held",held,first,firstInput,0)
                            assertTrue(held.sameChild && held.query=="SPACE")
                        }
                        afterFirst = stable(child,parentTask,"first Back hides only IME retains space") {
                            it.sameChild && it.windowFocus && it.query=="SPACE" && it.imeVisible==0 &&
                                it.imeBottom==0 && it.clearCount==1 && it.placeholderCount==0 && it.backOwned
                        }
                        record(dir,states,"ime-after",afterFirst,first,firstInput,3)
                        assertEquals(afterFirst,sample(child,parentTask)); unchanged()
                        metrics.appendText("FIRST_PHYSICAL_BACK_IME_HIDDEN_SPACE_RETAINED_SAME_CHILD=PASS\n")
                    } catch (t: Throwable) {
                        terminalEvidenceOnFailure("ime-after",first,firstInput)
                        throw t
                    }

                    val second = plan(afterFirst)
                    val secondInput = Delivery()
                    try {
                        // No focus change, clear icon click, hide call, or test callback
                        // between the two physical gestures.
                        assertEquals(afterFirst,sample(child,parentTask))
                        physicalBack(second,secondInput) {
                            val held = sample(child,parentTask)
                            record(dir,states,"query-held",held,second,secondInput,0)
                            assertTrue(held.sameChild && held.query=="SPACE" && held.imeVisible==0)
                        }
                        val cleared = stable(child,parentTask,"second Back clears exact query") {
                            it.sameChild && it.windowFocus && it.query=="EMPTY" && it.imeVisible==0 &&
                                it.imeBottom==0 && it.clearCount==0 && it.placeholderCount==1
                        }
                        record(dir,states,"query-after",cleared,second,secondInput,3)
                        assertEquals(cleared,sample(child,parentTask)); unchanged()
                        assertTrue(main("actual parent not finished"){ !parent.isFinishing && !parent.isDestroyed })
                        assertEquals(listOf(1,10,1),listOf(firstInput.down,firstInput.moves,firstInput.up))
                        assertEquals(listOf(1,10,1),listOf(secondInput.down,secondInput.moves,secondInput.up))
                        metrics.appendText("SECOND_PHYSICAL_BACK_QUERY_CLEARED_SAME_CHILD=PASS\n")
                        metrics.appendText("PHYSICAL_EDGE_INPUTS_1_DOWN_10_MOVE_1_UP_EACH=PASS\n")
                    } catch (t: Throwable) {
                        terminalEvidenceOnFailure("query-after",second,secondInput)
                        throw t
                    }
                    requireOffline()
                } finally {
                    // Fixture teardown only, after all acceptance/failure evidence.
                    main("close only owned child") {
                        if (!child.isFinishing && !child.isDestroyed) {
                            child.finish()
                            if (!child.isFinishing) child.finish()
                        }
                    }
                }
            }
        } finally {
            main("unregister IME fixture") { app.unregisterActivityLifecycleCallbacks(tracker) }
            try {
                if (inserted) {
                    val actual = checkNotNull(dao.getBookSource(source.bookSourceUrl))
                    check(source.equal(actual))
                    dao.delete(source.bookSourceUrl)
                }
                assertEquals(0,dao.allCount())
            } finally {
                assertTrue(LocalConfig.edit().also { e ->
                    if (hadHelp)e.putInt("bookSourceHelpVersion",oldHelp) else e.remove("bookSourceHelpVersion")
                }.commit())
                AppConfig.isEInkMode = oldEink
                assertTrue(prefs.edit().also { editor ->
                    UiDesignPreferences.keys.forEach { editor.remove(it) }
                    savedDesign.forEach { (k,v) -> when(v) {
                        is Boolean -> editor.putBoolean(k,v)
                        is String -> editor.putString(k,v)
                        is Int -> editor.putInt(k,v)
                        is Long -> editor.putLong(k,v)
                        is Float -> editor.putFloat(k,v)
                        is Set<*> -> editor.putStringSet(k,v.filterIsInstance<String>().toSet())
                        else -> error("unsupported fixture preference")
                    } }
                }.commit())
                assertEquals(savedDesign,prefs.all.filterKeys{it in UiDesignPreferences.keys})
            }
        }
        requireOffline()
        metrics.appendText("EXACT_SYNTHETIC_SOURCE_STATE_RESTORED_OFFLINE=PASS\n")
    }
}
