package io.legado.app.ui.widget

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import io.legado.app.ui.book.read.ReaderGlassRootLayout
import io.legado.app.ui.widget.ReaderMenuDirectionalMotion.Slot

internal class ReaderRouteFixtureDecision {
    private var selected:Boolean?=null
    fun choose(debug:Boolean,requestedNative:()->Boolean):Boolean =
        selected?: (debug&&requestedNative()).also{selected=it}
}

internal enum class ReaderRouteMaterialRegion { TOP, BOTTOM, CAPSULE, POPOVER }
internal fun Slot.routeRegion()=if(this==Slot.TOP)ReaderRouteMaterialRegion.TOP else ReaderRouteMaterialRegion.BOTTOM

/** Logical source/consumer charges, not a measured GPU-memory value. */
internal data class ReaderRouteCaptureCharge(val pixels:Int,val strengthCap:Int)

/** Route-wide allocation ledger. Old renderer bindings are released before a
 * replacement. A denied request reserves nothing. */
internal class ReaderRouteCaptureBudget<K:Any> {
    private val plans=linkedMapOf<K,Map<ReaderRouteMaterialRegion,ReaderRouteCaptureCharge>>()
    var generation=0L
        private set
    val totalPixels:Long get()=plans.values.flatMap{it.values}.sumOf{it.pixels.toLong()}
    // Mixed groups use the most conservative group ceiling; removing a
    // group cannot lower the remaining ceiling and overcommit existing nodes.
    val cap:Int get()=plans.values.minOfOrNull{group->group.values.maxOf{it.strengthCap}}?:0
    fun plan(key:K):Map<ReaderRouteMaterialRegion,ReaderRouteCaptureCharge> = plans[key].orEmpty()
    fun replace(key:K,request:Map<ReaderRouteMaterialRegion,ReaderRouteCaptureCharge>):Boolean {
        val before=plan(key)
        if(before==request)return true
        plans.remove(key)
        try {
            if(request.isEmpty())return true
            if(request.values.any{it.pixels<=0||it.strengthCap !in 1..1_600_000||it.pixels>it.strengthCap})return false
            val requestCap=request.values.maxOf{it.strengthCap}
            val aggregateCap=if(plans.isEmpty())requestCap else minOf(cap,requestCap)
            if(totalPixels+request.values.sumOf{it.pixels.toLong()}>aggregateCap)return false
            plans[key]=request.toMap();return true
        } finally {
            if(before!=plan(key))generation++
        }
    }
    fun clear(){if(plans.isNotEmpty()){plans.clear();generation++}}
}

internal fun <T:Any> readerRouteOwnsSurface(host:T,surface:T,parent:(T)->T?):Boolean {
    var ancestor=parent(surface)
    while(ancestor!=null) {
        if(ancestor===host)return true
        ancestor=parent(ancestor)
    }
    return false
}

/** One content-only revision listener, preDraw and wake on the actual reader
 * root. Each visual presentation owns a group, not this root's lifetime. */
internal class ReaderRouteLiveSourceHub(val root:ReaderGlassRootLayout,val source:ViewGroup) {
    private val producer=source as GlassContentRevisionSource
    private val active=linkedSetOf<ReaderRouteLiveSourceGroup>()
    private val waiting=linkedMapOf<ReaderRouteLiveSourceGroup,()->Unit>()
    val allocationGeneration:Long get()=budget.generation
    private val budget=ReaderRouteCaptureBudget<ReaderRouteLiveSourceGroup>()
    private var tree:ViewTreeObserver?=null
    private var postedDue:Long?=null
    private var actualWakePosts=0
    private var preparing=false
    var closed=false
        private set
    var generation=0L
        private set

    private val damage=Runnable {
        if(!closed)active.toList().forEach{it.onSourceDamage(preparing)}
    }
    private val preDraw=ViewTreeObserver.OnPreDrawListener {
        if(!closed&&!preparing) {
            val revision=producer.glassContentRevision
            val planGeneration=generation
            preparing=true
            try { active.toList().forEach{it.prepareFrame(revision,planGeneration)} }
            finally { preparing=false }
        }
        true
    }
    private val wake=Runnable {
        postedDue=null
        if(!closed&&root.isAttachedToWindow) {
            val now=SystemClock.uptimeMillis()
            val fired=active.toList().map{it.consumeWake(now)}.any{it}
            if(fired)root.invalidate()
            armWake()
        }
    }
    fun plan(group:ReaderRouteLiveSourceGroup)=budget.plan(group)
    fun reserve(group:ReaderRouteLiveSourceGroup,request:Map<ReaderRouteMaterialRegion,ReaderRouteCaptureCharge>):Boolean {
        if(closed)return false
        val before=budget.plan(group)
        if(before==request)return true
        val accepted=budget.replace(group,request)
        if(before!=budget.plan(group)) {
            changed()
            waiting.values.toList().forEach{it()}
        }
        return accepted
    }
    fun changed() {
        generation++
        active.toList().forEach{it.retireReceipt()}
        invalidate()
    }
    fun activate(group:ReaderRouteLiveSourceGroup):Boolean {
        if(closed||!root.isAttachedToWindow||!source.isAttachedToWindow)return false
        if(active.isEmpty()) {
            val observer=root.viewTreeObserver
            if(!observer.isAlive)return false
            tree=observer
            producer.addUnobservedDrawListener(damage)
            observer.addOnPreDrawListener(preDraw)
        }
        active.add(group);changed()
        return true
    }
    fun deactivate(group:ReaderRouteLiveSourceGroup) {
        if(active.remove(group))changed()
        if(active.isEmpty())disconnect() else armWake()
    }
    fun waitForAllocation(group:ReaderRouteLiveSourceGroup,retry:()->Unit){if(!closed)waiting[group]=retry}
    fun cancelAllocationWait(group:ReaderRouteLiveSourceGroup){waiting.remove(group)}
    fun release(group:ReaderRouteLiveSourceGroup) {
        waiting.remove(group);reserve(group,emptyMap());deactivate(group)
    }
    fun invalidate(){if(!closed&&root.isAttachedToWindow)root.invalidate()}
    fun armWake() {
        val next=active.mapNotNull{it.nextWake()}.minOrNull()
        if(next==postedDue)return
        root.removeCallbacks(wake);postedDue=null
        if(next!=null&&!closed&&root.isAttachedToWindow&&
            root.postDelayed(wake,(next-SystemClock.uptimeMillis()).coerceAtLeast(0L))){postedDue=next;actualWakePosts++}
    }
    private fun disconnect() {
        producer.removeUnobservedDrawListener(damage)
        tree?.takeIf{it.isAlive}?.removeOnPreDrawListener(preDraw)
        tree=null;root.removeCallbacks(wake);postedDue=null
    }
    fun close() {
        if(closed)return
        closed=true;generation++
        active.toList().forEach{it.routeClosed()}
        active.clear();waiting.clear();budget.clear();disconnect()
    }
    fun diagnostic()="routePlan="+generation+" routeCharge="+budget.totalPixels+" routeCap="+budget.cap+" routeGroups="+active.size+" routeActualWakePosts="+actualWakePosts
}

/** One menu/search/pill/popover group in the Activity's actual source owner.
 * Closing or changing one visual presentation does not clear other groups. */
internal class ReaderRouteLiveSourceGroup(private val root:View,private val directMenu:Boolean=false) {
    private class Rail(val identity:Any,val surface:View,
        val prepare:(Long)->Unit,val current:()->Boolean,val revision:()->Long?,val damage:()->Unit,
        val placementCurrent:()->Boolean,val invalidateDraw:()->Unit)
    private var boundHub:ReaderRouteLiveSourceHub?=null
    private var desired=emptyMap<ReaderRouteMaterialRegion,ReaderRouteCaptureCharge>()
    private val hub:ReaderRouteLiveSourceHub? get() {
        if(closed)return null
        val candidate=(root.parent as? ReaderGlassRootLayout)?.readerLiveSourceHub(directMenu)?:return null
        if(boundHub!==candidate) {
            boundHub=candidate
            if(desired.isNotEmpty())candidate.reserve(this,desired)
        }
        return candidate
    }
    private val rails=linkedMapOf<ReaderRouteMaterialRegion,Rail>()
    private var required=emptySet<ReaderRouteMaterialRegion>()
    private var source:ViewGroup?=null
    private var producer:GlassContentRevisionSource?=null
    private var preparing=false
    private var closed=false
    private var coherentRevision:Long?=null
    private var coherentGeneration:Long?=null
    private val wakes=ReaderRouteWakeQueue<ReaderRouteMaterialRegion>()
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

    fun configure(slots:Set<ReaderRouteMaterialRegion>) {
        if(closed||required==slots)return
        required=slots.toSet();invalidateReceipt()
        desired=desired.filterKeys{it in required}
        hub?.reserve(this,desired)
        hub?.changed()
    }
    /** Call only after old renderer bindings have synchronously released. */
    fun configureAllocations(request:Map<ReaderRouteMaterialRegion,ReaderRouteCaptureCharge>):Boolean {
        if(closed||request.keys!=required)return false
        desired=request.toMap()
        // Before attachment the plan is only desired, never a receipt.
        return hub?.reserve(this,desired) ?: true
    }
    internal fun routeGeneration():Long?=hub?.generation
    internal fun allocationGeneration():Long?=hub?.allocationGeneration
    internal fun waitForAllocation(retry:()->Unit){hub?.waitForAllocation(this,retry)}
    internal fun cancelAllocationWait(){boundHub?.cancelAllocationWait(this)}
    internal fun isRegistered(slot:ReaderRouteMaterialRegion,identity:Any):Boolean =
        rails[slot]?.identity===identity&&boundHub?.closed==false
    /** Direct draw separately proves live per-slot geometry; this check keeps
     * even settled interval draws anchored to the real current root/source. */
    internal fun directAnchorCurrent(slot:ReaderRouteMaterialRegion,identity:Any,content:ViewGroup,allocation:Int):Boolean {
        val rail=rails[slot]?:return false
        val route=boundHub?:return false
        return directMenu&&rail.identity===identity&&source===content&&
            route.plan(this)[slot]?.pixels==allocation&&validBinding(content,rail.surface,route)
    }
    internal fun invalidateReceipt(){coherentRevision=null;coherentGeneration=null}
    internal fun retireReceipt(){
        invalidateReceipt()
        // Invalidate actual consumer, not merely root display list. RenderNode
        // may otherwise replay a previously recorded hardware display list.
        rails.values.toList().forEach{it.invalidateDraw();it.damage()}
    }
    private fun validBinding(content:ViewGroup,surface:View,selected:ReaderRouteLiveSourceHub?=hub):Boolean {
        val route=selected?:return false
        return !closed&&!route.closed&&root.isAttachedToWindow&&surface.isAttachedToWindow&&content.isAttachedToWindow&&
            root.parent===route.root&&content===route.source&&content.parent===route.root&&content!==root&&
            readerRouteOwnsSurface(root,surface){it.parent as? View}&&
            root.windowToken!=null&&root.windowToken==content.windowToken&&root.windowToken==surface.windowToken&&
            route.root.viewTreeObserver.isAlive&&surface.viewTreeObserver===route.root.viewTreeObserver&&
            content.viewTreeObserver===route.root.viewTreeObserver
    }
    private fun validRail(content:ViewGroup,rail:Rail):Boolean =
        validBinding(content,rail.surface)&&rail.placementCurrent()
    fun observe(slot:ReaderRouteMaterialRegion,identity:Any,content:ViewGroup,surface:View,prepare:(Long)->Unit,
        current:()->Boolean,revision:()->Long?,onDamage:()->Unit):Boolean =
        !directMenu&&observeBinding(slot,identity,content,surface,prepare,current,revision,onDamage,{true},{surface.invalidate()},null)
    /** Direct Compose consumer still anchors to the actual descendant Compose
     * View. Its per-slot live coordinates are separately validated every pass. */
    fun observeDirect(slot:ReaderRouteMaterialRegion,identity:Any,content:ViewGroup,composeHost:View,
        allocation:Int,prepare:(Long)->Unit,current:()->Boolean,revision:()->Long?,onDamage:()->Unit,
        placementCurrent:()->Boolean,invalidateDraw:()->Unit):Boolean =
        directMenu&&slot in setOf(ReaderRouteMaterialRegion.TOP,ReaderRouteMaterialRegion.BOTTOM)&&
            observeBinding(slot,identity,content,composeHost,prepare,current,revision,onDamage,placementCurrent,invalidateDraw,allocation)
    private fun observeBinding(slot:ReaderRouteMaterialRegion,identity:Any,content:ViewGroup,surface:View,
        prepare:(Long)->Unit,current:()->Boolean,revision:()->Long?,onDamage:()->Unit,
        placementCurrent:()->Boolean,invalidateDraw:()->Unit,expectedPixels:Int?):Boolean {
        val p=content as? GlassContentRevisionSource ?:return false
        val route=hub?:return false
        if(slot !in required||!validBinding(content,surface)||!placementCurrent())return false
        if(slot !in route.plan(this)&&!route.reserve(this,desired))return false
        if(slot !in route.plan(this)||expectedPixels!=null&&route.plan(this)[slot]?.pixels!=expectedPixels)return false
        val existing=rails[slot]
        if(existing!=null)return existing.identity===identity&&existing.surface===surface&&source===content&&producer===p
        if(rails.isNotEmpty()&&(source!==content||producer!==p))return false
        if(rails.isEmpty()) {
            if(!route.activate(this))return false
            source=content;producer=p
        }
        rails[slot]=Rail(identity,surface,prepare,current,revision,onDamage,placementCurrent,invalidateDraw)
        route.changed()
        return true
    }
    fun unobserve(slot:ReaderRouteMaterialRegion,identity:Any) {
        if(rails[slot]?.identity!==identity)return
        rails.remove(slot);wakes.cancel(slot);invalidateReceipt();hub?.changed()
        if(rails.isEmpty()) { source=null;producer=null;hub?.deactivate(this) }
        else hub?.armWake()
    }
    fun close() {
        if(closed)return
        closed=true;rails.clear();required=emptySet();wakes.clear();invalidateReceipt()
        source=null;producer=null;boundHub?.release(this);boundHub=null
    }
    internal fun routeClosed() {
        rails.values.toList().forEach{it.invalidateDraw()}
        rails.clear();wakes.clear();invalidateReceipt();source=null;producer=null;boundHub=null
    }
    internal fun onSourceDamage(routePreparing:Boolean) {
        if(closed)return
        if(routePreparing||preparing)proxyNotificationsIgnored++
        else {
            sourceNotifications++;invalidateReceipt()
            rails.values.toList().forEach{it.damage()}
        }
    }
    fun requestMotionFrame(slots:Set<ReaderRouteMaterialRegion>):Boolean {
        val content=source?:return false
        if(closed||slots.isEmpty()||required!=slots||slots.any{rails[it]?.let{r->validRail(content,r)}!=true})return false
        sharedMotionFrames++;hub?.invalidate();return true
    }
    fun requestWake(slot:ReaderRouteMaterialRegion,identity:Any,delayMs:Long) {
        if(closed||rails[slot]?.identity!==identity||!root.isAttachedToWindow)return
        wakes.request(slot,SystemClock.uptimeMillis(),delayMs);wakePosts++;hub?.armWake()
    }
    fun cancelWake(slot:ReaderRouteMaterialRegion,identity:Any) {
        if(rails[slot]?.identity!==identity)return
        wakes.cancel(slot);hub?.armWake()
    }
    internal fun nextWake()=wakes.nextDue()
    internal fun consumeWake(now:Long):Boolean=wakes.consume(now).also{if(it)wakeFires++}

    internal fun prepareFrame(expected:Long?,planGeneration:Long) {
        if(closed||preparing)return
        val previousReceipt=coherentRevision!=null
        invalidateReceipt()
        fun reject(){if(previousReceipt)rails.values.toList().forEach{it.invalidateDraw()}}
        val content=source?:run{reject();return}
        val p=producer?:run{reject();return}
        val route=hub?:run{reject();return}
        if(expected==null||route.generation!=planGeneration){reject();return}
        val slots=required.toList().sortedBy{it.ordinal}
        if(slots.isEmpty()||route.plan(this).keys!=required||
            slots.any{rails[it]?.let{r->validRail(content,r)}!=true}){reject();return}
        val snapshot=slots.map{it to checkNotNull(rails[it])}
        preparePasses++;preparing=true
        val rev=try {
            readerMenuPrepareSharedRevision(slots,{p.glassContentRevision?.takeIf{it==expected&&route.generation==planGeneration}},
                {slot,wanted->
                    val rail=snapshot.first{it.first==slot}.second
                    if(rails[slot]!==rail||source!==content||producer!==p)return@readerMenuPrepareSharedRevision false
                    rail.prepare(wanted)
                    rails[slot]===rail&&source===content&&producer===p
                },{slot,wanted->
                    val rail=snapshot.first{it.first==slot}.second
                    rails[slot]===rail&&source===content&&producer===p&&validRail(content,rail)&&
                        rail.revision()==wanted&&rail.current()
                },{preparationExceptions++})
        }finally{preparing=false}
        val accepted=try {
            rev==expected&&route.generation==planGeneration&&required==slots.toSet()&&
                route.plan(this).keys==required&&source===content&&producer===p&&
                snapshot.all{(slot,rail)->rails[slot]===rail&&validRail(content,rail)}&&p.glassContentRevision==rev
        }catch(_:RuntimeException){preparationExceptions++;false}
        if(accepted){coherentRevision=rev;coherentGeneration=planGeneration;coherentPasses++}
        else {
            rejectedPasses++
            reject()
        }
    }
    fun currentReceipt(slots:Set<ReaderRouteMaterialRegion>):Boolean {
        val rev=coherentRevision?:return false
        val planGeneration=coherentGeneration?:return false
        val content=source?:return false
        val p=producer?:return false
        val route=hub?:return false
        val valid=try {
            !closed&&route.generation==planGeneration&&required==slots&&route.plan(this).keys==slots&&slots.isNotEmpty()&&
                p.glassContentRevision==rev&&slots.all{slot->rails[slot]?.let{rail->
                    validRail(content,rail)&&rail.revision()==rev&&rail.current()&&rails[slot]===rail
                }==true}&&source===content&&producer===p&&required==slots&&
                route.generation==planGeneration&&p.glassContentRevision==rev
        }catch(_:RuntimeException){receiptExceptions++;false}
        if(!valid)invalidateReceipt()
        return valid
    }
    fun confirmRecoveredCurrent(slots:Set<ReaderRouteMaterialRegion>):Boolean {
        invalidateReceipt()
        val content=source?:return false
        val p=producer?:return false
        val route=hub?:return false
        val planGeneration=route.generation
        return try {
            val rev=p.glassContentRevision?:return false
            if(closed||required!=slots||route.plan(this).keys!=slots||slots.isEmpty()||slots.any{slot->
                rails[slot]?.let{rail->validRail(content,rail)&&rail.revision()==rev&&
                    rail.current()&&rails[slot]===rail}!=true
            }||source!==content||producer!==p||required!=slots||route.generation!=planGeneration||p.glassContentRevision!=rev)return false
            coherentRevision=rev;coherentGeneration=planGeneration;true
        }catch(_:RuntimeException){receiptExceptions++;false}
    }
    fun diagnosticSummary():String =
        "sharedObserved="+rails.size+" sharedPending="+wakes.size()+" sharedPosted="+(if(wakes.nextDue()!=null)1 else 0)+
        " sharedTree="+(if(source!=null)1 else 0)+" sharedSource="+(if(source!=null)1 else 0)+" sharedClosed="+(if(closed)1 else 0)+
        " sharedPasses="+preparePasses+" sharedCoherent="+coherentPasses+" sharedRejected="+rejectedPasses+
        " sharedPrepExceptions="+preparationExceptions+" sharedReceiptExceptions="+receiptExceptions+
        " sharedNotifications="+sourceNotifications+" sharedProxyIgnored="+proxyNotificationsIgnored+
        " sharedWakeRequests="+wakePosts+" sharedWakeFires="+wakeFires+" sharedMotionFrames="+sharedMotionFrames+
        " sharedRevision="+(coherentRevision?:-1L)+" "+(hub?.diagnostic()?:"routeUnavailable=1")
}

/**
 * One presentation-owned live source observer for the requested bounded
 * renderer recordings. No full-source copy/bitmap or
 * change in crop, blur, sampling, budgets, or native render node ownership.
 *
 * This is a UI-thread preparation receipt, NOT immutable GPU content. The
 * actual root/renderer currentness checks must still reject source damage
 * (including normal sibling dispatchDraw after this preDraw).
 */
private class ReaderMenuIncumbentLiveSourceOwner(private val root:View) {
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


/** In production this facade delegates to the unchanged incumbent owner.
 * A synthetic DEBUG route explicitly opts into the entire route group. */
internal class ReaderMenuSharedLiveSourceOwner(private val root:View,private val directMenu:Boolean=false) {
    private var current:ReaderRouteLiveSourceGroup?=null
    private var incumbent:ReaderMenuIncumbentLiveSourceOwner?=null
    private var configured=emptySet<ReaderRouteMaterialRegion>()
    private var requested=emptyMap<ReaderRouteMaterialRegion,ReaderRouteCaptureCharge>()
    private var closed=false
    private fun choose() {
        if(closed||current!=null||incumbent!=null)return
        val parent=root.parent as? ReaderGlassRootLayout
        // Selector does not depend on attachment or actual renderer readiness.
        // If parent isn't assigned yet, resolve on the first real observation.
        if(root.parent==null)return
        if(parent!=null&&(directMenu||parent.readerRouteFixtureRequested())) {
            val group=ReaderRouteLiveSourceGroup(root,directMenu)
            current=group
            group.configure(configured)
            if(requested.keys==configured)group.configureAllocations(requested)
        } else if(!directMenu) {
            incumbent=ReaderMenuIncumbentLiveSourceOwner(root).also{it.configure(oldSlots(configured))}
        }
    }
    private fun oldSlot(slot:ReaderRouteMaterialRegion)=when(slot) {
        ReaderRouteMaterialRegion.TOP->Slot.TOP
        ReaderRouteMaterialRegion.BOTTOM->Slot.BOTTOM
        else->null
    }
    private fun oldSlots(slots:Set<ReaderRouteMaterialRegion>)=slots.mapNotNull(::oldSlot).toSet()
    fun configure(slots:Set<ReaderRouteMaterialRegion>) {
        if(closed)return
        configured=slots.toSet()
        requested=requested.filterKeys{it in configured}
        choose();current?.configure(configured);incumbent?.configure(oldSlots(configured))
    }
    fun configureAllocations(request:Map<ReaderRouteMaterialRegion,ReaderRouteCaptureCharge>):Boolean {
        if(closed)return false
        requested=request.toMap();choose()
        return current?.configureAllocations(request) ?: true
    }
    fun usesRouteFixture():Boolean {choose();return current!=null}
    fun routeGeneration():Long? {choose();return current?.routeGeneration()}
    fun allocationGeneration():Long? {choose();return current?.allocationGeneration()}
    fun waitForAllocation(retry:()->Unit){current?.waitForAllocation(retry)}
    fun cancelAllocationWait(){current?.cancelAllocationWait()}
    fun isRegistered(slot:ReaderRouteMaterialRegion,identity:Any)=current?.isRegistered(slot,identity)==true
    fun directAnchorCurrent(slot:ReaderRouteMaterialRegion,identity:Any,content:ViewGroup,allocation:Int)=
        directMenu&&current?.directAnchorCurrent(slot,identity,content,allocation)==true
    fun observe(slot:ReaderRouteMaterialRegion,identity:Any,content:ViewGroup,surface:View,prepare:(Long)->Unit,
        current:()->Boolean,revision:()->Long?,onDamage:()->Unit):Boolean {
        choose()
        this.current?.let{return it.observe(slot,identity,content,surface,prepare,current,revision,onDamage)}
        val old=oldSlot(slot)?:return false
        return incumbent?.observe(old,identity,content,surface,prepare,current,revision,onDamage)==true
    }
    fun observeDirect(slot:ReaderRouteMaterialRegion,identity:Any,content:ViewGroup,composeHost:View,
        allocation:Int,prepare:(Long)->Unit,current:()->Boolean,revision:()->Long?,onDamage:()->Unit,
        placementCurrent:()->Boolean,invalidateDraw:()->Unit):Boolean {
        choose()
        return directMenu&&this.current?.observeDirect(slot,identity,content,composeHost,allocation,prepare,
            current,revision,onDamage,placementCurrent,invalidateDraw)==true
    }
    fun unobserve(slot:ReaderRouteMaterialRegion,identity:Any) {
        current?.unobserve(slot,identity);oldSlot(slot)?.let{incumbent?.unobserve(it,identity)}
    }
    fun close(){if(closed)return;closed=true;current?.close();incumbent?.close()}
    fun requestMotionFrame(slots:Set<ReaderRouteMaterialRegion>)=
        current?.requestMotionFrame(slots)?:incumbent?.requestMotionFrame(oldSlots(slots))?:false
    fun requestWake(slot:ReaderRouteMaterialRegion,identity:Any,delayMs:Long) {
        current?.requestWake(slot,identity,delayMs);oldSlot(slot)?.let{incumbent?.requestWake(it,identity,delayMs)}
    }
    fun cancelWake(slot:ReaderRouteMaterialRegion,identity:Any) {
        current?.cancelWake(slot,identity);oldSlot(slot)?.let{incumbent?.cancelWake(it,identity)}
    }
    fun currentReceipt(slots:Set<ReaderRouteMaterialRegion>)=
        current?.currentReceipt(slots)?:incumbent?.currentReceipt(oldSlots(slots))?:false
    fun confirmRecoveredCurrent(slots:Set<ReaderRouteMaterialRegion>)=
        current?.confirmRecoveredCurrent(slots)?:incumbent?.confirmRecoveredCurrent(oldSlots(slots))?:false
    fun diagnosticSummary()=current?.diagnosticSummary()?:incumbent?.diagnosticSummary()?:"sourceOwnerNotMounted=1"
}

/** Same initial producer revision must survive every requested actual preparation
 * callbacks and final exact-current checks. Short circuit before stale peer
 * preparation. A root draw must independently recheck this live revision. */
internal fun <S:Any> readerMenuPrepareSharedRevision(slots:List<S>,revision:()->Long?,
    prepare:(S,Long)->Boolean,current:(S,Long)->Boolean,onRuntimeFailure:()->Unit={}):Long? {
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
internal open class ReaderRouteWakeQueue<S:Any> {
    private val due=mutableMapOf<S,Long>()
    fun request(slot:S,now:Long,delay:Long) {
        require(now>=0L&&delay>=0L)
        if(slot !in due)due[slot]=if(delay>Long.MAX_VALUE-now)Long.MAX_VALUE else now+delay
    }
    fun cancel(slot:S){due.remove(slot)}
    fun nextDue():Long?=due.values.minOrNull()
    fun size():Int=due.size
    fun consume(now:Long):Boolean {
        val ready=due.filterValues{it<=now}.keys
        ready.forEach{due.remove(it)}
        return ready.isNotEmpty()
    }
    fun clear(){due.clear()}
}

internal class ReaderMenuSharedWakeQueue : ReaderRouteWakeQueue<Slot>()
