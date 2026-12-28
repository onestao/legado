package io.legado.app.ui.config

/** Main-thread local import lease. HandleFileContract stores requestCode in
 * its instance, so never overlap chooser launches; a cancelled/recreated
 * outstanding chooser is a tombstone until its one callback is drained. */
internal class WorldBookImportOwnership {
    private enum class Phase { CHOOSER, READ, READY }
    private data class Active(val id: Int, val phase: Phase)
    private var nextId=0
    private var destroyed=false
    private var active: Active?=null
    var outstandingChooser: Int?=null
        private set
    val pendingId: Int? get()=active?.id

    fun restoreOutstandingChooser(id: Int) {
        require(!destroyed && id>0 && active==null && outstandingChooser==null)
        nextId=maxOf(nextId,id)
        outstandingChooser=id
    }

    private fun begin(phase: Phase): Int? {
        if(destroyed || active!=null || outstandingChooser!=null || nextId==Int.MAX_VALUE) return null
        val id=++nextId
        active=Active(id,phase)
        if(phase==Phase.CHOOSER) outstandingChooser=id
        return id
    }

    fun beginChooser(): Int?=begin(Phase.CHOOSER)
    fun beginRead(): Int?=begin(Phase.READ)

    /** An original chooser callback is drained once. Recreated callers
     * carry the tombstone, not a replayable active import. */
    fun chooserReturned(requestCode: Int, hasResult: Boolean, echoMatches: Boolean, echoPresent: Boolean=hasResult): Int? {
        if(destroyed)return null
        val launched=outstandingChooser ?: return null
        // A successful FILE result must echo the launch nonce from its
        // own Intent. A foreign positive result cannot drain this chooser.
        if((hasResult || echoPresent) && !echoMatches)return null
        outstandingChooser=null
        val owner=active
        if(owner==null || owner.id!=launched || owner.phase!=Phase.CHOOSER) return null
        if(requestCode!=launched || !hasResult) {
            active=null
            return null
        }
        active=owner.copy(phase=Phase.READ)
        return launched
    }

    fun chooserLaunchFailed(id: Int): Boolean {
        if(outstandingChooser!=id || active!=Active(id,Phase.CHOOSER)) return false
        outstandingChooser=null
        active=null
        return true
    }

    fun isReading(id: Int): Boolean=active==Active(id,Phase.READ)
    fun ready(id: Int): Boolean {
        if(!isReading(id)) return false
        active=Active(id,Phase.READY)
        return true
    }
    fun isReady(id: Int): Boolean=active==Active(id,Phase.READY)
    fun consume(id: Int): Boolean {
        if(!isReady(id)) return false
        active=null
        return true
    }
    fun cancel(id: Int): Boolean {
        if(active?.id!=id) return false
        active=null
        // Leave a chooser tombstone until its result really returns.
        return true
    }
    fun destroy() { destroyed=true;active=null;outstandingChooser=null }
}

internal enum class WorldBookBackAction {
    HIDE_IME, PENDING_IMPORT, CLEAR_SEARCH, DISCARD_CONFIRM, RETURN_ROOT, LEAVE
}

/** Raw query/dirty flags are not trimmed. Modal windows retain their own
 * Back; a callback reaching the host while a real IME is visible never exits. */
internal fun worldBookBackAction(
    imeVisible: Boolean,
    pendingImport: Boolean,
    searchFocused: Boolean,
    query: String,
    editing: Boolean,
    dirty: Boolean
): WorldBookBackAction = when {
    imeVisible -> WorldBookBackAction.HIDE_IME
    pendingImport -> WorldBookBackAction.PENDING_IMPORT
    editing && dirty -> WorldBookBackAction.DISCARD_CONFIRM
    editing -> WorldBookBackAction.RETURN_ROOT
    searchFocused || query.isNotEmpty() -> WorldBookBackAction.CLEAR_SEARCH
    else -> WorldBookBackAction.LEAVE
}
