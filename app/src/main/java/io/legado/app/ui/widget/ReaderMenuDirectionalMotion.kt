package io.legado.app.ui.widget

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt

/** UI-thread-only animation source for whole-card draw transforms and native optical gradients. */
internal class ReaderMenuDirectionalMotion(val regularRecovery:Boolean=false,
    val sharedLiveSource:ReaderMenuSharedLiveSourceOwner?=null) {
    enum class Slot { TOP, BOTTOM }
    private class Participant(val identity: Any, val invalidate: () -> Unit,
        val current: () -> Boolean, val recordedRevision: () -> Long?, val recoverStatic:()->Boolean, val disablePair:()->Unit)
    private val participants = mutableMapOf<Slot, Participant>()
    private var required = emptySet<Slot>()
    var pairLatched=false
        private set
    var fraction by mutableFloatStateOf(0f)
        private set
    var motionProofRequired = true
    var suppressedDraws = 0
        private set
    fun configure(top: Boolean, bottom: Boolean) {
        required = if(pairLatched) emptySet() else buildSet { if (top) add(Slot.TOP); if (bottom) add(Slot.BOTTOM) }
        sharedLiveSource?.configure(required)
    }
    fun register(slot: Slot, identity: Any, invalidate: () -> Unit, current: () -> Boolean,
        recordedRevision: () -> Long?, recoverStatic:()->Boolean={true}, disablePair:()->Unit={}): Boolean {
        if (participants[slot]?.identity?.let { it !== identity } == true) return false
        participants[slot] = Participant(identity, invalidate, current, recordedRevision, recoverStatic,disablePair)
        if(pairLatched)runCatching{disablePair()}
        return true
    }
    fun unregister(slot: Slot, identity: Any) {
        if (participants[slot]?.identity === identity) participants.remove(slot)
    }
    fun update(value: Float) {
        require(value.isFinite())
        val v = value.coerceIn(0f,1f)
        if (fraction == v) return
        fraction = v
        // The shared root schedules actual preparation once. Each native
        // surface still invalidates after its new gradient recording; do not
        // duplicate both host+surface invalidations before that preparation.
        if(sharedLiveSource?.requestMotionFrame(required)!=true)
            participants.values.toList().forEach { it.invalidate() }
    }
    fun offset(slot: Slot, height: Int): Int {
        if (height <= 0) return 0
        val px = ((1f-fraction)*height).roundToInt().coerceIn(0,height)
        return if(slot == Slot.TOP) -px else px
    }
    fun allCurrent(): Boolean = !pairLatched && required.isNotEmpty() &&
        (sharedLiveSource?.currentReceipt(required) != false) &&
        required.all { participants[it]?.current?.invoke() == true } &&
        required.map { participants[it]?.recordedRevision?.invoke() }.let {
            it.none { v -> v == null } && it.distinct().size == 1
        }
    /** A measured single/solid rail retains its native owner without any slide. */
    fun parkForLegacy():Boolean {
        if(!regularRecovery||pairLatched)return false
        update(1f);motionProofRequired=false
        return true
    }
    data class FaultReceipt(val topCurrentAfter:Boolean,val bottomCurrentAfter:Boolean)
    private var faultInjected=false
    fun injectTopFaultOnce():FaultReceipt? {
        if(!regularRecovery||faultInjected||!motionProofRequired||pairLatched||
            required.size!=2||!allCurrent())return null
        val top=participants[Slot.TOP]?:return null
        val bottom=participants[Slot.BOTTOM]?:return null
        faultInjected=true
        runCatching{top.disablePair()}
        return FaultReceipt(runCatching{top.current()}.getOrDefault(false),runCatching{bottom.current()}.getOrDefault(false))
    }
    fun revision(slot: Slot): Long? = participants[slot]?.recordedRevision?.invoke()
    fun noteSuppression() { suppressedDraws++ }
    /** Exceptional real-source loss after exposure: keep same mounted rails and restore normal static material. */
    fun recoverSettled():Boolean {
        check(regularRecovery)
        if(pairLatched)return false
        val moved=runCatching{update(1f)}.isSuccess
        var current=moved&&required.size==2&&required.all{participants[it]!=null}
        participants.values.toList().forEach { if(!runCatching{it.recoverStatic()}.getOrDefault(false))current=false }
        motionProofRequired=false
        val restored=current&&runCatching{sharedLiveSource?.confirmRecoveredCurrent(required)!=false&&allCurrent()}.getOrDefault(false)
        if(!restored)latchSolidPair()
        return restored
    }
    /** Pair verdict is atomic; even the successful rail must stop recording.
     * A late registration from the old composition is immediately disabled. */
    private fun latchSolidPair() {
        if(pairLatched)return
        pairLatched=true
        required=emptySet()
        sharedLiveSource?.configure(required)
        participants.values.toList().forEach{runCatching{it.disablePair()}}
    }
    fun canResetAfterExplicitChange(explicit:Boolean):Boolean = pairLatched&&explicit&&participants.isEmpty()
    fun resetAfterExplicitChange(explicit:Boolean):Boolean {
        if(!pairLatched)return true
        if(!canResetAfterExplicitChange(explicit))return false
        pairLatched=false
        return true
    }
    class RecoveryBudget {
        private var since:Long?=null
        private var misses=0
        fun reset(){since=null;misses=0}
        fun mayHold(now:Long):Boolean {
            if(now<0L)return false
            val start=since ?: now.also{since=it}
            if(now<start||now-start>120L||misses>=3)return false
            misses++;return true
        }
    }
    companion object {
        fun activeOwner(stored:ReaderMenuDirectionalMotion?,disabled:Boolean):ReaderMenuDirectionalMotion? =
            if(disabled)null else stored
        fun enabled(eligible:Boolean,animate:Boolean,sdk:Int,debug:Boolean,selection:Boolean?,incompatible:Boolean):Boolean =
            eligible&&animate&&sdk>=33&&!incompatible&&debug&&selection==true
        fun regularTextScope(localTxt:Boolean,nativeNonDirect:Boolean,completedCurrentPage:Boolean,
            requestedTop:Boolean,requestedBottom:Boolean):Boolean =
            localTxt&&nativeNonDirect&&completedCurrentPage&&requestedTop&&requestedBottom
        fun regularBothMeasuredPlan(solid:Boolean,measured:Boolean,topPixels:Int,bottomPixels:Int):Boolean =
            !solid&&(!measured||(topPixels>0&&bottomPixels>0))
        // Actual renderer uses these functions; the inverse transform keeps
        // screen-space sample coordinates stationary under moving card draw.
        fun visibleLocalTop(height:Int,offset:Int):Int=(-offset).coerceIn(0,height)
        fun visibleLocalBottom(height:Int,offset:Int):Int=(height-offset.coerceAtLeast(0)).coerceIn(0,height)
        fun sampleOffsetY(cropTop:Int,targetTop:Int,offset:Int):Int=cropTop-targetTop-offset
    }
}
