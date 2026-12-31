package io.legado.app.help.readaloud.plugin

import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.tts.plugin.api.TtsSpeakerDescriptor
import io.legado.tts.plugin.api.TtsVoiceStyle
import org.junit.Assert.*
import org.junit.Test

class DynamicSpeakerCatalogSafetyTest {
    private val engine = "fixture:instance-a"
    private val helper = DynamicSpeakerCatalogSafety
    private val source=DynamicSpeakerCatalogSafety.SourceIncarnation("a".repeat(32))
    private val otherSource=DynamicSpeakerCatalogSafety.SourceIncarnation("b".repeat(32))
    private val partial = DynamicSpeakerCatalogSafety.Coverage.UNKNOWN_OR_PARTIAL
    private val complete = DynamicSpeakerCatalogSafety.Coverage.COMPLETE
    private fun descriptor(code: String) = TtsSpeakerDescriptor(code=code,name=code,groupName="Fixture")
    private fun row(code: String, order: Int=0, rowId: String="$engine:$code") = TtsVoicePackSpeaker(
        id=rowId,engineCode=engine,code=code,name=code,groupName="Fixture",sortOrder=order
    )
    private fun baseline(rows:List<TtsVoicePackSpeaker>, missing:Set<String> = emptySet(), established:Boolean=true,
                         builtIns:List<TtsVoicePackSpeaker> = emptyList(),
                         origin:DynamicSpeakerCatalogSafety.SourceIncarnation? = source,
                         verified:Set<String> = (rows+builtIns).map{it.code}.toSet()) =
        DynamicSpeakerCatalogSafety.Baseline(rows,missing,established,origin,verified,builtIns)
    private fun plan(base:DynamicSpeakerCatalogSafety.Baseline, fetched:List<TtsSpeakerDescriptor>,
                     coverage:DynamicSpeakerCatalogSafety.Coverage=partial, foreign:Set<String> = emptySet(),
                     unresolved:Set<String> = emptySet(), origin:DynamicSpeakerCatalogSafety.SourceIncarnation = source,
                     covered:Set<String> = if(coverage==complete)base.verifiedCodes else emptySet()) =
        helper.plan(engine,origin,base,fetched,coverage,covered,foreign,unresolved)
    private fun apply(base:DynamicSpeakerCatalogSafety.Baseline, p:DynamicSpeakerCatalogSafety.Plan):DynamicSpeakerCatalogSafety.Baseline {
        val rows=base.rows.associateBy{it.code}.toMutableMap()
        p.upserts.forEach{rows[it.code]=it}
        return baseline(rows.values.toList(),p.providerMissing,p.established,origin=p.source,verified=p.verifiedCodes)
    }
    private fun rejects(block:()->Unit) {
        try{block();fail("expected fail-closed catalog rejection")}catch(_:IllegalArgumentException){}
    }

    @Test fun tenThousandToLegacyPartialHundredPreservesEveryRowAndTuning() {
        val old=(0 until 10_000).map{row("voice-$it",it)}.toMutableList()
        val custom=old.last().copy(id="stable-old-id",speed=1.35f,pitch=.85f,volume=.75f,extendUiJson="{fixture}",avatarPath="local-fixture")
        old[old.lastIndex]=custom
        val b=baseline(old)
        val fetched=(0 until 100).map{descriptor("voice-$it")}
        val p=plan(b,fetched);assertFalse(p.changed);assertTrue(p.providerMissing.isEmpty())
        val result=apply(b,p)
        assertEquals(10_000,result.rows.size)
        assertEquals(custom,result.rows.last())
    }

    @Test fun explicitCompleteArchivesAbsentNotDeleteAndReturnOnlyClearsPresence() {
        val old=(0 until 10_000).map{row("voice-$it",it)}
        val b=baseline(old)
        val fetched=(0 until 100).map{descriptor("voice-$it")}
        val p=plan(b,fetched,complete)
        assertTrue(p.changed);assertTrue(p.upserts.isEmpty());assertEquals(9_900,p.providerMissing.size)
        val current=apply(b,p);assertEquals(old,current.rows)
        val returning=plan(current,listOf(descriptor("voice-100")),partial)
        assertFalse("voice-100" in returning.providerMissing)
        assertTrue("voice-101" in returning.providerMissing)
        assertEquals(9_899,returning.providerMissing.size)
        assertTrue(returning.upserts.isEmpty()) // provider presence only, no row or manual-policy mutation in this helper
        val repeat=plan(apply(b,p),fetched.reversed(),complete)
        assertFalse(repeat.changed);assertTrue(repeat.upserts.isEmpty())
    }

    @Test fun firstLegacyPartialPreservesEffectiveBuiltInsAndExplicitEmptyCannotFallback() {
        val builtin=listOf(row("known-a",1),row("known-b",2))
        val start=baseline(emptyList(),established=false,builtIns=builtin)
        val first=plan(start,listOf(descriptor("new")))
        assertTrue(first.established);assertEquals(setOf("known-a","known-b","new"),first.upserts.map{it.code}.toSet())
        assertTrue(first.providerMissing.isEmpty())
        val empty=plan(start,emptyList(),complete)
        assertTrue(empty.established);assertEquals(setOf("known-a","known-b"),empty.providerMissing)
        assertEquals(2,empty.upserts.size)
        val repeated=plan(apply(start,empty),emptyList(),complete)
        assertTrue(repeated.established);assertFalse(repeated.changed)
        val nothing=plan(start,emptyList(),partial)
        assertFalse(nothing.established);assertFalse(nothing.changed)
    }

    @Test fun completeEmptyWithNoOldRowsStillEstablishesCatalog() {
        val p=plan(baseline(emptyList(),established=false),emptyList(),complete)
        assertTrue(p.established);assertTrue(p.changed);assertTrue(p.upserts.isEmpty())
        assertFalse(plan(apply(baseline(emptyList(),established=false),p),emptyList(),complete).changed)
    }

    @Test fun canonicalCaseSensitiveCodesPreserveOldRowIdentityAndLatestUserOverrides() {
        val old=row("Voice",4,"old-unusual-id").copy(speed=1.45f,pitch=.7f,volume=.65f,extendUiJson="fixture-ui",avatarPath="owned-avatar")
        val other=row("voice",8)
        val update=descriptor("Voice").copy(name="New provider name",avatarPath="provider-avatar",defaultSpeed=.8f,
            styles=listOf(TtsVoiceStyle("neutral","Neutral")),tags=listOf("one"))
        val p=plan(baseline(listOf(old,other)),listOf(update,descriptor("voice")))
        assertEquals(1,p.upserts.size)
        val updated=p.upserts.single()
        assertEquals("old-unusual-id",updated.id);assertEquals("Voice",updated.code)
        assertEquals(old.speed,updated.speed);assertEquals(old.pitch,updated.pitch);assertEquals(old.volume,updated.volume)
        assertEquals(old.extendUiJson,updated.extendUiJson);assertEquals(old.avatarPath,updated.avatarPath);assertEquals(old.sortOrder,updated.sortOrder)
        assertEquals("New provider name",updated.name)
        assertEquals("[{\"code\":\"neutral\",\"name\":\"Neutral\",\"paramKey\":\"style\"}]",updated.stylesJson)
        assertEquals("[\"one\"]",updated.tagsJson)
        assertFalse(plan(apply(baseline(listOf(old,other)),p),listOf(descriptor("voice"),update)).changed)
    }

    @Test fun invalidDuplicateCrossInstanceAndProtectedUnresolvedAreFailClosed() {
        val b=baseline(listOf(row("stable")))
        rejects{plan(b,listOf(descriptor("repeat"),descriptor("repeat")))}
        rejects{plan(b,listOf(descriptor(" voice")))}
        rejects{plan(b,listOf(descriptor("bad\ncode")))}
        rejects{plan(b,listOf(descriptor("bad").copy(defaultSpeed=Float.NaN)))}
        rejects{plan(b,listOf(descriptor("new")),foreign=setOf("$engine:new"))}
        rejects{plan(b,listOf(descriptor("gone")),unresolved=setOf("gone"))}
        rejects{plan(baseline(listOf(row("stable").copy(engineCode="fixture:instance-b"))),listOf(descriptor("stable")))}
        assertEquals(listOf(row("stable")),b.rows)
    }

    private fun scope(activation:Any=Any(), engineCode:String=engine,
                      config:Long=1,resource:Long=1,catalog:Long=1,owner:String="fixture.owner") =
        DynamicSpeakerCatalogSafety.Scope(engineCode,owner,activation,source,config,resource,catalog)

    @Test fun leasesRejectOldDuplicateAndCrossInstanceWithoutConsumingNewOwner() {
        val l=DynamicSpeakerCatalogSafety.Leases()
        val initial=scope();val stale=l.begin(initial);val latest=l.begin(initial)
        var calls=0
        assertNull(l.consume(stale,initial){++calls})
        assertFalse(l.cancel(stale))
        assertEquals(1,l.consume(latest,initial){++calls})
        assertNull(l.consume(latest,initial){++calls});assertEquals(1,calls)
        val a=l.begin(initial);val other=scope(engineCode="fixture:instance-b")
        val b=l.begin(other)
        assertNull(l.consume(a,other){++calls})
        assertEquals(2,l.consume(b,other){++calls})
    }

    @Test fun leasesRejectConfigResourceRevisionProviderActivationAndAliasAba() {
        val l=DynamicSpeakerCatalogSafety.Leases();val initial=scope()
        val variants=listOf(initial.copy(configRevision=2),initial.copy(resourceRevision=2),initial.copy(catalogRevision=2),
            initial.copy(activation=Any()),initial.copy(source=otherSource),initial.copy(ownerPackage="fixture.other"),initial.copy(engineCode=engine.uppercase()))
        var calls=0
        variants.forEach{changed->
            val lease=l.begin(initial)
            assertNull(l.consume(lease,changed){++calls})
            assertNull(l.consume(lease,initial){++calls})
        }
        assertEquals(0,calls)
        val old=l.begin(initial)
        val newer=l.begin(initial.copy(engineCode=engine.uppercase()))
        assertNull(l.consume(old,initial){++calls})
        assertEquals(1,l.consume(newer,initial.copy(engineCode=engine.uppercase())){++calls})
        val cancelled=l.begin(initial);assertTrue(l.cancel(cancelled));assertNull(l.consume(cancelled,initial){++calls})
    }

    @Test fun commitFailureCannotReplayAndPresenceResultIsNotMutable() {
        val l=DynamicSpeakerCatalogSafety.Leases();val s=scope();val lease=l.begin(s)
        try{l.consume(lease,s){throw IllegalStateException("synthetic transaction failure")};fail()}catch(_:IllegalStateException){}
        assertNull(l.consume(lease,s){1})
        val p=plan(baseline(listOf(row("voice"))),emptyList(),complete)
        try{(p.providerMissing as MutableSet<String>).clear();fail()}catch(_:UnsupportedOperationException){}
        assertEquals(setOf("voice"),p.providerMissing)
    }
    @Test fun sourceSwitchCannotClearMissingOrClaimForeignRows() {
        val b=baseline(listOf(row("previous")),missing=setOf("previous"))
        rejects{plan(b,listOf(descriptor("previous")),origin=otherSource)}
        rejects{plan(b,emptyList(),complete,origin=otherSource)}
        assertEquals(setOf("previous"),b.providerMissing)
        assertEquals(source,b.source)
    }

    @Test fun unknownLegacyRowsNeverOverwrittenOrArchivedByNewScope() {
        val unknown=row("legacy").copy(speed=1.5f)
        val start=baseline(listOf(unknown),established=false,origin=null,verified=emptySet())
        rejects{plan(start,listOf(descriptor("legacy")))}
        val p=plan(start,listOf(descriptor("new")),complete)
        assertEquals(source,p.source);assertEquals(setOf("new"),p.verifiedCodes)
        assertEquals(setOf("new"),p.upserts.map{it.code}.toSet());assertTrue(p.providerMissing.isEmpty())
        val established=apply(start,p)
        assertEquals(unknown,established.rows.single{it.code=="legacy"})
        rejects{plan(established,listOf(descriptor("legacy")))}
        val next=plan(established,emptyList(),complete)
        assertEquals(setOf("new"),next.providerMissing)
    }

    @Test fun authoritativeScopeDoesNotArchiveUncoveredRowsOrSeedHiddenBuiltin() {
        val b=baseline(listOf(row("covered"),row("not-covered",1),row("unowned",2)),
            verified=setOf("covered","not-covered"))
        val p=plan(b,emptyList(),complete,covered=setOf("covered"))
        assertEquals(setOf("covered"),p.providerMissing)
        assertEquals(setOf("covered","not-covered"),p.verifiedCodes)
        assertTrue(p.upserts.isEmpty())
        rejects{plan(b,emptyList(),complete,covered=setOf("unowned"))}
        rejects{plan(baseline(listOf(row("stored")),established=false,builtIns=listOf(row("hidden"))),listOf(descriptor("new")))}
    }
    @Test fun projectionNeverInventsVoiceForUnconfiguredSource() {
        val placeholder = "" to false
        val builtin = "authentic" to true
        fun project(rows: List<Pair<String, Boolean>>, verified: Set<String>? = null,
                    suppressed: Set<String> = emptySet()) = helper.selectableVoices(rows,
            { it.first }, { it.second }, verified, suppressed)
        assertEquals(emptyList<Pair<String,Boolean>>(), project(emptyList()))
        assertEquals(emptyList<Pair<String,Boolean>>(), project(listOf(placeholder)))
        assertEquals(listOf(builtin), project(listOf(placeholder, builtin)))
        assertEquals(listOf(builtin), project(listOf(builtin), setOf("authentic")))
        assertTrue(project(listOf(builtin), emptySet()).isEmpty()) // complete empty or unknown
        assertTrue(project(listOf(builtin), setOf("another")).isEmpty()) // historical/unknown
        assertTrue(project(listOf(builtin), suppressed = setOf("authentic")).isEmpty())
        assertTrue(project(listOf(builtin, builtin)).isEmpty())
    }
    @Test fun historicDynamicBindingIsRetainedWhenNewVoiceIsSelectable() {
        val saved = io.legado.app.help.readaloud.speech.SpeechRoute(
            engineType = "plugin", engineValue = engine, toneID = "unverified-old")
        assertTrue(io.legado.app.help.readaloud.speech.SpeechRouteSanitizer.isStructurallyValidPluginRoute(
            saved, dynamicCatalog = true) { error("historical identity is not catalog membership") })
        assertTrue(helper.selectableVoices(listOf("unverified-old", "new"),
            { it }, { true }, setOf("new")) == listOf("new"))
    }
    @Test fun historicalDynamicCaseAliasNeverBecomesStaticProofAfterProviderReplacement() {
        // DAO returns NOCASE history even if replacement provider is no longer dynamic.
        val matched = listOf("Foo")
        assertTrue(matched.isNotEmpty())
        assertFalse(helper.exactSourceCode("foo", matched))
        assertTrue(helper.exactSourceCode("Foo", matched))
        assertFalse(helper.exactSourceCode("Foo", listOf("Foo", "foo")))
        assertFalse(helper.exactSourceCode("Foo", emptyList()))
    }
}
