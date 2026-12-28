package io.legado.app.ui.book.character

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.legado.app.BuildConfig
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.entities.ReadAloudSpeakerGroup
import io.legado.app.data.entities.ReadAloudSpeakerGroupItem
import io.legado.app.help.character.BookCharacterIdentityMigrator
import io.legado.app.help.knowledge.KnowledgeStore
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechRouteAvailability
import io.legado.app.help.readaloud.speech.SpeechVoiceGroupRepository
import io.legado.app.model.ReadBook
import io.legado.app.service.AudioPlayService
import io.legado.app.service.BaseReadAloudService
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Real role-library entry, actual CASTING screen and Room writes on a disposable
 * offline guest only. Declared synthetic HTTP metadata, no synthesis/AI call. */
@RunWith(AndroidJUnit4::class)
class KnowledgeCastingUiDeviceTest {
    private val inst=InstrumentationRegistry.getInstrumentation()
    private val context=inst.targetContext
    private val automation=inst.uiAutomation
    private val args=InstrumentationRegistry.getArguments()
    private val owner=args.getString("casting_ui_owner").orEmpty()
    private val ownerRoot=context.dataDir.canonicalFile
    private val filesRoot=context.filesDir.canonicalFile
    private val marker=File(ownerRoot,"knowledge-casting-ui-fixture-owner")
    private val output=File(filesRoot,"knowledge-casting-ui-target")
    // Fixed-enum failure receipt plus bounded owned synthetic target geometry/crop only.
    // Never record raw exception messages, stacks, credentials or a UI dump.
    private enum class Phase {
        OFFLINE_PREFLIGHT, OUTPUT_CREATE, FRESH_DATA, LOOPBACK_SETUP, BOOK_SEED, CATALOG_SEED,
        ROLE_SEED, LIBRARY_LAUNCH, LIBRARY_READY, CAST_ENTRY, CAST_OWNER,
        GROUP_INITIAL, GROUP_DESELECT, GROUP_RESELECT, PREVIEW_REQUEST, PREVIEW_READY,
        PREVIEW_SELECTION, PREVIEW_DB, PREVIEW_CAPTURE, APPLY_OPEN, APPLY_CONFIRM, APPLY_RESULT,
        APPLY_DB, APPLY_CAPTURE, UNDO_OPEN, UNDO_PREVIEW_CAPTURE, UNDO_CONFIRM, UNDO_RESULT,
        UNDO_DB, UNDO_CAPTURE, NO_SYNTHESIS, CLEANUP_ACTIVITY, CLEANUP_DATA, CLEANUP_OFFLINE,
        RESULT_WRITE, V3_POOL_OPEN, V3_POOL_SCOPE, V3_POOL_PREVIEW, V3_POOL_SAVE,
        V3_AUTO_SELECT, V3_EXCLUDE_FIRST_ACTION, V3_EXCLUDE_FIRST_STATE,
        V3_EXCLUDE_SECOND_ACTION, V3_EXCLUDE_SECOND_STATE,
        V3_ALL_POOL_PREVIEW, V3_AUTO_PREVIEW, V3_AUTO_APPLY, V3_AUTO_UNDO
    }
    private enum class FailureKind { ASSERTION, PRECONDITION, INTERRUPTED, TIMEOUT, EXCEPTION, ERROR }
    private enum class CleanupState { NOT_STARTED, IN_PROGRESS, PASS, FAILED }
    private var phase=Phase.OFFLINE_PREFLIGHT
    private var failure:Pair<Phase,FailureKind>?=null
    private var cleanupState=CleanupState.NOT_STARTED
    private var outputOwned=false
    private var diagnosticCastingOwner:Pair<String,String>?=null
    private var diagnosticExpectedPoolCount:Int?=null

    private fun rememberFailure(t:Throwable) {
        if(failure!=null)return
        val kind=when(t){
            is InterruptedException -> FailureKind.INTERRUPTED
            is TimeoutException -> FailureKind.TIMEOUT
            is AssertionError -> FailureKind.ASSERTION
            is IllegalArgumentException,is IllegalStateException -> FailureKind.PRECONDITION
            is Exception -> FailureKind.EXCEPTION
            else -> FailureKind.ERROR
        }
        failure=phase to kind
    }

    private fun writeOwnedFailureReceipt(){
        requireOwner()
        if(!outputOwned){
            // Never open or replace a pre-existing output directory.
            check(!output.exists()&&output.mkdirs());outputOwned=true
        }
        check(output.isDirectory&&output.canonicalFile==output.absoluteFile)
        val target=File(output,"failure-stage.json")
        check(target.canonicalFile==target.absoluteFile&&target.createNewFile())
        val (failedPhase,kind)=checkNotNull(failure)
        target.writeText(JSONObject().put("phase",failedPhase.name)
            .put("failureKind",kind.name).put("cleanupState",cleanupState.name).toString(2))
        requireOwner()
    }

    private fun requireOwner() {
        check(BuildConfig.DEBUG&&context.packageName=="io.legado.app.tts.test"&&
            context.applicationInfo.uid==android.os.Process.myUid())
        check(args.getString("casting_ui_fixture")=="disposable-emulator-only")
        check(Build.VERSION.SDK_INT==36&&Build.FINGERPRINT==args.getString("casting_ui_fingerprint")&&
            (Build.FINGERPRINT.contains("sdk_gphone",true)||Build.FINGERPRINT.contains("generic",true)))
        check(context.dataDir.canonicalFile==ownerRoot&&context.filesDir.canonicalFile==filesRoot)
        check(owner.matches(Regex("[0-9a-f]{48}"))&&marker.isFile&&marker.canonicalFile==marker.absoluteFile&&marker.readText()==owner)
        check(output.canonicalFile==output.absoluteFile&&output.parentFile==filesRoot)
    }

    private fun offline(){
        requireOwner()
        val pipes=automation.executeShellCommandRw("/system/bin/sh")
        val task=FutureTask(Callable {
            val script="set -eu\n"+
                "airplane=\$(settings get global airplane_mode_on)\n"+
                "route4=\$(ip -4 route show default)\nroute6=\$(ip -6 route show default)\n"+
                "test \"\$airplane\" = 1\ntest -z \"\$route4\"\ntest -z \"\$route6\"\n"+
                "printf 'CAST_OFFLINE_OK\\n'\n"
            ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use{it.write(script.toByteArray(Charsets.UTF_8))}
            ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use{
                val bytes=ByteArray(40);var n=0
                while(n<bytes.size){val count=it.read(bytes,n,bytes.size-n);if(count<0)break;if(count>0)n+=count}
                n<bytes.size&&String(bytes,0,n,Charsets.UTF_8)=="CAST_OFFLINE_OK\n"
            }
        })
        try {
            Thread(task,"casting-fixture-offline").apply{isDaemon=true;start()}
            try{assertTrue("Verified airplane and absent IPv4/IPv6 default routes",task.get(10,TimeUnit.SECONDS))}
            catch(f:ExecutionException){throw(f.cause?:f)}
            catch(_:TimeoutException){throw AssertionError("Casting fixture offline command deadline")}
        }finally{
            if(!task.isDone)task.cancel(true)
            pipes.forEach{runCatching{it.close()}}
        }
        requireOwner()
        assertNull(ReadBook.book)
        assertFalse(BaseReadAloudService.isRun);assertFalse(AudioPlayService.isRun)
    }

    private fun nodes(root:AccessibilityNodeInfo?):List<AccessibilityNodeInfo>{
        if(root==null)return emptyList()
        return buildList{add(root);for(i in 0 until root.childCount)addAll(nodes(root.getChild(i)))}
    }
    private fun visibleNodes()=nodes(automation.rootInActiveWindow).filter{
        it.isVisibleToUser&&it.packageName?.toString()==context.packageName
    }
    private fun exact(n:AccessibilityNodeInfo,label:String)=n.text?.toString()==label||n.contentDescription?.toString()==label
    private fun waitFor(label:String,match:()->AccessibilityNodeInfo?):AccessibilityNodeInfo{
        val end=SystemClock.uptimeMillis()+15000L
        while(SystemClock.uptimeMillis()<end){match()?.let{return it};SystemClock.sleep(100)}
        // Capture non-action label/viewport failures too, before the fixture finally cleans up.
        runCatching { captureOwnedPreActionFailure(label) }
        throw AssertionError("Actual casting UI missing: "+label)
    }
    private fun text(label:String)=waitFor(label){visibleNodes().firstOrNull{exact(it,label)}}
    private fun click(label:String)=clickNode(label)
    private fun scrollFind(label:String):AccessibilityNodeInfo{
        revealScroll(label){visibleNodes().singleOrNull{exact(it,label)}!=null}
        return text(label)
    }

    // Match exact counter phrase even when Compose merges whole lines into
    // the containing semantics node. Numeric equality is still strict.
    // Never dump arbitrary node text or infer a label from nearby controls.
    private val poolCounterPattern=Regex("""(?m)^[\p{Zs}\t]*全部可用音色[\p{Zs}\t]+([0-9]{1,5})[\p{Zs}\t]*种[\p{Zs}\t]*·[\p{Zs}\t]*本次排除[\p{Zs}\t]+([0-9]{1,5})[\p{Zs}\t]*种[\p{Zs}\t\r]*$""")
    private data class PoolCounter(val available:Int,val excluded:Int)
    private fun poolCounters(node:AccessibilityNodeInfo):List<PoolCounter> =
        listOfNotNull(node.text?.toString(),node.contentDescription?.toString()).distinct()
            .flatMap{value->poolCounterPattern.findAll(value).map{m->
                PoolCounter(m.groupValues[1].toInt(),m.groupValues[2].toInt())
            }.toList()}.distinct()
    private fun scrollPoolCounter(expected:Int):PoolCounter{
        check(expected>0)
        diagnosticExpectedPoolCount=expected
        // A visible but discrepant number is a different failure than no
        // counter in the viewport: stop scrolling so it remains observable.
        revealScroll("全部可用音色"){visibleNodes().any{poolCounters(it).isNotEmpty()}}
        val counter=waitFor("全部可用音色 $expected 种 · 本次排除 0 种"){
            val matches=visibleNodes().map{it to poolCounters(it)}.filter{it.second.isNotEmpty()}
            // No nearest-match, no lower bound, no arbitrary count. Every
            // visible exact counter must agree with the independent lease.
            if(matches.isNotEmpty()&&matches.flatMap{it.second}.distinct()==listOf(PoolCounter(expected,0)))
                matches.first().first else null
        }
        // Independent fresh observation immediately before returning proof.
        // Do not accept a stale or contradictory accessibility snapshot.
        val exact=PoolCounter(expected,0)
        if(!counter.refresh()||!counter.isVisibleToUser||counter.packageName?.toString()!=context.packageName||
            poolCounters(counter)!=listOf(exact)||
            visibleNodes().flatMap(::poolCounters).distinct()!=listOf(exact)){
            runCatching{captureOwnedPreActionFailure("全部可用音色 $expected 种 · 本次排除 0 种")}
            throw AssertionError("Actual default pool counter changed before receipt")
        }
        val observed=poolCounters(counter).single()
        diagnosticExpectedPoolCount=null
        return observed
    }

    private fun scrollClick(label:String)=clickNode(label,reveal=true)
    private fun refreshPoolAndWait(){
        scrollClick("刷新可用音色")
        var consecutive=0
        // Fresh accessibility observations; the subsequent actual preview
        // independently rejects the stale original source guard if refresh failed.
        SystemClock.sleep(250)
        waitFor("Refreshed casting pool ready"){
            val node=visibleNodes().singleOrNull{exact(it,"预览配音方案")}?.takeIf{entry->
                generateSequence(entry){it.parent}.any{it.isVisibleToUser&&it.isEnabled&&it.isClickable}
            }
            consecutive=if(node!=null)consecutive+1 else 0
            node?.takeIf{consecutive>=2}
        }
    }

    private data class PhysicalTouchReceipt(
        val windowId:Int,val rootBounds:Rect,val labelBounds:Rect,val actionBounds:Rect,
        val viewportBounds:Rect,val x:Int,val y:Int,val checked:Boolean?=null
    )
    private data class StablePhysicalTouch(val receipt:PhysicalTouchReceipt,val observe:()->PhysicalTouchReceipt?)

    private fun exactViewport(label:AccessibilityNodeInfo,action:AccessibilityNodeInfo,
                              root:AccessibilityNodeInfo):Rect? {
        fun scrollOwner(node:AccessibilityNodeInfo)=generateSequence(node.parent){it.parent}
            .firstOrNull{it.isScrollable&&it.isVisibleToUser}
        val a=scrollOwner(label);val b=scrollOwner(action)
        val viewport=when{
            a!=null&&b!=null&&a==b -> b
            a==null&&b==null -> root
            else -> return null
        }
        if(!viewport.refresh()||!viewport.isVisibleToUser||viewport.windowId!=action.windowId)return null
        return Rect().also(viewport::getBoundsInScreen).takeUnless{it.isEmpty}
    }

    private fun labelTouchObservation(label:String,dialogTitle:String?):PhysicalTouchReceipt? {
        val root=automation.rootInActiveWindow?:return null
        val visible=nodes(root).filter{it.isVisibleToUser&&it.packageName?.toString()==context.packageName}
        val prompt=if(dialogTitle!=null)visible.singleOrNull{exact(it,dialogTitle)}?:return null else null
        if(prompt!=null&&(!prompt.refresh()||!exact(prompt,checkNotNull(dialogTitle))||!prompt.isVisibleToUser))return null
        val target=visible.singleOrNull{exact(it,label)&&(prompt==null||it.windowId==prompt.windowId)}?:return null
        if(!target.refresh()||!exact(target,label)||!target.isVisibleToUser)return null
        val action=generateSequence(target){it.parent}.firstOrNull{it.windowId==target.windowId&&it.isVisibleToUser&&
            it.isEnabled&&it.isClickable&&it.actionList.any{item->item.id==AccessibilityNodeInfo.ACTION_CLICK}}?:return null
        if(!action.refresh()||!target.refresh()||!exact(target,label)||!target.isVisibleToUser||
            !action.isVisibleToUser||!action.isEnabled||!action.isClickable||action.windowId!=target.windowId||
            action.actionList.none{it.id==AccessibilityNodeInfo.ACTION_CLICK})return null
        if(prompt!=null&&(!prompt.refresh()||!exact(prompt,checkNotNull(dialogTitle))||prompt.windowId!=action.windowId))return null
        if(!root.refresh()||!root.isVisibleToUser||root.windowId!=action.windowId)return null
        val labelRect=Rect().also(target::getBoundsInScreen)
        val actionRect=Rect().also(action::getBoundsInScreen)
        val rootRect=Rect().also(root::getBoundsInScreen)
        val viewport=exactViewport(target,action,root)?:return null
        if(labelRect.isEmpty||actionRect.isEmpty||!actionRect.contains(labelRect)||!rootRect.contains(actionRect)||
            !viewport.contains(labelRect))return null
        if(!viewport.contains(actionRect)){
            // The exact pending-review tab uses a minimum touch target slightly
            // taller than its horizontal scroll row. Only its vertical hit slop
            // may extend outside: the entire real label and its tap center must
            // still lie inside the freshly proven action/viewport intersection.
            if(dialogTitle!=null||label!="待确认 1"||phase !in setOf(Phase.V3_ALL_POOL_PREVIEW,Phase.V3_AUTO_PREVIEW)||
                !listOf("核对与确认","全部 5","保留 4","共选择 1 项").all{expected->
                    visible.singleOrNull{exact(it,expected)&&it.windowId==action.windowId}?.let{
                        it.refresh()&&it.isVisibleToUser&&exact(it,expected)
                    }==true
                })return null
            if(actionRect.left<viewport.left||actionRect.right>viewport.right||
                actionRect.top>=viewport.top||actionRect.bottom<=viewport.bottom||
                kotlin.math.abs(actionRect.centerY()-viewport.centerY())>1)return null
            val clipped=Rect(actionRect)
            if(!clipped.intersect(viewport)||!clipped.contains(labelRect))return null
            // The scope-label proof itself refreshes nodes. Reaffirm the same
            // exact actionable geometry after it and before issuing a receipt.
            if(!target.refresh()||!action.refresh()||!root.refresh()||!exact(target,label)||
                !root.isVisibleToUser||!target.isVisibleToUser||!action.isVisibleToUser||!action.isEnabled||!action.isClickable||
                action.actionList.none{it.id==AccessibilityNodeInfo.ACTION_CLICK}||
                target.windowId!=action.windowId||root.windowId!=action.windowId||
                Rect().also(target::getBoundsInScreen)!=labelRect||Rect().also(action::getBoundsInScreen)!=actionRect||
                Rect().also(root::getBoundsInScreen)!=rootRect||exactViewport(target,action,root)!=viewport)return null
        }
        return PhysicalTouchReceipt(action.windowId,rootRect,labelRect,actionRect,viewport,labelRect.centerX(),labelRect.centerY())
    }

    /** Owned scroll viewport, not a guessed screen coordinate. A source
     * Column/LazyColumn or preview list exposes exact scroll semantics; a
     * fixed CTA is a separate active control and must never be touched. */
    private data class ScrollSwipe(val windowId:Int,val rootBounds:Rect,val viewport:Rect,
                                   val x:Int,val fromY:Int,val toY:Int)

    private fun scrollSwipeCandidates(label:String,direction:Int):List<ScrollSwipe>{
        val root=automation.rootInActiveWindow?:return emptyList()
        if(!root.refresh()||!root.isVisibleToUser||root.packageName?.toString()!=context.packageName)return emptyList()
        val visible=nodes(root).filter{it.isVisibleToUser&&it.packageName?.toString()==context.packageName&&it.windowId==root.windowId}
        val rootBounds=Rect().also(root::getBoundsInScreen)
        val stickyLabels=setOf("预览配音方案","确认应用","确认撤销整批")
        val sticky=visible.filter{node->stickyLabels.any{exact(node,it)}}.mapNotNull{n->
            generateSequence(n){it.parent}.firstOrNull{it.isVisibleToUser&&it.isClickable&&it.windowId==root.windowId}
        }.distinct()
        // The source/preview exposes at most one fixed bottom primary button.
        // An ambiguous overlay is not a safe place to inject scrolling.
        if(sticky.size>1)return emptyList()
        val stickyTop=sticky.singleOrNull()?.let{n->
            if(!n.refresh()||!n.isVisibleToUser||n.windowId!=root.windowId)return emptyList()
            val r=Rect().also(n::getBoundsInScreen)
            if(r.isEmpty||!rootBounds.contains(r))return emptyList()
            r.top
        }?:rootBounds.bottom
        val exactTarget=visible.singleOrNull{exact(it,label)}
        val ancestors=exactTarget?.let{generateSequence(it.parent){n->n.parent}.toList()}.orEmpty()
        val verticalAction=if(direction==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id else AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id
        fun supports(n:AccessibilityNodeInfo)=n.actionList.any{a->a.id==direction||a.id==verticalAction}
        val options=visible.filter{it.isScrollable&&it.isEnabled&&supports(it)}
            .mapNotNull{n->
                if(!n.refresh()||!n.isVisibleToUser||!n.isScrollable||!n.isEnabled||n.windowId!=root.windowId||
                    !supports(n))return@mapNotNull null
                val raw=Rect().also(n::getBoundsInScreen)
                if(raw.isEmpty||!rootBounds.contains(raw))return@mapNotNull null
                val viewport=Rect(raw).apply{bottom=minOf(bottom,stickyTop)}
                if(viewport.width()<80||viewport.height()<160)return@mapNotNull null
                // Offscreen target: broad reveal; visible but partly clipped:
                // smaller adjustment avoids jumping over its exact control.
                val span=if(exactTarget==null)viewport.height()*3/5 else maxOf(80,viewport.height()/4)
                val upper=viewport.centerY()-span/2;val lower=viewport.centerY()+span/2
                if(lower-upper<80)return@mapNotNull null
                val forward=direction==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                val swipe=ScrollSwipe(root.windowId,rootBounds,viewport,viewport.centerX(),
                    if(forward)lower else upper,if(forward)upper else lower)
                val ancestor=ancestors.indexOf(n).let{if(it<0)Int.MAX_VALUE else it}
                ancestor to swipe
            }
        // Exact target's closest scroll parent first. For offscreen targets
        // cycle visible nested and outer viewports; unique physical geometry.
        return options.sortedWith(compareBy<Pair<Int,ScrollSwipe>>{it.first}
            .thenBy{it.second.viewport.width().toLong()*it.second.viewport.height()}
            .thenBy{it.second.viewport.top}.thenBy{it.second.viewport.left})
            .map{it.second}.distinct()
    }

    private fun physicalScroll(label:String,direction:Int,receipt:ScrollSwipe,found:()->Boolean):Boolean{
        val owned=checkNotNull(diagnosticCastingOwner)
        requireOwner();assertCastingOwner(owned.first,owned.second)
        // The viewport can change while ownership is checked. Never inject a
        // stale gesture or scroll an actionable target that has just appeared.
        // A no-input rejection consumes the caller\'s existing bounded slot.
        if(found()||!scrollSwipeCandidates(label,direction).contains(receipt))return false
        assertTrue(receipt.rootBounds.contains(receipt.viewport)&&receipt.viewport.contains(receipt.x,receipt.fromY)&&
            receipt.viewport.contains(receipt.x,receipt.toY))
        val down=SystemClock.uptimeMillis()
        fun inject(action:Int,y:Int){
            val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,receipt.x.toFloat(),y.toFloat(),0)
            event.source=InputDevice.SOURCE_TOUCHSCREEN
            try{assertTrue("Owned physical scroll pointer accepted",automation.injectInputEvent(event,true))}
            finally{event.recycle()}
        }
        inject(MotionEvent.ACTION_DOWN,receipt.fromY)
        for(step in 1..8){
            SystemClock.sleep(24)
            inject(MotionEvent.ACTION_MOVE,receipt.fromY+(receipt.toY-receipt.fromY)*step/8)
        }
        inject(MotionEvent.ACTION_UP,receipt.toY)
        return true
    }

    private fun revealScroll(label:String,found:()->Boolean){
        for(direction in listOf(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)){
            for(step in 0 until 8){
                if(found())return
                // A newly visible label may precede its matching checkbox/action
                // semantics during a nested scroll. Wait briefly before moving it.
                if(visibleNodes().singleOrNull{exact(it,label)}!=null){
                    SystemClock.sleep(100)
                    if(found())return
                }
                val choices=scrollSwipeCandidates(label,direction)
                if(choices.isEmpty())break
                val chosen=choices[step%choices.size]
                SystemClock.sleep(100)
                if(!scrollSwipeCandidates(label,direction).contains(chosen))continue
                val injected=try{physicalScroll(label,direction,chosen,found)}
                catch(t:Throwable){runCatching{captureOwnedPreActionFailure(label)};throw t}
                if(injected)SystemClock.sleep(350)
                else if(found())return
            }
        }
    }

    private fun revealTouch(label:String,observe:()->PhysicalTouchReceipt?)=
        revealScroll(label){observe()!=null}

    private fun stableTouchReceipt(label:String,observe:()->PhysicalTouchReceipt?):StablePhysicalTouch {
        val end=SystemClock.uptimeMillis()+15000L
        var prior:PhysicalTouchReceipt?=null
        var consecutive=0
        while(SystemClock.uptimeMillis()<end){
            val observed=observe()
            consecutive=if(observed!=null&&observed==prior)consecutive+1 else if(observed!=null)1 else 0
            prior=observed
            if(observed!=null&&consecutive>=2)return StablePhysicalTouch(observed,observe)
            SystemClock.sleep(100)
        }
        runCatching { captureOwnedPreActionFailure(label) }
        throw AssertionError("Actual physical target not stably actionable: "+label)
    }

    /** Exactly one physical pointer gesture. Accessibility action execution
     * is intentionally not an acceptance claim; only target semantics and
     * the real post-touch UI/DB state are evaluated. */
    private fun physicalTap(target:StablePhysicalTouch){
        requireOwner()
        val receipt=target.receipt
        // Re-query the exact actionable target immediately before the one pointer gesture.
        assertEquals(receipt,target.observe())
        val root=checkNotNull(automation.rootInActiveWindow)
        assertTrue(root.refresh()&&root.isVisibleToUser&&root.windowId==receipt.windowId)
        val current=Rect().also(root::getBoundsInScreen)
        assertEquals(receipt.rootBounds,current)
        assertTrue(current.contains(receipt.x,receipt.y)&&receipt.actionBounds.contains(receipt.x,receipt.y)&&
            receipt.viewportBounds.contains(receipt.x,receipt.y))
        val down=SystemClock.uptimeMillis()
        for(action in intArrayOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)){
            val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,receipt.x.toFloat(),receipt.y.toFloat(),0)
            event.source=InputDevice.SOURCE_TOUCHSCREEN
            try{assertTrue("One physical pointer event accepted",automation.injectInputEvent(event,true))}
            finally{event.recycle()}
            if(action==MotionEvent.ACTION_DOWN)SystemClock.sleep(32)
        }
    }

    private fun clickNode(label:String,reveal:Boolean=false,dialogTitle:String?=null){
        val observe={labelTouchObservation(label,dialogTitle)}
        if(reveal)revealTouch(label,observe)
        physicalTap(stableTouchReceipt(label,observe))
    }

    private fun clickDialog(title:String,action:String){
        // Exact active dialog window, no click-through to duplicate underlying button.
        clickNode(action,dialogTitle=title)
    }
    // The checkbox and label are sibling Compose semantics nodes. Match
    // this exact labelled row, never a generic checkable element.
    private fun visibleGroupCheck(label:String,vs:List<AccessibilityNodeInfo> = visibleNodes()):AccessibilityNodeInfo? {
        val title=vs.singleOrNull{exact(it,label)} ?: return null
        val r=Rect().also(title::getBoundsInScreen)
        val matches=vs.filter { n->
            if(!n.isCheckable||!n.isEnabled||!n.isClickable)false else {
                val b=Rect().also(n::getBoundsInScreen)
                b.right<=r.left+16&&b.centerY() in (r.top-24)..(r.bottom+24)
            }
        }
        return matches.singleOrNull()
    }

    private fun checkboxTouchObservation(label:String,checked:Boolean):PhysicalTouchReceipt? {
        val root=automation.rootInActiveWindow?:return null
        val visible=nodes(root).filter{it.isVisibleToUser&&it.packageName?.toString()==context.packageName}
        val title=visible.singleOrNull{exact(it,label)}?:return null
        val check=visibleGroupCheck(label,visible)?:return null
        if(!title.refresh()||!check.refresh()||!exact(title,label)||!title.isVisibleToUser||!check.isVisibleToUser||
            !check.isEnabled||!check.isCheckable||!check.isClickable||check.isChecked!=checked||
            title.windowId!=check.windowId||check.actionList.none{it.id==AccessibilityNodeInfo.ACTION_CLICK})return null
        if(!root.refresh()||!root.isVisibleToUser||root.windowId!=check.windowId)return null
        val titleBounds=Rect().also(title::getBoundsInScreen)
        val checkBounds=Rect().also(check::getBoundsInScreen)
        val rootBounds=Rect().also(root::getBoundsInScreen)
        val viewport=exactViewport(title,check,root)?:return null
        if(titleBounds.isEmpty||checkBounds.isEmpty||!viewport.contains(titleBounds)||!viewport.contains(checkBounds)||
            !rootBounds.contains(titleBounds)||!rootBounds.contains(checkBounds)||checkBounds.right>titleBounds.left+16||
            checkBounds.centerY() !in (titleBounds.top-24)..(titleBounds.bottom+24))return null
        return PhysicalTouchReceipt(check.windowId,rootBounds,titleBounds,checkBounds,viewport,
            checkBounds.centerX(),checkBounds.centerY(),checked)
    }

    /** Shared real checkbox path for group and exclusion rows: exact fresh
     * same-viewport label/control, two stable observations, physical touch only. */
    private fun stablePoolCheckbox(label:String,checked:Boolean,reveal:Boolean=true):StablePhysicalTouch {
        val observe={checkboxTouchObservation(label,checked)}
        if(reveal)revealTouch(label,observe)
        return stableTouchReceipt("Exact checkbox "+label,observe)
    }

    private fun priorityTouchObservation(checked:Boolean):PhysicalTouchReceipt? {
        val root=automation.rootInActiveWindow?:return null
        val visible=nodes(root).filter{it.isVisibleToUser&&it.packageName?.toString()==context.packageName}
        val titleText="优先我选择的分组"
        val subtitleText="优先尝试已选组，找不到合格空闲音色时仍可使用其他可用音色。"
        val title=visible.singleOrNull{exact(it,titleText)}?:return null
        val subtitle=visible.singleOrNull{exact(it,subtitleText)}?:return null
        if(!title.refresh()||!subtitle.refresh()||!exact(title,titleText)||!exact(subtitle,subtitleText)||
            !title.isVisibleToUser||!subtitle.isVisibleToUser||title.windowId!=subtitle.windowId)return null
        val a=Rect().also(title::getBoundsInScreen);val b=Rect().also(subtitle::getBoundsInScreen)
        val node=visible.singleOrNull{candidate->
            if(!candidate.isCheckable||!candidate.isEnabled||!candidate.isClickable)false else {
                val r=Rect().also(candidate::getBoundsInScreen)
                r.left>=maxOf(a.right,b.right)-16&&r.centerY() in minOf(a.top,b.top)..maxOf(a.bottom,b.bottom)
            }
        }?:return null
        if(!node.refresh()||!title.refresh()||!subtitle.refresh()||!exact(title,titleText)||!exact(subtitle,subtitleText)||
            !node.isVisibleToUser||!node.isEnabled||!node.isCheckable||!node.isClickable||node.isChecked!=checked||
            node.windowId!=title.windowId||node.windowId!=subtitle.windowId||node.actionList.none{it.id==AccessibilityNodeInfo.ACTION_CLICK})return null
        if(!root.refresh()||!root.isVisibleToUser||root.windowId!=node.windowId)return null
        val top=Rect().also(title::getBoundsInScreen);val bottom=Rect().also(subtitle::getBoundsInScreen)
        val bounds=Rect().also(node::getBoundsInScreen);val rootBounds=Rect().also(root::getBoundsInScreen)
        val viewport=exactViewport(title,node,root)?:return null
        if(exactViewport(subtitle,node,root)!=viewport||top.isEmpty||bottom.isEmpty||bounds.isEmpty||
            !viewport.contains(top)||!viewport.contains(bottom)||!viewport.contains(bounds)||!rootBounds.contains(bounds)||
            bounds.left<maxOf(top.right,bottom.right)-16||bounds.centerY() !in minOf(top.top,bottom.top)..maxOf(top.bottom,bottom.bottom))return null
        val labelBounds=Rect(top).apply{union(bottom)}
        return PhysicalTouchReceipt(node.windowId,rootBounds,labelBounds,bounds,viewport,bounds.centerX(),bounds.centerY(),checked)
    }

    private fun stablePrioritySwitch(checked:Boolean,reveal:Boolean=true):StablePhysicalTouch {
        val observe={priorityTouchObservation(checked)}
        if(reveal)revealTouch("优先我选择的分组",observe)
        return stableTouchReceipt("优先我选择的分组",observe)
    }

    private fun enablePriority(){
        physicalTap(stablePrioritySwitch(false))
        stablePrioritySwitch(true,reveal=false)
    }

    private fun explicitGroup(label:String){
        phase=Phase.GROUP_INITIAL
        val initial=stablePoolCheckbox(label,true)
        phase=Phase.GROUP_DESELECT
        physicalTap(initial)
        val unselected=stablePoolCheckbox(label,false,reveal=false)
        phase=Phase.GROUP_RESELECT
        physicalTap(unselected)
        stablePoolCheckbox(label,true,reveal=false)
    }
    /** Filter through the actual visible review tabs. This isolates the one
     * changed proposal instead of repeatedly swiping through protected rows;
     * exact role, expected target and whole-book DB assertions still apply.
     * A real changed proposal must not be inferred from count alone. */
    private fun verifySingleAutoPreview(expected:SpeechRoute){
        text("全部 5");text("保留 4");text("待确认 1");text("共选择 1 项")
        val onlySelected="当前显示 1 项 · 已选 1"
        // The previous preview's saveable filter may be restored.
        if(visibleNodes().none{exact(it,onlySelected)})click("待确认 1")
        text(onlySelected)
        scrollFind("原自动配音角色")
        scrollFind("原自动音色 → "+expected.speakerName)
    }

    private fun capture(label:String){
        requireOwner();val bitmap=checkNotNull(automation.takeScreenshot())
        try {
            val target=File(output,label+".png")
            check(!target.exists());target.outputStream().use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
        }finally{bitmap.recycle()}
    }
    // Restricted diagnostic: owned synthetic CASTING activity only, exact target geometry
    // and action flags, no accessibility text dump, no full-display/status-bar capture.
    private fun captureOwnedPreActionFailure(label:String){
        val owned=diagnosticCastingOwner?:return
        requireOwner();assertCastingOwner(owned.first,owned.second);offline()
        check(outputOwned&&output.isDirectory&&output.canonicalFile==output.absoluteFile)
        val root=automation.rootInActiveWindow?:return
        check(root.refresh()&&root.isVisibleToUser&&root.packageName?.toString()==context.packageName)
        val bounds=Rect().also(root::getBoundsInScreen)
        val matches=nodes(root).filter{it.packageName?.toString()==context.packageName&&
            (exact(it,label)||exact(it,label.removePrefix("Exact checkbox ")))}
        val details=org.json.JSONArray()
        matches.take(8).forEach{target->
            val chain=org.json.JSONArray()
            generateSequence(target){it.parent}.take(8).forEach{n->
                val r=Rect().also(n::getBoundsInScreen)
                chain.put(JSONObject().put("bounds",r.flattenToString()).put("visible",n.isVisibleToUser)
                    .put("enabled",n.isEnabled).put("clickable",n.isClickable).put("scrollable",n.isScrollable)
                    .put("sameWindow",n.windowId==root.windowId).put("checkable",n.isCheckable)
                    .put("checked",n.isChecked).put("clickAction",n.actionList.any{it.id==AccessibilityNodeInfo.ACTION_CLICK}))
            }
            details.put(chain)
        }
        val receipt=File(output,"pre-action-failure.json")
        check(receipt.canonicalFile==receipt.absoluteFile&&receipt.createNewFile())
        val record=JSONObject().put("phase",phase.name).put("rootBounds",bounds.flattenToString())
            .put("matchCount",matches.size).put("matchingChains",details)
        diagnosticExpectedPoolCount?.let{expected->
            val counters=nodes(root).filter{it.packageName?.toString()==context.packageName}
                .flatMap{n->poolCounters(n).map{n to it}}
            val samples=org.json.JSONArray()
            counters.take(8).forEach{(n,value)->
                samples.put(JSONObject().put("available",value.available).put("excluded",value.excluded)
                    .put("bounds",Rect().also(n::getBoundsInScreen).flattenToString())
                    .put("sameWindow",n.windowId==root.windowId).put("visible",n.isVisibleToUser))
            }
            record.put("expectedPoolCount",expected).put("poolCounterCount",counters.size).put("poolCounters",samples)
        }
        receipt.writeText(record.toString(2))
        // Only crop the exact active app root. Recheck ownership and root around capture.
        val display=checkNotNull(automation.takeScreenshot())
        try {
            requireOwner();assertCastingOwner(owned.first,owned.second)
            val current=checkNotNull(automation.rootInActiveWindow)
            check(current.refresh()&&current.packageName?.toString()==context.packageName&&
                current.windowId==root.windowId&&Rect().also(current::getBoundsInScreen)==bounds)
            check(!bounds.isEmpty&&bounds.left>=0&&bounds.top>=0&&bounds.right<=display.width&&bounds.bottom<=display.height)
            val cropped=Bitmap.createBitmap(display,bounds.left,bounds.top,bounds.width(),bounds.height())
            try {
                val png=File(output,"pre-action-failure.png")
                check(png.canonicalFile==png.absoluteFile&&png.createNewFile())
                png.outputStream().use{assertTrue(cropped.compress(Bitmap.CompressFormat.PNG,100,it))}
            }finally{if(cropped!==display)cropped.recycle()}
        }finally{display.recycle()}
    }

    private fun finishOwnedCasting(url:String){
        inst.runOnMainSync {
            ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<KnowledgeImportActivity>().filter{
                    it.intent.getStringExtra(KnowledgeImportActivity.EXTRA_MODE)=="CASTING"&&
                        it.intent.getStringExtra(BookCharacterManageActivity.EXTRA_BOOK_URL)==url
                }.forEach{it.finish()}
        }
    }
    private fun assertCastingOwner(url:String,key:String){
        inst.runOnMainSync{
            val a=ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<KnowledgeImportActivity>().single()
            assertEquals("CASTING",a.intent.getStringExtra(KnowledgeImportActivity.EXTRA_MODE))
            assertEquals(url,a.intent.getStringExtra(BookCharacterManageActivity.EXTRA_BOOK_URL))
            assertEquals(key,a.intent.getStringExtra(BookCharacterManageActivity.EXTRA_CHARACTER_BOOK_KEY))
        }
    }

    @Test fun actualRoleLibraryCastingPreviewApplyUndoPreservesOwnedBindings(){
        try { runOwnedCasting() }
        catch(t:Throwable){
            rememberFailure(t)
            // Failure evidence is best effort only under an exact valid owner.
            // The original throwable is always rethrown; no assertion is relaxed.
            runCatching { writeOwnedFailureReceipt() }
            throw t
        }
    }

    @Test fun actualPriorityExclusionAndAutoReassignmentPreserveProtectedBindings(){
        try { runOwnedCasting(Lane.PRIORITY_EXCLUSION) }
        catch(t:Throwable){
            rememberFailure(t)
            runCatching { writeOwnedFailureReceipt() }
            throw t
        }
    }

    @Test fun actualDefaultAllVerifiedUngroupedPreviewApplyUndoPreservesOwnedBindings(){
        try { runOwnedCasting(Lane.DEFAULT_ALL) }
        catch(t:Throwable){
            rememberFailure(t);runCatching { writeOwnedFailureReceipt() };throw t
        }
    }

    @Test fun actualOptionalRecommendationPreviewAndCreatePreservesOwnedBindings(){
        try { runOwnedCasting(Lane.RECOMMENDATION) }
        catch(t:Throwable){
            rememberFailure(t);runCatching { writeOwnedFailureReceipt() };throw t
        }
    }

    private enum class Lane { LEGACY, DEFAULT_ALL, PRIORITY_EXCLUSION, RECOMMENDATION }

    private fun runOwnedCasting(lane:Lane=Lane.LEGACY){
        val v3=lane==Lane.PRIORITY_EXCLUSION||lane==Lane.RECOMMENDATION
        val recommend=lane==Lane.RECOMMENDATION
        val defaultAll=lane==Lane.DEFAULT_ALL
        phase=Phase.OFFLINE_PREFLIGHT
        offline()
        phase=Phase.OUTPUT_CREATE
        check(!output.exists()&&output.mkdirs());outputOwned=true
        phase=Phase.FRESH_DATA
        val tag=UUID.randomUUID().toString()
        val book=Book(bookUrl="casting-ui:$tag",name="合成角色书-"+tag.take(8),author="虚构作者-"+tag)
        val other=Book(bookUrl="casting-ui-canary:$tag",name="不同角色书-"+tag.take(8),author="另一作者-"+tag)
        val groupName="CAST选择-"+tag.take(8)
        val engineName="CAST本地目录-"+tag.take(8)
        val recommendationName="推荐音色 · 未分类"
        val speakerPairs=listOf("held" to "已占用音色","free" to "空闲音色") +
            if(v3) listOf("oldauto" to "原自动音色", "aaa-blocked" to "不要用音色") else emptyList()
        val groupPairs=if(v3) speakerPairs.filter{it.first in setOf("held","oldauto")} else speakerPairs
        val groupDao=appDb.readAloudSpeakerGroupDao
        // Do not mutate existing groups or user data; the target runner owns
        // a fresh disposable guest with no enabled user casting groups.
        check(groupDao.enabledGroups().isEmpty())
        if(v3) check(groupDao.groups().none{it.name==recommendationName})
        val groupsBefore=groupDao.groups();val itemsBefore=groupDao.items()
        if(defaultAll)check(groupsBefore.isEmpty()&&itemsBefore.isEmpty())
        check(appDb.httpTTSDao.all.none{it.id>0L}) // no configured user HTTP provider
        check(appDb.bookDao.getBook(book.bookUrl)==null&&appDb.bookDao.getBook(other.bookUrl)==null)
        phase=Phase.LOOPBACK_SETUP
        val endpoint=ServerSocket(0,8,InetAddress.getByName("127.0.0.1"))
        val engine=HttpTTS(id=HttpTTS.nextId{appDb.httpTTSDao.get(it)!=null},name=engineName,
            url="http://127.0.0.1:${endpoint.localPort}/casting-fixture-no-synthesis",contentType="audio/wav",
            speakersJson="""[{"groupId":"fixture","groupName":"本地声明","items":[${speakerPairs.joinToString(","){(tone,name)->JSONObject().put("speakerName",name).put("toneID",tone).toString()}}]}]""")
        var groupId=0L;var bookKey="";var otherKey=""
        var excludedEngine:HttpTTS?=null
        var scenario:ActivityScenario<BookCharacterManageActivity>?=null
        var receipt:JSONObject?=null
        var defaultPoolProof:PoolCounter?=null
        val ownedRows=linkedMapOf<Long,String>()
        fun roles(key:String)=appDb.bookCharacterDao.characters(key).sortedBy{it.id}
        fun insert(key:String,name:String,raw:String="",policy:Int=BookCharacter.VOICE_BINDING_LEGACY):BookCharacter{
            val row=BookCharacter(bookUrl=key,name=name,identity="fixture-"+name,speechRouteJson=raw,
                voiceBindingPolicy=policy,entityUuid=BookCharacter.newEntityUuid())
            val id=appDb.bookCharacterDao.insertCharacter(row)
            ownedRows[id]=row.entityUuid
            return checkNotNull(appDb.bookCharacterDao.getCharacter(id))
        }
        try{
            phase=Phase.BOOK_SEED
            requireOwner()
            appDb.bookDao.insert(book);appDb.bookDao.insert(other)
            bookKey=BookCharacterIdentityMigrator.migrate(book);otherKey=BookCharacterIdentityMigrator.migrate(other)
            check(bookKey.isNotBlank()&&otherKey.isNotBlank()&&bookKey!=otherKey&&roles(bookKey).isEmpty()&&roles(otherKey).isEmpty())
            check(appDb.knowledgeDao.all().none{it.scope==bookKey||it.scope==otherKey})
            phase=Phase.CATALOG_SEED
            appDb.httpTTSDao.insertRestoredSource(engine)
            if(v3){
                val extra=HttpTTS(id=HttpTTS.nextId{appDb.httpTTSDao.get(it)!=null},name="CAST不选目录-"+tag.take(8),
                    url="http://127.0.0.1:${endpoint.localPort}/casting-fixture-excluded",contentType="audio/wav",
                    speakersJson="""[{"groupId":"excluded","groupName":"未选来源","items":[{"speakerName":"未选音色","toneID":"excluded"}]}]""")
                excludedEngine=extra
                appDb.httpTTSDao.insertRestoredSource(extra)
            }
            val catalog=io.legado.app.help.readaloud.speech.SpeechVoiceCatalogRepository.httpGroups(listOf(engine))
                .single().options
            val group=if(defaultAll)null else {
                groupId=groupDao.insertRestoredGroup(ReadAloudSpeakerGroup(name=groupName,enabled=!v3,castingGender="neutral"))
                check(groupId>0L)
                groupDao.insertRestoredGroupItems(groupPairs.mapIndexed{index,p->
                    ReadAloudSpeakerGroupItem(groupId=groupId,engineType=SpeechRoute.ENGINE_HTTP,engineValue=engine.id.toString(),
                        engineName=engineName,speakerName=p.second,toneID=p.first,sourceGroupId="fixture",
                        sourceGroupName="本地声明",sortOrder=index)
                })
                SpeechVoiceGroupRepository.managedGroups(appDb.httpTTSDao.all,enabledOnly=!v3).single{it.group.id==groupId}.also{
                    assertEquals("neutral",it.group.castingGender)
                    assertEquals(groupPairs.map{p->p.first}.toSet(),it.routes.map{r->r.toneID}.toSet())
                }
            }
            val held=(group?.routes?.single{it.toneID=="held"}?:catalog.single{it.toneID=="held"}.toRoute())
                .copy(source=SpeechRoute.SOURCE_MANUAL)
            val free=(if(v3||defaultAll)catalog.single{it.toneID=="free"}.toRoute()
                else checkNotNull(group).routes.single{it.toneID=="free"}).copy(source=SpeechRoute.SOURCE_AUTO)
            assertTrue(SpeechRouteAvailability.isPlayable(held)&&SpeechRouteAvailability.isPlayable(free))
            phase=Phase.ROLE_SEED
            val blank=insert(bookKey,"空白角色")
            assertEquals(BookCharacter.GENDER_UNKNOWN,blank.gender)
            insert(bookKey,"已配置角色",held.toJson())
            insert(bookKey,"手动默认角色",policy=BookCharacter.VOICE_BINDING_MANUAL_DEFAULT)
            insert(bookKey,"未知旧绑定","unrecognized-fixture-$tag")
            val auto=if(v3) insert(bookKey,"原自动配音角色",checkNotNull(group).routes.single{it.toneID=="oldauto"}.copy(source=SpeechRoute.SOURCE_AUTO).toJson()) else null
            insert(otherKey,"空白角色")
            val before=roles(bookKey);val otherBefore=roles(otherKey)
            assertEquals(if(v3)5 else 4,before.size);assertEquals(1,otherBefore.size)
            phase=Phase.LIBRARY_LAUNCH
            val entry=Intent(context,BookCharacterManageActivity::class.java)
                .putExtra(BookCharacterManageActivity.EXTRA_BOOK_URL,book.bookUrl)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            scenario=ActivityScenario.launch<BookCharacterManageActivity>(entry)
            phase=Phase.LIBRARY_READY
            text("空白角色")
            phase=Phase.CAST_ENTRY
            click("批量配音");text("适配角色配音");text(book.name)
            phase=Phase.CAST_OWNER
            assertCastingOwner(book.bookUrl,bookKey)
            diagnosticCastingOwner=book.bookUrl to bookKey
            if(defaultAll||lane==Lane.PRIORITY_EXCLUSION){
                // Wait for the actual screen's initialized pool, including any
                // legitimate catalogue source published during app startup.
                waitFor("Initial verified pool preview enabled"){
                    visibleNodes().singleOrNull{exact(it,"预览配音方案")}?.takeIf{n->
                        generateSequence(n){it.parent}.any{it.isVisibleToUser&&it.isEnabled&&it.isClickable}
                    }
                }
            }
            // ALL_VERIFIED includes legitimate system/plugin defaults, not just
            // the two declared HTTP tones. Read the independent exact local
            // lease while offline and prove fixture voices are actually valid.
            // No source is disabled, hidden or modified to force a result.
            val observed=if(defaultAll||lane==Lane.PRIORITY_EXCLUSION){
                offline()
                val (prepared,entries)=io.legado.app.help.readaloud.speech.PreparedCastingCatalog.prepareAll {
                    io.legado.app.help.knowledge.KnowledgeVoiceCatalog.load(context,strictIdentity=true)
                }
                val verified=prepared.validRouteKeysAtCommit()
                val valid=entries.filter{it.voice.available&&it.route.isConfigured&&it.voice.key in verified}
                check(prepared.matchesSource()&&verified==valid.map{it.voice.key}.toSet())
                check(valid.any{it.voice.key==SpeechVoiceGroupRepository.routeKey(held)}&&
                    valid.any{it.voice.key==SpeechVoiceGroupRepository.routeKey(free)})
                valid
            }else emptyList()
            val poolCount=observed.map{it.voice.physicalAllocationId}.distinct().size
            // Both edited fixture roles have empty gender, age, hints and tags;
            // no exact match, age preference or similarity can differentiate.
            // For no-group default the independent expected winner is hence
            // the first eligible unoccupied identity by exact catalogue key.
            // For priority overflow the only preferred group's seats (held,
            // oldauto) remain reserved. After excluding both test voices the
            // same key order determines the ungrouped fallback.
            val targetForRanking=if(lane==Lane.PRIORITY_EXCLUSION)checkNotNull(auto)else blank
            assertEquals(BookCharacter.GENDER_UNKNOWN,targetForRanking.gender)
            assertEquals("",io.legado.app.help.character.BookCharacterProfileMeta.ageOf(targetForRanking))
            val expectedAllRoute=if(observed.isNotEmpty()){
                val occupied=before.map{SpeechRoute.fromJson(it.speechRouteJson)}.filter{it.isConfigured}
                    .map{io.legado.app.help.knowledge.KnowledgeVoiceCatalog.physicalAllocationId(it)}.toSet()
                val excluded=if(lane==Lane.PRIORITY_EXCLUSION)observed.filter {
                    (it.route.engineValue==engine.id.toString()&&it.route.toneID=="aaa-blocked"&&it.route.engineType==SpeechRoute.ENGINE_HTTP)||
                    (it.route.engineValue==checkNotNull(excludedEngine).id.toString()&&it.route.toneID=="excluded"&&it.route.engineType==SpeechRoute.ENGINE_HTTP)
                }.map{it.voice.physicalAllocationId}.toSet().also{assertEquals(2,it.size)}else emptySet()
                check(observed.any{it.voice.key==SpeechVoiceGroupRepository.routeKey(free)&&
                    it.voice.physicalAllocationId !in occupied&&it.voice.physicalAllocationId !in excluded})
                observed.filter{it.voice.physicalAllocationId !in occupied&&it.voice.physicalAllocationId !in excluded}
                    .minByOrNull{it.voice.key}?.route?.copy(source=SpeechRoute.SOURCE_AUTO)
                    ?:error("No eligible unoccupied fixture candidate")
            }else free
            if(recommend){
                val initialGroups=groupDao.groups();val initialItems=groupDao.items()
                phase=Phase.V3_POOL_OPEN
                scrollClick("按当前音色自动推荐分组")
                phase=Phase.V3_POOL_SCOPE
                val chosenLabel="$engineName · 4 种"
                val excludedLabel="${checkNotNull(excludedEngine).name} · 1 种"
                physicalTap(stablePoolCheckbox(chosenLabel,false))
                stablePoolCheckbox(chosenLabel,true,reveal=false)
                stablePoolCheckbox(excludedLabel,false)
                phase=Phase.V3_POOL_PREVIEW
                scrollClick("预览推荐分组");text("核对推荐分组");text("共选择 0 项")
                assertEquals(initialGroups,groupDao.groups());assertEquals(initialItems,groupDao.items())
                assertEquals(before,roles(bookKey));assertTrue(KnowledgeStore.instance.history(bookKey).isEmpty())
                scrollClick("全选当前");text("共选择 1 项")
                // New unclassified metadata must not fabricate neutral gender.
                scrollFind(recommendationName);capture("01-pool-preview")
                phase=Phase.V3_POOL_SAVE
                click("确认应用");clickDialog("应用所选变更？","确认应用");text("已创建 1 个停用分组。")
                val recommended=groupDao.groups().single{it.name==recommendationName}
                assertFalse(recommended.enabled);assertEquals("auto",recommended.castingGender)
                assertEquals(initialGroups,groupDao.groups().filter{it.id!=recommended.id})
                assertEquals(initialItems,groupDao.items().filter{it.groupId!=recommended.id})
                val newItems=groupDao.itemsByGroup(recommended.id)
                assertEquals(speakerPairs.map{it.first}.toSet(),newItems.map{it.toneID}.toSet())
                assertTrue(newItems.all{it.engineType==SpeechRoute.ENGINE_HTTP&&it.engineValue==engine.id.toString()})
                assertEquals(excludedEngine,appDb.httpTTSDao.get(checkNotNull(excludedEngine).id))
                assertEquals(before,roles(bookKey));assertEquals(otherBefore,roles(otherKey))
                val groupBatch=KnowledgeStore.instance.history(bookKey).single()
                assertEquals(KnowledgeStore.GROUP,groupBatch.changes.single().target.kind)
                capture("02-pool-created")
                receipt=JSONObject().put("entry","RECOMMENDATION_ONLY").put("sourceSelectionExplicit",true)
                    .put("excludedSourcePreserved",true).put("groupPreviewNoWrites",true).put("createdDisabledGroups",1)
                    .put("existingGroupsPreserved",true).put("protectedRolesPreserved",true).put("otherBookUnchanged",true)
                    .put("loopbackConnections",0).put("interactionPath","PHYSICAL_TOUCH").put("accessibilityAction","NOT_EVALUATED")
            } else if(v3) {
                phase=Phase.V3_AUTO_SELECT
                scrollClick("重配已有自动配音")
                // Independent test, only the original disabled group exists.
                assertTrue(groupDao.enabledGroups().isEmpty())
                // Observe the default-off switch at the required enablePriority step;
                // do not perform a redundant offscreen precheck before exclusions.
                scrollClick("排除不想用的音色")
                for((index,label) in listOf("不要用音色","未选音色").withIndex()){
                    phase=if(index==0)Phase.V3_EXCLUDE_FIRST_ACTION else Phase.V3_EXCLUDE_SECOND_ACTION
                    val off=stablePoolCheckbox(label,false)
                    physicalTap(off)
                    phase=if(index==0)Phase.V3_EXCLUDE_FIRST_STATE else Phase.V3_EXCLUDE_SECOND_STATE
                    stablePoolCheckbox(label,true,reveal=false)
                }
                scrollClick("收起排除列表")
                phase=Phase.V3_ALL_POOL_PREVIEW
                click("预览配音方案");text("核对与确认");text("共选择 1 项")
                verifySingleAutoPreview(expectedAllRoute)
                assertEquals(before,roles(bookKey));assertEquals(otherBefore,roles(otherKey))
                assertTrue(KnowledgeStore.instance.history(bookKey).isEmpty())
                click("取消，返回上一步");text("适配角色配音")
                // Controlled fixture setup only: enable exactly the original
                // occupied-only group, without any recommendation creation.
                requireOwner()
                val oldGroup=groupDao.groups().single{it.id==groupId&&it.name==groupName}
                assertFalse(oldGroup.enabled);groupDao.updateGroup(oldGroup.copy(enabled=true))
                assertEquals(setOf(groupId),groupDao.enabledGroups().map{it.id}.toSet())
                assertTrue(groupDao.groups().none{it.name==recommendationName})
                assertTrue(groupDao.itemsByGroup(groupId).none{it.toneID=="free"})
                refreshPoolAndWait()
                // The explicit exclusions survive refresh of a changed group snapshot.
                scrollClick("排除不想用的音色")
                stablePoolCheckbox("不要用音色",true);stablePoolCheckbox("未选音色",true)
                scrollClick("收起排除列表")
                // Re-enter explicit priority after catalogue refresh; new group
                // selection starts unchecked, and exclusions remain in force.
                enablePriority()
                physicalTap(stablePoolCheckbox(groupName,false))
                stablePoolCheckbox(groupName,true,reveal=false)
                phase=Phase.V3_AUTO_PREVIEW
                click("预览配音方案");text("核对与确认");text("共选择 1 项")
                verifySingleAutoPreview(expectedAllRoute)
                assertEquals(before,roles(bookKey));assertEquals(otherBefore,roles(otherKey))
                assertTrue(KnowledgeStore.instance.history(bookKey).isEmpty())
                capture("03-auto-preview")
                phase=Phase.V3_AUTO_APPLY
                click("确认应用");clickDialog("应用所选变更？","确认应用");text("已保存 1 项修改。")
                val oldAuto=checkNotNull(auto);val after=roles(bookKey);val assigned=after.single{it.id==oldAuto.id}
                assertEquals(expectedAllRoute,SpeechRoute.fromJson(assigned.speechRouteJson))
                assertEquals(oldAuto,assigned.copy(speechRouteJson=oldAuto.speechRouteJson,updatedAt=oldAuto.updatedAt))
                assertEquals(before.filter{it.id!=oldAuto.id},after.filter{it.id!=oldAuto.id});assertEquals(otherBefore,roles(otherKey))
                val autoBatch=KnowledgeStore.instance.history(bookKey).single()
                assertEquals(oldAuto.entityUuid,autoBatch.changes.single().target.entityUuid)
                capture("04-auto-applied")
                phase=Phase.V3_AUTO_UNDO
                click("撤销本次操作");text("撤销预览");click("确认撤销整批");clickDialog("撤销整批变更？","确认撤销")
                text("已撤销 1 项。后续修改未被覆盖。")
                assertEquals(before,roles(bookKey));assertEquals(otherBefore,roles(otherKey))
                assertTrue(KnowledgeStore.instance.history(bookKey).single{it.id==autoBatch.id}.undoneAt>0L)
                assertTrue(groupDao.groups().none{it.name==recommendationName})
                capture("05-auto-restored")
                receipt=JSONObject().put("entry","PRIORITY_EXCLUSION_AUTO_REASSIGN").put("allPoolWithoutEnabledGroups",true)
                    .put("excludedVoicesRespected",true).put("priorityFallbackUngrouped",true)
                    .put("fixturePriorityGroupEnabled",true).put("autoPreviewNoWrites",true).put("appliedAuto",1)
                    .put("restoredAuto",1).put("protectedRolesPreserved",true).put("otherBookUnchanged",true)
                    .put("existingSeatReserved",true).put("autoSource",true).put("loopbackConnections",0)
                    .put("interactionPath","PHYSICAL_TOUCH").put("accessibilityAction","NOT_EVALUATED")
            } else {
            if(defaultAll){
                assertTrue(groupDao.groups().isEmpty());assertTrue(groupDao.items().isEmpty())
                defaultPoolProof=scrollPoolCounter(poolCount)
            } else {
                enablePriority();explicitGroup(groupName)
            }
            phase=Phase.PREVIEW_REQUEST
            click("预览配音方案")
            phase=Phase.PREVIEW_READY
            text("核对与确认")
            phase=Phase.PREVIEW_SELECTION
            text("共选择 1 项")
            phase=Phase.PREVIEW_DB
            if(defaultAll){scrollFind("空白角色");scrollFind("未分配 → "+expectedAllRoute.speakerName)}
            assertEquals(before,roles(bookKey));assertEquals(otherBefore,roles(otherKey))
            assertTrue(KnowledgeStore.instance.history(bookKey).isEmpty())
            phase=Phase.PREVIEW_CAPTURE
            capture("01-preview")
            phase=Phase.APPLY_OPEN
            click("确认应用")
            phase=Phase.APPLY_CONFIRM
            clickDialog("应用所选变更？","确认应用")
            phase=Phase.APPLY_RESULT
            text("操作结果");text("已保存 1 项修改。")
            phase=Phase.APPLY_DB
            val after=roles(bookKey);val applied=after.single{it.id==blank.id}
            assertEquals(if(defaultAll)expectedAllRoute else free,SpeechRoute.fromJson(applied.speechRouteJson))
            assertEquals(blank,applied.copy(speechRouteJson=blank.speechRouteJson,updatedAt=blank.updatedAt))
            assertEquals(before.filter{it.id!=blank.id},after.filter{it.id!=blank.id})
            assertEquals(otherBefore,roles(otherKey))
            val batch=KnowledgeStore.instance.history(bookKey).single()
            assertEquals(0L,batch.undoneAt);assertEquals(1,batch.changes.size)
            assertEquals(bookKey,batch.changes.single().target.scope)
            assertEquals(blank.entityUuid,batch.changes.single().target.entityUuid)
            phase=Phase.APPLY_CAPTURE
            capture("02-applied")
            phase=Phase.UNDO_OPEN
            click("撤销本次操作");text("撤销预览")
            phase=Phase.UNDO_PREVIEW_CAPTURE
            capture("03-undo-preview")
            phase=Phase.UNDO_CONFIRM
            click("确认撤销整批");clickDialog("撤销整批变更？","确认撤销")
            phase=Phase.UNDO_RESULT
            text("操作结果");text("已撤销 1 项。后续修改未被覆盖。")
            phase=Phase.UNDO_DB
            assertEquals(before,roles(bookKey));assertEquals(otherBefore,roles(otherKey))
            val undone=KnowledgeStore.instance.history(bookKey).single()
            assertEquals(batch.id,undone.id);assertTrue(undone.undoneAt>0L)
            phase=Phase.UNDO_CAPTURE
            capture("04-restored")
            if(defaultAll){assertEquals(groupsBefore,groupDao.groups());assertEquals(itemsBefore,groupDao.items())}
            receipt=JSONObject().put("entry",if(defaultAll)"DEFAULT_ALL_VERIFIED_UNGROUPED" else "ROLE_LIBRARY_BATCH_CASTING").put("selectedGroupExplicitly",!defaultAll)
                .apply{if(defaultAll){
                    val countProof=checkNotNull(defaultPoolProof)
                    check(poolCount>=2&&countProof.available==poolCount&&countProof.excluded==0)
                    put("noManagedGroups",true);put("interactionPath","PHYSICAL_TOUCH");put("accessibilityAction","NOT_EVALUATED")
                    put("expectedPoolCount",poolCount);put("observedPoolCount",countProof.available)
                    put("observedExcludedCount",countProof.excluded);put("verifiedFixtureRoutes",2)
                }}
                .put("previewNoWrites",true).put("roles",4).put("applied",1).put("restored",1)
                .put("otherBookUnchanged",true).put("boundAndManualAndUnknownPreserved",true)
                .put("existingSeatReserved",true).put("autoSource",true).put("loopbackConnections",0)
            }
            phase=Phase.NO_SYNTHESIS
            offline()
            endpoint.soTimeout=200
            try{endpoint.accept().use{fail("Unexpected synthesis request to synthetic loopback endpoint")}}
            catch(_:SocketTimeoutException){}
        } catch(t:Throwable){
            rememberFailure(t)
            throw t
        } finally {
            diagnosticExpectedPoolCount=null
            diagnosticCastingOwner=null
            cleanupState=CleanupState.IN_PROGRESS
            try {
            phase=Phase.CLEANUP_ACTIVITY
            finishOwnedCasting(book.bookUrl);scenario?.close();endpoint.close()
            phase=Phase.CLEANUP_DATA
            requireOwner()
            // Only the exact fixture-owned rows, never global deletes.
            for(key in listOf(bookKey,otherKey).filter{it.isNotBlank()}){
                val rows=roles(key)
                check(rows.all{ownedRows[it.id]==it.entityUuid})
                rows.forEach{appDb.bookCharacterDao.deleteCharacterById(it.id)}
            }
            if(bookKey.isNotBlank()){
                val records=appDb.knowledgeDao.all().filter{it.scope==bookKey}
                check(records.all{it.kind==KnowledgeStore.BATCH}&&records.size<=1)
                records.forEach{appDb.knowledgeDao.delete(it.id)}
            }
            if(recommend) groupDao.groups().singleOrNull{it.name==recommendationName}?.let{created->
                check(!created.enabled&&created.castingGender=="auto")
                val members=groupDao.itemsByGroup(created.id)
                check(members.map{it.toneID}.toSet()==speakerPairs.map{it.first}.toSet()&&
                    members.all{it.engineValue==engine.id.toString()&&it.engineType==SpeechRoute.ENGINE_HTTP})
                groupDao.deleteItemsByGroup(created.id);groupDao.deleteGroup(created.id)
            }
            if(groupId>0){check(groupDao.groups().singleOrNull{it.id==groupId}?.name==groupName)
                check(groupDao.itemsByGroup(groupId).all{it.engineValue==engine.id.toString()&&it.toneID in groupPairs.map{p->p.first}.toSet()})
                groupDao.deleteItemsByGroup(groupId);groupDao.deleteGroup(groupId)}
            appDb.httpTTSDao.get(engine.id)?.let{check(it==engine);appDb.httpTTSDao.delete(it)}
            excludedEngine?.let{extra->appDb.httpTTSDao.get(extra.id)?.let{check(it==extra);appDb.httpTTSDao.delete(it)}}
            appDb.bookDao.getBook(book.bookUrl)?.let{check(it.name==book.name&&it.author==book.author);appDb.bookDao.delete(it)}
            appDb.bookDao.getBook(other.bookUrl)?.let{check(it.name==other.name&&it.author==other.author);appDb.bookDao.delete(it)}
            check(bookKey.isBlank()||roles(bookKey).isEmpty())
            check(otherKey.isBlank()||roles(otherKey).isEmpty())
            check(appDb.knowledgeDao.all().none{it.scope==bookKey||it.scope==otherKey})
            check(groupId==0L||groupDao.groups().none{it.id==groupId})
            if(v3)check(groupDao.groups().none{it.name==recommendationName}&&excludedEngine?.let{appDb.httpTTSDao.get(it.id)==null}!=false)
            if(defaultAll)check(groupDao.groups()==groupsBefore&&groupDao.items()==itemsBefore)
            check(appDb.httpTTSDao.get(engine.id)==null&&appDb.bookDao.getBook(book.bookUrl)==null&&appDb.bookDao.getBook(other.bookUrl)==null)
            phase=Phase.CLEANUP_OFFLINE
            offline()
            cleanupState=CleanupState.PASS
            }catch(t:Throwable){
                cleanupState=CleanupState.FAILED
                rememberFailure(t)
                throw t
            }
        }
        phase=Phase.RESULT_WRITE
        requireOwner()
        File(output,"result.json").writeText(checkNotNull(receipt).put("cleanup",true).toString(2))
    }
}
