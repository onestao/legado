package io.legado.app.ui.main.explore

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import io.legado.app.R
import io.legado.app.databinding.ItemFindBookBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.UiCorner
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.dpToPx

/** HapeLee/legado-with-MD3 b63553c9 ExploreSourceHeader (GPLv3) presentation strategy.
 * The real source control tree remains owned by ExploreAdapter; never touches JS, requests or state. */
internal fun bindClassicSourceCard(binding: ItemFindBookBinding, context: Context, sourceUrl: String, expanded: Boolean) {
    val sameSource = binding.ivStatus.tag == sourceUrl
    val targetRotation = if (expanded) 90f else 0f
    val oldRotation = binding.ivStatus.rotation
    binding.ivStatus.animate().cancel()
    binding.ivStatus.tag = sourceUrl
    binding.ivStatus.setImageResource(R.drawable.ic_arrow_right)
    if (sameSource && !AppConfig.isEInkMode && oldRotation != targetRotation) {
        binding.ivStatus.animate().rotation(targetRotation).setDuration(200L).start()
    } else binding.ivStatus.rotation = targetRotation
    val backdrop = ColorUtils.stripAlpha(context.bottomBackground)
    val collapsed = ColorUtils.blendColors(backdrop, context.primaryTextColor, .055f)
    val selected = ColorUtils.blendColors(collapsed, context.accentColor, .10f)
    val target = if (expanded) selected else collapsed
    val shape = GradientDrawable().apply { cornerRadius = UiCorner.panelRadius(context); setColor(target) }
    // The inset matches the existing recycler outer spacing. Restore measured padding
    // because setBackground() may apply drawable padding on Android.
    val root = binding.root
    val left = root.paddingLeft; val top = root.paddingTop
    val right = root.paddingRight; val bottom = root.paddingBottom
    root.background = InsetDrawable(shape, 16.dpToPx(), 10.dpToPx(), 16.dpToPx(), bottom)
    root.setPadding(left, top, right, bottom)
    binding.tvName.setTextColor(ColorUtils.readableForeground(context.primaryTextColor, target))
    binding.tvExploreState.setTextColor(ColorUtils.readableForeground(context.secondaryTextColor, target))
}
