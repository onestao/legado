package io.legado.app.ui.config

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
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.ui.main.ai.AiWorldBookConfig
import io.legado.app.ui.main.ai.AiWorldBookEntry
import io.legado.app.help.config.AppConfig
import io.legado.app.help.ai.AiWorldBookManager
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

/** Actual world-book UI Back ownership only; no external import, no service/provider. */
@RunWith(AndroidJUnit4::class)
class WorldBookBackDeviceTest {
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
            throw AssertionError("WORLD_BOOK_A12 main deadline: $label", e)
        }
    }

    private fun <T> bounded(label: String, block: () -> T): T {
        val task = FutureTask(Callable { block() })
        Thread(task, "world-book-a12-bounded").apply { isDaemon = true; start() }
        try { return task.get(8, TimeUnit.SECONDS) }
        catch (e: ExecutionException) { throw (e.cause ?: e) }
        catch (e: TimeoutException) { task.cancel(true); throw AssertionError("WORLD_BOOK_A12 deadline: $label", e) }
    }

    private fun await(label: String, predicate: () -> Boolean) {
        val stop = SystemClock.uptimeMillis() + 15_000L
        while (SystemClock.uptimeMillis() < stop) {
            if (predicate()) return
            SystemClock.sleep(80)
        }
        fail("WORLD_BOOK_A12 actual state missing: $label")
    }

    private fun requireOffline() {
        val pipes = inst.uiAutomation.executeShellCommandRw("/system/bin/sh")
        try {
            assertTrue(bounded("offline") {
                val script = "set -eu\n" +
                    "test \"\$(settings get global airplane_mode_on)\" = 1\n" +
                    "test -z \"\$(ip -4 route show default)\"\n" +
                    "test -z \"\$(ip -6 route show default)\"\n" +
                    "printf 'WORLD_BOOK_A12_OFFLINE_OK\\n'\n"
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
                    n < bytes.size && String(bytes, 0, n, Charsets.UTF_8) == "WORLD_BOOK_A12_OFFLINE_OK\n"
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
        val top=focusedTop(card) ?: return emptyList()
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
        bounded("actual world-book click") {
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


    private fun ownedFixtureMarker(): Boolean {
        val token=InstrumentationRegistry.getArguments().getString("legadoWorldBookBackOwner") ?: return false
        return token.matches(Regex("[a-f0-9]{48}")) && runCatching {
            val marker=File(ctx.dataDir,"world-book-a12-fixture-owner")
            marker.isFile && !java.nio.file.Files.isSymbolicLink(marker.toPath()) &&
                marker.length()==48L && marker.canonicalFile.parentFile==ctx.dataDir.canonicalFile &&
                marker.readText(Charsets.US_ASCII)==token
        }.getOrDefault(false)
    }

    private fun requireFixture() {
        require(ctx.packageName == "io.legado.app.tts.test" && ctx.applicationInfo.uid == android.os.Process.myUid())
        require(InstrumentationRegistry.getArguments().getString("legadoWorldBookBackFixture") == "disposable-emulator-only")
        require(Build.VERSION.SDK_INT == 36 && (Build.FINGERPRINT.lowercase().contains("generic") ||
            Build.MODEL.lowercase().contains("sdk")))
        require(Settings.Secure.getInt(ctx.contentResolver, "navigation_mode", -1) == 2)
        require(ownedFixtureMarker())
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
            error("WORLD_BOOK_A12 frame deadline")
        }
    }

    private data class ScrollTarget(val top: View,val token: android.os.IBinder,val owner: ViewRootForTest,
        val nodeId: Int,val point: VisibleRect,val offset: Float,val max: Float)

    private fun scrollTarget(parent: ConfigActivity): ScrollTarget? = main("actual AI settings list scroll owner") {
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

    private fun visibleWorldBookRow(parent: ConfigActivity): Boolean = main("fully usable world-book entry") {
        val min=48f*ctx.resources.displayMetrics.density-1f
        focusedNodes(parent).filter { it.text("世界书管理") && rect(it)!=null }.any { ref ->
            generateSequence(ref.node) { it.parent }.firstOrNull {
                it.config.getOrNull(SemanticsActions.OnClick)?.action!=null &&
                    it.config.getOrNull(SemanticsProperties.Disabled)==null
            }?.let { rect(ref.copy(node=it)) }?.let { it.width>=min && it.height>=min }==true
        }
    }

    private fun scrollForWorldBookRow(parent: ConfigActivity) {
        repeat(12) {
            if (visibleWorldBookRow(parent)) return
            var prior: ScrollTarget?=null
            var target: ScrollTarget?=null
            await("stable actual AI settings scroll lane") {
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
            bounded("actual AI settings scroll") {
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
            await("actual AI settings list moved or target appeared") {
                visibleWorldBookRow(parent) || scrollTarget(parent)?.let {
                    it.top===exact.top && it.token==exact.token && it.owner===exact.owner &&
                        it.nodeId==exact.nodeId && it.offset!=exact.offset
                }==true
            }
        }
        check(visibleWorldBookRow(parent)) { "AI world-book row not reached by bounded physical scroll" }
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

    private fun plan(state: Geometry): GesturePlan {
        check(state.width > 0 && state.height > state.width && state.safeTop >= 0 &&
            state.safeBottom > state.safeTop && state.imeBottom>=0 && state.leftGesture>1)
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
            assertTrue("WORLD_BOOK_A12 physical input rejected", bounded("physical global edge") {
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


    private data class Geometry(val width:Int,val height:Int,val safeTop:Int,val safeBottom:Int,
        val imeBottom:Int,val leftGesture:Int)

    private fun geometry(child:AiWorldBookManageActivity):Geometry=main("actual edge geometry") {
        check(resumed.get()===child&&!child.isFinishing&&!child.isDestroyed)
        val insets=checkNotNull(ViewCompat.getRootWindowInsets(child.window.decorView))
        val ime=insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
        val system=insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val display=child.windowManager.currentWindowMetrics.bounds
        check(display.left==0&&display.top==0&&display.height()>display.width())
        Geometry(display.width(),display.height(),system.top,display.height()-maxOf(system.bottom,ime),
            ime,insets.getInsets(WindowInsetsCompat.Type.systemGestures()).left)
    }

    private data class FieldState(val top:View,val token:android.os.IBinder,val owner:ViewRootForTest,
        val nodeId:Int,val point:VisibleRect,val focused:Boolean,val imeVisible:Int,
        val imeBottom:Int,val backOwned:Boolean)

    private fun field(child:AiWorldBookManageActivity,label:String?,value:String):FieldState? =
        main("exact visible world-book editable") {
            if(resumed.get()!==child||!child.hasWindowFocus()||child.isFinishing||child.isDestroyed)return@main null
            val refs=focusedNodes(child)
            val candidates=refs.filter {
                it.top===child.window.decorView&&rect(it)!=null&&
                    it.node.config.getOrNull(SemanticsProperties.EditableText)?.text==value&&
                    it.node.config.getOrNull(SemanticsActions.SetText)?.action!=null
            }
            val match=(if(label==null) candidates.singleOrNull() else {
                // The label may be a child of the editor or its decoration.
                // Use the nearest actual common ancestor containing one field,
                // never choose among multiple blank fields by screen position.
                val anchors=refs.filter{it.text(label)&&rect(it)!=null}
                val hits=anchors.mapNotNull{anchor->
                    generateSequence(anchor.node){it.parent}.mapNotNull{ancestor->
                        candidates.filter{candidate->candidate.owner===anchor.owner&&
                            generateSequence(candidate.node){it.parent}.any{it.id==ancestor.id}}
                            .singleOrNull()
                    }.firstOrNull()
                }.distinctBy{it.owner to it.node.id}
                hits.singleOrNull() ?: if(anchors.isEmpty()&&value.isNotEmpty())candidates.singleOrNull() else null
            }) ?: return@main null
            val insets=ViewCompat.getRootWindowInsets(child.window.decorView)
            val visible=when(insets?.isVisible(WindowInsetsCompat.Type.ime())){true->1;false->0;null->-1}
            FieldState(match.top,match.top.windowToken ?: return@main null,match.owner,match.node.id,
                rect(match) ?: return@main null,
                match.node.config.getOrNull(SemanticsProperties.Focused)==true,
                visible,insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: -1,
                child.onBackPressedDispatcher.hasEnabledCallbacks())
        }

    private fun stableField(child:AiWorldBookManageActivity,label:String?,value:String,
                            predicate:(FieldState)->Boolean):FieldState {
        var previous:FieldState?=null;var stable=0;var result:FieldState?=null
        await("stable exact world-book field") {
            nextFrame()
            val current=field(child,label,value)
            val valid=current!=null&&predicate(current)
            stable=if(valid&&current==previous)stable+1 else if(valid)1 else 0
            previous=current
            if(stable>=3)result=current
            stable>=3
        }
        return checkNotNull(result)
    }

    private fun tapField(child:AiWorldBookManageActivity,label:String?,value:String,before:FieldState) {
        assertEquals(before,field(child,label,value))
        bounded("actual field pointer") {
            val down=SystemClock.uptimeMillis()
            fun send(action:Int):Boolean {
                val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,before.point.centerX,before.point.centerY,0)
                event.source=InputDevice.SOURCE_TOUCHSCREEN
                return try{inst.uiAutomation.injectInputEvent(event,true)}finally{event.recycle()}
            }
            assertTrue(send(MotionEvent.ACTION_DOWN));var released=false
            try{SystemClock.sleep(40);assertTrue(send(MotionEvent.ACTION_UP));released=true}
            finally{if(!released)send(MotionEvent.ACTION_CANCEL)}
        }
    }

    private fun enterRaw(child:AiWorldBookManageActivity,label:String?,original:String,changed:String):FieldState {
        val before=stableField(child,label,original){it.imeVisible==0&&it.imeBottom==0}
        tapField(child,label,original,before)
        val focused=stableField(child,label,original){it.focused&&it.imeVisible==1&&it.imeBottom>0}
        main("actual focused fixture text input") {
            val ref=focusedNodes(child).single {
                it.top===focused.top&&it.owner===focused.owner&&it.node.id==focused.nodeId&&
                    rect(it)!=null&&it.node.config.getOrNull(SemanticsProperties.EditableText)?.text==original&&
                    it.node.config.getOrNull(SemanticsProperties.Focused)==true
            }
            assertTrue(checkNotNull(ref.node.config.getOrNull(SemanticsActions.SetText)?.action).invoke(AnnotatedString(changed)))
        }
        // Text injection is limited to the actual focused synthetic field.
        // Every Back, popup and confirm button uses physical global input.
        return stableField(child,label,changed){it.focused&&it.imeVisible==1&&it.imeBottom>0&&it.backOwned}
    }

    /** Card expansion is owned by the visible name's clickable ancestor,
     * but its center includes destructive sibling actions. Tap the exact
     * name text rectangle, never the whole card/ancestor center. */
    private fun clickCardName(child:AiWorldBookManageActivity,name:String) {
        data class Target(val top:View,val token:android.os.IBinder,val owner:ViewRootForTest,
                          val nodeId:Int,val point:VisibleRect)
        fun current():Target?=main("exact world-book name touch region") {
            val ref=focusedNodes(child).singleOrNull{
                it.top===child.window.decorView&&it.text(name)&&rect(it)!=null
            } ?: return@main null
            val click=generateSequence(ref.node){it.parent}.firstOrNull{
                it.config.getOrNull(SemanticsActions.OnClick)?.action!=null&&
                    it.config.getOrNull(SemanticsProperties.Disabled)==null
            } ?: return@main null
            val area=rect(ref) ?: return@main null
            val ownerArea=rect(ref.copy(node=click)) ?: return@main null
            if(area.left<ownerArea.left||area.top<ownerArea.top||area.right>ownerArea.right||area.bottom>ownerArea.bottom)
                return@main null
            Target(ref.top,ref.top.windowToken ?: return@main null,ref.owner,ref.node.id,area)
        }
        var prior:Target?=null;var exact:Target?=null
        await("stable safe card name"){val now=current();val same=now!=null&&now==prior;prior=now;if(same)exact=now;same}
        val t=checkNotNull(exact);assertEquals(t,current())
        bounded("actual card name pointer"){
            val down=SystemClock.uptimeMillis()
            fun send(action:Int):Boolean{
                val e=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,t.point.centerX,t.point.centerY,0)
                e.source=InputDevice.SOURCE_TOUCHSCREEN
                return try{inst.uiAutomation.injectInputEvent(e,true)}finally{e.recycle()}
            }
            assertTrue(send(MotionEvent.ACTION_DOWN));var released=false
            try{SystemClock.sleep(40);assertTrue(send(MotionEvent.ACTION_UP));released=true}
            finally{if(!released)send(MotionEvent.ACTION_CANCEL)}
        }
    }

    private fun rootField(child:AiWorldBookManageActivity,query:String,nameA:String,nameB:String,
                          entryTitle:String?,expectExpanded:Boolean,quiet:Boolean=false):FieldState {
        var result:FieldState?=null;var previous:FieldState?=null;var stable=0
        await("actual root query, scope and expansion") {
            nextFrame()
            val current=field(child,null,query)
            val valid=current!=null&&current.imeVisible==0&&current.imeBottom==0&&
                visibleText(child,"世界书")&&visibleText(child,nameA)&&
                (if(query.isBlank())true else !visibleText(child,nameB))&&
                (entryTitle==null || visibleText(child,entryTitle)==expectExpanded)&&
                (!quiet || !current.backOwned&&!current.focused)
            stable=if(valid&&current==previous)stable+1 else if(valid)1 else 0
            previous=current
            if(stable>=3)result=current
            stable>=3
        }
        return checkNotNull(result)
    }

    private fun awaitTitle(child:AiWorldBookManageActivity,title:String) {
        await("actual editor title") {
            visibleText(child,title)&&main("same editor activity"){resumed.get()===child&&child.hasWindowFocus()&&
                !child.isFinishing&&!child.isDestroyed}&&guarded(child)
        }
    }

    private fun sameRoot(child:AiWorldBookManageActivity,query:String):FieldState {
        val f=checkNotNull(field(child,null,query))
        assertTrue(visibleText(child,"世界书"))
        return f
    }

    private fun stateReceipt(file:File,phase:String,kind:String,state:FieldState,stable:Boolean){
        fun bit(b:Boolean)=if(b)1 else 0
        file.appendText(listOf(phase,SystemClock.uptimeMillis(),kind,bit(state.focused),state.imeVisible,
            state.imeBottom,bit(state.backOwned),if(stable)3 else 0).joinToString("\t")+"\n")
    }

    private fun popupOwner(child:AiWorldBookManageActivity,labels:List<String>):View? =
        main("actual independent world-book popup/modal") {
            val top=focusedTop(child) ?: return@main null
            if(top===child.window.decorView||child.hasWindowFocus())return@main null
            val refs=focusedNodes(child)
            top.takeIf{labels.all{label->refs.count{it.top===top&&it.text(label)&&rect(it)!=null}==1}}
        }
    private fun awaitPopup(child:AiWorldBookManageActivity,labels:List<String>):View {
        var result:View?=null
        await("exact independent popup"){result=popupOwner(child,labels);result!=null}
        return checkNotNull(result)
    }
    private val menuLabels=listOf("新增世界书","本地导入","网络导入","粘贴导入")
    private val discardLabels=listOf("放弃未保存的修改？","继续编辑","放弃")

    @Test fun actualWorldBookNativeBackImeSearchAndNestedDrafts() {
        requireFixture()
        val dir=File(ctx.filesDir,"visual-device-instrumentation/world-book-a12")
        check(!dir.exists()&&dir.mkdirs())
        val metrics=File(dir,"metrics.txt")
        metrics.writeText("sdk=36 scope=WORLD_BOOK_A12 parent=ACTUAL_AI_SETTINGS source=GLOBAL_TOUCHSCREEN\n")
        val gestures=File(dir,"gestures.tsv")
        gestures.writeText("gesture\twidth\theight\tsafeTop\tsafeBottom\timeBottom\tleftGesture\tx\ty\tendX\tdown\tforwards\treverse\tup\tcancel\n")
        val states=File(dir,"states.tsv")
        states.writeText("phase\tuptimeMs\tvalueKind\tfieldFocus\timeVisible\timeBottom\tbackOwned\tstableFrames\n")
        val prefs=ctx.defaultSharedPreferences
        // Fresh fixture must have no original raw world-book preference and
        // no configured AI provider/model. Never touch a real library.
        check(!prefs.contains(PreferKey.aiWorldBookList)&&AppConfig.aiWorldBookList.isEmpty()&&
            AppConfig.aiProviderList.isEmpty()&&AppConfig.aiModelConfigList.isEmpty())
        val token=UUID.randomUUID().toString().take(8)
        val nameA="World fixture A $token";val nameB="World fixture B $token"
        val entry=AiWorldBookEntry(title="Fixture entry $token",content="Synthetic entry not for a provider",keys=listOf("fixture"))
        val a=AiWorldBookConfig(name=nameA,description="Fixture A",order=0,entries=listOf(entry))
        val b=AiWorldBookConfig(name=nameB,description="Fixture B",order=1)
        val savedDesign=prefs.all.filterKeys{it in UiDesignPreferences.keys}
        val oldEink=AppConfig.isEInkMode
        var expected:List<AiWorldBookConfig>?=null
        var expectedRaw:String?=null
        val app=ctx.applicationContext as Application
        val tracker=object:Application.ActivityLifecycleCallbacks{
            override fun onActivityCreated(a:Activity,b:Bundle?){}
            override fun onActivityStarted(a:Activity){}
            override fun onActivityResumed(a:Activity){resumed.set(a)}
            override fun onActivityPaused(a:Activity){resumed.compareAndSet(a,null)}
            override fun onActivityStopped(a:Activity){}
            override fun onActivitySaveInstanceState(a:Activity,b:Bundle){}
            override fun onActivityDestroyed(a:Activity){resumed.compareAndSet(a,null)}
        }
        main("register world-book fixture"){app.registerActivityLifecycleCallbacks(tracker)}
        try {
            main("seed exact synthetic worldbooks"){
                check(ownedFixtureMarker()&&!prefs.contains(PreferKey.aiWorldBookList)&&AppConfig.aiWorldBookList.isEmpty())
                AppConfig.isEInkMode=false
                UiDesignPreferences.write(ctx,UiDesignPreferences.read(ctx).copy(engine=UiDesignEngine.MATERIAL_EXPRESSIVE,glass=false))
                AppConfig.aiWorldBookList=listOf(a,b)
                expected=AppConfig.aiWorldBookList
                expectedRaw=checkNotNull(prefs.getString(PreferKey.aiWorldBookList,null))
                check(expected!!.map{it.id}.toSet()==setOf(a.id,b.id)&&
                    expected!!.single{it.id==a.id}.entries.single().id==entry.id)
            }
            fun unchanged(){
                check(ownedFixtureMarker()&&AppConfig.aiWorldBookList==expected&&
                    prefs.getString(PreferKey.aiWorldBookList,null)==expectedRaw)
                assertFalse(BaseReadAloudService.isRun);assertFalse(AudioPlayService.isRun)
            }
            unchanged()
            val intent=Intent(ctx,ConfigActivity::class.java).putExtra("configTag",ConfigTag.AI_CONFIG)
            ActivityScenario.launch<ConfigActivity>(intent).use{scenario->
                val parent=page(ConfigActivity::class.java);val task=parent.taskId
                var fragment:AiConfigFragment?=null
                await("actual AI settings fragment"){
                    fragment=main("exact AI settings owner"){
                        parent.supportFragmentManager.findFragmentById(R.id.configFrameLayout) as? AiConfigFragment
                    }
                    fragment!=null
                }
                val exactFragment=checkNotNull(fragment)
                fun awaitParent(){
                    assertSame(parent,page(ConfigActivity::class.java))
                    var previous:VisibleRect?=null;var stable=0
                    await("settled actual AI settings and world-book entry"){
                        nextFrame()
                        val current=main("same AI settings fragment"){
                            check(parent.intent.getStringExtra("configTag")==ConfigTag.AI_CONFIG&&
                                parent.supportFragmentManager.findFragmentById(R.id.configFrameLayout)===exactFragment)
                            focusedNodes(parent).singleOrNull{it.text("世界书管理")&&rect(it)!=null}?.let(::rect)
                        }
                        stable=if(current!=null&&current==previous)stable+1 else if(current!=null)1 else 0
                        previous=current;stable>=3
                    }
                }
                var child:AiWorldBookManageActivity?=null
                try{
                    scrollForWorldBookRow(parent);awaitParent();capture(dir,"parent-before")
                    click(parent,"世界书管理",false,requireTouchTarget=true)
                    val owned=page(AiWorldBookManageActivity::class.java);child=owned
                    assertEquals(task,owned.taskId);assertFalse(owned.isTaskRoot)
                    val before=rootField(owned,"",nameA,nameB,entry.title,false,quiet=true)
                    check(visibleText(owned,nameB));unchanged()
                    stateReceipt(states,"quiet-before","EMPTY",before,true)
                    snapshot(dir,"quiet-before",window=true)
                    gesture("quiet-cancel",geometry(owned),gestures,cancel=true,reverseHeld={
                        val r=sameRoot(owned,"");assertFalse(r.backOwned);unchanged()
                        stateReceipt(states,"quiet-cancel-reversed","EMPTY",r,false)
                        snapshot(dir,"quiet-cancel-reversed",window=true)
                    }){
                        val r=sameRoot(owned,"");assertFalse(r.backOwned);unchanged()
                        stateReceipt(states,"quiet-cancel-held","EMPTY",r,false)
                        snapshot(dir,"quiet-cancel-held",window=true)
                    }
                    assertSame(owned,page(AiWorldBookManageActivity::class.java))
                    val cancelled=rootField(owned,"",nameA,nameB,entry.title,false,quiet=true)
                    unchanged();stateReceipt(states,"quiet-after-cancel","EMPTY",cancelled,true)
                    snapshot(dir,"quiet-after-cancel",window=true)
                    metrics.appendText("QUIET_NATIVE_CANCEL_EXACT_CHILD_AND_RECORDS_UNCHANGED=PASS\n")

                    val space=enterRaw(owned,null,""," ")
                    unchanged();stateReceipt(states,"root-ime-before","SPACE",space,true)
                    snapshot(dir,"root-ime-before",window=true,ime=true)
                    gesture("root-ime",geometry(owned),gestures){
                        val r=checkNotNull(field(owned,null," "));assertTrue(r.backOwned)
                        unchanged();stateReceipt(states,"root-ime-held","SPACE",r,false)
                        snapshot(dir,"root-ime-held",window=true,ime=true)
                    }
                    val hidden=stableField(owned,null," "){it.imeVisible==0&&it.imeBottom==0&&it.backOwned}
                    unchanged();stateReceipt(states,"root-ime-after","SPACE",hidden,true)
                    snapshot(dir,"root-ime-after",window=true,ime=true)
                    gesture("root-query",geometry(owned),gestures)
                    val cleared=rootField(owned,"",nameA,nameB,entry.title,false,quiet=true)
                    unchanged();stateReceipt(states,"root-query-cleared","EMPTY",cleared,true)
                    capture(dir,"root-query-cleared")
                    metrics.appendText("FIRST_PHYSICAL_BACK_HIDES_IME_RETAINS_RAW_SPACE_SECOND_CLEARS_EXACT_QUERY=PASS\n")

                    // The actual Add popup has an independent focusable window.
                    click(owned,"新增",false,matchDescription=true)
                    val menu=awaitPopup(owned,menuLabels);capture(dir,"add-menu")
                    gesture("add-popup-back",geometry(owned),gestures){
                        check(popupOwner(owned,menuLabels)===menu);unchanged()
                    }
                    rootField(owned,"",nameA,nameB,entry.title,false,quiet=true)
                    unchanged();capture(dir,"add-menu-cancelled")
                    metrics.appendText("PHYSICAL_BACK_DISMISSES_ADD_POPUP_ONLY_NO_IMPORT=PASS\n")

                    // Filter exactly one synthetic book, preserving this raw
                    // query throughout all nested return and discard paths.
                    enterRaw(owned,null,"",nameA)
                    gesture("root-filter-ime",geometry(owned),gestures)
                    val filtered=rootField(owned,nameA,nameA,nameB,entry.title,false)
                    unchanged();stateReceipt(states,"root-filtered","FILTER",filtered,true)

                    click(owned,"编辑",false)
                    awaitTitle(owned,"编辑世界书")
                    stableField(owned,"名称",nameA){it.imeVisible==0&&it.backOwned}
                    gesture("clean-book-back",geometry(owned),gestures)
                    val cleanReturn=rootField(owned,nameA,nameA,nameB,entry.title,false)
                    unchanged();stateReceipt(states,"clean-book-return","FILTER",cleanReturn,true)
                    capture(dir,"clean-book-return")
                    metrics.appendText("CLEAN_NESTED_BACK_RETURNS_LOCAL_LIST_WITH_QUERY_NO_WRITE=PASS\n")

                    fun exerciseDirty(prefix:String,title:String,label:String,original:String,changed:String,
                                      expanded:Boolean) {
                        awaitTitle(owned,title)
                        val dirty=enterRaw(owned,label,original,changed)
                        unchanged()
                        check(dirty.point.left>1f) // actual global edge is outside the editable field
                        gesture("$prefix-ime",geometry(owned),gestures)
                        val hiddenDraft=stableField(owned,label,changed){it.imeVisible==0&&it.imeBottom==0&&it.backOwned}
                        unchanged();stateReceipt(states,"$prefix-ime-hidden","DIRTY",hiddenDraft,true)
                        gesture("$prefix-dirty-back",geometry(owned),gestures)
                        awaitPopup(owned,discardLabels);unchanged();capture(dir,"$prefix-discard-prompt")
                        click(owned,"继续编辑",false)
                        awaitTitle(owned,title)
                        val retained=stableField(owned,label,changed){it.imeVisible==0&&it.imeBottom==0&&it.backOwned}
                        unchanged();stateReceipt(states,"$prefix-retained","DIRTY",retained,true)
                        capture(dir,"$prefix-retained")
                        gesture("$prefix-discard-back",geometry(owned),gestures)
                        awaitPopup(owned,discardLabels);unchanged()
                        click(owned,"放弃",false)
                        val returned=rootField(owned,nameA,nameA,nameB,entry.title,expanded)
                        unchanged();stateReceipt(states,"$prefix-returned","FILTER",returned,true)
                        capture(dir,"$prefix-returned")
                    }

                    click(owned,"编辑",false)
                    // Exact trailing whitespace is dirty even though the old
                    // save normalization would trim it from the name.
                    exerciseDirty("book","编辑世界书","名称",nameA,nameA+" ",false)
                    metrics.appendText("DIRTY_BOOK_RAW_WHITESPACE_CONTINUE_RETAINS_DISCARD_LOCAL_NO_WRITE=PASS\n")

                    clickCardName(owned,nameA)
                    rootField(owned,nameA,nameA,nameB,entry.title,true)
                    click(owned,"新增条目",false)
                    exerciseDirty("entry","新增条目","条目名称","","Fixture unsaved entry ",true)
                    metrics.appendText("DIRTY_ENTRY_CONTINUE_RETAINS_DISCARD_PRESERVES_EXPANSION_NO_WRITE=PASS\n")

                    // Open the paste editor but never submit or start any import.
                    click(owned,"新增",false,matchDescription=true)
                    awaitPopup(owned,menuLabels)
                    click(owned,"粘贴导入",false)
                    exerciseDirty("paste","导入世界书 JSON","JSON",""," {\"fixture\":true} ",true)
                    metrics.appendText("DIRTY_PASTE_JSON_CONTINUE_RETAINS_DISCARD_NO_IMPORT=PASS\n")

                    val originalExport=AiWorldBookManager.exportStandardWorldBook(
                        checkNotNull(expected).single{it.id==a.id}).toString(2)
                    click(owned,"导出",false)
                    exerciseDirty("export","$nameA · 导出 JSON","JSON",originalExport,originalExport+" ",true)
                    metrics.appendText("DIRTY_EXPORT_JSON_CONTINUE_RETAINS_DISCARD_NO_WRITE=PASS\n")

                    // Return to quiet root. The expanded row was retained by
                    // every nested return; collapse it explicitly for a clear
                    // two-record native preview, not as part of Back.
                    clickCardName(owned,nameA)
                    rootField(owned,nameA,nameA,nameB,entry.title,false)
                    gesture("root-filter-clear",geometry(owned),gestures)
                    val ready=rootField(owned,"",nameA,nameB,entry.title,false,quiet=true)
                    assertTrue(visibleText(owned,nameB));unchanged()
                    stateReceipt(states,"quiet-before-commit","EMPTY",ready,true)
                    snapshot(dir,"quiet-before-commit",window=true)
                    gesture("quiet-commit",geometry(owned),gestures){
                        val r=sameRoot(owned,"");assertFalse(r.backOwned);unchanged()
                        stateReceipt(states,"quiet-commit-held","EMPTY",r,false)
                        snapshot(dir,"quiet-commit-held",window=true)
                    }
                    awaitParent()
                    assertTrue(main("exact world-book child terminal"){owned.isFinishing||owned.isDestroyed})
                    unchanged();snapshot(dir,"parent-return",window=true)
                    metrics.appendText("QUIET_NATIVE_COMMIT_EXACT_AI_SETTINGS_PARENT_RECORDS_UNCHANGED=PASS\n")
                }finally{
                    child?.let{owned->main("teardown only exact world-book child"){
                        if(!owned.isFinishing&&!owned.isDestroyed&&owned.taskId==task)owned.finish()
                    }}
                }
            }
        }finally{
            main("unregister world-book fixture"){app.unregisterActivityLifecycleCallbacks(tracker)}
            try{
                main("remove only exact synthetic worldbooks"){
                    // If unexpected data appeared, fail closed and leave it
                    // untouched; the disposable guest is the teardown boundary.
                    val actual=AppConfig.aiWorldBookList
                    if(expected!=null) {
                        check(ownedFixtureMarker()&&actual==expected&&
                            prefs.getString(PreferKey.aiWorldBookList,null)==expectedRaw)
                        AppConfig.aiWorldBookList=emptyList()
                    }
                    check(AppConfig.aiWorldBookList.isEmpty()&&!prefs.contains(PreferKey.aiWorldBookList))
                }
            }finally{
                AppConfig.isEInkMode=oldEink
                assertTrue(prefs.edit().also{editor->
                    UiDesignPreferences.keys.forEach{editor.remove(it)}
                    savedDesign.forEach{(k,v)->when(v){
                        is Boolean->editor.putBoolean(k,v)
                        is String->editor.putString(k,v)
                        is Int->editor.putInt(k,v)
                        is Long->editor.putLong(k,v)
                        is Float->editor.putFloat(k,v)
                        is Set<*>->editor.putStringSet(k,v.filterIsInstance<String>().toSet())
                        else->error("unsupported fixture design preference")
                    }}
                }.commit())
                assertEquals(savedDesign,prefs.all.filterKeys{it in UiDesignPreferences.keys})
            }
        }
        requireOffline();check(ownedFixtureMarker())
        metrics.appendText("EXACT_SYNTHETIC_WORLD_BOOKS_REMOVED_OFFLINE_NO_REAL_IMPORT_OR_SERVICE=PASS\n")
    }

    @Test fun actualWorldBookRemainingPopupNestedDraftsAndNativeCommit() {
        requireFixture()
        val dir=File(ctx.filesDir,"visual-device-instrumentation/world-book-remainder-a12")
        check(!dir.exists()&&dir.mkdirs())
        val metrics=File(dir,"metrics.txt")
        metrics.writeText("sdk=36 scope=WORLD_BOOK_REMAINDER_A12 parent=ACTUAL_AI_SETTINGS source=GLOBAL_TOUCHSCREEN_AND_SYSTEM_BACK_KEY\n")
        val gestures=File(dir,"gestures.tsv")
        gestures.writeText("gesture\twidth\theight\tsafeTop\tsafeBottom\timeBottom\tleftGesture\tx\ty\tendX\tdown\tforwards\treverse\tup\tcancel\n")
        val states=File(dir,"states.tsv")
        states.writeText("phase\tuptimeMs\tvalueKind\tfieldFocus\timeVisible\timeBottom\tbackOwned\tstableFrames\n")
        val prefs=ctx.defaultSharedPreferences
        // Fresh fixture must have no original raw world-book preference and
        // no configured AI provider/model. Never touch a real library.
        check(!prefs.contains(PreferKey.aiWorldBookList)&&AppConfig.aiWorldBookList.isEmpty()&&
            AppConfig.aiProviderList.isEmpty()&&AppConfig.aiModelConfigList.isEmpty())
        val token=UUID.randomUUID().toString().take(8)
        val nameA="World fixture A $token";val nameB="World fixture B $token"
        val entry=AiWorldBookEntry(title="Fixture entry $token",content="Synthetic entry not for a provider",keys=listOf("fixture"))
        val a=AiWorldBookConfig(name=nameA,description="Fixture A",order=0,entries=listOf(entry))
        val b=AiWorldBookConfig(name=nameB,description="Fixture B",order=1)
        val savedDesign=prefs.all.filterKeys{it in UiDesignPreferences.keys}
        val oldEink=AppConfig.isEInkMode
        var expected:List<AiWorldBookConfig>?=null
        var expectedRaw:String?=null
        val app=ctx.applicationContext as Application
        val tracker=object:Application.ActivityLifecycleCallbacks{
            override fun onActivityCreated(a:Activity,b:Bundle?){}
            override fun onActivityStarted(a:Activity){}
            override fun onActivityResumed(a:Activity){resumed.set(a)}
            override fun onActivityPaused(a:Activity){resumed.compareAndSet(a,null)}
            override fun onActivityStopped(a:Activity){}
            override fun onActivitySaveInstanceState(a:Activity,b:Bundle){}
            override fun onActivityDestroyed(a:Activity){resumed.compareAndSet(a,null)}
        }
        main("register world-book fixture"){app.registerActivityLifecycleCallbacks(tracker)}
        try {
            main("seed exact synthetic worldbooks"){
                check(ownedFixtureMarker()&&!prefs.contains(PreferKey.aiWorldBookList)&&AppConfig.aiWorldBookList.isEmpty())
                AppConfig.isEInkMode=false
                UiDesignPreferences.write(ctx,UiDesignPreferences.read(ctx).copy(engine=UiDesignEngine.MATERIAL_EXPRESSIVE,glass=false))
                AppConfig.aiWorldBookList=listOf(a,b)
                expected=AppConfig.aiWorldBookList
                expectedRaw=checkNotNull(prefs.getString(PreferKey.aiWorldBookList,null))
                check(expected!!.map{it.id}.toSet()==setOf(a.id,b.id)&&
                    expected!!.single{it.id==a.id}.entries.single().id==entry.id)
            }
            fun unchanged(){
                check(ownedFixtureMarker()&&AppConfig.aiWorldBookList==expected&&
                    prefs.getString(PreferKey.aiWorldBookList,null)==expectedRaw)
                assertFalse(BaseReadAloudService.isRun);assertFalse(AudioPlayService.isRun)
            }
            unchanged()
            val intent=Intent(ctx,ConfigActivity::class.java).putExtra("configTag",ConfigTag.AI_CONFIG)
            ActivityScenario.launch<ConfigActivity>(intent).use{scenario->
                val parent=page(ConfigActivity::class.java);val task=parent.taskId
                var fragment:AiConfigFragment?=null
                await("actual AI settings fragment"){
                    fragment=main("exact AI settings owner"){
                        parent.supportFragmentManager.findFragmentById(R.id.configFrameLayout) as? AiConfigFragment
                    }
                    fragment!=null
                }
                val exactFragment=checkNotNull(fragment)
                fun awaitParent(){
                    assertSame(parent,page(ConfigActivity::class.java))
                    var previous:VisibleRect?=null;var stable=0
                    await("settled actual AI settings and world-book entry"){
                        nextFrame()
                        val current=main("same AI settings fragment"){
                            check(parent.intent.getStringExtra("configTag")==ConfigTag.AI_CONFIG&&
                                parent.supportFragmentManager.findFragmentById(R.id.configFrameLayout)===exactFragment)
                            focusedNodes(parent).singleOrNull{it.text("世界书管理")&&rect(it)!=null}?.let(::rect)
                        }
                        stable=if(current!=null&&current==previous)stable+1 else if(current!=null)1 else 0
                        previous=current;stable>=3
                    }
                }
                var child:AiWorldBookManageActivity?=null
                try{
                    scrollForWorldBookRow(parent);awaitParent();capture(dir,"parent-before")
                    click(parent,"世界书管理",false,requireTouchTarget=true)
                    val owned=page(AiWorldBookManageActivity::class.java);child=owned
                    assertEquals(task,owned.taskId);assertFalse(owned.isTaskRoot)
                    val before=rootField(owned,"",nameA,nameB,entry.title,false,quiet=true)
                    check(visibleText(owned,nameB));unchanged()
                    stateReceipt(states,"remainder-before","EMPTY",before,true)
                    snapshot(dir,"remainder-before",window=true)
                    // The actual focusable popup sits away from both display
                    // edges; a left-edge DOWN outside can dismiss it by an
                    // outside-touch route before Back is completed. Exercise
                    // genuine global system BACK key, not an outside touch,
                    // and do not claim a native predictive gesture for it.
                    click(owned,"新增",false,matchDescription=true)
                    val menu=awaitPopup(owned,menuLabels);capture(dir,"add-menu")
                    check(popupOwner(owned,menuLabels)===menu);unchanged()
                    val downTime=SystemClock.uptimeMillis()
                    fun sendBackKey(action:Int) {
                        val e=android.view.KeyEvent(downTime,SystemClock.uptimeMillis(),action,
                            android.view.KeyEvent.KEYCODE_BACK,0,0,
                            android.view.KeyCharacterMap.VIRTUAL_KEYBOARD,0,0,InputDevice.SOURCE_KEYBOARD)
                        assertTrue("actual global BACK key rejected",bounded("physical button-style global BACK") {
                            inst.uiAutomation.injectInputEvent(e,true)
                        })
                    }
                    sendBackKey(android.view.KeyEvent.ACTION_DOWN)
                    sendBackKey(android.view.KeyEvent.ACTION_UP)
                    rootField(owned,"",nameA,nameB,entry.title,false,quiet=true)
                    assertSame(owned,page(AiWorldBookManageActivity::class.java))
                    check(popupOwner(owned,menuLabels)==null && visibleText(owned,nameB));unchanged()
                    capture(dir,"add-menu-cancelled")
                    File(dir,"key-back.tsv").writeText("stage\tsource\tkeyCode\tdown\tup\n"+
                        "add-popup-back\tKEYBOARD\t4\t1\t1\n")
                    metrics.appendText("GLOBAL_SYSTEM_BACK_KEY_DISMISSES_ADD_POPUP_ONLY_NO_IMPORT=PASS\n")

                    // Filter exactly one synthetic book, preserving this raw
                    // query throughout all nested return and discard paths.
                    enterRaw(owned,null,"",nameA)
                    gesture("root-filter-ime",geometry(owned),gestures)
                    val filtered=rootField(owned,nameA,nameA,nameB,entry.title,false)
                    unchanged();stateReceipt(states,"root-filtered","FILTER",filtered,true)

                    click(owned,"编辑",false)
                    awaitTitle(owned,"编辑世界书")
                    stableField(owned,"名称",nameA){it.imeVisible==0&&it.backOwned}
                    gesture("clean-book-back",geometry(owned),gestures)
                    val cleanReturn=rootField(owned,nameA,nameA,nameB,entry.title,false)
                    unchanged();stateReceipt(states,"clean-book-return","FILTER",cleanReturn,true)
                    capture(dir,"clean-book-return")
                    metrics.appendText("CLEAN_NESTED_BACK_RETURNS_LOCAL_LIST_WITH_QUERY_NO_WRITE=PASS\n")

                    fun exerciseDirty(prefix:String,title:String,label:String,original:String,changed:String,
                                      expanded:Boolean) {
                        awaitTitle(owned,title)
                        val dirty=enterRaw(owned,label,original,changed)
                        unchanged()
                        check(dirty.point.left>1f) // actual global edge is outside the editable field
                        gesture("$prefix-ime",geometry(owned),gestures)
                        val hiddenDraft=stableField(owned,label,changed){it.imeVisible==0&&it.imeBottom==0&&it.backOwned}
                        unchanged();stateReceipt(states,"$prefix-ime-hidden","DIRTY",hiddenDraft,true)
                        gesture("$prefix-dirty-back",geometry(owned),gestures)
                        awaitPopup(owned,discardLabels);unchanged();capture(dir,"$prefix-discard-prompt")
                        click(owned,"继续编辑",false)
                        awaitTitle(owned,title)
                        val retained=stableField(owned,label,changed){it.imeVisible==0&&it.imeBottom==0&&it.backOwned}
                        unchanged();stateReceipt(states,"$prefix-retained","DIRTY",retained,true)
                        capture(dir,"$prefix-retained")
                        gesture("$prefix-discard-back",geometry(owned),gestures)
                        awaitPopup(owned,discardLabels);unchanged()
                        click(owned,"放弃",false)
                        val returned=rootField(owned,nameA,nameA,nameB,entry.title,expanded)
                        unchanged();stateReceipt(states,"$prefix-returned","FILTER",returned,true)
                        capture(dir,"$prefix-returned")
                    }

                    click(owned,"编辑",false)
                    // Exact trailing whitespace is dirty even though the old
                    // save normalization would trim it from the name.
                    exerciseDirty("book","编辑世界书","名称",nameA,nameA+" ",false)
                    metrics.appendText("DIRTY_BOOK_RAW_WHITESPACE_CONTINUE_RETAINS_DISCARD_LOCAL_NO_WRITE=PASS\n")

                    clickCardName(owned,nameA)
                    rootField(owned,nameA,nameA,nameB,entry.title,true)
                    click(owned,"新增条目",false)
                    exerciseDirty("entry","新增条目","条目名称","","Fixture unsaved entry ",true)
                    metrics.appendText("DIRTY_ENTRY_CONTINUE_RETAINS_DISCARD_PRESERVES_EXPANSION_NO_WRITE=PASS\n")

                    // Open the paste editor but never submit or start any import.
                    click(owned,"新增",false,matchDescription=true)
                    awaitPopup(owned,menuLabels)
                    click(owned,"粘贴导入",false)
                    exerciseDirty("paste","导入世界书 JSON","JSON",""," {\"fixture\":true} ",true)
                    metrics.appendText("DIRTY_PASTE_JSON_CONTINUE_RETAINS_DISCARD_NO_IMPORT=PASS\n")

                    val originalExport=AiWorldBookManager.exportStandardWorldBook(
                        checkNotNull(expected).single{it.id==a.id}).toString(2)
                    click(owned,"导出",false)
                    exerciseDirty("export","$nameA · 导出 JSON","JSON",originalExport,originalExport+" ",true)
                    metrics.appendText("DIRTY_EXPORT_JSON_CONTINUE_RETAINS_DISCARD_NO_WRITE=PASS\n")

                    // Return to quiet root. The expanded row was retained by
                    // every nested return; collapse it explicitly for a clear
                    // two-record native preview, not as part of Back.
                    clickCardName(owned,nameA)
                    rootField(owned,nameA,nameA,nameB,entry.title,false)
                    gesture("root-filter-clear",geometry(owned),gestures)
                    val ready=rootField(owned,"",nameA,nameB,entry.title,false,quiet=true)
                    assertTrue(visibleText(owned,nameB));unchanged()
                    stateReceipt(states,"quiet-before-commit","EMPTY",ready,true)
                    snapshot(dir,"quiet-before-commit",window=true)
                    gesture("quiet-commit",geometry(owned),gestures){
                        val r=sameRoot(owned,"");assertFalse(r.backOwned);unchanged()
                        stateReceipt(states,"quiet-commit-held","EMPTY",r,false)
                        snapshot(dir,"quiet-commit-held",window=true)
                    }
                    awaitParent()
                    assertTrue(main("exact world-book child terminal"){owned.isFinishing||owned.isDestroyed})
                    unchanged();snapshot(dir,"parent-return",window=true)
                    metrics.appendText("QUIET_NATIVE_COMMIT_EXACT_AI_SETTINGS_PARENT_RECORDS_UNCHANGED=PASS\n")
                }finally{
                    child?.let{owned->main("teardown only exact world-book child"){
                        if(!owned.isFinishing&&!owned.isDestroyed&&owned.taskId==task)owned.finish()
                    }}
                }
            }
        }finally{
            main("unregister world-book fixture"){app.unregisterActivityLifecycleCallbacks(tracker)}
            try{
                main("remove only exact synthetic worldbooks"){
                    // If unexpected data appeared, fail closed and leave it
                    // untouched; the disposable guest is the teardown boundary.
                    val actual=AppConfig.aiWorldBookList
                    if(expected!=null) {
                        check(ownedFixtureMarker()&&actual==expected&&
                            prefs.getString(PreferKey.aiWorldBookList,null)==expectedRaw)
                        AppConfig.aiWorldBookList=emptyList()
                    }
                    check(AppConfig.aiWorldBookList.isEmpty()&&!prefs.contains(PreferKey.aiWorldBookList))
                }
            }finally{
                AppConfig.isEInkMode=oldEink
                assertTrue(prefs.edit().also{editor->
                    UiDesignPreferences.keys.forEach{editor.remove(it)}
                    savedDesign.forEach{(k,v)->when(v){
                        is Boolean->editor.putBoolean(k,v)
                        is String->editor.putString(k,v)
                        is Int->editor.putInt(k,v)
                        is Long->editor.putLong(k,v)
                        is Float->editor.putFloat(k,v)
                        is Set<*>->editor.putStringSet(k,v.filterIsInstance<String>().toSet())
                        else->error("unsupported fixture design preference")
                    }}
                }.commit())
                assertEquals(savedDesign,prefs.all.filterKeys{it in UiDesignPreferences.keys})
            }
        }
        requireOffline();check(ownedFixtureMarker())
        metrics.appendText("EXACT_SYNTHETIC_WORLD_BOOKS_REMOVED_OFFLINE_NO_REAL_IMPORT_OR_SERVICE=PASS\n")
    }
}
