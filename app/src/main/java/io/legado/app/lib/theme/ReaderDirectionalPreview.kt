package io.legado.app.lib.theme

import android.content.Context
import android.os.Build
import io.legado.app.BuildConfig

/** An explicit, process-local preview for the isolated debug test APK.
 * No SharedPreferences, saved state, theme key, or backup data. */
internal object ReaderDirectionalPreview {
    private val session = ReaderDirectionalPreviewSession()

    fun isAvailable(context: Context): Boolean =
        readerDirectionalPreviewAllowed(BuildConfig.DEBUG, context.packageName, Build.VERSION.SDK_INT)

    fun isEnabled(context: Context): Boolean = session.isEnabled(isAvailable(context))

    fun setEnabled(context: Context, enabled: Boolean) {
        session.setEnabled(isAvailable(context), enabled)
    }
}

internal fun readerDirectionalPreviewAllowed(debug: Boolean, packageName: String, sdk: Int): Boolean =
    debug && packageName == "io.legado.app.tts.test" && sdk >= 33

/** State is not retained outside this process, and a denied request cannot arm it. */
internal class ReaderDirectionalPreviewSession {
    @Volatile private var selected = false

    fun isEnabled(available: Boolean): Boolean = available && selected

    fun setEnabled(available: Boolean, enabled: Boolean) {
        selected = available && enabled
    }
}
