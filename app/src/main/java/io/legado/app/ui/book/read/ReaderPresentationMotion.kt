package io.legado.app.ui.book.read

import android.animation.ValueAnimator
import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.rememberUiDesignSettings

/** Invalidates delayed presentation work when a newer open/close request supersedes it. */
internal class ReaderPresentationEpoch {
    private var current = 0L
    fun advance(): Long = ++current
    fun isCurrent(token: Long): Boolean = token == current
    fun consume(token: Long): Boolean {
        if (!isCurrent(token)) return false
        advance()
        return true
    }
}

internal fun mayReopenReaderMenu(closePending: Boolean, hasCompletion: Boolean): Boolean =
    !closePending || !hasCompletion

internal fun readerMotionEnabled(context: Context, requested: Boolean): Boolean {
    if (!requested || AppConfig.isEInkMode) return false
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ValueAnimator.areAnimatorsEnabled()
    else runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f }.getOrDefault(true)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun readerSpatialMotion(animate: Boolean, fast: Boolean = false): FiniteAnimationSpec<IntOffset> {
    if (!readerMotionEnabled(LocalContext.current, animate)) return snap()
    return if (rememberUiDesignSettings().engine == UiDesignEngine.MIUIX) {
        spring(dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = if (fast) Spring.StiffnessMedium else Spring.StiffnessMediumLow,
            visibilityThreshold = IntOffset(1, 1))
    } else if (fast) MaterialTheme.motionScheme.fastSpatialSpec()
        else MaterialTheme.motionScheme.defaultSpatialSpec()
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun readerEffectsMotion(animate: Boolean): FiniteAnimationSpec<Float> {
    if (!readerMotionEnabled(LocalContext.current, animate)) return snap()
    return if (rememberUiDesignSettings().engine == UiDesignEngine.MIUIX) tween(180)
        else MaterialTheme.motionScheme.fastEffectsSpec()
}
