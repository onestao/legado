package io.legado.app.service

import org.junit.Assert.*
import org.junit.Test

class ReadAloudWakeLockControllerTest {
    private class Lock : ReadAloudLockAccess {
        override var isHeld = false
        var acquisitions = 0
        var releases = 0

        override fun acquire() {
            check(!isHeld)
            isHeld = true
            acquisitions++
        }
        override fun release() {
            check(isHeld)
            isHeld = false
            releases++
        }
    }

    private class Fixture {
        val cpu = Lock()
        val wifi = Lock()
        var cpuCreated = 0
        var wifiCreated = 0
        val failures = mutableListOf<Exception>()
        val controller = ReadAloudWakeLockController(
            cpu = lazy { cpuCreated++; cpu },
            wifi = lazy { wifiCreated++; wifi },
            onFailure = { failures.add(it) }
        )
        fun sync(enabled: Boolean = true, owner: Boolean = true, running: Boolean = true,
            paused: Boolean = false, requested: Boolean? = null, destroyed: Boolean = false) =
            controller.reconcile(enabled, owner, running, paused, requested, destroyed)
    }

    @Test fun disabledAndInitialIdleNeverCreatePlatformLocks() {
        val f = Fixture()
        f.sync()
        f.sync(enabled = false, requested = true)
        f.sync(enabled = false)
        f.sync(paused = true)
        f.sync(destroyed = true)
        assertEquals(0, f.cpuCreated)
        assertEquals(0, f.wifiCreated)
        assertTrue(f.failures.isEmpty())
    }

    @Test fun enabledPlayPauseAndDirectResumeReconcileActualHeldStateOnce() {
        val f = Fixture()
        f.sync(requested = true)
        f.sync(requested = true)
        assertTrue(f.cpu.isHeld && f.wifi.isHeld)
        assertEquals(1, f.cpu.acquisitions)
        assertEquals(1, f.wifi.acquisitions)
        // Releasing one lock externally must not cause double acquisition of sibling.
        f.cpu.isHeld = false
        f.sync()
        assertEquals(2, f.cpu.acquisitions)
        assertEquals(1, f.wifi.acquisitions)
        f.sync(paused = true, requested = false)
        f.sync(paused = true, requested = false)
        assertFalse(f.cpu.isHeld || f.wifi.isHeld)
        assertEquals(1, f.cpu.releases)
        assertEquals(1, f.wifi.releases)
        // Http existing-track resume does not call the play entry.
        f.sync(requested = true)
        assertTrue(f.cpu.isHeld && f.wifi.isHeld)
        assertEquals(3, f.cpu.acquisitions)
        assertEquals(2, f.wifi.acquisitions)
        assertTrue(f.failures.isEmpty())
    }

    @Test fun preferenceChangesRespectPreviouslyRequestedPlaybackNotIdle() {
        val f = Fixture()
        f.sync(enabled = false, requested = true)
        assertEquals(0, f.cpuCreated)
        f.sync(enabled = true)
        assertTrue(f.cpu.isHeld && f.wifi.isHeld)
        f.sync(enabled = false)
        assertFalse(f.cpu.isHeld || f.wifi.isHeld)
        f.sync(enabled = true)
        assertTrue(f.cpu.isHeld && f.wifi.isHeld)
        f.sync(paused = true)
        f.sync(enabled = false, paused = true)
        f.sync(enabled = true, paused = true)
        f.sync() // Idle state alone cannot revive the hold without real resume.
        assertFalse(f.cpu.isHeld || f.wifi.isHeld)
        assertEquals(2, f.cpu.acquisitions)
        assertEquals(2, f.cpu.releases)
    }

    @Test fun staleOwnerStopAndDestroyNeverRetainOrReacquireLocks() {
        val f = Fixture()
        f.sync(requested = true)
        f.sync(owner = false)
        f.sync(owner = false, requested = true)
        assertFalse(f.cpu.isHeld || f.wifi.isHeld)
        f.sync(requested = true)
        f.sync(running = false)
        assertFalse(f.cpu.isHeld || f.wifi.isHeld)
        f.sync(requested = true)
        f.sync(destroyed = true)
        f.sync(requested = true)
        f.sync(destroyed = true)
        assertFalse(f.cpu.isHeld || f.wifi.isHeld)
        assertEquals(3, f.cpu.acquisitions)
        assertEquals(3, f.cpu.releases)
        assertTrue(f.failures.isEmpty())
    }

    @Test fun unavailableSiblingDoesNotPreventCpuRelease() {
        val cpu = Lock()
        val failures = mutableListOf<Exception>()
        val controller = ReadAloudWakeLockController(
            cpu = lazy { cpu },
            wifi = lazy { throw SecurityException("fixture unavailable lock") },
            onFailure = { failures.add(it) }
        )
        controller.reconcile(true, true, true, false, true)
        assertTrue(cpu.isHeld)
        assertEquals(1, failures.size)
        controller.reconcile(false, true, true, true, false)
        assertFalse(cpu.isHeld)
        assertEquals(1, cpu.releases)
        // A failed lazy initialization is not retried solely for release.
        assertEquals(1, failures.size)
    }
}
