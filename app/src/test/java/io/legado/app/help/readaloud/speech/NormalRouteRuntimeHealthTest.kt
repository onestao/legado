package io.legado.app.help.readaloud.speech

import org.junit.Assert.*
import org.junit.Test

class NormalRouteRuntimeHealthTest {
    private var clock = 100L
    private val epoch = Any()
    private val chapter = Any()
    private val scope = NormalRouteRuntimeHealth.Scope("book",chapter,1,epoch)
    private val key = NormalRouteRuntimeHealth.RouteKey("http","source-a","speaker","rev1")
    private val health = NormalRouteRuntimeHealth<String>({clock})

    @Test fun transientActualFailureUsesSameChapterReplacementThenExpires() {
        health.record(scope,key,NormalRouteRuntimeHealth.Failure.TRANSIENT,"local-A",reached=true,current=true)
        assertEquals("local-A",health.replacement(scope,key))
        clock += 59_999
        assertEquals("local-A",health.replacement(scope,key))
        clock++
        assertNull(health.replacement(scope,key))
        health.recovered(scope,key)
        assertNull(health.replacement(scope,key))
    }
    @Test fun noContactPreloadAndStaleOwnerNeverPoisonHealth() {
        health.record(scope,key,null,"no-contact",true,true)
        health.record(scope,key,NormalRouteRuntimeHealth.Failure.TRANSIENT,"prefetch",false,true)
        health.record(scope,key,NormalRouteRuntimeHealth.Failure.TRANSIENT,"stale",true,false)
        assertNull(health.replacement(scope,key))
    }
    @Test fun chapterVoiceSourceConfigSessionAndEpochAreDistinct() {
        health.record(scope,key,NormalRouteRuntimeHealth.Failure.PROVIDER_UNAVAILABLE,"local-A",true,true)
        assertNull(health.replacement(NormalRouteRuntimeHealth.Scope("book",Any(),1,epoch),key))
        assertNull(health.replacement(NormalRouteRuntimeHealth.Scope("other",chapter,1,epoch),key))
        assertNull(health.replacement(NormalRouteRuntimeHealth.Scope("book",chapter,2,epoch),key))
        assertNull(health.replacement(NormalRouteRuntimeHealth.Scope("book",chapter,1,Any()),key))
        assertNull(health.replacement(scope,key.copy(engine="source-b")))
        assertNull(health.replacement(scope,key.copy(voice="other")))
        assertNull(health.replacement(scope,key.copy(config="rev2")))
        assertNull(health.replacement(scope,key.copy(emotionTag="sad")))
        assertNull(health.replacement(scope,key.copy(emotionName="sad")))
        assertEquals("local-A",health.replacement(NormalRouteRuntimeHealth.Scope("book",chapter,1,epoch),key))
    }
    @Test fun actualRecoveryResetsCooldownAndBoundsEntries() {
        val limited = NormalRouteRuntimeHealth<String>({clock}, maxEntries=2)
        repeat(3) { number -> limited.record(scope,key.copy(config="rev$number"),
            NormalRouteRuntimeHealth.Failure.TRANSIENT,"local-$number",true,true) }
        assertNull(limited.replacement(scope,key.copy(config="rev0")))
        assertEquals("local-2",limited.replacement(scope,key.copy(config="rev2")))
        limited.recovered(scope,key.copy(config="rev2"))
        assertNull(limited.replacement(scope,key.copy(config="rev2")))
    }
    private fun ticket(start:Int=0,length:Int=8,url:String="chapter",book:String="book",index:Int=1) =
        NormalCueAttempts.Ticket(book,url,index,start,length)

    @Test fun fakeProviderCannotRepeatUnknownCueOrOverlappingResegment() {
        val ledger=NormalCueAttempts()
        var providerCalls=0
        fun attempt(t:NormalCueAttempts.Ticket) { if (ledger.claim(t)) providerCalls++ }
        val initial=ticket()
        attempt(initial)
        assertTrue(initial.invoked)
        attempt(initial)
        attempt(ticket())
        attempt(ticket(2,2))
        attempt(ticket(7,3))
        assertEquals(1,providerCalls)
        attempt(ticket(8,2))
        attempt(ticket(url="next",index=2))
        attempt(ticket(book="different"))
        assertEquals(4,providerCalls)
    }
    @Test fun completedBodyDoesNotAuthorizeAnotherProviderCall() {
        val ledger=NormalCueAttempts(); val original=ticket()
        assertTrue(ledger.claim(original))
        // No automatic confirmation/refund API: EOF/cache creation may precede a decoder failure.
        assertFalse(ledger.claim(original))
        val replacement=ticket()
        assertFalse(ledger.claim(replacement))
        assertTrue(replacement.mayHaveSent)
        assertFalse(replacement.invoked)
    }
    @Test fun explicitReplayExactRangeOnlyNoAutomaticRefund() {
        val ledger=NormalCueAttempts()
        val initial=ticket(start=2,length=6)
        assertTrue(ledger.claim(initial))
        ledger.explicitReplay("book","chapter",1,2,7)
        assertFalse(ledger.claim(ticket(start=2,length=6)))
        ledger.explicitReplay("book","chapter",1,2,6)
        assertTrue(ledger.claim(ticket(start=2,length=6)))
        // Old ticket is still once-only; it cannot reopen/clear the replacement.
        assertFalse(ledger.claim(initial))
        assertFalse(ledger.claim(ticket(start=2,length=6)))
    }
    @Test fun invalidLogicalRangesFailClosed() {
        val ledger=NormalCueAttempts()
        assertFalse(ledger.claim(ticket(start=-1)))
        assertFalse(ledger.claim(ticket(length=0)))
        assertFalse(ledger.claim(ticket(start=Int.MAX_VALUE-1,length=2)))
        assertFalse(ledger.claim(ticket(book="")))
    }
}
