package io.legado.app.lib.theme

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import io.legado.app.help.config.AppConfig

/** Permission gate only: existing per-surface configuration still decides whether to use glass. */
object UiGlassPolicy {
    fun allowed(sdkInt: Int, eInk: Boolean, lowRam: Boolean, enabled: Boolean): Boolean =
        sdkInt >= 33 && !eInk && !lowRam && enabled

    fun allowed(context: Context): Boolean {
        val lowRam = context.getSystemService(ActivityManager::class.java)?.isLowRamDevice ?: true
        return allowed(Build.VERSION.SDK_INT, AppConfig.isEInkMode, lowRam, UiDesignPreferences.read(context).glass)
    }
}
