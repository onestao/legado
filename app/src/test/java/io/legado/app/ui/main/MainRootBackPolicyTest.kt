package io.legado.app.ui.main

import org.junit.Assert.assertEquals
import org.junit.Test

class MainRootBackPolicyTest {
    private fun route(
        sdk: Int = 35,
        sidebar: Boolean = false,
        shelf: Boolean = true,
        folder: Boolean? = false,
        double: Boolean = false,
        playback: Boolean = false
    ) = MainRootBackPolicy.resolve(sdk, sidebar, shelf, folder, double, playback)

    @Test fun realChildRoutesAlwaysPrecedeExitPolicy() {
        for (sdk in listOf(28, 34, 36))
            for (double in listOf(false, true))
                for (playback in listOf(false, true)) {
                    assertEquals(MainRootBackRoute.SIDEBAR, route(sdk, true, false, true, double, playback))
                    assertEquals(MainRootBackRoute.TAB, route(sdk, false, false, true, double, playback))
                    assertEquals(MainRootBackRoute.FOLDER, route(sdk, folder = true, double = double, playback = playback))
                    assertEquals(MainRootBackRoute.FOLDER_UNRESOLVED, route(sdk, folder = null, double = double, playback = playback))
                }
    }

    @Test fun defaultDoubleBackAndActivePlaybackPreserveCommittedExitBehavior() {
        for (sdk in listOf(24, 28, 33, 34, 36)) {
            assertEquals(MainRootBackRoute.DOUBLE_EXIT, route(sdk, double = true))
            assertEquals(MainRootBackRoute.DOUBLE_EXIT, route(sdk, double = true, playback = true))
            assertEquals(MainRootBackRoute.BACKGROUND_PLAYBACK, route(sdk, playback = true))
        }
    }

    @Test fun onlyQuietKnownRootWithOptOutReleasesNativeSystemBack() {
        for (sdk in listOf(24, 28, 33)) assertEquals(MainRootBackRoute.LEGACY_EXIT, route(sdk))
        for (sdk in listOf(34, 35, 36)) assertEquals(MainRootBackRoute.PLATFORM, route(sdk))
    }
}
