package io.legado.app.help.readaloud.plugin

import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.data.entities.TtsDynamicCatalogSource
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
    @Test fun selectionMustBeExplicitNonEmptySubsetAndCurrentSourceAcknowledged() {
        val available = setOf("row-a", "row-b")
        assertFalse(LegacyDynamicVoiceReview.selectionAllowed(available,emptySet(),true))
        assertFalse(LegacyDynamicVoiceReview.selectionAllowed(available,setOf("row-a"),false))
        assertFalse(LegacyDynamicVoiceReview.selectionAllowed(available,setOf("row-a","foreign-row"),true))
        assertTrue(LegacyDynamicVoiceReview.selectionAllowed(available,setOf("row-a"),true))
    }
    private fun marker(valid: Boolean = true) = TtsDynamicCatalogSource(
        engineCode = "engine", sourceId = "a".repeat(32), ownerPackage = "fixture.owner",
        pluginId = "fixture.plugin", certSha256 = "b".repeat(64), versionCode = 3,
        packageLastUpdate = 19, established = true, valid = valid
    )

    private fun sourceDisposition(marker: TtsDynamicCatalogSource?) = LegacyDynamicVoiceReview.sourceDisposition(
        marker, "engine", "fixture.owner", "fixture.plugin", "B".repeat(64), 3, 19
    )

    @Test fun invalidatedSameInstalledSourceRequiresFreshEvidenceIdentity() {
        assertEquals(LegacyDynamicVoiceReview.SourceDisposition.NEW, sourceDisposition(null))
        assertEquals(LegacyDynamicVoiceReview.SourceDisposition.REUSE, sourceDisposition(marker()))
        assertEquals(LegacyDynamicVoiceReview.SourceDisposition.NEW, sourceDisposition(marker(valid = false)))
        val old = marker(valid = false)
        assertEquals("c".repeat(32), LegacyDynamicVoiceReview.sourceIdForReview(old, sourceDisposition(old)) { "c".repeat(32) })
        val valid = marker()
        assertEquals(valid.sourceId, LegacyDynamicVoiceReview.sourceIdForReview(valid, sourceDisposition(valid)) { error("must not mint") })
        try {
            LegacyDynamicVoiceReview.sourceIdForReview(old, sourceDisposition(old)) { old.sourceId }
            fail("invalidated incarnation must not be reused")
        } catch (_: IllegalArgumentException) {}
        try {
            LegacyDynamicVoiceReview.sourceIdForReview(valid, LegacyDynamicVoiceReview.SourceDisposition.NEW) { error("must not mint") }
            fail("valid incarnation cannot be replaced by NEW")
        } catch (_: IllegalArgumentException) {}
        assertFalse(old.valid)
        assertEquals("a".repeat(32), old.sourceId)
    }

    @Test fun foreignOrChangedInstalledIdentityIsNeverAdoptedBySameCodeConsent() {
        val prior = marker(valid = false)
        listOf(
            prior.copy(engineCode = "ENGINE"), prior.copy(ownerPackage = "other.owner"),
            prior.copy(pluginId = "other.plugin"), prior.copy(certSha256 = "c".repeat(64)),
            prior.copy(versionCode = 4), prior.copy(packageLastUpdate = 20),
            prior.copy(sourceId = "legacy-unverified-id")
        ).forEach { changed ->
            assertEquals(LegacyDynamicVoiceReview.SourceDisposition.REJECT, sourceDisposition(changed))
        }
    }
}
