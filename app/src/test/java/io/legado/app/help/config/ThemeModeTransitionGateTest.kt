package io.legado.app.help.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeModeTransitionGateTest {
    @Test
    fun duplicateRequestAndCompletionGiveOneRecreateEvent() {
        val gate = ThemeModeTransitionGate()
        val first = requireNotNull(gate.request("2", true))
        assertTrue(gate.hasPending("2"))
        assertNull(gate.request("2", true))
        val event = requireNotNull(gate.complete(first, "2"))
        assertEquals(first.generation, ThemeModeTransitionGate.generationOf(event))
        assertNull(gate.complete(first, "2"))
        assertNull(gate.request("2", true))
        assertFalse(gate.hasPending("2"))
        assertEquals(first.generation, gate.committedGeneration())
    }

    @Test
    fun rapidModeChangesOnlyCommitLatestEvenIfOlderProjectionFinishesLater() {
        val gate = ThemeModeTransitionGate()
        val light = requireNotNull(gate.request("1", false))
        val dark = requireNotNull(gate.request("2", true))
        val eInk = requireNotNull(gate.request("3", false))
        assertFalse(gate.isCurrent(light))
        assertFalse(gate.isCurrent(dark))
        assertNull(gate.complete(light, "1"))
        assertNull(gate.complete(dark, "3"))
        assertTrue(gate.isCurrent(eInk))
        assertFalse(gate.hasPending("2"))
        assertTrue(gate.hasPending("3"))
        assertNotNull(gate.complete(eInk, "3"))
        assertNull(gate.complete(light, "3"))
        assertEquals(eInk.generation, gate.committedGeneration())
    }

    @Test
    fun followSystemNightChangesAndSameNightPreferenceChangesAreIndependent() {
        val gate = ThemeModeTransitionGate()
        val followLight = requireNotNull(gate.request("0", false))
        assertNotNull(gate.complete(followLight, "0"))
        val manualLight = requireNotNull(gate.request("1", false))
        assertNotNull(gate.complete(manualLight, "1"))
        val followDark = requireNotNull(gate.request("0", true))
        assertNotNull(gate.complete(followDark, "0"))
        val systemLight = requireNotNull(gate.request("0", false))
        assertNotNull(gate.complete(systemLight, "0"))
        assertEquals(4L, gate.committedGeneration())
    }

    @Test
    fun failedProjectionReleasesPendingRefreshWithoutAbandoningANewerRequest() {
        val gate = ThemeModeTransitionGate()
        val first = requireNotNull(gate.request("2", true))
        val latest = requireNotNull(gate.request("1", false))
        gate.abandonIfPending(first)
        assertTrue(gate.hasPending("1"))
        gate.abandonIfPending(latest)
        assertFalse(gate.hasPending("1"))
        val retry = requireNotNull(gate.request("1", false))
        assertNotNull(gate.complete(retry, "1"))
    }

    @Test
    fun completionRejectedIfPreferenceChangedOutsideScheduledProjection() {
        val gate = ThemeModeTransitionGate()
        val request = requireNotNull(gate.request("2", true))
        assertNull(gate.complete(request, "1"))
        val current = requireNotNull(gate.request("1", false))
        assertNotNull(gate.complete(current, "1"))
    }

    @Test
    fun newActivityDoesNotRecreateAgainForModeAlreadyUsedAtCreation() {
        val gate = ThemeModeTransitionGate()
        val oldHost = ThemeActivityRecreationGate()
        val first = requireNotNull(gate.request("2", true))
        val event = requireNotNull(gate.complete(first, "2"))
        // AppCompat may already have scheduled recreate on the old instance.
        assertTrue(oldHost.beginRecreate())
        assertTrue(oldHost.shouldHandle(event))
        assertFalse(oldHost.beginRecreate())
        assertFalse(oldHost.shouldHandle(event))
        val newHost = ThemeActivityRecreationGate()
        newHost.initialized(gate.committedGeneration())
        assertFalse(newHost.shouldHandle(event))
        val second = requireNotNull(gate.request("1", false))
        val nextEvent = requireNotNull(gate.complete(second, "1"))
        assertTrue(newHost.shouldHandle(nextEvent))
        assertTrue(newHost.beginRecreate())
    }

    @Test
    fun onlyModeEventsWithUnchangedEInkShellHotApply() {
        val gate = ThemeModeTransitionGate()
        val event = requireNotNull(gate.complete(requireNotNull(gate.request("2", true)), "2"))
        assertTrue(ThemeModeTransitionGate.canHotApply(event, false, false))
        assertTrue(ThemeModeTransitionGate.canHotApply(event, true, true))
        assertFalse(ThemeModeTransitionGate.canHotApply(event, true, false))
        assertFalse(ThemeModeTransitionGate.canHotApply(event, false, true))
        assertFalse(ThemeModeTransitionGate.canHotApply("", false, false))
        assertFalse(ThemeModeTransitionGate.canHotApply("legado-theme-mode:invalid", false, false))
    }

    @Test
    fun sameModeThemeRefreshStillAcceptedAndFailedRecreateCanRetry() {
        val host = ThemeActivityRecreationGate()
        host.initialized(10L)
        assertTrue(host.shouldHandle("")) // existing theme package and restore events
        assertTrue(host.beginRecreate())
        assertFalse(host.beginRecreate())
        host.recreateFailed()
        assertTrue(host.beginRecreate())
        assertNull(ThemeModeTransitionGate.generationOf(""))
    }
}
