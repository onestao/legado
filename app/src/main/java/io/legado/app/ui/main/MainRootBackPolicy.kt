package io.legado.app.ui.main

/** The app consumes only its own committed routes. PLATFORM is a disabled callback,
 * never a simulated gesture or an Activity.finish() masquerading as system navigation. */
internal enum class MainRootBackRoute {
    SIDEBAR, TAB, FOLDER, FOLDER_UNRESOLVED, DOUBLE_EXIT, BACKGROUND_PLAYBACK, LEGACY_EXIT, PLATFORM
}

internal object MainRootBackPolicy {
    fun resolve(
        sdk: Int,
        sidebarOpen: Boolean,
        onBookshelf: Boolean,
        folderOpen: Boolean?,
        doubleExit: Boolean,
        playbackActive: Boolean
    ): MainRootBackRoute = when {
        sidebarOpen -> MainRootBackRoute.SIDEBAR
        !onBookshelf -> MainRootBackRoute.TAB
        folderOpen == true -> MainRootBackRoute.FOLDER
        folderOpen == null -> MainRootBackRoute.FOLDER_UNRESOLVED
        doubleExit -> MainRootBackRoute.DOUBLE_EXIT
        playbackActive -> MainRootBackRoute.BACKGROUND_PLAYBACK
        sdk >= 34 -> MainRootBackRoute.PLATFORM
        else -> MainRootBackRoute.LEGACY_EXIT
    }
}
