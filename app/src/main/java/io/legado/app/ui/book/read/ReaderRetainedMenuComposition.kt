package io.legado.app.ui.book.read

import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ReusableContentHost
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Strict synthetic fixture only. Own one actual reader chrome ComposeView
 * across ordinary hide/reopen. Inactive ReusableContentHost forgets remembered
 * objects/effects and retains only eligible UI nodes; it is NOT a hidden live
 * menu or an optical cache. A failed/missing inactive apply never delays tap.
 */
internal class ReaderRetainedMenuComposition(private val host:FrameLayout,
    private val content: @Composable (Boolean) -> Unit) {
    private enum class State { PRIME, OPEN, INACTIVE }
    private var state by mutableStateOf(State.INACTIVE)
    private var child:ReaderTransientComposition?=null
    private var disposed=false
    private var bodyActive=false
    private var inactiveApplied=false
    private var primeRails=0
    private var primeRootWidth=0;private var primeRootHeight=0
    private var primeMeasuredWidth=0;private var primeMeasuredHeight=0
    private var primeLaidWidth=0;private var primeLaidHeight=0
    private var primeTopWidth=0;private var primeTopHeight=0
    private var primeBottomWidth=0;private var primeBottomHeight=0
    private var bodyCommits=0
    private var outerCommits=0
    private var parkedBodyCommits=0
    private var parkedOuterCommits=0
    private var parkedAt=0L
    private var primeStart=0L
    private var primeElapsed=0L
    private var originalImportance=View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    private var originalFocusable=false
    private var originalClickable=false
    private var openSerial=0L
    private var openLayoutRequested=false
    private var openLayoutTask:Runnable?=null
    private var openLayoutWatchdog:Runnable?=null
    private var onOpenLayoutMiss:(()->Unit)?=null
    private var openTopWidth=0;private var openTopHeight=0
    private var openBottomWidth=0;private var openBottomHeight=0
    val active:Boolean get()=!disposed&&child!=null&&state==State.OPEN
    val hidden:Boolean get()=!disposed&&child!=null&&state!=State.OPEN
    val priming:Boolean get()=!disposed&&state==State.PRIME
    private val timeout=Runnable {
        if(!disposed&&state==State.INACTIVE&&!inactiveApplied) {
            log(5,"inactiveTimeout=1");dispose()
        }
    }

    private fun log(stage:Int,extra:String="") {
        android.util.Log.d("LegadoReaderRetained","stage=$stage at=${SystemClock.uptimeMillis()} " +
            "primeStart=$primeStart primeMs=$primeElapsed primeRails=$primeRails bodyCommits=$bodyCommits " +
            "rootConstraint=${primeRootWidth}x${primeRootHeight} rootMeasured=${primeMeasuredWidth}x${primeMeasuredHeight} " +
            "rootLaid=${primeLaidWidth}x${primeLaidHeight} primeTop=${primeTopWidth}x${primeTopHeight} primeBottom=${primeBottomWidth}x${primeBottomHeight} " +
            "outerCommits=$outerCommits bodyActive=${if(bodyActive)1 else 0} inactiveApplied=${if(inactiveApplied)1 else 0} " +
            "child=${if(child!=null)1 else 0} hostChildren=${host.childCount} $extra")
    }
    fun notePrimeRail(top:Boolean) {if(!disposed&&state==State.PRIME)primeRails=primeRails or (if(top)1 else 2)}
    fun notePrimeSize(top:Boolean,width:Int,height:Int) {
        if(disposed||state!=State.PRIME)return
        if(top){primeTopWidth=width;primeTopHeight=height}
        else {primeBottomWidth=width;primeBottomHeight=height}
    }
    @Composable
    private fun Root() {
        val pass=state
        ReusableContentHost(active=pass!=State.INACTIVE) {
            DisposableEffect(Unit) {
                bodyActive=true
                onDispose{bodyActive=false}
            }
            content(pass==State.PRIME)
            SideEffect{
                bodyCommits++
                if(pass==State.OPEN&&state==State.OPEN&&!disposed)requestOpenLayoutAfterCommit()
            }
        }
        SideEffect {
            outerCommits++
            if(!disposed&&state==State.INACTIVE&&pass==State.INACTIVE&&!inactiveApplied&&!bodyActive) {
                inactiveApplied=true;parkedBodyCommits=bodyCommits;parkedOuterCommits=outerCommits
                parkedAt=SystemClock.uptimeMillis()
                host.removeCallbacks(timeout)
                log(2,"hidden=${if(child?.view?.isShown==false)1 else 0} a11yBlocked=${if(child?.view?.importantForAccessibility==View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)1 else 0}")
            }
        }
    }
    private fun hide(view:View) {
        view.visibility=View.INVISIBLE
        view.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        view.clearFocus()
        view.isFocusable=false;view.isClickable=false
    }
    /** One actual content composition/measure in the exact live reader root
     * dimensions while the reader menu host is hidden. No active tap wait. */
    fun prime(width:Int,height:Int,stillEligible:()->Boolean):Boolean {
        if(disposed||child!=null||host.childCount!=0||!host.isAttachedToWindow||host.isShown||
            width<=0||height<=0||!stillEligible())return false
        primeStart=SystemClock.uptimeMillis()
        primeRootWidth=width;primeRootHeight=height
        state=State.PRIME
        return try {
            val mounted=ReaderTransientComposition(host.context,host)
            child=mounted
            val view=mounted.view
            originalImportance=view.importantForAccessibility
            originalFocusable=view.isFocusable;originalClickable=view.isClickable
            hide(view)
            view.setContent { Root() }
            host.addView(view,FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,FrameLayout.LayoutParams.MATCH_PARENT))
            view.createComposition()
            if(!stillEligible()){dispose();return false}
            // BoxWithConstraints / other actual menu subcomposition must
            // execute; avoid an empty ComposeView-only warmup.
            view.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
            view.layout(0,0,width,height)
            primeMeasuredWidth=view.measuredWidth;primeMeasuredHeight=view.measuredHeight
            primeLaidWidth=view.width;primeLaidHeight=view.height
            primeElapsed=SystemClock.uptimeMillis()-primeStart
            if(!stillEligible()||!bodyActive||bodyCommits<=0||!readerRetainedPrimeMeasured(primeRails,
                    primeRootWidth,primeRootHeight,primeMeasuredWidth,primeMeasuredHeight,primeLaidWidth,primeLaidHeight,
                    primeTopWidth,primeTopHeight,primeBottomWidth,primeBottomHeight)||
                host.isShown||view.isShown||host.childCount!=1){
                log(4,"primeRejected=1");dispose();false
            } else {
                log(1,"actualPrime=1")
                park()
                true
            }
        } catch(_:RuntimeException){log(4,"primeException=1");dispose();false}
    }
    /** Inactive apply must already have completed, with no extra hidden body
     * or outer commits. On a racing tap callers dispose and use original mount. */
    fun activate(onLayoutMiss:()->Unit):Boolean {
        val view=child?.view ?:return false
        if(!readerRetainedMenuReuseAllowed(disposed,state==State.INACTIVE,inactiveApplied,bodyActive,view.isAttachedToWindow,
            view.isShown,view.importantForAccessibility==View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
            bodyCommits-parkedBodyCommits,outerCommits-parkedOuterCommits,host.childCount))return false
        log(3,"reuse=1 hiddenMs=${SystemClock.uptimeMillis()-parkedAt} hiddenBodyDelta=${bodyCommits-parkedBodyCommits} hiddenOuterDelta=${outerCommits-parkedOuterCommits}")
        host.removeCallbacks(timeout)
        inactiveApplied=false
        cancelOpenLayout()
        openSerial++
        openLayoutRequested=false;openTopWidth=0;openTopHeight=0;openBottomWidth=0;openBottomHeight=0
        onOpenLayoutMiss=onLayoutMiss
        state=State.OPEN
        view.importantForAccessibility=originalImportance
        view.isFocusable=originalFocusable;view.isClickable=originalClickable
        view.visibility=View.VISIBLE
        // Request the real parent traversal after OPEN was actually applied,
        // not here while a retained fixed-size subtree is still inactive.
        return true
    }
    private fun hasOpenMeasurements():Boolean=openTopWidth>0&&openTopHeight>0&&openBottomWidth>0&&openBottomHeight>0
    fun noteOpenSize(top:Boolean,width:Int,height:Int) {
        if(!active)return
        if(top){openTopWidth=width;openTopHeight=height}
        else {openBottomWidth=width;openBottomHeight=height}
        if(hasOpenMeasurements()&&openLayoutWatchdog!=null) {
            openLayoutWatchdog?.let{host.removeCallbacks(it)};openLayoutWatchdog=null
            log(9,"openMeasured=1 top=${openTopWidth}x${openTopHeight} bottom=${openBottomWidth}x${openBottomHeight}")
        }
    }
    private fun cancelOpenLayout() {
        openLayoutTask?.let{host.removeCallbacks(it)};openLayoutTask=null
        openLayoutWatchdog?.let{host.removeCallbacks(it)};openLayoutWatchdog=null
        onOpenLayoutMiss=null
    }
    /**
     * Compose fixed-size internal remeasurement can be scheduled by invalidate
     * instead of parent requestLayout. The existing optical admission withholds
     * dispatchDraw, which would otherwise service that pending layout. Issue
     * one actual public Android layout request AFTER OPEN composition applies.
     * Do not draw a hidden surrogate, set measured rails, or extend deadline.
     */
    private fun requestOpenLayoutAfterCommit() {
        if(openLayoutRequested||!active)return
        openLayoutRequested=true
        val serial=openSerial
        val view=child?.view?:return
        if(hasOpenMeasurements()){
            log(9,"openMeasured=1 layoutAlready=1 top=${openTopWidth}x${openTopHeight} bottom=${openBottomWidth}x${openBottomHeight}")
            return
        }
        fun valid()=active&&openSerial==serial&&child?.view===view&&view.parent===host&&
            host.isAttachedToWindow&&host.isShown&&view.isAttachedToWindow&&view.isShown
        val task=Runnable {
            openLayoutTask=null
            if(!valid())return@Runnable
            if(hasOpenMeasurements()){
                log(9,"openMeasured=1 layoutAlready=1 top=${openTopWidth}x${openTopHeight} bottom=${openBottomWidth}x${openBottomHeight}")
                return@Runnable
            }
            // The actual attached ComposeView owns exactly one native owner
            // view. Force same-spec measurement on BOTH levels; normal parent
            // layout supplies real bounds and callbacks, never prime geometry.
            val composeOwner=if(view.childCount==1)view.getChildAt(0) else null
            if(composeOwner!=null&&composeOwner.parent===view&&composeOwner.isAttachedToWindow) {
                composeOwner.forceLayout();view.forceLayout();host.forceLayout()
                view.requestLayout();host.requestLayout()
                log(9,"layoutRequested=1 openSerial=$serial")
            } else log(9,"layoutRequested=0 openSerial=$serial")
            val watchdog=Runnable {
                openLayoutWatchdog=null
                if(valid()&&!hasOpenMeasurements()) {
                    log(10,"retainedLayoutMiss=1 top=${openTopWidth}x${openTopHeight} bottom=${openBottomWidth}x${openBottomHeight}")
                    onOpenLayoutMiss?.invoke()
                }
            }
            openLayoutWatchdog=watchdog
            host.postDelayed(watchdog,160L)
        }
        openLayoutTask=task
        if(!host.post(task))openLayoutTask=null
    }
    /** Actual native controller must be cleared by caller before parking. */
    fun park() {
        if(disposed||child==null)return
        cancelOpenLayout()
        child?.view?.let(::hide)
        inactiveApplied=false
        state=State.INACTIVE
        host.removeCallbacks(timeout)
        if(!inactiveApplied)host.postDelayed(timeout,300L)
    }
    fun dispose() {
        if(disposed)return
        disposed=true;host.removeCallbacks(timeout);cancelOpenLayout()
        val old=child;child=null
        old?.dispose()
        state=State.INACTIVE
        log(6,"disposed=1")
    }
}

/** Actual activate gate, evaluated before changing the existing child. */
internal fun readerRetainedMenuReuseAllowed(disposed:Boolean,inactive:Boolean,inactiveApplied:Boolean,
    bodyActive:Boolean,attached:Boolean,shown:Boolean,a11yBlocked:Boolean,
    bodyDelta:Int,outerDelta:Int,childCount:Int):Boolean =
    !disposed&&inactive&&inactiveApplied&&!bodyActive&&attached&&!shown&&a11yBlocked&&bodyDelta==0&&outerDelta==0&&childCount==1

/** Actual prime acceptance: body commits alone do not prove both rails were
 * measured by the exact requested root constraints. No live layout state. */
internal fun readerRetainedPrimeMeasured(railBits:Int,rootWidth:Int,rootHeight:Int,
    measuredWidth:Int,measuredHeight:Int,laidWidth:Int,laidHeight:Int,
    topWidth:Int,topHeight:Int,bottomWidth:Int,bottomHeight:Int):Boolean =
    railBits==3&&rootWidth>0&&rootHeight>0&&measuredWidth==rootWidth&&measuredHeight==rootHeight&&
        laidWidth==rootWidth&&laidHeight==rootHeight&&topWidth in 1..rootWidth&&topHeight in 1..rootHeight&&
        bottomWidth in 1..rootWidth&&bottomHeight in 1..rootHeight
