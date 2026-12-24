package io.legado.app.ui.book.read.config

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.ui.config.compose.readableSettingColor
import top.yukonga.miuix.kmp.basic.TextButton as NativeMiuixTextButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults as NativeMiuixButtonDefaults
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.legado.app.ui.widget.compose.LegadoMiuixPalette

/** A compact action row with independent 48dp targets; wrap only when space requires it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AudioCompactActions(
    modifier: Modifier = Modifier,
    content: @Composable FlowRowScope.() -> Unit
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
        content = content
    )
}

@Composable
internal fun AudioCompactAction(
    label: String,
    palette: LegadoMiuixPalette,
    enabled: Boolean = true,
    emphasized: Boolean = false,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    // HapeLee 4c55607: native Miuix TextButton for compact action rails,
    // native Material TextButton under M3E. One callback; do not clone controls.
    val nativeTarget = modifier.widthIn(min = 48.dp).heightIn(min = 48.dp)
    val requestedInk = if (danger) palette.danger else if (emphasized) palette.accent else palette.primaryText
    val fill = if (emphasized && enabled) palette.accent.copy(alpha = 0.08f) else Color.Transparent
    val ink = readableSettingColor(requestedInk, fill.compositeOver(palette.surface))
    if (AppConfig.isEInkMode || rememberUiDesignSettings().engine == UiDesignEngine.MIUIX) {
        NativeMiuixTextButton(
            text = label, onClick = onClick, enabled = enabled, modifier = nativeTarget,
            minWidth = 48.dp, minHeight = 48.dp,
            insideMargin = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            colors = NativeMiuixButtonDefaults.textButtonColors(
                color = fill, disabledColor = Color.Transparent, textColor = ink,
                disabledTextColor = palette.secondaryText.copy(alpha = 0.65f)
            )
        )
        return
    }
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = nativeTarget,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
        colors = ButtonDefaults.textButtonColors(
            containerColor = fill,
            contentColor = ink,
            disabledContentColor = palette.secondaryText.copy(alpha = 0.65f)
        )
    ) {
        Text(label, fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Normal)
    }
}
