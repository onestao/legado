package io.legado.app.help.knowledge

import org.junit.Assert.*
import org.junit.Test

class KnowledgeVoicePoolRulesTest {
    private fun voice(key: String, gender: String = "male", age: String = "",
                      tags: List<String> = emptyList(), available: Boolean = true, id: String = key) =
        KnowledgeLocalVoice(key, KnowledgeVoiceHint(engine = "fixture", voiceId = id, displayName = key),
            gender, age, tags, available, enabledGroups = listOf(KnowledgeCastingGroup("fixture", "male", "male")))

    @Test fun recommendationIsExplicitDeterministicAndUnknownStaysUnclassified() {
        val a = voice("a", age = "young", tags = listOf("warm", "温暖"))
        val b = voice("b", age = "青年", tags = listOf("温柔"))
        val unknown = voice("u", gender = "unknown", age = "young", tags = listOf("warm"))
        val neutral = voice("n", gender = "neutral")
        val ignored = voice("other", gender = "female")
        val rows = listOf(a, b, unknown, neutral, ignored)
        val selected = setOf("a", "b", "u", "n")
        val result = KnowledgeVoiceGroupRules.plan(rows, selected)
        assertEquals(result, KnowledgeVoiceGroupRules.plan(rows.reversed(), selected.reversed().toSet()))
        assertEquals(setOf("a", "b", "u", "n"), result.flatMap { it.voiceKeys }.toSet())
        assertEquals(listOf("a", "b"), result.single { it.name == "推荐音色 · 男声 · 青年 · 温暖" }.voiceKeys)
        assertEquals("auto", result.single { it.voiceKeys == listOf("u") }.castingGender)
        assertEquals("neutral", result.single { it.voiceKeys == listOf("n") }.castingGender)
    }

    @Test fun recommendationRejectsEmptyStaleUnavailableAndConflictingSelection() {
        val a = voice("a")
        val tests = listOf(
            listOf(a) to emptySet(), listOf(a) to setOf("missing"),
            listOf(a.copy(available = false)) to setOf("a"),
            listOf(a, a.copy(gender = "female")) to setOf("a")
        )
        tests.forEach { (rows, selected) ->
            assertTrue(runCatching { KnowledgeVoiceGroupRules.plan(rows, selected) }.isFailure)
        }
        val conflictingStyle = a.copy(tags = listOf("warm", "calm"))
        assertEquals("推荐音色 · 男声", KnowledgeVoiceGroupRules.plan(listOf(conflictingStyle), setOf("a")).single().name)
    }

    @Test fun policySeparatesBlankAutoExplicitAndProtectedBindings() {
        fun access(mode: KnowledgeCastingMode, source: String = "auto", blank: Boolean = false,
                   verified: Boolean = true, selected: Boolean = false, choice: Boolean = false,
                   manualDefault: Boolean = false, valid: Boolean = true, legacy: Boolean = true) =
            KnowledgeCastingPolicyRules.evaluate(valid, legacy, manualDefault, blank, verified,
                source, mode, selected, choice)
        val fill = KnowledgeCastingMode.FILL_BLANKS
        val auto = KnowledgeCastingMode.REASSIGN_AUTO
        val explicit = KnowledgeCastingMode.REASSIGN_EXPLICIT
        assertEquals(KnowledgeCastAccess.BLANK, access(fill, blank = true, verified = false))
        assertEquals(KnowledgeCastAccess.BLANK_OTHER_MODE, access(auto, blank = true, selected = true))
        assertEquals(KnowledgeCastAccess.EXISTING_AUTO, access(fill))
        assertEquals(KnowledgeCastAccess.AUTO_NOT_SELECTED, access(auto))
        assertEquals(KnowledgeCastAccess.AUTO_REASSIGN, access(auto, selected = true))
        for (source in listOf("manual", "")) {
            assertFalse(access(auto, source, selected = true).editable)
            assertFalse(access(explicit, source).editable)
            assertEquals(KnowledgeCastAccess.EXPLICIT_REASSIGN, access(explicit, source, choice = true))
        }
        assertEquals(KnowledgeCastAccess.UNKNOWN_SOURCE, access(explicit, "unknown", choice = true))
        assertEquals(KnowledgeCastAccess.UNVERIFIED, access(explicit, verified = false, choice = true))
        assertEquals(KnowledgeCastAccess.MANUAL_DEFAULT, access(explicit, choice = true, blank = true, manualDefault = true))
        assertFalse(access(auto, selected = true, valid = false).editable)
        assertFalse(access(auto, selected = true, legacy = false).editable)
    }

    @Test fun autoReassignmentReservesEveryOldSeatEvenWhenPreviewRowsDeselected() {
        val a = KnowledgeCastingRole("1", KnowledgeRole(name = "a", gender = "男"), "oldA")
        val b = KnowledgeCastingRole("2", KnowledgeRole(name = "b", gender = "男"), "oldB")
        val manual = KnowledgeCastingRole("3", KnowledgeRole(name = "manual", gender = "男"), "held",
            locked = true, lockReason = "手选")
        val blank = KnowledgeCastingRole("4", KnowledgeRole(name = "blank", gender = "男"))
        val voices = listOf(voice("oldA"), voice("oldB"), voice("held"), voice("free"), voice("aliasOldA", id = "oldA"))
        val opts = KnowledgeCastingOptions(replaceExisting = true,
            mode = KnowledgeCastingMode.REASSIGN_AUTO, autoRoleIds = setOf(1, 2))
        val plan = KnowledgeVoiceAssignment.plan(listOf(a, b, manual, blank), voices, opts)
        assertEquals(listOf("free"), plan.changed.map { it.proposedVoiceKey })
        assertEquals("held", plan.entries.single { it.roleKey == "3" }.proposedVoiceKey)
        assertEquals("手选", plan.entries.single { it.roleKey == "3" }.reason)
        assertNull(plan.entries.single { it.roleKey == "4" }.proposedVoiceKey)
        assertTrue(runCatching { KnowledgeVoiceAssignment.plan(listOf(a, b, manual, blank), voices,
            opts.copy(autoRoleIds = setOf(4))) }.isFailure)
        assertTrue(runCatching { KnowledgeVoiceAssignment.plan(listOf(a, b, manual, blank), voices,
            opts.copy(autoRoleIds = setOf(3))) }.isFailure)
        assertTrue(runCatching { KnowledgeVoiceAssignment.plan(listOf(a, b, manual, blank), voices,
            opts.copy(replaceExisting = false)) }.isFailure)
        val onlyB = KnowledgeVoiceAssignment.plan(listOf(a, b, manual, blank), voices,
            opts.copy(autoRoleIds = setOf(2)))
        assertEquals("2", onlyB.changed.single().roleKey)
        assertEquals("free", onlyB.changed.single().proposedVoiceKey)
    }

    @Test fun exactCatalogDuplicateConflictsCannotBeCollapsedByAliasOrOrder() {
        val a = voice("same")
        assertEquals(listOf(a), KnowledgeVoiceGroupRules.uniqueExact(listOf(a, a)) { it.key })
        assertTrue(runCatching {
            KnowledgeVoiceGroupRules.uniqueExact(listOf(a, a.copy(gender = "female"))) { it.key }
        }.isFailure)
        assertTrue(runCatching {
            KnowledgeVoiceGroupRules.uniqueExact(listOf(a.copy(gender = "female"), a)) { it.key }
        }.isFailure)
        assertTrue(runCatching {
            KnowledgeVoiceGroupRules.uniqueExact(listOf(a.copy(key = ""))) { it.key }
        }.isFailure)
        // Distinct route keys with the same allocation identity remain
        // distinct catalog rows, but previous-seat reservation prevents
        // their use as competing new voices (covered by auto planner test).
        val alias = a.copy(key = "alias")
        assertEquals(2, KnowledgeVoiceGroupRules.uniqueExact(listOf(a, alias)) { it.key }.size)
        assertEquals(KnowledgeVoiceAssignment.allocationIdentity(a), KnowledgeVoiceAssignment.allocationIdentity(alias))
        assertNotEquals(KnowledgeVoiceAssignment.allocationIdentity(a),
            KnowledgeVoiceAssignment.allocationIdentity(alias.copy(hint = alias.hint.copy(voiceId = "other"))))
    }

    @Test fun wholeCatalogWorksWithoutGroupsAndPreferenceFallsBackWhenOccupied() {
        val preferred = voice("preferred").copy(enabledGroups = listOf(KnowledgeCastingGroup("chosen", "男声", "male")))
        val ungrouped = voice("ungrouped").copy(enabledGroups = emptyList())
        val opposite = voice("opposite", gender = "female").copy(enabledGroups = emptyList())
        val unknown = voice("unknown", gender = "unknown").copy(enabledGroups = emptyList())
        val roles = listOf(KnowledgeCastingRole("1", KnowledgeRole(name = "first", gender = "男")))
        val all = KnowledgeCastingOptions(catalogScope = KnowledgeCastingCatalogScope.ALL_VERIFIED)
        assertEquals("ungrouped", KnowledgeVoiceAssignment.plan(roles, listOf(ungrouped), all).changed.single().proposedVoiceKey)
        assertTrue(KnowledgeVoiceAssignment.isEligible(roles.single().role, unknown, all))
        assertFalse(KnowledgeVoiceAssignment.isEligible(roles.single().role, opposite, all))
        val opt = all.copy(selectedGroupIds = setOf("chosen"), preferSelectedGroups = true)
        assertEquals("preferred", KnowledgeVoiceAssignment.plan(roles, listOf(preferred, ungrouped), opt).changed.single().proposedVoiceKey)
        val held = KnowledgeCastingRole("2", KnowledgeRole(name = "held", gender = "男"), "preferred", locked = true)
        assertEquals("ungrouped", KnowledgeVoiceAssignment.plan(roles + held, listOf(preferred, ungrouped), opt).changed.single().proposedVoiceKey)
        val restrict = opt.copy(catalogScope = KnowledgeCastingCatalogScope.SELECTED_GROUPS_ONLY)
        assertTrue(KnowledgeVoiceAssignment.plan(roles + held, listOf(preferred, ungrouped), restrict).changed.isEmpty())
        assertTrue(KnowledgeVoiceAssignment.plan(roles, listOf(ungrouped), KnowledgeCastingOptions()).changed.isEmpty())
        assertTrue(KnowledgeVoiceAssignment.plan(roles, listOf(preferred), restrict.copy(selectedGroupIds = emptySet())).changed.isEmpty())
    }

    @Test fun exclusionUsesPhysicalAllocationIdentityAndNeverReleasesHeldSeat() {
        val blocked = voice("blocked")
        val alias = blocked.copy(key = "alias")
        val free = voice("free").copy(enabledGroups = emptyList())
        val role = KnowledgeCastingRole("1", KnowledgeRole(name = "target", gender = "男"))
        val excluded = KnowledgeVoiceAssignment.allocationIdentity(blocked)
        val opts = KnowledgeCastingOptions(catalogScope = KnowledgeCastingCatalogScope.ALL_VERIFIED,
            excludedAllocationIds = setOf(excluded))
        assertFalse(KnowledgeVoiceAssignment.isEligible(role.role, blocked, opts))
        assertFalse(KnowledgeVoiceAssignment.isEligible(role.role, alias, opts))
        val held = KnowledgeCastingRole("2", KnowledgeRole(name = "existing", gender = "男"), "blocked", locked = true)
        val result = KnowledgeVoiceAssignment.plan(listOf(role, held), listOf(blocked, alias, free), opts)
        assertEquals("free", result.changed.single().proposedVoiceKey)
        assertEquals("blocked", result.entries.single { it.roleKey == "2" }.proposedVoiceKey)
        assertTrue(KnowledgeVoiceAssignment.plan(listOf(role), listOf(blocked,alias), opts.copy(allowReuse = true)).changed.isEmpty())
    }

    @Test fun sameNamedConfiguredAccountsAreNotExclusionAliases() {
        val first = voice("route-a", id = "same-tone").copy(physicalAllocationId = "fixture-configured-account-A")
        val alias = first.copy(key = "same-account-alias")
        val other = voice("route-b", id = "same-tone").copy(physicalAllocationId = "fixture-configured-account-B")
        val target = KnowledgeCastingRole("1", KnowledgeRole(name = "target", gender = "男"))
        assertEquals(KnowledgeVoiceAssignment.allocationIdentity(first), KnowledgeVoiceAssignment.allocationIdentity(alias))
        assertNotEquals(KnowledgeVoiceAssignment.allocationIdentity(first), KnowledgeVoiceAssignment.allocationIdentity(other))
        val opts = KnowledgeCastingOptions(catalogScope = KnowledgeCastingCatalogScope.ALL_VERIFIED,
            excludedAllocationIds = setOf(KnowledgeVoiceAssignment.allocationIdentity(first)))
        val result = KnowledgeVoiceAssignment.plan(listOf(target), listOf(first,alias,other), opts)
        assertEquals("route-b", result.changed.single().proposedVoiceKey)
        val absentOld = KnowledgeCastingRole("2", KnowledgeRole(name = "held", gender = "男"),
            "missing-alias", locked = true, existingAllocationId = first.physicalAllocationId)
        val held = KnowledgeVoiceAssignment.plan(listOf(target, absentOld), listOf(first, other),
            opts.copy(excludedAllocationIds = emptySet()))
        assertEquals("route-b", held.changed.single().proposedVoiceKey)
    }
}
