package io.legado.app.ui.book.read

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.legado.app.utils.defaultSharedPreferences

/** Ordinary default preferences participate in the existing config.xml backup.
 * This key is deliberately outside the main reader, app font and floating-window settings. */
internal object ReadAloudPlayerDisplayPreferences {
    const val KEY = "readAloudPlayerTextScalePercent"

    fun read(preferences: SharedPreferences): Int = ReadAloudPlayerTypography.clamp(
        runCatching { preferences.getInt(KEY, ReadAloudPlayerTypography.DEFAULT) }
            .getOrDefault(ReadAloudPlayerTypography.DEFAULT)
    )

    fun write(context: Context, value: Int) {
        context.defaultSharedPreferences.edit()
            .putInt(KEY, ReadAloudPlayerTypography.clamp(value)).apply()
    }
}

/** Re-read changes (including backup restore) while this actual UI exists.
 * No speaker/reader service event is emitted and the composition is not keyed by size. */
@Composable
internal fun rememberReadAloudPlayerTextScale(): Int {
    val preferences = LocalContext.current.applicationContext.defaultSharedPreferences
    var scale by remember(preferences) {
        mutableIntStateOf(ReadAloudPlayerDisplayPreferences.read(preferences))
    }
    DisposableEffect(preferences) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == ReadAloudPlayerDisplayPreferences.KEY) {
                scale = ReadAloudPlayerDisplayPreferences.read(preferences)
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        scale = ReadAloudPlayerDisplayPreferences.read(preferences)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return scale
}
