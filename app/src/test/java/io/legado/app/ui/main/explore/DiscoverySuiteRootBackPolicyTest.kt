package io.legado.app.ui.main.explore

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverySuiteRootBackPolicyTest {
    @Test fun onlyExplicitInTaskAndroid16MotionEnabledParentCanAdmit() {
        for (sdk in listOf(24, 25, 26, 33, 34, 35, 36, 37)) for (targetSdk in listOf(35, 36, 37)) {
            for (bits in 0..15) {
                val fromExplore = bits and 1 != 0
                val taskRoot = bits and 2 != 0
                val eInk = bits and 4 != 0
                val animations = bits and 8 != 0
                val actual = DiscoverySuiteRootBackPolicy.canInstall(
                    sdk, targetSdk, fromExplore, taskRoot, eInk, animations
                )
                if (sdk >= 36 && targetSdk >= 36 && bits == 9) assertTrue(actual) else assertFalse(actual)
            }
        }
    }

    private fun quiet(admitted: Boolean = true, inTask: Boolean = true,
        window: Boolean = true, list: Boolean = true, editor: Boolean = false,
        discard: Boolean = false, saving: Boolean = false, menu: Boolean = false,
        dialog: Boolean = false, ime: Boolean? = false, eInk: Boolean = false,
        animations: Boolean = true) = DiscoverySuiteRootBackPolicy.allowsPlatformExit(
        admitted, inTask, window, list, editor, discard, saving, menu, dialog,
        ime, eInk, animations
    )

    @Test fun everyUnknownOrNonQuietGateKeepsLocalOwner() {
        assertTrue(quiet())
        assertFalse(quiet(admitted = false))
        assertFalse(quiet(inTask = false))
        assertFalse(quiet(window = false))
        assertFalse(quiet(list = false))
        assertFalse(quiet(editor = true))
        assertFalse(quiet(discard = true))
        assertFalse(quiet(saving = true))
        assertFalse(quiet(menu = true))
        assertFalse(quiet(dialog = true))
        assertFalse(quiet(ime = true))
        assertFalse(quiet(ime = null))
        assertFalse(quiet(eInk = true))
        assertFalse(quiet(animations = false))
    }

    @Test fun listToDetailEditorAndBackCannotReleaseWhileSavingOrDialogPending() {
        assertTrue(quiet())
        assertFalse(quiet(list = false))
        assertFalse(quiet(list = false, editor = true))
        assertFalse(quiet(list = false, editor = true, discard = true))
        assertFalse(quiet(list = false, editor = true, saving = true))
        // A validated detail can return to List while save's finally is pending.
        assertFalse(quiet(list = true, saving = true))
        assertFalse(quiet(list = true, editor = true))
        assertFalse(quiet(list = true, discard = true))
        assertFalse(quiet(list = true, menu = true, dialog = true))
        assertFalse(quiet(list = true, menu = false, dialog = true))
        assertFalse(quiet(list = true, dialog = false, window = false))
        assertTrue(quiet())
    }

    @Test fun restoredChildColdRootAndUnavailableInsetsRemainLocal() {
        assertFalse(quiet(list = false, window = false))
        assertFalse(quiet(list = false, editor = true))
        assertFalse(quiet(inTask = false))
        assertFalse(quiet(ime = null))
        assertFalse(quiet(window = false))
        assertTrue(quiet())
    }
    @Test fun realAndroidXDispatcherUsesSingleLocalOrFallbackCommitAndNoCancelCommit() {
        var local = 0
        var fallback = 0
        var cancelled = 0
        val dispatcher = OnBackPressedDispatcher(Runnable { fallback++ })
        val callback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { local++ }
            override fun handleOnBackCancelled() { cancelled++ }
        }
        dispatcher.addCallback(callback)
        val down = BackEventCompat(0f, 0f, .25f, BackEventCompat.EDGE_LEFT)
        // A quiet list has no enabled app callback: actual system gesture and
        // cross-activity frames still require Android 16 device proof.
        callback.isEnabled = !quiet()
        assertFalse(dispatcher.hasEnabledCallbacks())
        dispatcher.dispatchOnBackStarted(down)
        dispatcher.dispatchOnBackCancelled()
        assertEquals(0, fallback)
        assertEquals(0, local)
        dispatcher.onBackPressed()
        assertEquals(1, fallback)
        // Local detail/dirty editor/menu states retain their app owner.
        callback.isEnabled = !quiet(list = false, editor = true)
        assertTrue(dispatcher.hasEnabledCallbacks())
        dispatcher.dispatchOnBackStarted(down)
        dispatcher.dispatchOnBackCancelled()
        assertEquals(1, cancelled)
        assertEquals(0, local)
        dispatcher.dispatchOnBackStarted(down)
        dispatcher.onBackPressed()
        assertEquals(1, local)
        assertEquals(1, fallback)
        callback.remove()
    }
}
