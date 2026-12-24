package io.legado.app.ui.widget.compose

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.rememberUiDesignSettings

/**
 * Shared dialog width tiers. Content type chooses the tier while every dialog in that tier
 * keeps the same phone width and tablet cap.
 */
enum class AppDialogSize(
    val widthFraction: Float,
    val maxWidthDp: Int
) {
    Confirm(widthFraction = 0.92f, maxWidthDp = 620),
    Form(widthFraction = 0.94f, maxWidthDp = 660),
    Management(widthFraction = 0.96f, maxWidthDp = 700),
    Wide(widthFraction = 0.98f, maxWidthDp = 760)
}

object AppListSpacing {
    val Compact = 6.dp
    val Normal = 8.dp
    val Section = 12.dp
}

/** Public sizes for real navigation and management surfaces. */
object AppChromeSpacing {
    val TouchTarget = 48.dp
    val IconSize = 22.dp
    val Horizontal = 16.dp
    val Between = 8.dp
    val Section = 12.dp
    val SearchRadius = 16.dp
}

/** Full-size touch targets with the compact setting hierarchy used by the MD3 reference.
 * Text remains in sp; native/system font scaling and multiline layout remain available.
 */
object AppSettingDensity {
    val MinTouch = 48.dp
    val RowHorizontal = 16.dp
    val NativeRowVertical = 10.dp
    val MaterialRowVertical = 8.dp
    val MaterialGroupRadius = 16.dp
    val SectionTop = 16.dp // 8dp trailing + 8dp leading, as the reference group
    val FirstSectionTop = 8.dp
    val SectionBottom = 8.dp
    val TitleSize = 16.sp
    val SummarySize = 12.sp
    val SectionTitleSize = 14.sp
}

/** All shared native components use the same engine decision and preserve e-ink fallback. */
@Composable
internal fun appUsesMiuix(): Boolean =
    AppConfig.isEInkMode || rememberUiDesignSettings().engine == UiDesignEngine.MIUIX
