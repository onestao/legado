package io.legado.app.help.knowledge

import org.junit.Assert.*
import org.junit.Test

class KnowledgeVoiceMatcherTest {
    private fun hint(engine: String = "edge", id: String = "01", name: String = "暖暖", mode: String = "",
                     version: String = "", fingerprint: String = "") =
        KnowledgeVoiceHint(engine = engine, voiceId = id, displayName = name, mode = mode,
            modelVersion = version, modelFingerprint = fingerprint)
    private fun local(key: String, hint: KnowledgeVoiceHint, available: Boolean = true) =
        KnowledgeLocalVoice(key, hint, available = available)

    @Test fun identityRequiresEngineAndId() {
        assertEquals("a", KnowledgeVoiceMatcher.match(hint(), listOf(local("a", hint()))).exactVoiceKey)
        val cross = KnowledgeVoiceMatcher.match(hint(), listOf(local("a", hint(engine = "vivo"))))
        assertEquals(KnowledgeMatchStatus.AMBIGUOUS, cross.status)
        assertNull(cross.exactVoiceKey)
        val similar = KnowledgeVoiceMatcher.match(hint(), listOf(local("a", hint(id = "02"))))
        assertEquals(KnowledgeMatchStatus.SIMILAR, similar.status)
        assertNull(similar.exactVoiceKey)
    }

    @Test fun versionsAndModesMustAgree() {
        val incoming = hint(mode = "在线", version = "v2", fingerprint = "abc")
        assertEquals("a", KnowledgeVoiceMatcher.match(incoming,
            listOf(local("a", hint(mode = "online", version = "v2", fingerprint = "abc")))).exactVoiceKey)
        for (candidate in listOf(hint(), incoming.copy(mode = "offline"), incoming.copy(modelVersion = "v1"),
            incoming.copy(modelFingerprint = "xyz"))) {
            assertEquals(KnowledgeMatchStatus.AMBIGUOUS,
                KnowledgeVoiceMatcher.match(incoming, listOf(local("a", candidate))).status)
        }
    }

    @Test fun duplicateRouteAndMissingAreNotExact() {
        assertEquals(KnowledgeMatchStatus.AMBIGUOUS,
            KnowledgeVoiceMatcher.match(hint(), listOf(local("a", hint()), local("b", hint()))).status)
        assertEquals(KnowledgeMatchStatus.MISSING,
            KnowledgeVoiceMatcher.match(hint(), listOf(local("a", hint(), false))).status)
        val match = KnowledgeVoiceMatcher.match(hint(), listOf(local("a", hint(id = "02"))))
        assertEquals(listOf("a"), KnowledgeVoiceMatcher.reorder(match, listOf("invented", "a")).candidates.map { it.voiceKey })
        assertNull(KnowledgeVoiceMatcher.reorder(match, listOf("a")).exactVoiceKey)
    }

    @Test fun genericChineseLanguageMatchesDeclaredChineseLocaleNotAnotherLanguage() {
        val imported = hint(mode = "online").copy(language = "中文")
        assertEquals("a",KnowledgeVoiceMatcher.match(imported,
            listOf(local("a", imported.copy(language = "zh-CN")))).exactVoiceKey)
        assertNull(KnowledgeVoiceMatcher.match(imported,
            listOf(local("a", imported.copy(language = "en-US")))).exactVoiceKey)
        assertNull(KnowledgeVoiceMatcher.match(imported.copy(language = "zh-CN"),
            listOf(local("a", imported.copy(language = "zh-TW")))).exactVoiceKey)
    }
}

class KnowledgeVoiceAssignmentTest {
    private fun voice(key: String, gender: String = "male", age: String = "", id: String = key,
                      enabled: Boolean = true) = KnowledgeLocalVoice(
        key, KnowledgeVoiceHint(engine = "edge", voiceId = id, displayName = key), gender, age,
        enabledGroups = if (enabled) listOf(KnowledgeCastingGroup("g-$gender", gender, gender)) else emptyList()
    )

    private fun role(key: String, gender: String = "男", age: String = "", main: Boolean = false,
                     existing: String? = null, locked: Boolean = false, requested: String? = null) =
        KnowledgeCastingRole(key, KnowledgeRole(name = key, gender = gender, age = age,
            roleType = if (main) "主角" else "配角"), existing, locked, requested)

    @Test fun enoughVoicesNeverRepeatEvenWithAConstrainedRole() {
        val roles = listOf(role("a", main = true), role("b", requested = "one"), role("c", gender = "女"))
        val voices = listOf(voice("one"), voice("two"), voice("three", "female"))
        val plan = KnowledgeVoiceAssignment.plan(roles, voices)
        assertEquals(3, plan.changed.size)
        assertEquals(3, plan.entries.mapNotNull { it.proposedVoiceKey }.distinct().size)
        assertEquals("one", plan.entries.first { it.roleKey == "b" }.proposedVoiceKey)
    }

    @Test fun mainGetsScarceVoiceAndReuseRequiresApproval() {
        val roles = listOf(role("a"), role("z", main = true))
        val voices = listOf(voice("one"))
        val plan = KnowledgeVoiceAssignment.plan(roles, voices)
        assertEquals(KnowledgeCastingStatus.UNASSIGNED, plan.entries[0].status)
        assertEquals(KnowledgeCastingStatus.ASSIGNED, plan.entries[1].status)
        val reused = KnowledgeVoiceAssignment.plan(roles, voices, KnowledgeCastingOptions(allowReuse = true))
        assertEquals(KnowledgeCastingStatus.REUSED, reused.entries[0].status)
    }

    @Test fun keepsLockedAndExistingRoutesAndRejectsHardConstraintViolation() {
        val roles = listOf(role("a", existing = "one", locked = true),
            role("b", existing = "two"), role("c", requested = "female"), role("d", requested = "disabled"))
        val voices = listOf(voice("one"), voice("two"), voice("female", "female"), voice("disabled", enabled = false))
        val plan = KnowledgeVoiceAssignment.plan(roles, voices)
        assertEquals(listOf(KnowledgeCastingStatus.PRESERVED, KnowledgeCastingStatus.PRESERVED,
            KnowledgeCastingStatus.CONFLICT, KnowledgeCastingStatus.CONFLICT), plan.entries.map { it.status })
        assertEquals(listOf("one", "two", null, null), plan.entries.map { it.proposedVoiceKey })
    }

    @Test fun oldReservationsAndDuplicateVoiceRoutesPreventAccidentalReuse() {
        val voices = listOf(voice("one"), voice("alias", id = "one"))
        val roles = listOf(role("new"), role("old", existing = "one", requested = "missing"))
        val plan = KnowledgeVoiceAssignment.plan(roles, voices, KnowledgeCastingOptions(replaceExisting = true))
        assertNull(plan.entries[0].proposedVoiceKey)
        assertEquals("one", plan.entries[1].proposedVoiceKey)
    }
    @Test fun autoFillPolicyLocksEveryExistingOrUnknownBindingAndRetainsOccupancy() {
        fun row(id: Long, route: String="", policy: Int=0) =
            io.legado.app.data.entities.BookCharacter(id=id, bookUrl="book", name="Role$id",
                entityUuid=id.toString().padStart(32,'0'), speechRouteJson=route, voiceBindingPolicy=policy)
        val blank=row(1)
        val pinned=row(2,"configured")
        val unknown=row(3,"unrecognized")
        val manualDefault=row(4,policy=io.legado.app.data.entities.BookCharacter.VOICE_BINDING_MANUAL_DEFAULT)
        assertTrue(KnowledgeVoiceWorkflow.canCastRole(blank,false,false))
        assertFalse(KnowledgeVoiceWorkflow.canCastRole(pinned,true,false))
        assertTrue(KnowledgeVoiceWorkflow.canCastRole(pinned,true,true))
        assertFalse(KnowledgeVoiceWorkflow.canCastRole(unknown,false,true))
        assertFalse(KnowledgeVoiceWorkflow.canCastRole(manualDefault,false,true))
        assertFalse(KnowledgeVoiceWorkflow.canCastRole(blank.copy(entityUuid=""),false,false))
        val roles=listOf(role("pinned",existing="one",locked=true),role("unknown",locked=true),
            role("manualDefault",locked=true),role("blank"))
        val plan=KnowledgeVoiceAssignment.plan(roles,listOf(voice("one"),voice("two")))
        assertEquals(listOf(KnowledgeCastingStatus.PRESERVED,KnowledgeCastingStatus.PRESERVED,
            KnowledgeCastingStatus.PRESERVED,KnowledgeCastingStatus.ASSIGNED),plan.entries.map{it.status})
        assertEquals("two",plan.changed.single().proposedVoiceKey)
    }

}
