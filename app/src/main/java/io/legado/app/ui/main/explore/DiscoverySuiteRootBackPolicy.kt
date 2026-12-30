package io.legado.app.ui.main.explore

/** This leaf has no older manifest opt-in. Only the real in-task Explore
 * launch on target-36 Android 16+ admits platform back ownership. */
internal object DiscoverySuiteRootBackPolicy {
    fun canInstall(sdk: Int, targetSdk: Int, fromExplore: Boolean, taskRoot: Boolean,
        eInk: Boolean, animationsEnabled: Boolean): Boolean =
        sdk >= 36 && targetSdk >= 36 && fromExplore && !taskRoot && !eInk && animationsEnabled

    fun allowsPlatformExit(admitted: Boolean, inTask: Boolean, windowReady: Boolean,
        listMode: Boolean, hasEditor: Boolean, hasDiscard: Boolean, saving: Boolean,
        menuOwned: Boolean, dialogOwned: Boolean, imeVisible: Boolean?,
        eInk: Boolean, animationsEnabled: Boolean): Boolean =
        admitted && inTask && windowReady && listMode && !hasEditor && !hasDiscard &&
            !saving && !menuOwned && !dialogOwned && imeVisible == false &&
            !eInk && animationsEnabled
}
