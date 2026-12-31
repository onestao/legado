package io.legado.app.help.readaloud.plugin

import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.tts.plugin.api.TtsSpeakerDescriptor
import io.legado.tts.plugin.api.TtsVoiceStyle
import org.junit.Assert.*
import org.junit.Test

class LegacyDynamicVoiceReviewTest {
    private val old = TtsVoicePackSpeaker("row-id","provider-a","voice-a","Voice A",
        speed = 1.4f, pitch = .8f, volume = .5f)
    private val current = TtsSpeakerDescriptor("voice-a","Voice A")
    @Test fun exactCurrentDescriptorPreservesExistingTuning() {
        assertTrue(LegacyDynamicVoiceReview.compatible(old,current))
        assertEquals(1.4f,old.speed,0f)
        assertEquals("row-id",old.id)
        assertFalse(LegacyDynamicVoiceReview.compatible(old,current.copy(code="VOICE-A")))
        assertFalse(LegacyDynamicVoiceReview.compatible(old,current.copy(name="Different")))
        assertFalse(LegacyDynamicVoiceReview.compatible(old,current.copy(param="otherAccountVoice")))
        assertFalse(LegacyDynamicVoiceReview.compatible(old,current.copy(locale="en-US")))
        assertFalse(LegacyDynamicVoiceReview.compatible(old,current.copy(sampleRate=16000)))
        assertFalse(LegacyDynamicVoiceReview.compatible(old,current.copy(isOnline=false)))
    }
    @Test fun unknownOrChangedStyleAndExtensionFailClosed() {
        val style = TtsVoiceStyle("calm","Calm","style")
        val row = old.copy(stylesJson="""[{"code":"calm","name":"Calm","paramKey":"style"}]""")
        assertTrue(LegacyDynamicVoiceReview.compatible(row,current.copy(styles=listOf(style))))
        assertTrue(LegacyDynamicVoiceReview.styleAllowed(row,"calm"))
        assertFalse(LegacyDynamicVoiceReview.styleAllowed(row,"unlisted"))
        assertFalse(LegacyDynamicVoiceReview.compatible(row,current))
        assertFalse(LegacyDynamicVoiceReview.compatible(row,current.copy(styles=listOf(style.copy(paramKey="other")))))
        assertFalse(LegacyDynamicVoiceReview.compatible(old.copy(stylesJson="malformed"),current))
        assertFalse(LegacyDynamicVoiceReview.compatible(old.copy(extendUiJson="""{"unknown":"value"}"""),current))
    }
    @Test fun oneShotReceiptBoundToExactOwnerAndLatestRequest() {
        var time = 0L
        val receipts = LegacyDynamicVoiceReview.Receipts<String>({time},100)
        val a = receipts.owner(); val b = receipts.owner()
        val oldTicket = receipts.begin(a,"engine")
        val fresh = receipts.begin(b,"ENGINE")
        assertFalse(receipts.publish(oldTicket,"old"))
        assertTrue(receipts.publish(fresh,"fresh"))
        assertFalse(receipts.publish(fresh,"second"))
        assertNull(receipts.consume(a,fresh))
        assertEquals("fresh",receipts.consume(b,fresh))
        assertNull(receipts.consume(b,fresh))
    }
    @Test fun expiryCancellationAndViewRevocationLeaveNoReceipt() {
        var time = 0L
        val r = LegacyDynamicVoiceReview.Receipts<String>({time},100)
        val a = r.owner()
        val expired = r.begin(a,"engine"); assertTrue(r.publish(expired,"payload"))
        time=100; assertNull(r.consume(a,expired))
        val cancelled = r.begin(a,"engine"); r.cancel(a,cancelled)
        assertFalse(r.publish(cancelled,"late"))
        val revoked=r.begin(a,"engine"); assertTrue(r.publish(revoked,"payload")); r.revoke(a)
        assertNull(r.consume(a,revoked))
        try { r.begin(a,"engine"); fail("revoked owner") } catch (_:IllegalArgumentException) {}
    }
    @Test fun newerOrdinaryRefreshInvalidatesReviewEvenWithNoRowChange() {
        val r = LegacyDynamicVoiceReview.Receipts<String>({0L})
        val a=r.owner(); val ticket=r.begin(a,"Foo"); assertTrue(r.publish(ticket,"receipt"))
        r.invalidate("foo")
        assertNull(r.consume(a,ticket))
    }
    @Test fun selectionMustBeExplicitNonEmptySubsetAndAccountAcknowledged() {
        val available = setOf("row-a", "row-b")
        assertFalse(LegacyDynamicVoiceReview.selectionAllowed(available,emptySet(),true))
        assertFalse(LegacyDynamicVoiceReview.selectionAllowed(available,setOf("row-a"),false))
        assertFalse(LegacyDynamicVoiceReview.selectionAllowed(available,setOf("row-a","foreign-row"),true))
        assertTrue(LegacyDynamicVoiceReview.selectionAllowed(available,setOf("row-a"),true))
    }
}
