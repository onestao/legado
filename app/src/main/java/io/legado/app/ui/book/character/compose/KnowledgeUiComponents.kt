@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package io.legado.app.ui.book.character.compose

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import top.yukonga.miuix.kmp.basic.TabRowWithContour as MiTabRow
import top.yukonga.miuix.kmp.basic.TabRowDefaults as MiTabDefaults
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator as MiProgress
import top.yukonga.miuix.kmp.basic.ProgressIndicatorDefaults

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.composeActionRadius
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.ui.widget.compose.LegadoMiuixCard
import io.legado.app.ui.widget.compose.LegadoMiuixSwitch
import top.yukonga.miuix.kmp.basic.Button as MiButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults as MiButtonDefaults
import top.yukonga.miuix.kmp.basic.Checkbox as MiCheckbox
import top.yukonga.miuix.kmp.basic.RadioButton as MiRadio
import top.yukonga.miuix.kmp.basic.TextField as MiTextField

// Use the same dispatch as the shared card and switch facades. E-ink retains Miuix.
@Composable
internal fun knowledgeUsesMiuix(): Boolean =
    AppConfig.isEInkMode || rememberUiDesignSettings().engine == UiDesignEngine.MIUIX

@Composable
internal fun KnowledgeCardSurface(style: CharacterStyle, content: @Composable ColumnScope.() -> Unit) {
    // This shared facade actually dispatches to Miuix or Material Card.
    LegadoMiuixCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = style.radius,
        color = style.colors.card,
        contentColor = style.colors.text,
        insidePadding = PaddingValues(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
internal fun KnowledgeMainAction(text: String, enabled: Boolean, style: CharacterStyle, onClick: () -> Unit) {
    val modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    val palette = style.toCharacterMiuixPalette()
    if (knowledgeUsesMiuix()) {
        // Existing generic action facade has no enabled parameter. Preserve disabled controls exactly.
        MiButton(onClick = onClick, enabled = enabled, modifier = modifier,
            cornerRadius = style.smallRadius, minWidth = 0.dp, minHeight = 48.dp,
            colors = MiButtonDefaults.buttonColors(color = palette.accent,
                contentColor = palette.onAccent, disabledColor = palette.accent.copy(alpha = .32f),
                disabledContentColor = palette.onAccent.copy(alpha = .45f))) {
            Text(text, color = if (enabled) palette.onAccent else palette.onAccent.copy(alpha = .45f))
        }
    } else {
        Button(onClick = onClick, enabled = enabled, modifier = modifier,
            shapes = ButtonDefaults.shapes(
                shape = RoundedCornerShape(style.smallRadius),
                pressedShape = RoundedCornerShape((style.smallRadius * .65f).coerceAtLeast(0.dp))
            ),
            colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent)) {
            Text(text)
        }
    }
}

@Composable
internal fun KnowledgeTextAction(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit
) {
    if (knowledgeUsesMiuix()) {
        val c = MaterialTheme.colorScheme
        val inactive = c.onSurface.copy(alpha = .38f)
        MiButton(onClick = onClick, modifier = modifier, enabled = enabled,
            cornerRadius = LocalContext.current.composeActionRadius(),
            minWidth = 58.dp, minHeight = 48.dp,
            insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            colors = MiButtonDefaults.buttonColors(color = Color.Transparent, disabledColor = Color.Transparent,
                contentColor = c.primary, disabledContentColor = inactive)) {
            // Source Text uses the Material content local, while Miuix uses a different one.
            CompositionLocalProvider(LocalContentColor provides if (enabled) c.primary else inactive) {
                content()
            }
        }
    } else TextButton(onClick = onClick, modifier = modifier, enabled = enabled, content = content)
}

@Composable
internal fun KnowledgeOutlineAction(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit
) {
    if (knowledgeUsesMiuix()) {
        val c = MaterialTheme.colorScheme
        val inactive = c.onSurface.copy(alpha=.38f)
        MiButton(onClick = onClick, modifier = modifier, enabled = enabled,
            cornerRadius = LocalContext.current.composeActionRadius(), minWidth = 58.dp, minHeight = 48.dp,
            colors = MiButtonDefaults.buttonColors(color = c.surfaceVariant, disabledColor = c.surfaceVariant.copy(alpha=.42f),
                contentColor = c.onSurfaceVariant, disabledContentColor = inactive)) {
            CompositionLocalProvider(LocalContentColor provides if (enabled) c.onSurfaceVariant else inactive) {
                content()
            }
        }
    } else {
        FilledTonalButton(onClick = onClick, modifier = modifier, enabled = enabled,
            shape = RoundedCornerShape(LocalContext.current.composeActionRadius()), content = content)
    }
}

@Composable
internal fun KnowledgeField(
    value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, singleLine: Boolean = false, minLines: Int = 1,
    label: String = "", placeholder: String = ""
) {
    if (knowledgeUsesMiuix()) {
        val c = MaterialTheme.colorScheme
        MiTextField(value = value, onValueChange = onValueChange, modifier = modifier,
            enabled = enabled, singleLine = singleLine, minLines = minLines,
            label = label.ifBlank { placeholder }, useLabelAsPlaceholder = label.isBlank(),
            labelColor = c.onSurfaceVariant, borderColor = c.primary,
            backgroundColor = c.surfaceVariant, cornerRadius = LocalContext.current.composeActionRadius(),
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.onSurface))
    } else {
        val l: (@Composable () -> Unit)? = if (label.isNotEmpty()) { { Text(label) } } else null
        val p: (@Composable () -> Unit)? = if (placeholder.isNotEmpty()) { { Text(placeholder) } } else null
        OutlinedTextField(value, onValueChange, modifier, enabled = enabled, singleLine = singleLine,
            minLines = minLines, label = l, placeholder = p)
    }
}

@Composable
internal fun KnowledgeCheck(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, enabled: Boolean = true) {
    if (knowledgeUsesMiuix()) {
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            MiCheckbox(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
        }
    } else Checkbox(checked, onCheckedChange, enabled = enabled)
}

@Composable
internal fun KnowledgeRadio(selected: Boolean, onClick: (() -> Unit)?, enabled: Boolean = true) {
    if (knowledgeUsesMiuix()) {
        // Passive options continue to delegate clicks to the parent Row.
        Box(Modifier.size(if (onClick == null) 24.dp else 48.dp), contentAlignment = Alignment.Center) {
            MiRadio(selected = selected, onClick = onClick, enabled = enabled)
        }
    } else RadioButton(selected, onClick, enabled = enabled)
}

@Composable
internal fun KnowledgeSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, enabled: Boolean = true) {
    LegadoMiuixSwitch(checked = checked, onCheckedChange = onCheckedChange,
        palette = rememberCharacterStyle().toCharacterMiuixPalette(), enabled = enabled)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun KnowledgeNativeTabs(
    labels: List<String>, selected: Int, onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier, scrollable: Boolean = false
) {
    if (labels.isEmpty()) return
    val style = rememberCharacterStyle()
    val palette = style.toCharacterMiuixPalette()
    val index = selected.coerceIn(0, labels.lastIndex)
    if (knowledgeUsesMiuix()) {
        BoxWithConstraints(modifier.fillMaxWidth()) {
            val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val width = ((maxWidth - 10.dp) / labels.size).coerceAtLeast(64.dp)
            MiTabRow(
                tabs = labels, selectedTabIndex = index, onTabSelected = onSelect,
                height = (54f * fontScale).dp,
                minWidth = if (scrollable) (76f * fontScale).dp else width,
                maxWidth = if (scrollable) (152f * fontScale).dp else width,
                itemSpacing = 3.dp, modifier = Modifier.fillMaxWidth(),
                colors = MiTabDefaults.tabRowColors(
                    backgroundColor = style.colors.card, contentColor = style.colors.text,
                    selectedBackgroundColor = palette.accent, selectedContentColor = palette.onAccent
                )
            )
        }
    } else if (scrollable) {
        PrimaryScrollableTabRow(
            selectedTabIndex = index, modifier = modifier.fillMaxWidth(), edgePadding = 0.dp,
            containerColor = style.colors.page, contentColor = style.colors.accent,
            indicator = { TabRowDefaults.PrimaryIndicator(
                modifier = Modifier.tabIndicatorOffset(index, matchContentSize = true), color = style.colors.accent
            ) }
        ) {
            labels.forEachIndexed { i, label ->
                Tab(selected = i == index, onClick = { onSelect(i) }, modifier = Modifier.heightIn(min = 48.dp),
                    selectedContentColor = style.colors.accent, unselectedContentColor = style.colors.subText,
                    text = { Text(label, maxLines = 2, fontWeight = if (i == index) FontWeight.SemiBold else FontWeight.Normal) })
            }
        }
    } else {
        PrimaryTabRow(
            selectedTabIndex = index, modifier = modifier.fillMaxWidth(),
            containerColor = style.colors.page, contentColor = style.colors.accent,
            indicator = { TabRowDefaults.PrimaryIndicator(
                modifier = Modifier.tabIndicatorOffset(index, matchContentSize = true), color = style.colors.accent
            ) }
        ) {
            labels.forEachIndexed { i, label ->
                Tab(selected = i == index, onClick = { onSelect(i) }, modifier = Modifier.heightIn(min = 48.dp),
                    selectedContentColor = style.colors.accent, unselectedContentColor = style.colors.subText,
                    text = { Text(label, maxLines = 2, fontWeight = if (i == index) FontWeight.SemiBold else FontWeight.Normal) })
            }
        }
    }
}

@Composable
internal fun KnowledgeProgress(style: CharacterStyle) {
    if (AppConfig.isEInkMode) {
        // The actual text status remains available; avoid an infinite animation on e-ink.
        HorizontalDivider(color = style.colors.accent)
    } else if (knowledgeUsesMiuix()) {
        MiProgress(modifier = Modifier.fillMaxWidth(), colors = ProgressIndicatorDefaults.progressIndicatorColors(
            foregroundColor = style.colors.accent, backgroundColor = style.colors.stroke), height = 4.dp)
    } else {
        LinearProgressIndicator(Modifier.fillMaxWidth(), color = style.colors.accent)
    }
}
