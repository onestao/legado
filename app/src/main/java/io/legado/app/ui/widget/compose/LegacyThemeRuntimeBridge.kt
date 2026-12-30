package io.legado.app.ui.widget.compose

import android.os.Build
import io.legado.app.lib.theme.UiDesignSettings
import io.legado.app.lib.theme.adapter.LegacyThemeAdapter

/** Live theme entry supplies only already-observed scalar values; no package or resource reads. */
internal fun resolveLegacyThemeRuntime(
    settings: UiDesignSettings,
    night: Boolean,
    eInk: Boolean,
    resolvedPolicyFontScale: Float,
    contextFontScale: Float,
    platformFontScale: Float,
): LegacyThemeAdapter.RuntimePlan = LegacyThemeAdapter.resolveRuntime(
    night, eInk, Build.VERSION.SDK_INT, settings.engine.name, settings.colorMode.name,
    settings.seedArgb, settings.paletteStyle, settings.uiFontScale,
    resolvedPolicyFontScale, contextFontScale, platformFontScale,
)
