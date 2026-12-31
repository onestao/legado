package io.legado.app.help.readaloud.speech

import io.legado.app.help.readaloud.speech.ReadAloudOfflinePolicy as Policy
import io.legado.app.help.readaloud.speech.ReadAloudOfflinePolicy.Candidate
import io.legado.app.help.readaloud.speech.ReadAloudOfflinePolicy.Capability
import io.legado.app.help.readaloud.speech.ReadAloudOfflinePolicy.Connectivity
import io.legado.app.help.readaloud.speech.ReadAloudOfflinePolicy.Desired
import io.legado.app.help.readaloud.speech.ReadAloudOfflinePolicy.Mode
import io.legado.app.help.readaloud.speech.ReadAloudOfflinePolicy.RouteIdentity
import io.legado.app.help.readaloud.speech.ReadAloudOfflinePolicy.Selection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadAloudOfflinePolicyTest {
    private val remoteId = RouteIdentity("http", "fixture-remote", "online-speaker")
    private val localId = RouteIdentity("plugin", "fixture-local", "offline-speaker")
    private val remote = Candidate(remoteId, Capability.NETWORK, "remote-rev", "zh-CN")
    private val local = Candidate(localId, Capability.LOCAL_VERIFIED, "local-rev", "zh-CN")
    private val desired = Desired(remoteId, "fixture-book:role-1", roleLocked = true, localeTag = "zh-CN")

    @Test fun normalPreservesLegacyBehaviorEvenWhenUnavailable() {
        val snapshot = Policy.start(Mode.NORMAL, Connectivity.UNAVAILABLE)
        assertTrue(snapshot.onlineAllowed)
        assertEquals(Selection.UseLegacy(desired), Policy.resolve(snapshot, desired, listOf(local)))
        val permit = Policy.admit(snapshot, remote)
        assertNotNull(permit)
        val changed = Policy.updateConnectivity(snapshot, Connectivity.UNKNOWN)
        assertTrue(Policy.isCurrent(changed, permit!!, remote))
    }

    @Test fun autoValidatedLeavesOriginalOnlineRouteAndAdmission() {
        val snapshot = Policy.start(Mode.AUTO, Connectivity.VALIDATED)
        assertTrue(snapshot.onlineAllowed)
        assertEquals(Selection.UseLegacy(desired), Policy.resolve(snapshot, desired, listOf(local, remote)))
        assertNotNull(Policy.admit(snapshot, remote))
    }

    @Test fun autoUnknownOrUnavailableRequiresLocalAndNeverAdmitsNetwork() {
        for (connectivity in listOf(Connectivity.UNKNOWN, Connectivity.UNAVAILABLE)) {
            val snapshot = Policy.start(Mode.AUTO, connectivity)
            assertTrue(snapshot.localOnly)
            assertNull(Policy.admit(snapshot, remote))
            assertEquals(Selection.UseLocal(desired, local),
                Policy.resolve(snapshot, desired, listOf(remote, local)))
        }
    }

    @Test fun forcedOfflineStaysLocalOnValidatedNetworkAndRecovery() {
        val snapshot = Policy.start(Mode.LOCAL_ONLY, Connectivity.VALIDATED)
        assertFalse(snapshot.onlineAllowed)
        val changed = Policy.updateConnectivity(snapshot, Connectivity.UNAVAILABLE, atSafeBoundary = true)
        val recovered = Policy.updateConnectivity(changed, Connectivity.VALIDATED, atSafeBoundary = true)
        assertTrue(recovered.localOnly)
        assertNull(Policy.admit(recovered, remote))
    }

    @Test fun lossImmediatelyRevokesNetworkAndRecoveryWaitsForBoundary() {
        val initial = Policy.start(Mode.AUTO, Connectivity.VALIDATED)
        val onlinePermit = Policy.admit(initial, remote)!!
        val lost = Policy.updateConnectivity(initial, Connectivity.UNAVAILABLE)
        assertTrue(lost.localOnly)
        assertEquals(initial.generation + 1, lost.generation)
        assertFalse(Policy.isCurrent(lost, onlinePermit, remote))
        val localPermit = Policy.admit(lost, local)!!
        val pending = Policy.updateConnectivity(lost, Connectivity.VALIDATED)
        assertTrue(pending.localOnly)
        assertEquals(lost.generation, pending.generation)
        assertTrue(Policy.isCurrent(pending, localPermit, local))
        val restored = Policy.updateConnectivity(pending, Connectivity.VALIDATED, atSafeBoundary = true)
        assertTrue(restored.onlineAllowed)
        assertEquals(pending.generation + 1, restored.generation)
        assertFalse(Policy.isCurrent(restored, localPermit, local))
        assertEquals(Selection.UseLegacy(desired), Policy.resolve(restored, desired, listOf(local, remote)))
    }

    @Test fun flappingRecoveryDoesNotPermitNetworkBeforeBoundary() {
        val offline = Policy.start(Mode.AUTO, Connectivity.UNKNOWN)
        val pending = Policy.updateConnectivity(offline, Connectivity.VALIDATED)
        val lost = Policy.updateConnectivity(pending, Connectivity.UNAVAILABLE, atSafeBoundary = true)
        assertTrue(lost.localOnly)
        assertNull(Policy.admit(lost, remote))
        assertSame(lost, Policy.updateConnectivity(lost, Connectivity.UNAVAILABLE))
    }

    @Test fun explicitModeChangesInvalidateOldPermitEvenIfBothWereLocal() {
        val initial = Policy.start(Mode.AUTO, Connectivity.UNKNOWN)
        val permit = Policy.admit(initial, local)!!
        val forced = Policy.changeMode(initial, Mode.LOCAL_ONLY)
        assertTrue(forced.localOnly)
        assertFalse(Policy.isCurrent(forced, permit, local))
        assertSame(forced, Policy.changeMode(forced, Mode.LOCAL_ONLY))
        val changed = Policy.changeMode(forced, Mode.NORMAL)
        assertTrue(changed.onlineAllowed)
        assertNotNull(Policy.admit(changed, remote))
    }

    @Test fun oldPermitCannotCrossSessionOrExplicitInvalidation() {
        val initial = Policy.start(Mode.LOCAL_ONLY, Connectivity.UNKNOWN)
        val permit = Policy.admit(initial, local)!!
        val other = Policy.start(Mode.LOCAL_ONLY, Connectivity.UNKNOWN)
        assertEquals(initial.generation, other.generation)
        assertFalse(Policy.isCurrent(other, permit, local))
        assertFalse(Policy.isCurrent(Policy.invalidate(initial), permit, local))
        assertTrue(Policy.isCurrent(initial, permit, local))
    }

    @Test fun localProjectionRetainsOriginalRouteRoleAndLock() {
        val snapshot = Policy.start(Mode.LOCAL_ONLY, Connectivity.UNKNOWN)
        val result = Policy.resolve(snapshot, desired, listOf(remote, local)) as Selection.UseLocal
        assertSame(desired, result.desired)
        assertEquals(remoteId, result.desired.route)
        assertTrue(result.desired.roleLocked)
        assertEquals("fixture-book:role-1", result.desired.roleKey)
        assertEquals(localId, result.candidate.identity)
        assertNotNull(Policy.admit(snapshot, result.candidate))
    }

    @Test fun previouslySelectedLocalVoiceStaysExactOverPreferenceAndPriority() {
        val snapshot = Policy.start(Mode.LOCAL_ONLY, Connectivity.UNKNOWN)
        val high = local.copy(identity = localId.copy(voiceId = "higher"), priority = Int.MAX_VALUE)
        val localDesired = desired.copy(route = localId, preferredLocal = high.identity)
        assertEquals(Selection.UseLocal(localDesired, local),
            Policy.resolve(snapshot, localDesired, listOf(high, local)))
    }

    @Test fun explicitOfflinePreferenceBeatsOrdinaryRankWithoutChangingDesiredRoute() {
        val snapshot = Policy.start(Mode.LOCAL_ONLY, Connectivity.UNKNOWN)
        val high = local.copy(identity = localId.copy(voiceId = "higher"), priority = 900)
        val preferred = desired.copy(preferredLocal = localId)
        assertEquals(Selection.UseLocal(preferred, local), Policy.resolve(snapshot, preferred, listOf(high, local)))
        assertEquals(remoteId, preferred.route)
    }

    @Test fun blockedExcludedAmbiguousAndUnknownCandidatesAreRejected() {
        val snapshot = Policy.start(Mode.LOCAL_ONLY, Connectivity.UNKNOWN)
        val disabled = local.copy(allowed = false)
        val uncertain = local.copy(capability = Capability.UNKNOWN)
        assertEquals(Selection.NoLocalVoice(desired), Policy.resolve(snapshot, desired, listOf(disabled, remote)))
        assertEquals(Selection.NoLocalVoice(desired), Policy.resolve(snapshot, desired, listOf(local), setOf(localId)))
        assertEquals(Selection.NoLocalVoice(desired), Policy.resolve(snapshot, desired, listOf(local, uncertain)))
        assertNull(Policy.admit(snapshot, disabled))
        assertNull(Policy.admit(snapshot, uncertain))
        assertEquals(Selection.UseLocal(desired, local), Policy.resolve(snapshot, desired, listOf(local, local)))
    }

    @Test fun actualSystemVoiceMustBeExplicitAndVerifiedNotDefault() {
        val snapshot = Policy.start(Mode.LOCAL_ONLY, Connectivity.UNKNOWN)
        val system = Candidate(RouteIdentity("system", "fixture.system", "voice-zh"),
            Capability.LOCAL_VERIFIED, "system-rev", "zh-CN")
        assertEquals(Selection.UseLocal(desired, system), Policy.resolve(snapshot, desired, listOf(system)))
        for (ineligible in listOf(
            system.copy(identity = system.identity.copy(engineValue = "")),
            system.copy(identity = system.identity.copy(voiceId = "")),
            system.copy(capability = Capability.NETWORK),
            system.copy(capability = Capability.UNKNOWN),
            system.copy(cacheRevision = ""),
            system.copy(localeTag = null)
        )) {
            assertNull(Policy.admit(snapshot, ineligible))
            assertEquals(Selection.NoLocalVoice(desired), Policy.resolve(snapshot, desired, listOf(ineligible)))
        }
    }

    @Test fun httpAndImportedFileProvidersCannotMasqueradeAsOfflineEvenWithFalseLabels() {
        val snapshot = Policy.start(Mode.LOCAL_ONLY, Connectivity.VALIDATED)
        val mislabeledHttp = remote.copy(capability = Capability.LOCAL_VERIFIED)
        val imported = local.copy(identity = RouteIdentity("plugin", "file:imported:example/speech",
            "file:imported:example/speech#speaker"))
        assertNull(Policy.admit(snapshot, mislabeledHttp))
        assertNull(Policy.admit(snapshot, imported))
        assertEquals(Selection.NoLocalVoice(desired),
            Policy.resolve(snapshot, desired, listOf(mislabeledHttp, imported)))
    }

    @Test fun explicitLocaleCompatibleAndExactLocaleRankBeforeGeneralPriority() {
        val snapshot = Policy.start(Mode.LOCAL_ONLY, Connectivity.UNKNOWN)
        val wrong = local.copy(identity = localId.copy(voiceId = "wrong"), localeTag = "en-US", priority = 9999)
        val opposite = local.copy(identity = localId.copy(voiceId = "other-script"), localeTag = "zh-TW", priority = 9999)
        val generic = local.copy(identity = localId.copy(voiceId = "generic"), localeTag = "zh-Hans", priority = 99)
        val malformed = local.copy(identity = localId.copy(voiceId = "malformed"), localeTag = "zh_CN")
        assertEquals(Selection.UseLocal(desired, local),
            Policy.resolve(snapshot, desired, listOf(wrong, opposite, generic, local, malformed)))
        assertEquals(Selection.NoLocalVoice(desired), Policy.resolve(snapshot, desired, listOf(wrong, opposite, malformed)))
        assertEquals(Selection.NoLocalVoice(desired.copy(localeTag = "zh_CN")),
            Policy.resolve(snapshot, desired.copy(localeTag = "zh_CN"), listOf(local)))
        assertEquals(Selection.UseLocal(desired.copy(localeTag = null), local),
            Policy.resolve(snapshot, desired.copy(localeTag = null), listOf(local)))
    }

    @Test fun stableRoleMappingDoesNotDependOnCatalogIterationOrderOrOtherRoles() {
        val snapshot = Policy.start(Mode.LOCAL_ONLY, Connectivity.UNKNOWN)
        val pool = (1..8).map { local.copy(identity = localId.copy(voiceId = "voice-$it")) }
        val first = Policy.resolve(snapshot, desired, pool)
        assertEquals(first, Policy.resolve(snapshot, desired, pool.reversed()))
        val other = desired.copy(roleKey = "fixture-book:role-2")
        assertEquals(Policy.resolve(snapshot, other, pool), Policy.resolve(snapshot, other, pool.reversed()))
        // A removed voice must never win again, and the stored original remains.
        val chosen = (first as Selection.UseLocal).candidate
        val updated = Policy.resolve(snapshot, desired, pool, setOf(chosen.identity)) as Selection.UseLocal
        assertFalse(chosen.identity == updated.candidate.identity)
        assertEquals(remoteId, updated.desired.route)
    }

    @Test fun staleIdentityCapabilityRevisionAvailabilityAndLocaleNeverPublish() {
        val snapshot = Policy.start(Mode.LOCAL_ONLY, Connectivity.UNKNOWN)
        val permit = Policy.admit(snapshot, local)!!
        assertTrue(Policy.isCurrent(snapshot, permit, local))
        assertFalse(Policy.isCurrent(snapshot, permit, local.copy(cacheRevision = "changed")))
        assertFalse(Policy.isCurrent(snapshot, permit, local.copy(capability = Capability.UNKNOWN)))
        assertFalse(Policy.isCurrent(snapshot, permit, local.copy(allowed = false)))
        assertFalse(Policy.isCurrent(snapshot, permit, local.copy(localeTag = "zh-Hans")))
        assertFalse(Policy.isCurrent(snapshot, permit, local.copy(identity = localId.copy(voiceId = "different"))))
    }

    @Test fun syntheticDispatchAndCachePublishCannotEscapeOfflinePolicy() {
        var transportCalls = 0
        var cachePublishes = 0
        var snapshot = Policy.start(Mode.AUTO, Connectivity.VALIDATED)
        fun dispatch(candidate: Candidate): Policy.Permit? {
            val permit = Policy.admit(snapshot, candidate) ?: return null
            if (candidate.capability != Capability.LOCAL_VERIFIED) transportCalls++
            return permit
        }
        fun publish(permit: Policy.Permit, actual: Candidate) {
            if (Policy.isCurrent(snapshot, permit, actual)) cachePublishes++
        }
        val pendingOnline = dispatch(remote)!!
        snapshot = Policy.updateConnectivity(snapshot, Connectivity.UNAVAILABLE)
        // Foreground, streaming fallback and next prefetch each use the same policy.
        repeat(3) { assertNull(dispatch(remote)) }
        publish(pendingOnline, remote)
        val pendingLocal = dispatch(local)!!
        publish(pendingLocal, local.copy(cacheRevision = "new"))
        publish(pendingLocal, local)
        assertEquals(1, transportCalls)
        assertEquals(1, cachePublishes)
    }

    @Test fun offlineUsesCachedExactRolesOrNarratorNeverWaitsForInference() {
        val snapshot = Policy.start(Mode.LOCAL_ONLY, Connectivity.VALIDATED)
        assertEquals(Policy.ContentPlan.LOCAL_CACHED_ROLES,
            Policy.contentPlan(snapshot, true, true, true))
        assertEquals(Policy.ContentPlan.LOCAL_NARRATOR,
            Policy.contentPlan(snapshot, true, true, false))
        assertEquals(Policy.ContentPlan.LOCAL_NARRATOR,
            Policy.contentPlan(snapshot, true, false, true))
        assertEquals(Policy.ContentPlan.PAUSE_MISSING_LOCAL_TEXT,
            Policy.contentPlan(snapshot, false, true, true))
        val online = Policy.start(Mode.AUTO, Connectivity.VALIDATED)
        assertEquals(Policy.ContentPlan.LEGACY, Policy.contentPlan(online, false, true, false))
    }

    @Test fun scarceLocalVoiceCanBeReusedWithoutMutatingLockedRoleAssignments() {
        val snapshot = Policy.start(Mode.AUTO, Connectivity.UNKNOWN)
        val roles = listOf(desired,
            desired.copy(roleKey = "fixture-book:role-2", route = remoteId.copy(voiceId = "second")),
            Desired(null, "fixture-book:narrator", localeTag = "zh-CN"))
        roles.forEach { role ->
            val localSelection = Policy.resolve(snapshot, role, listOf(remote, local)) as Selection.UseLocal
            assertSame(role, localSelection.desired)
            assertEquals(localId, localSelection.candidate.identity)
            assertEquals(Selection.NoLocalVoice(role), Policy.resolve(snapshot, role, emptyList()))
        }
        assertEquals(remoteId, roles[0].route)
        assertTrue(roles[0].roleLocked)
    }
}
