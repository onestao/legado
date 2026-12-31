package io.legado.app.help.config

import android.content.Context
import android.os.Looper
import io.legado.app.lib.theme.MainTopGlassProfile
import io.legado.app.lib.theme.UiDesignPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Main-route package/theme snapshot. Local digests prove bytes/ownership at
 * request time, not decode success or optical/geometry admission. No renderer
 * should use DEFERRED package/asset as a fabricated built-in material result. */
data class MainTopPresentationSnapshot(
    val selection: MainTopSelection,
    val generation: Long,
    val source: MainTopPackageSource,
    val packageRevision: String?,
    val tokens: MainTopTokens?,
    val wallpaper: MainTopWallpaper,
    val profile: MainTopGlassProfile
) {
    val rawPackageResolved: Boolean
        get() = source != MainTopPackageSource.DEFERRED && tokens != null && wallpaper !is MainTopWallpaper.Deferred
}

/** One per actual Main route owner. Call after existing top-package/theme
 * events, never on every geometry/layout/draw. The caller owns its coroutine
 * and cancels a superseded request; the generation gate independently rejects
 * stale results even when the selected name returns A→B→A.
 *
 * Built-in palette/config tokens are read once on Main from the existing
 * theme owner. Custom package file/asset identity resolves only on IO.
 * An explicit new top material setting never writes package JSON/asset data.
 */
class MainTopPresentationOwner {
    private val requests = MainTopRequestGate()

    suspend fun resolve(context: Context, isNight: Boolean): MainTopPresentationSnapshot? =
        withContext(Dispatchers.Main.immediate) main@{
            checkMain()
            if (AppConfig.isNightTheme != isNight) return@main null
            val selection = MainTopSelection(isNight, TopBarConfig.activeDirName(isNight))
            val ticket = requests.begin(selection)
            val local = if (!selection.customPackageSelected) {
                MainTopLocalSnapshot(MainTopPackageSource.BUILTIN, null,
                    TopBarConfig.presentationTokens(TopBarConfig.defaultConfig(context, isNight)), MainTopWallpaper.Absent)
            } else withContext(Dispatchers.IO) {
                val ioContext = coroutineContext
                MainTopPackageFiles.read(
                    TopBarConfig.rootDir, selection,
                    parse = { TopBarConfig.parsePresentationTokens(it, isNight) },
                    checkCancelled = { ioContext.ensureActive() }
                )
            }
            if (AppConfig.isNightTheme != isNight ||
                !requests.isCurrent(ticket, MainTopSelection(isNight, TopBarConfig.activeDirName(isNight)))) return@main null
            MainTopPresentationSnapshot(selection, ticket.generation, local.source,
                local.packageRevision, local.tokens, local.wallpaper,
                UiDesignPreferences.readMainTopGlassProfile(context, selection.customPackageSelected))
        }

    fun invalidate() {
        checkMain()
        requests.invalidate()
    }

    private fun checkMain() = check(Looper.myLooper() == Looper.getMainLooper())
}
