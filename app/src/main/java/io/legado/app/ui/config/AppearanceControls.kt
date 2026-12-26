package io.legado.app.ui.config

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.utils.getPrefString
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignColorSchemes
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.lib.theme.uiDesignColorSchemeOrNull
import io.legado.app.ui.config.compose.SettingChoiceSpec
import io.legado.app.ui.config.compose.SettingSwitchSpec
import io.legado.app.ui.config.compose.SettingActionSpec
import io.legado.app.ui.config.compose.SettingItemSpec
import io.legado.app.ui.config.compose.SettingPageSpec
import io.legado.app.ui.config.compose.rememberReadableFullPageSettingPalette
import io.legado.app.ui.widget.compose.AppNativeSectionSurface
import top.yukonga.miuix.kmp.extra.SuperArrow
import top.yukonga.miuix.kmp.extra.SuperSwitch

internal fun appearanceHeaderKeys(page: SettingPageSpec, engine: UiDesignEngine, eInk: Boolean): Set<String> =
    if (engine == UiDesignEngine.MATERIAL_EXPRESSIVE && !eInk)
        setOf(PreferKey.themeMode, UiDesignPreferences.COLOR_MODE)
    else page.sections.firstOrNull()?.items?.filter { it.visible }?.mapTo(mutableSetOf()) { it.key }.orEmpty()

/** Controls are a projection of the live, preference-backed page spec, never a separate theme model. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AppearanceControls(page: SettingPageSpec, onItemClick: (SettingItemSpec) -> Unit) {
    val items = page.sections.flatMap { it.items }.filterIsInstance<SettingChoiceSpec>().associateBy { it.key }
    val engine = items[UiDesignPreferences.ENGINE] ?: return
    val mode = items[PreferKey.themeMode] ?: return
    val colors = items[UiDesignPreferences.COLOR_MODE] ?: return
    val settings = rememberUiDesignSettings()
    val palette = rememberReadableFullPageSettingPalette()
    val context = LocalContext.current
    val currentTheme = context.getPrefString(if (AppConfig.isNightTheme) PreferKey.dNThemeName else PreferKey.dThemeName)
        ?.takeIf { it.isNotBlank() } ?: context.getString(R.string.appearance_current_theme_default)
    if (settings.engine != UiDesignEngine.MATERIAL_EXPRESSIVE || AppConfig.isEInkMode) {
        val nativeItems = page.sections.first().items.filter { it.visible }
        AppNativeSectionSurface(palette, Modifier.fillMaxWidth(), drawPanelImage = false) {
            // Actual theme name and palette reference, not a simulated optical effect.
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag("appearance-palette-preview"), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(context.getString(R.string.appearance_current_theme), color = palette.secondaryText,
                        style = MaterialTheme.typography.labelMedium)
                    Text(currentTheme, color = palette.primaryText, style = MaterialTheme.typography.titleMedium,
                        maxLines = 2)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primaryContainer,
                        MaterialTheme.colorScheme.surfaceContainerHigh).forEach { color ->
                        Box(Modifier.size(24.dp).clip(CircleShape).background(color).border(
                            1.dp, palette.divider, CircleShape))
                    }
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = palette.divider)
            nativeItems.forEachIndexed { index, spec ->
                if (index > 0) HorizontalDivider(Modifier.padding(start = 16.dp, end = 16.dp), color = palette.divider)
                val modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("appearance-head:" + spec.key)
                when (spec) {
                    is SettingChoiceSpec -> SuperArrow(title = spec.title.toString(), enabled = spec.enabled,
                        modifier = modifier,
                        endActions = { Text(spec.selectedLabel.toString(), color = palette.secondaryText,
                            style = MaterialTheme.typography.bodyMedium, maxLines = 2, textAlign = TextAlign.End,
                            modifier = Modifier.widthIn(max = 148.dp)) }, onClick = {
                            onItemClick(spec)
                        })
                    is SettingSwitchSpec -> SuperSwitch(checked = spec.checked, onCheckedChange = spec.onCheckedChange,
                        title = spec.title.toString(), summary = spec.summary?.toString(), enabled = spec.enabled, modifier = modifier)
                    is SettingActionSpec -> SuperArrow(title = spec.title.toString(), enabled = spec.enabled, modifier = modifier,
                        summary = if (spec.key == UiDesignPreferences.SEED_ARGB) spec.summary?.toString() else null,
                        onClick = { onItemClick(spec) })
                    else -> Unit
                }
            }
        }
        return
    }
    val scheme = MaterialTheme.colorScheme
    val fontScale = LocalDensity.current.fontScale
    Column(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(context.getString(R.string.appearance_current_theme), color = palette.secondaryText,
            style = MaterialTheme.typography.labelMedium)
        Text(currentTheme, color = palette.primaryText, style = MaterialTheme.typography.titleMedium,
            maxLines = 2, textAlign = TextAlign.Center)
        // Small actual palette preview, not an image or a replacement settings store.
        Box(Modifier.padding(vertical = 10.dp).size(76.dp, 140.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(scheme.surface)
            .border(1.dp, scheme.primary, RoundedCornerShape(13.dp))
            .testTag("appearance-palette-preview")) {
            Column(Modifier.fillMaxWidth().padding(8.dp)) {
                Box(Modifier.width(26.dp).height(7.dp).clip(CircleShape).background(scheme.primary))
                Spacer(Modifier.height(8.dp))
                Box(Modifier.width(36.dp).height(38.dp).clip(RoundedCornerShape(10.dp)).background(scheme.primaryContainer))
                Spacer(Modifier.height(8.dp))
                repeat(2) {
                    Box(Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(scheme.surfaceContainerHighest))
                    Spacer(Modifier.height(5.dp))
                }
            }
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(23.dp).background(scheme.surfaceContainerLow)) {
                Box(Modifier.align(Alignment.Center).size(16.dp, 8.dp).clip(CircleShape).background(scheme.primary))
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().testTag("appearance-mode-segments")) {
            if (maxWidth < 340.dp || fontScale > 1.2f) {
                // The four complete options remain accessible in a single picker
                // when a four-way segmented control would truncate translated text.
                OutlinedButton(onClick = { onItemClick(mode) }, enabled = mode.enabled,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(mode.title.toString() + " · " + mode.selectedLabel)
                }
            } else {
                val ordinaryModes = mode.options
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth(), space = 0.dp) {
                    ordinaryModes.forEach { option ->
                        SegmentedButton(selected = option.value == mode.selectedValue,
                            onClick = { mode.onSelected(option.value) },
                            shape = RoundedCornerShape(22.dp), border = BorderStroke(0.dp, Color.Transparent),
                            colors = SegmentedButtonDefaults.colors(
                                activeContainerColor = scheme.secondaryContainer,
                                activeContentColor = scheme.onSecondaryContainer,
                                inactiveContainerColor = scheme.surfaceContainerLow,
                                inactiveContentColor = scheme.onSurfaceVariant),
                            modifier = Modifier.padding(horizontal = 2.dp).heightIn(min = 48.dp).testTag("appearance-mode:" + option.value), enabled = mode.enabled,
                            icon = {}) {
                            Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                val tint = if (option.value == mode.selectedValue) scheme.onSecondaryContainer else scheme.onSurfaceVariant
                                if (option.value == "2") {
                                    Canvas(Modifier.size(16.dp)) {
                                        val outer = Path().apply { addOval(Rect(0f, 0f, size.width, size.height)) }
                                        val inner = Path().apply { addOval(Rect(size.width*.32f, -size.height*.15f,
                                            size.width*1.18f, size.height*.75f)) }
                                        drawPath(Path.combine(PathOperation.Difference, outer, inner), tint)
                                    }
                                } else if (option.value != "3") {
                                    Icon(painterResource(if (option.value == "0") R.drawable.ic_brightness_auto else R.drawable.ic_daytime),
                                        contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
                                }
                                Text(option.label.toString(), textAlign = TextAlign.Center,
                                    style = MaterialTheme.typography.labelLarge, maxLines = 2)
                            }
                        }
                    }
                }

            }
        }

        val availableColors = colors.options.sortedBy { when (it.value) {
            UiDesignColorMode.SYSTEM.name -> 0
            UiDesignColorMode.EXISTING.name -> 1
            else -> 2
        } }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp),
            horizontalArrangement = Arrangement.SpaceAround, verticalAlignment = Alignment.Top) {
            availableColors.forEach { option ->
                val selected = colors.selectedValue == option.value
                val preview = remember(option.value, settings, AppConfig.isNightTheme, scheme, context) {
                    when (option.value) {
                        UiDesignColorMode.SYSTEM.name -> context.uiDesignColorSchemeOrNull(
                            settings.copy(colorMode = UiDesignColorMode.SYSTEM)) ?: scheme
                        UiDesignColorMode.SEED.name -> UiDesignColorSchemes.seed(settings.seedArgb, AppConfig.isNightTheme, settings.paletteStyle)
                        else -> {
                            // Existing user package retains its own authentic accent/primary/background colors.
                            val original = Color(ThemeStore.originalAccentColor(context))
                            scheme.copy(primary = original, primaryContainer = Color(ThemeStore.originalPrimaryColor(context)),
                                secondaryContainer = Color(ThemeStore.originalBackgroundColor(context)), onPrimary = io.legado.app.ui.widget.compose.readableForeground(original, Color.White))
                        }
                    }
                }
                Column(Modifier.weight(1f).heightIn(min = 60.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(enabled = colors.enabled, role = Role.RadioButton) { colors.onSelected(option.value) }
                    .semantics { this.selected = selected }
                    .testTag("appearance-color:" + option.value)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(54.dp).clip(RoundedCornerShape(12.dp))
                        .background(preview.secondaryContainer)
                        .then(if (selected) Modifier.border(2.dp, scheme.primary, RoundedCornerShape(12.dp)) else Modifier),
                        contentAlignment = Alignment.Center) {
                        Box(Modifier.size(39.dp).clip(CircleShape).background(preview.primaryContainer), contentAlignment = Alignment.Center) {
                            Box(Modifier.size(25.dp).clip(CircleShape).background(preview.primary), contentAlignment = Alignment.Center) {
                                if (selected) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp), tint = preview.onPrimary)
                            }
                        }
                    }
                    Text(option.label.toString(), color = scheme.onSurfaceVariant, textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(top = 4.dp).heightIn(min = if (fontScale > 1.2f) 28.dp else 16.dp))
                }
            }
        }

    }
}
