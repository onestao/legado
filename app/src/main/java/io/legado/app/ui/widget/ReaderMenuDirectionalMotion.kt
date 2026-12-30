package io.legado.app.ui.widget

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt

/** UI-thread-only DEBUG candidate. One animation source for whole-card draw transforms and native optical gradients. */
internal class ReaderMenuDirectionalMotion {
    enum class Slot { TOP, BOTTOM }
    private class Participant(val identity: Any, val invalidate: () -> Unit,
        val current: () -> Boolean, val recordedRevision: () -> Long?)
    private val participants = mutableMapOf<Slot, Participant>()
    private var required = emptySet<Slot>()
    var fraction by mutableFloatStateOf(0f)
        private set
    var motionProofRequired = true
    var suppressedDraws = 0
        private set
    fun configure(top: Boolean, bottom: Boolean) {
        required = buildSet { if (top) add(Slot.TOP); if (bottom) add(Slot.BOTTOM) }
    }
    fun register(slot: Slot, identity: Any, invalidate: () -> Unit, current: () -> Boolean,
        recordedRevision: () -> Long?): Boolean {
        if (participants[slot]?.identity?.let { it !== identity } == true) return false
        participants[slot] = Participant(identity, invalidate, current, recordedRevision)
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
        participants.values.toList().forEach { it.invalidate() }
    }
    fun offset(slot: Slot, height: Int): Int {
        if (height <= 0) return 0
        val px = ((1f-fraction)*height).roundToInt().coerceIn(0,height)
        return if(slot == Slot.TOP) -px else px
    }
    fun allCurrent(): Boolean = required.isNotEmpty() &&
        required.all { participants[it]?.current?.invoke() == true } &&
        required.map { participants[it]?.recordedRevision?.invoke() }.let {
            it.none { v -> v == null } && it.distinct().size == 1
        }
    fun revision(slot: Slot): Long? = participants[slot]?.recordedRevision?.invoke()
    fun noteSuppression() { suppressedDraws++ }
    companion object {
        // Actual renderer uses these functions; the inverse transform keeps
        // screen-space sample coordinates stationary under moving card draw.
        fun visibleLocalTop(height:Int,offset:Int):Int=(-offset).coerceIn(0,height)
        fun visibleLocalBottom(height:Int,offset:Int):Int=(height-offset.coerceAtLeast(0)).coerceIn(0,height)
        fun sampleOffsetY(cropTop:Int,targetTop:Int,offset:Int):Int=cropTop-targetTop-offset
    }
}
