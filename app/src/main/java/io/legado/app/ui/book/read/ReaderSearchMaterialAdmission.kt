package io.legado.app.ui.book.read

/** One bounded visual admission per exact selection and presentation episode.
 * Hidden selection commits survive temporary chrome hide, but cannot request
 * work until the actual host is resumed/focused and the chrome is open. */
internal class ReaderSearchMaterialAdmission {
    data class Ticket(val presentation:Long,val selection:Long,val serial:Long)
    private var selection:Long?=null
    private var presentation:Long?=null
    private var serial=0L
    private var spent=false
    private var hostReady=false
    private fun rearm(){serial++;spent=false}
    fun commit(token:Long):Boolean {
        if(selection==token)return false
        selection=token;rearm();return true
    }
    fun revokeSelection(){selection=null;rearm()}
    fun open(token:Long){presentation=token;rearm()}
    fun close(){presentation=null;rearm()}
    fun detach(){close();revokeSelection();hostReady=false}
    /** Only genuine ready->unavailable transitions cancel prior work. */
    fun hostChanged(ready:Boolean):Boolean {
        val lost=hostReady&&!ready
        hostReady=ready
        if(lost)rearm()
        return lost
    }
    fun settingsChanged(){rearm()}
    fun pending(visible:Boolean,settled:Boolean):Ticket? {
        val p=presentation?:return null
        val s=selection?:return null
        return if(visible&&settled&&hostReady&&!spent)Ticket(p,s,serial)else null
    }
    fun current(ticket:Ticket):Boolean =
        presentation==ticket.presentation&&selection==ticket.selection&&serial==ticket.serial&&hostReady
    /** Take a single bounded episode; retries stay within this same ticket. */
    fun spend(ticket:Ticket):Boolean {
        if(!current(ticket)||spent)return false
        spent=true;return true
    }
    fun snapshot()="presentation="+presentation+" selection="+selection+" serial="+serial+
        " spent="+spent+" hostReady="+hostReady
}
