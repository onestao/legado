package io.legado.app.ui.book.read.config

import android.app.Activity
import android.app.Application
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
import android.view.ViewConfiguration
import android.widget.TextView
import android.view.inspector.WindowInspector
import android.view.Choreographer
import android.provider.Settings
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.data.appDb
import io.legado.app.R
import io.legado.app.data.entities.AiReadAloudUsageRecord
import io.legado.app.ui.about.AboutActivity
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

/** Scoped usage history actual native Back, modal ownership, synthetic local ledger only. */
@RunWith(AndroidJUnit4::class)
class UsageHistoryBackDeviceTest {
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
            throw AssertionError("USAGE_HISTORY main deadline: $label", e)
        }
    }

    private fun <T> bounded(label: String, block: () -> T): T {
        val task = FutureTask(Callable { block() })
        Thread(task, "usage-history-bounded").apply { isDaemon = true; start() }
        try { return task.get(8, TimeUnit.SECONDS) }
        catch (e: ExecutionException) { throw (e.cause ?: e) }
        catch (e: TimeoutException) { task.cancel(true); throw AssertionError("USAGE_HISTORY deadline: $label", e) }
    }

    private fun await(label: String, predicate: () -> Boolean) {
        val stop = SystemClock.uptimeMillis() + 15_000L
        while (SystemClock.uptimeMillis() < stop) {
            if (predicate()) return
            SystemClock.sleep(80)
        }
        fail("USAGE_HISTORY actual state missing: $label")
    }

    private fun requireOffline() {
        val pipes = inst.uiAutomation.executeShellCommandRw("/system/bin/sh")
        try {
            assertTrue(bounded("offline") {
                val script = "set -eu\n" +
                    "test \"\$(settings get global airplane_mode_on)\" = 1\n" +
                    "test -z \"\$(ip -4 route show default)\"\n" +
                    "test -z \"\$(ip -6 route show default)\"\n" +
                    "printf 'USAGE_HISTORY_OFFLINE_OK\\n'\n"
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
                    n < bytes.size && String(bytes, 0, n, Charsets.UTF_8) == "USAGE_HISTORY_OFFLINE_OK\n"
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
    private fun focusedTop(card: Activity): View? {
        if (resumed.get() !== card || card.isFinishing || card.isDestroyed) return null
        return WindowInspector.getGlobalWindowViews().filter {
            it.hasWindowFocus() && it.isShown && it.isAttachedToWindow
        }.singleOrNull()
    }

    private fun focusedNodes(card: Activity): List<NodeRef> {
        val top = focusedTop(card) ?: return emptyList()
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

    private fun NodeRef.text(value: String) = node.config.getOrNull(SemanticsProperties.Text)
        .orEmpty().any { it.text == value }

    private fun click(card: Activity, label: String, requireTouchTarget: Boolean = false,
                      longPress: Boolean = false) {
        data class ClickTarget(val top: View, val token: android.os.IBinder,
                               val owner: ViewRootForTest, val nodeId: Int, val point: VisibleRect)
        fun currentTarget(): ClickTarget? = main("real click target and focused window identity") {
            val hits = focusedNodes(card).filter {
                it.text(label) && rect(it) != null
            }.mapNotNull { ref ->
                generateSequence(ref.node) { it.parent }.firstOrNull {
                    (if (longPress) it.config.getOrNull(SemanticsActions.OnLongClick)?.action
                        else it.config.getOrNull(SemanticsActions.OnClick)?.action) != null &&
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
        bounded("actual usage click") {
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
                SystemClock.sleep(if (longPress) ViewConfiguration.getLongPressTimeout().toLong()+100 else 40L)
                assertTrue(send(MotionEvent.ACTION_UP))
                released = true
            } finally { if (!released) send(MotionEvent.ACTION_CANCEL) }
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


    private fun requireFixture() {
        require(ctx.packageName == "io.legado.app.tts.test" && ctx.applicationInfo.uid == android.os.Process.myUid())
        require(InstrumentationRegistry.getArguments().getString("legadoUsageHistoryFixture") == "disposable-emulator-only")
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
            error("USAGE_HISTORY frame deadline")
        }
    }


    private fun nativeRect(view: View): VisibleRect? {
        if (!view.isAttachedToWindow || !view.isShown || view.alpha <= 0f) return null
        val local = Rect()
        if (!view.getLocalVisibleRect(local) || local.isEmpty) return null
        val screen = IntArray(2)
        view.getLocationOnScreen(screen)
        return VisibleRect((screen[0]+local.left).toFloat(),(screen[1]+local.top).toFloat(),
            (screen[0]+local.right).toFloat(),(screen[1]+local.bottom).toFloat())
    }

    private fun descendants(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) addAll(descendants(view.getChildAt(i)))
    }

    private fun tap(point: VisibleRect) = bounded("actual native pointer") {
        val down = SystemClock.uptimeMillis()
        fun send(action: Int): Boolean {
            val event = MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,point.centerX,point.centerY,0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            return try { inst.uiAutomation.injectInputEvent(event,true) } finally { event.recycle() }
        }
        assertTrue(send(MotionEvent.ACTION_DOWN))
        var released=false
        try {
            SystemClock.sleep(40); assertTrue(send(MotionEvent.ACTION_UP)); released=true
        } finally { if (!released) send(MotionEvent.ACTION_CANCEL) }
    }

    private fun clickNative(child: AiReadAloudUsageRecordActivity, label: String, popup: Boolean) {
        data class Target(val top: View,val token: android.os.IBinder,val view: View,val point: VisibleRect)
        fun sample(): Target? = main("exact native toolbar or popup") {
            val top=focusedTop(child) ?: return@main null
            if ((top !== child.window.decorView) != popup) return@main null
            val views=descendants(top)
            if (popup && views.none { it is TextView && it.text.toString()=="清空全部" && nativeRect(it)!=null })
                return@main null
            val match=views.filter {
                nativeRect(it)!=null && if (popup) it is TextView && it.text.toString()==label
                else it.contentDescription?.toString()==label && it.isEnabled && it.isClickable
            }.singleOrNull() ?: return@main null
            Target(top,top.windowToken ?: return@main null,match,nativeRect(match) ?: return@main null)
        }
        var previous: Target?=null
        var ready: Target?=null
        await("positive native item $label") {
            val now=sample()
            val same=now!=null && now==previous
            if (same) ready=now
            previous=now
            same
        }
        val exact=checkNotNull(ready)
        assertEquals(exact,sample())
        tap(exact.point)
    }

    private data class ScrollTarget(val top: View,val token: android.os.IBinder,val owner: ViewRootForTest,
        val nodeId: Int,val point: VisibleRect,val offset: Float,val max: Float)

    private fun scrollTarget(parent: AudioResourceManagementActivity): ScrollTarget? = main("actual ROLE list scroll owner") {
        val refs=focusedNodes(parent).filter {
            it.top===parent.window.decorView && rect(it)!=null &&
                it.node.config.getOrNull(SemanticsActions.ScrollBy)?.action!=null &&
                it.node.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)!=null
        }
        val ref=refs.singleOrNull() ?: return@main null
        val axis=ref.node.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) ?: return@main null
        val bounds=rect(ref) ?: return@main null
        val max=axis.maxValue();val offset=axis.value()
        if (bounds.width<=0 || bounds.height<200 || !max.isFinite() || !offset.isFinite() || max<=0 || offset<0 || offset>max)
            return@main null
        ScrollTarget(ref.top,ref.top.windowToken ?: return@main null,ref.owner,ref.node.id,bounds,offset,max)
    }

    private fun visibleUsageRow(parent: AudioResourceManagementActivity): Boolean = main("fully usable usage entry") {
        val min=48f*ctx.resources.displayMetrics.density-1f
        focusedNodes(parent).filter { it.text("消耗记录") && rect(it)!=null }.any { ref ->
            generateSequence(ref.node) { it.parent }.firstOrNull {
                it.config.getOrNull(SemanticsActions.OnClick)?.action!=null &&
                    it.config.getOrNull(SemanticsProperties.Disabled)==null
            }?.let { rect(ref.copy(node=it)) }?.let { it.width>=min && it.height>=min }==true
        }
    }

    private fun scrollForUsageRow(parent: AudioResourceManagementActivity) {
        repeat(12) {
            if (visibleUsageRow(parent)) return
            var prior: ScrollTarget?=null
            var target: ScrollTarget?=null
            await("stable actual ROLE scroll lane") {
                nextFrame()
                val current=scrollTarget(parent)
                val ready=current!=null && current==prior && current.offset<current.max
                prior=current
                if (ready) target=current
                ready
            }
            val exact=checkNotNull(target)
            assertEquals(exact,scrollTarget(parent))
            // Physical vertical pointer inside the exact visible scroll owner,
            // clear of horizontal edge Back and top/bottom navigation bars.
            val x=exact.point.centerX;val y0=exact.point.top+exact.point.height*.82f
            val y1=exact.point.top+exact.point.height*.22f
            bounded("actual ROLE scroll") {
                val down=SystemClock.uptimeMillis()
                fun send(action: Int,y: Float): Boolean {
                    val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0)
                    event.source=InputDevice.SOURCE_TOUCHSCREEN
                    return try { inst.uiAutomation.injectInputEvent(event,true) } finally { event.recycle() }
                }
                assertTrue(send(MotionEvent.ACTION_DOWN,y0))
                var released=false
                try {
                    repeat(10) { i ->
                        SystemClock.sleep(32)
                        assertTrue(send(MotionEvent.ACTION_MOVE,y0+(y1-y0)*(i+1)/10f))
                    }
                    assertTrue(send(MotionEvent.ACTION_UP,y1));released=true
                } finally { if (!released) send(MotionEvent.ACTION_CANCEL,y1) }
            }
            await("actual ROLE list moved or target appeared") {
                visibleUsageRow(parent) || scrollTarget(parent)?.let {
                    it.top===exact.top && it.token==exact.token && it.owner===exact.owner &&
                        it.nodeId==exact.nodeId && it.offset!=exact.offset
                }==true
            }
        }
        check(visibleUsageRow(parent)) { "ROLE usage row not reached by bounded physical scroll" }
    }

    private data class Geometry(val width: Int,val height: Int,val safeTop: Int,val safeBottom: Int,
        val imeBottom: Int,val leftGesture: Int)

    private fun geometry(child: AiReadAloudUsageRecordActivity): Geometry = main("actual safe edge geometry") {
        check(resumed.get()===child && !child.isFinishing && !child.isDestroyed)
        val insets=checkNotNull(ViewCompat.getRootWindowInsets(child.window.decorView))
        check(!insets.isVisible(WindowInsetsCompat.Type.ime()))
        val ime=insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
        val system=insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val display=child.windowManager.currentWindowMetrics.bounds
        check(display.left==0 && display.top==0 && display.height()>display.width() && ime==0)
        Geometry(display.width(),display.height(),system.top,display.height()-system.bottom,ime,
            insets.getInsets(WindowInsetsCompat.Type.systemGestures()).left)
    }

    private data class HistoryState(val sameChild: Boolean,val foreground: Boolean,val rowCount: Int,
        val selectedCount: Int,val callbackOwned: Boolean,val rowA: VisibleRect?,val rowB: VisibleRect?,
        val summary: VisibleRect?,val geometry: Geometry)

    private fun history(child: AiReadAloudUsageRecordActivity,task: Int,labelA: String,labelB: String,
                        count: Int,selected: Int): HistoryState = main("actual owned usage rows") {
        val same=resumed.get()===child && child.taskId==task && !child.isTaskRoot &&
            !child.isFinishing && !child.isDestroyed
        val active=same && child.hasWindowFocus() && focusedTop(child)===child.window.decorView
        val refs=if(active) focusedNodes(child) else emptyList()
        fun rectFor(label:String)=refs.filter { it.text(label) && rect(it)!=null }.singleOrNull()?.let(::rect)
        val summary=child.findViewById<TextView>(R.id.tv_summary)
        val expected=if(count==2)
            "全部类型 · 全部书籍 · 2 条 · 已选 $selected\n输入 18 · 缓存 3 · 输出 7 · 总 25"
        else "全部类型 · 全部书籍 · 1 条 · 已选 $selected\n输入 11 · 缓存 2 · 输出 4 · 总 15"
        val displayed=summary?.let { if(it.text.toString()==expected) nativeRect(it) else null }
        val recycler=child.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.recycler_view)
        val insets=ViewCompat.getRootWindowInsets(child.window.decorView)
        val system=insets?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val display=child.windowManager.currentWindowMetrics.bounds
        val valid=display.left==0 && display.top==0 && display.height()>display.width() &&
            insets?.isVisible(WindowInsetsCompat.Type.ime())==false && system!=null
        val g=if(valid && system!=null && insets!=null) Geometry(display.width(),display.height(),system.top,display.height()-system.bottom,
            insets.getInsets(WindowInsetsCompat.Type.ime()).bottom,
            insets.getInsets(WindowInsetsCompat.Type.systemGestures()).left) else Geometry(-1,-1,-1,-1,-1,-1)
        HistoryState(same,active,recycler?.adapter?.itemCount ?: -1,if(displayed!=null) selected else -1,
            child.onBackPressedDispatcher.hasEnabledCallbacks(),rectFor(labelA),rectFor(labelB),displayed,g)
    }

    private fun stableHistory(child: AiReadAloudUsageRecordActivity,task: Int,labelA: String,labelB: String,
                              count: Int,selected: Int): HistoryState {
        var prior: HistoryState?=null;var stable=0;var result: HistoryState?=null
        await("stable visible actual usage rows ($count/$selected)") {
            nextFrame()
            val current=history(child,task,labelA,labelB,count,selected)
            val valid=current.sameChild && current.foreground && current.rowCount==count &&
                current.selectedCount==selected && current.summary!=null && current.rowB!=null &&
                (if(count==2) current.rowA!=null else current.rowA==null) && !current.callbackOwned &&
                current.geometry.width>0 && current.geometry.imeBottom==0
            stable=if(valid && current==prior) stable+1 else if(valid) 1 else 0
            prior=current
            if(stable>=3) result=current
            stable>=3
        }
        return checkNotNull(result)
    }

    private fun sameHistoryDuringNative(child: AiReadAloudUsageRecordActivity,task: Int,labelA: String,labelB: String,
                                        count: Int,selected: Int): HistoryState {
        val current=history(child,task,labelA,labelB,count,selected)
        assertTrue(current.sameChild && current.foreground && current.rowCount==count &&
            current.selectedCount==selected && current.summary!=null && current.rowB!=null &&
            (if(count==2) current.rowA!=null else current.rowA==null) && !current.callbackOwned)
        return current
    }

    private fun stateReceipt(file: File,phase: String,state: HistoryState,stable: Boolean) {
        fun bit(b:Boolean)=if(b)1 else 0
        file.appendText(listOf(phase,SystemClock.uptimeMillis(),bit(state.sameChild),bit(state.foreground),
            state.rowCount,state.selectedCount,bit(state.callbackOwned),bit(state.rowA!=null),
            bit(state.rowB!=null),bit(state.summary!=null),if(stable)3 else 0).joinToString("\t")+"\n")
    }

    private fun modalOwner(child: AiReadAloudUsageRecordActivity): View? = main("exact independent confirmation window") {
        val top=focusedTop(child) ?: return@main null
        if(top===child.window.decorView || child.hasWindowFocus()) return@main null
        val refs=focusedNodes(child)
        if(listOf("删除记录","确定删除选中的 1 条消耗记录？",
                child.getString(R.string.delete),child.getString(R.string.cancel)).all { label ->
                refs.count { it.top===top && it.text(label) && rect(it)!=null }==1
            }) top else null
    }

    private fun awaitModal(child: AiReadAloudUsageRecordActivity): View {
        var result: View?=null
        await("visible exact selected-delete confirmation") { result=modalOwner(child);result!=null }
        return checkNotNull(result)
    }

    private fun openSelectedConfirm(child: AiReadAloudUsageRecordActivity): View {
        clickNative(child, child.getString(androidx.appcompat.R.string.abc_action_menu_overflow_description),false)
        clickNative(child,"删除选中",true)
        return awaitModal(child)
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

    private fun snapshot(dir: File, phase: String, window: Boolean = false) {
        capture(dir,phase)
        if (window) dump(dir,phase,"window","dumpsys window --proto",16 * 1024 * 1024)
    }

    private data class GesturePlan(val width: Int, val height: Int, val safeTop: Int, val safeBottom: Int,
        val imeBottom: Int, val edge: Int, val x: Int, val y: Int, val endX: Int)

    private fun plan(state: Geometry): GesturePlan {
        check(state.width > 0 && state.height > state.width &&
            state.safeTop >= 0 && state.safeBottom > state.safeTop &&
            state.imeBottom == 0 && state.leftGesture > 1)
        val y = state.safeTop + (state.safeBottom - state.safeTop) / 2
        val endX = state.width * 4 / 5
        check(y > state.safeTop && y < state.safeBottom && endX > state.leftGesture)
        return GesturePlan(state.width,state.height,state.safeTop,state.safeBottom,
            state.imeBottom,state.leftGesture,1,y,endX)
    }

    /** Global physical edge Back. A reverse is a real reverse movement
     * followed by CANCEL; completing uses UP only. No key Back or direct callback. */
    private fun gesture(label: String, state: Geometry, receipt: File, cancel: Boolean = false,
                        reverseHeld: (() -> Unit)? = null, held: () -> Unit = {}) {
        val p = plan(state)
        val downTime = SystemClock.uptimeMillis()
        var x = p.x
        var down = 0; var forwards = 0; var reverse = 0; var up = 0; var cancelled = 0
        fun send(action: Int) {
            assertTrue("USAGE_HISTORY physical input rejected", bounded("physical global edge") {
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

    @Test fun actualUsageHistoryNativeBackAndDialogOwnership() {
        requireFixture()
        val dir=File(ctx.filesDir,"visual-device-instrumentation/usage-history-native-back")
        check(!dir.exists() && dir.mkdirs())
        val metrics=File(dir,"metrics.txt")
        metrics.writeText("sdk=36 scope=USAGE_HISTORY_NATIVE_BACK parent=ACTUAL_AUDIO_RESOURCE_ROLE source=GLOBAL_TOUCHSCREEN\n")
        val gestures=File(dir,"gestures.tsv")
        gestures.writeText("gesture\twidth\theight\tsafeTop\tsafeBottom\timeBottom\tleftGesture\tx\ty\tendX\tdown\tforwards\treverse\tup\tcancel\n")
        val states=File(dir,"states.tsv")
        states.writeText("phase\tuptimeMs\tsameChild\twindowFocus\trowCount\tselectedCount\tbackOwned\trowAVisible\trowBVisible\tsummaryVisible\tstableFrames\n")
        val dao=appDb.aiReadAloudUsageRecordDao
        // Fail before any write if this is not a fresh empty synthetic ledger.
        check(dao.list(limit=3).isEmpty())
        val token=UUID.randomUUID().toString()
        val aBatch="A11-A-"+token.take(8);val bBatch="A11-B-"+token.take(8)
        val a=AiReadAloudUsageRecord(bookUrl="usage-history-fixture:$token",bookName="Owned fixture A",
            chapterTitle="Synthetic chapter A",batchName=aBatch,modelId="fixture-only",
            inputTokens=7,cachedInputTokens=1,outputTokens=3,totalTokens=10,createdAt=2L)
        val b=AiReadAloudUsageRecord(bookUrl="usage-history-other:$token",bookName="Owned fixture B",
            chapterTitle="Synthetic chapter B",batchName=bBatch,modelId="fixture-only",
            inputTokens=11,cachedInputTokens=2,outputTokens=4,totalTokens=15,createdAt=1L)
        val labelA="多角色 · 成功 · $aBatch";val labelB="多角色 · 成功 · $bBatch"
        val inserted=linkedMapOf<Long,AiReadAloudUsageRecord>()
        val prefs=ctx.defaultSharedPreferences
        val savedDesign=prefs.all.filterKeys { it in UiDesignPreferences.keys }
        val oldEink=AppConfig.isEInkMode
        val app=ctx.applicationContext as Application
        val tracker=object: Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a:Activity,b:Bundle?) {}
            override fun onActivityStarted(a:Activity) {}
            override fun onActivityResumed(a:Activity) { resumed.set(a) }
            override fun onActivityPaused(a:Activity) { resumed.compareAndSet(a,null) }
            override fun onActivityStopped(a:Activity) {}
            override fun onActivitySaveInstanceState(a:Activity,b:Bundle) {}
            override fun onActivityDestroyed(a:Activity) { resumed.compareAndSet(a,null) }
        }
        main("register exact fixture") { app.registerActivityLifecycleCallbacks(tracker) }
        try {
            AppConfig.isEInkMode=false
            UiDesignPreferences.write(ctx,UiDesignPreferences.read(ctx).copy(engine=UiDesignEngine.MATERIAL_EXPRESSIVE,glass=false))
            val aId=dao.insert(a);check(aId>0);inserted[aId]=a.copy(id=aId)
            val bId=dao.insert(b);check(bId>0 && bId!=aId);inserted[bId]=b.copy(id=bId)
            fun exactRows(aPresent:Boolean) {
                val expected=if(aPresent) inserted.values.toList() else listOf(checkNotNull(inserted[bId]))
                assertEquals(expected.toSet(),dao.list(limit=3).toSet())
                assertEquals(expected.toSet(),dao.records(listOf(aId,bId)).toSet())
                assertFalse(BaseReadAloudService.isRun);assertFalse(AudioPlayService.isRun)
            }
            exactRows(true)
            ActivityScenario.launch(AboutActivity::class.java).use { scenario ->
                // Production public entry, not a direct usage-history intent.
                scenario.onActivity { AudioResourceManagementActivity.start(it,AudioResourceManagementActivity.Section.ROLE) }
                val parent=page(AudioResourceManagementActivity::class.java)
                val task=parent.taskId
                val fragment=main("exact actual ROLE section") {
                    val f=parent.supportFragmentManager.findFragmentById(R.id.audioResourceContent)
                    check(f is ReadAloudConfigDialog.ReadAloudPreferenceFragment &&
                        f.tag=="audioResource:ROLE" && f.subpage==null)
                    f as ReadAloudConfigDialog.ReadAloudPreferenceFragment
                }
                var child:AiReadAloudUsageRecordActivity?=null
                fun awaitParent() {
                    assertSame(parent,page(AudioResourceManagementActivity::class.java))
                    var prior:VisibleRect?=null;var stable=0
                    await("settled same real ROLE section and usage row") {
                        nextFrame()
                        val current=main("exact same ROLE fragment") {
                            check(parent.supportFragmentManager.findFragmentById(R.id.audioResourceContent)===fragment &&
                                fragment.subpage==null && fragment.tag=="audioResource:ROLE")
                            focusedNodes(parent).singleOrNull { it.text("消耗记录") && rect(it)!=null }?.let(::rect)
                        }
                        stable=if(current!=null && current==prior)stable+1 else if(current!=null)1 else 0
                        prior=current;stable>=3
                    }
                }
                try {
                    scrollForUsageRow(parent);awaitParent()
                    capture(dir,"parent-before")
                    click(parent,"消耗记录",requireTouchTarget=true)
                    val owned=page(AiReadAloudUsageRecordActivity::class.java);child=owned
                    assertEquals(task,owned.taskId);assertFalse(owned.isTaskRoot)
                    val before=stableHistory(owned,task,labelA,labelB,2,0)
                    exactRows(true);stateReceipt(states,"quiet-before",before,true)
                    snapshot(dir,"quiet-before",window=true)
                    assertEquals(before,history(owned,task,labelA,labelB,2,0))
                    gesture("quiet-cancel",before.geometry,gestures,cancel=true,reverseHeld={
                        val r=sameHistoryDuringNative(owned,task,labelA,labelB,2,0)
                        exactRows(true);stateReceipt(states,"quiet-cancel-reversed",r,false)
                        snapshot(dir,"quiet-cancel-reversed",window=true)
                    }) {
                        val r=sameHistoryDuringNative(owned,task,labelA,labelB,2,0)
                        exactRows(true);stateReceipt(states,"quiet-cancel-held",r,false)
                        snapshot(dir,"quiet-cancel-held",window=true)
                    }
                    assertSame(owned,page(AiReadAloudUsageRecordActivity::class.java))
                    val cancelled=stableHistory(owned,task,labelA,labelB,2,0)
                    exactRows(true);stateReceipt(states,"quiet-after-cancel",cancelled,true)
                    snapshot(dir,"quiet-after-cancel",window=true)
                    metrics.appendText("QUIET_NATIVE_CANCEL_EXACT_CHILD_AND_BOTH_ROWS_UNCHANGED=PASS\n")

                    click(owned,labelA,requireTouchTarget=true,longPress=true)
                    val selected=stableHistory(owned,task,labelA,labelB,2,1)
                    exactRows(true);stateReceipt(states,"selection-before",selected,true)
                    capture(dir,"selection-before")
                    val modal=openSelectedConfirm(owned)
                    exactRows(true);capture(dir,"delete-confirm")
                    val modalGeometry=geometry(owned)
                    check(modalOwner(owned)===modal)
                    gesture("modal-cancel",modalGeometry,gestures) {
                        check(modalOwner(owned)===modal);exactRows(true)
                        capture(dir,"delete-confirm-held")
                    }
                    assertSame(owned,page(AiReadAloudUsageRecordActivity::class.java))
                    val retained=stableHistory(owned,task,labelA,labelB,2,1)
                    exactRows(true);stateReceipt(states,"delete-confirm-cancelled",retained,true)
                    capture(dir,"delete-confirm-cancelled")
                    metrics.appendText("PHYSICAL_BACK_DISMISSES_EXACT_DELETE_CONFIRM_ONLY_AND_PRESERVES_SELECTION_AND_BOTH_ROWS=PASS\n")

                    // Explicitly confirm deletion of exactly one synthetic selected
                    // row in an empty-at-admission fixture. Never clear all.
                    val confirmed=openSelectedConfirm(owned)
                    exactRows(true);check(modalOwner(owned)===confirmed)
                    capture(dir,"delete-confirm-positive")
                    requireOffline()
                    click(owned,owned.getString(R.string.delete))
                    assertSame(owned,page(AiReadAloudUsageRecordActivity::class.java))
                    val after=stableHistory(owned,task,labelA,labelB,1,0)
                    exactRows(false);stateReceipt(states,"quiet-before-commit",after,true)
                    snapshot(dir,"quiet-before-commit",window=true)
                    metrics.appendText("EXPLICIT_SELECTED_DELETE_REMOVES_ONLY_ONE_SYNTHETIC_ROW_OTHER_EXACT=PASS\n")
                    assertEquals(after,history(owned,task,labelA,labelB,1,0))
                    gesture("quiet-commit",after.geometry,gestures) {
                        val r=sameHistoryDuringNative(owned,task,labelA,labelB,1,0)
                        exactRows(false);stateReceipt(states,"quiet-commit-held",r,false)
                        snapshot(dir,"quiet-commit-held",window=true)
                    }
                    awaitParent();assertTrue(main("exact usage child terminal"){owned.isFinishing||owned.isDestroyed})
                    exactRows(false);snapshot(dir,"parent-return",window=true)
                    metrics.appendText("QUIET_NATIVE_COMMIT_EXACT_ROLE_PARENT_AND_OTHER_ROW_UNCHANGED=PASS\n")
                } finally {
                    // Teardown only: exact owned Activity refs, never invoke a
                    // production deletion or Back callback for test acceptance.
                    val owned=child
                    if(owned!=null) {
                        await("fixture child deletion no longer owns Back") {
                            main("exact child teardown eligibility") {
                                owned.isFinishing || owned.isDestroyed ||
                                    !owned.onBackPressedDispatcher.hasEnabledCallbacks()
                            }
                        }
                        main("close exact usage child") {
                            if(!owned.isFinishing&&!owned.isDestroyed&&owned.taskId==task)owned.finish()
                        }
                    }
                    main("close exact role parent") {
                        if(!parent.isFinishing&&!parent.isDestroyed&&parent.taskId==task)parent.finish()
                    }
                }
            }
        } finally {
            main("unregister exact fixture") { app.unregisterActivityLifecycleCallbacks(tracker) }
            try {
                // Never clear the ledger; only delete verified exact inserted
                // records. An unexpected record fails closed and is untouched.
                for((id,row) in inserted) {
                    dao.records(listOf(id)).singleOrNull()?.let {
                        check(it==row);dao.delete(id)
                    }
                    assertTrue(dao.records(listOf(id)).isEmpty())
                }
                assertTrue(dao.list(limit=3).isEmpty())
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
        metrics.appendText("EXACT_SYNTHETIC_LEDGER_REMOVED_OFFLINE_NO_ACTIVE_SERVICE=PASS\n")
    }
}
