package io.legado.app.ui.book.read

/** UI-thread search navigation state. A newer request or real exit revokes all
 * earlier page/selection callbacks, even if the same result is selected again. */
internal class ReaderSearchNavigationState<R:Any,C:Any> {
    private val epoch = ReaderPresentationEpoch()
    data class Request<R:Any>(val token:Long,val target:R)
    private var request:Request<R>?=null
    private var jumpClaimed=false
    var committed:C?=null
        private set
    fun begin(target:R):Request<R> = Request(epoch.advance(),target).also {
        request=it;committed=null;jumpClaimed=false
    }
    fun isCurrent(ticket:Request<R>):Boolean = request===ticket && epoch.isCurrent(ticket.token)
    // Loading a chapter may reuse a previously queued model request, which
    // carries a different success callback. Completion of the current chapter
    // must still be able to claim its latest unstarted search navigation.
    fun pendingRequest():Request<R>? = request?.takeIf { !jumpClaimed && isCurrent(it) }
    fun claimJump(ticket:Request<R>):Boolean {
        if (!isCurrent(ticket) || jumpClaimed) return false
        jumpClaimed=true
        return true
    }
    fun commit(ticket:Request<R>,value:C):Boolean {
        if (!isCurrent(ticket)) return false
        committed=value
        return true
    }
    fun revoke() {
        epoch.advance(); request=null; committed=null;jumpClaimed=false
    }
}
