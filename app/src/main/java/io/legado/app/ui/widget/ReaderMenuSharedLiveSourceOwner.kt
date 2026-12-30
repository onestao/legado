package io.legado.app.ui.widget

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import io.legado.app.ui.widget.ReaderMenuDirectionalMotion.Slot

/**
 * One presentation-owned live source observer for the requested bounded
 * renderer recordings. No full-source copy/bitmap or
 * change in crop, blur, sampling, budgets, or native render node ownership.
 *
 * This is a UI-thread preparation receipt, NOT immutable GPU content. The
 * actual root/renderer currentness checks must still reject source damage
 * (including normal sibling dispatchDraw after this preDraw).
 */
internal class ReaderMenuSharedLiveSourceOwner(private val root:View) {
    private class Rail(val identity:Any,val surface:View,
        val prepare:(Long)->Unit,val current:()->Boolean,val revision:()->Long?,val damage:()->Unit)
    private val rails=linkedMapOf<Slot,Rail>()
    private var required=emptySet<Slot>()
    private var source:ViewGroup?=null
    private var producer:GlassContentRevisionSource?=null
    private var tree:ViewTreeObserver?=null
    private var preparing=false
    private var closed=false
    private var coherentRevision:Long?=null
    private val wakes=ReaderMenuSharedWakeQueue()
    private var postedDue:Long?=null
    var preparePasses=0
        private set
    var coherentPasses=0
        private set
    var rejectedPasses=0
        private set
    var preparationExceptions=0
        private set
    var receiptExceptions=0
        private set
    var sourceNotifications=0
        private set
    var proxyNotificationsIgnored=0
        private set
    var wakePosts=0
        private set
    var wakeFires=0
        private set
    var sharedMotionFrames=0
        private set

    private val damage=Runnable {
        if(!closed) {
            if(preparing) proxyNotificationsIgnored++
            else {
                sourceNotifications++
                coherentRevision=null
                // Keep each renderer's interval/failure eligibility checks.
                rails.values.toList().forEach{it.damage()}
            }
        }
    }
    private val preDraw=ViewTreeObserver.OnPreDrawListener {prepareFrame();true}
    private val wake=Runnable {
        postedDue=null
        if(!closed&&root.isAttachedToWindow) {
            if(wakes.consume(SystemClock.uptimeMillis())){wakeFires++;root.invalidate()}
            armWake()
        } else wakes.clear()
    }

    fun configure(slots:Set<Slot>) {
        if(required!=slots){required=slots.toSet();coherentRevision=null}
    }
    private fun validBinding(content:ViewGroup,surface:View):Boolean =
        !closed&&root.isAttachedToWindow&&surface.isAttachedToWindow&&content.isAttachedToWindow&&
            root.parent!=null&&content.parent===root.parent&&content!==root&&
            root.windowToken!=null&&root.windowToken==content.windowToken&&
            root.windowToken==surface.windowToken&&root.viewTreeObserver.isAlive&&
            surface.viewTreeObserver===root.viewTreeObserver&&content.viewTreeObserver===root.viewTreeObserver

    fun observe(slot:Slot,identity:Any,content:ViewGroup,surface:View,prepare:(Long)->Unit,
        current:()->Boolean,revision:()->Long?,onDamage:()->Unit):Boolean {
        val p=content as? GlassContentRevisionSource ?:return false
        if(!validBinding(content,surface))return false
        val existing=rails[slot]
        if(existing!=null)return existing.identity===identity&&existing.surface===surface&&
            source===content&&producer===p&&tree===root.viewTreeObserver
        if(rails.isNotEmpty()&&(source!==content||producer!==p||tree!==root.viewTreeObserver))return false
        if(rails.isEmpty()) {
            val observer=root.viewTreeObserver
            source=content;producer=p;tree=observer
            p.addUnobservedDrawListener(damage)
            observer.addOnPreDrawListener(preDraw)
        }
        rails[slot]=Rail(identity,surface,prepare,current,revision,onDamage)
        coherentRevision=null
        root.invalidate()
        return true
    }
    fun unobserve(slot:Slot,identity:Any) {
        if(rails[slot]?.identity!==identity)return
        rails.remove(slot)
        wakes.cancel(slot);coherentRevision=null
        if(rails.isEmpty()) disconnect() else armWake()
    }
    fun close() {
        if(closed)return
        closed=true;rails.clear();required=emptySet();disconnect()
    }
    private fun disconnect() {
        producer?.removeUnobservedDrawListener(damage)
        tree?.takeIf{it.isAlive}?.removeOnPreDrawListener(preDraw)
        producer=null;source=null;tree=null;coherentRevision=null
        root.removeCallbacks(wake);postedDue=null;wakes.clear()
    }
    fun requestMotionFrame(slots:Set<Slot>):Boolean {
        val content=source?:return false
        if(closed||slots.isEmpty()||required!=slots||slots.any{rails[it]?.let{r->validBinding(content,r.surface)}!=true})return false
        sharedMotionFrames++;root.invalidate();return true
    }
    fun requestWake(slot:Slot,identity:Any,delayMs:Long) {
        if(closed||rails[slot]?.identity!==identity||!root.isAttachedToWindow)return
        wakes.request(slot,SystemClock.uptimeMillis(),delayMs)
        armWake()
    }
    fun cancelWake(slot:Slot,identity:Any) {
        if(rails[slot]?.identity!==identity)return
        wakes.cancel(slot);armWake()
    }
    private fun armWake() {
        val next=wakes.nextDue()
        if(postedDue==next)return
        root.removeCallbacks(wake);postedDue=null
        if(next!=null&&!closed&&root.isAttachedToWindow) {
            if(root.postDelayed(wake,(next-SystemClock.uptimeMillis()).coerceAtLeast(0L))) {
                postedDue=next;wakePosts++
            }
        }
    }
    private fun prepareFrame() {
        if(closed||preparing)return
        coherentRevision=null
        val content=source?:return
        val p=producer?:return
        val slots=required.toList().sortedBy{it.ordinal}
        if(slots.isEmpty()||slots.any{rails[it]?.let{r->validBinding(content,r.surface)}!=true})return
        val snapshot=slots.map{it to checkNotNull(rails[it])}
        preparePasses++
        preparing=true
        val rev=try {
            readerMenuPrepareSharedRevision(slots,{p.glassContentRevision},{slot,expected->
                val rail=snapshot.first{it.first==slot}.second
                if(rails[slot]!==rail||source!==content||producer!==p)return@readerMenuPrepareSharedRevision false
                rail.prepare(expected)
                rails[slot]===rail&&source===content&&producer===p
            },{slot,expected->
                val rail=snapshot.first{it.first==slot}.second
                rails[slot]===rail&&source===content&&producer===p&&validBinding(content,rail.surface)&&
                    rail.revision()==expected&&rail.current()
            },{preparationExceptions++})
        } finally{preparing=false}
        val accepted=try {
            rev!=null&&required==slots.toSet()&&source===content&&producer===p&&
                snapshot.all{(slot,rail)->rails[slot]===rail&&validBinding(content,rail.surface)}&&p.glassContentRevision==rev
        } catch(_:RuntimeException){preparationExceptions++;false}
        if(accepted){coherentRevision=rev;coherentPasses++} else rejectedPasses++
    }
    /** Called at real root draw admission, not only at preDraw. */
    fun currentReceipt(slots:Set<Slot>):Boolean {
        val rev=coherentRevision?:return false
        val content=source?:run{coherentRevision=null;return false}
        val p=producer?:run{coherentRevision=null;return false}
        val valid=try {
            !closed&&required==slots&&slots.isNotEmpty()&&p.glassContentRevision==rev&&
                slots.all{slot->rails[slot]?.let{rail->
                    validBinding(content,rail.surface)&&rail.revision()==rev&&rails[slot]===rail
                }==true}&&source===content&&producer===p&&required==slots&&p.glassContentRevision==rev
        } catch(_:RuntimeException){receiptExceptions++;false}
        if(!valid)coherentRevision=null
        return valid
    }
    /** Existing exceptional settled recovery reblends exactly the requested current native nodes.
     * No new capture and no readiness bypass: revalidate exact live geometry. */
    fun confirmRecoveredCurrent(slots:Set<Slot>):Boolean {
        coherentRevision=null
        val content=source?:return false
        val p=producer?:return false
        return try {
            val rev=p.glassContentRevision?:return false
            if(closed||required!=slots||slots.isEmpty()||slots.any{slot->
                rails[slot]?.let{rail->validBinding(content,rail.surface)&&rail.revision()==rev&&
                    rail.current()&&rails[slot]===rail}!=true
            }||source!==content||producer!==p||required!=slots||p.glassContentRevision!=rev)return false
            coherentRevision=rev
            true
        } catch(_:RuntimeException){receiptExceptions++;false}
    }
    fun diagnosticSummary():String =
        "sharedObserved=${rails.size} sharedPending=${wakes.size()} sharedPosted=${if(postedDue!=null)1 else 0} " +
            "sharedTree=${if(tree!=null)1 else 0} sharedSource=${if(source!=null||producer!=null)1 else 0} sharedClosed=${if(closed)1 else 0} sharedPasses=$preparePasses sharedCoherent=$coherentPasses " +
            "sharedRejected=$rejectedPasses sharedPrepExceptions=$preparationExceptions sharedReceiptExceptions=$receiptExceptions sharedNotifications=$sourceNotifications sharedProxyIgnored=$proxyNotificationsIgnored " +
            "sharedWakePosts=$wakePosts sharedWakeFires=$wakeFires sharedMotionFrames=$sharedMotionFrames sharedRevision=${coherentRevision ?: -1L}"
}

/** Same initial producer revision must survive every requested actual preparation
 * callbacks and final exact-current checks. Short circuit before stale peer
 * preparation. A root draw must independently recheck this live revision. */
internal fun readerMenuPrepareSharedRevision(slots:List<Slot>,revision:()->Long?,
    prepare:(Slot,Long)->Boolean,current:(Slot,Long)->Boolean,onRuntimeFailure:()->Unit={}):Long? {
    return try {
        if(slots.isEmpty()||slots.distinct().size!=slots.size)return null
        val expected=revision()?:return null
        for(slot in slots) {
            if(revision()!=expected||!prepare(slot,expected)||revision()!=expected)return null
        }
        if(slots.any{!current(it,expected)}||revision()!=expected)return null
        expected
    } catch(_:RuntimeException) {
        // Reject the whole live receipt. Do not convert VM/linkage/assertion
        // Errors into readiness failures or allow a stale ready bit to pass.
        onRuntimeFailure()
        null
    }
}

/** One pending wake per rail, preserving the first requested due time, with
 * a single root runnable posted for the minimum. No recurring timer. */
internal class ReaderMenuSharedWakeQueue {
    private val due=mutableMapOf<Slot,Long>()
    fun request(slot:Slot,now:Long,delay:Long) {
        require(now>=0L&&delay>=0L)
        if(slot !in due)due[slot]=if(delay>Long.MAX_VALUE-now)Long.MAX_VALUE else now+delay
    }
    fun cancel(slot:Slot){due.remove(slot)}
    fun nextDue():Long?=due.values.minOrNull()
    fun size():Int=due.size
    fun consume(now:Long):Boolean {
        val ready=due.filterValues{it<=now}.keys
        ready.forEach{due.remove(it)}
        return ready.isNotEmpty()
    }
    fun clear(){due.clear()}
}
