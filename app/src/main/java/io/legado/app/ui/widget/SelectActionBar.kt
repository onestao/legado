package io.legado.app.ui.widget

import android.content.Context
import android.graphics.Color
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.PopupMenu
import androidx.annotation.MenuRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.legado.app.ui.widget.compose.menuicon.MenuIcon
import io.legado.app.ui.widget.compose.menuicon.MenuIconColors
import io.legado.app.ui.widget.compose.menuicon.MenuIconScale
import io.legado.app.ui.widget.compose.menuicon.MenuIconView
import io.legado.app.R
import io.legado.app.databinding.ViewSelectActionBarBinding
import io.legado.app.lib.theme.TintHelper
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.elevation
import io.legado.app.lib.theme.getSecondaryDisabledTextColor
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.transparentNavBar
import io.legado.app.lib.theme.uiTypeface
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.applyNavigationBarPadding
import io.legado.app.utils.visible


@Suppress("unused")
class SelectActionBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val bgIsLight = ColorUtils.isColorLight(context.bottomBackground)
    private val primaryTextColor = context.primaryTextColor
    private val disabledColor = context.getSecondaryDisabledTextColor(bgIsLight)
    private val menuTint = mutableIntStateOf(disabledColor)

    private var callBack: CallBack? = null
    private var selMenu: Menu? = null
    private var modernMenuPopup: ModernActionPopup.Handle? = null
    private var menuItemClickListener: MenuItem.OnMenuItemClickListener? = null
    private val binding = ViewSelectActionBarBinding
        .inflate(LayoutInflater.from(context), this, true)

    init {
        if (!isInEditMode) {
            val transparentNavBar = context.transparentNavBar
            if (transparentNavBar) {
                setBackgroundColor(Color.TRANSPARENT)
            } else {
                setBackgroundColor(context.bottomBackground)
                elevation = context.elevation
            }
            binding.cbSelectedAll.setTextColor(primaryTextColor)
            binding.cbSelectedAll.typeface = context.uiTypeface()
            binding.btnRevertSelection.typeface = context.uiTypeface()
            binding.btnSelectActionMain.typeface = context.uiTypeface()
            TintHelper.setTint(binding.cbSelectedAll, context.accentColor, !bgIsLight)
            // Native frame remains the only click/tooltip/pressed/accessibility owner.
            binding.ivMenuMore.bindArtwork(binding.ivMenuMoreArtwork) {
                val tint = ComposeColor(menuTint.intValue)
                MenuIconView(
                    icon = MenuIcon.Painted(painterResource(R.drawable.ic_more_vert)),
                    colors = MenuIconColors(tint, tint),
                    size = 24.dp,
                    scale = MenuIconScale.Fit
                )
            }
            binding.cbSelectedAll.setOnUserCheckedChangeListener { isChecked ->
                callBack?.selectAll(isChecked)
            }
            binding.btnRevertSelection.setOnClickListener { callBack?.revertSelection() }
            binding.btnSelectActionMain.setOnClickListener { callBack?.onClickSelectBarMainAction() }
            binding.ivMenuMore.setOnClickListener {
                if (!binding.ivMenuMore.isEnabled || !binding.ivMenuMore.isClickable) return@setOnClickListener
                val menu = selMenu ?: return@setOnClickListener
                modernMenuPopup = ModernActionPopup.show(
                    binding.ivMenuMore,
                    menu.visibleActions(),
                    modernMenuPopup
                )
            }
            binding.ivMenuMore.isEnabled = false
            binding.ivMenuMore.isClickable = false
            applyNavigationBarPadding()
        }
    }

    override fun onDetachedFromWindow() {
        modernMenuPopup?.dismiss()
        modernMenuPopup = null
        super.onDetachedFromWindow()
    }

    fun setMainActionText(text: String) = binding.run {
        btnSelectActionMain.text = text
        btnSelectActionMain.visible()
    }

    fun setMainActionText(@StringRes id: Int) = binding.run {
        btnSelectActionMain.setText(id)
        btnSelectActionMain.visible()
    }

    fun inflateMenu(@MenuRes resId: Int): Menu? {
        val popupMenu = PopupMenu(context, binding.ivMenuMore)
        popupMenu.inflate(resId)
        selMenu = popupMenu.menu
        binding.ivMenuMore.visible()
        return selMenu
    }

    fun setCallBack(callBack: CallBack) {
        this.callBack = callBack
    }

    fun setOnMenuItemClickListener(listener: MenuItem.OnMenuItemClickListener) {
        menuItemClickListener = listener
    }

    private fun Menu.visibleActions(): List<ModernActionPopup.Action> {
        val actions = mutableListOf<ModernActionPopup.Action>()
        for (index in 0 until size()) {
            val item = getItem(index)
            if (item.isVisible) {
                actions.add(
                    ModernActionPopup.Action(
                        title = item.title.toString(),
                        checked = item.isChecked,
                        enabled = item.isEnabled
                    ) {
                        // Popup action is posted after dismissal begins. Recheck
                        // the live selection and item owner before invoking it.
                        if (selMenu === this && binding.ivMenuMore.isEnabled &&
                            binding.ivMenuMore.isClickable && item.isEnabled && item.isVisible
                        ) {
                            menuItemClickListener?.onMenuItemClick(item)
                        }
                    }
                )
            }
        }
        return actions
    }

    fun upCountView(selectCount: Int, allCount: Int) = binding.run {
        if (selectCount == 0) {
            cbSelectedAll.isChecked = false
        } else {
            cbSelectedAll.isChecked = selectCount >= allCount
        }

        //重置全选的文字
        if (cbSelectedAll.isChecked) {
            cbSelectedAll.text = context.getString(
                R.string.select_cancel_count,
                selectCount,
                allCount
            )
        } else {
            cbSelectedAll.text = context.getString(
                R.string.select_all_count,
                selectCount,
                allCount
            )
        }
        setMenuClickable(selectCount > 0)
    }

    private fun setMenuClickable(isClickable: Boolean) = binding.run {
        btnRevertSelection.isEnabled = isClickable
        btnRevertSelection.isClickable = isClickable
        btnSelectActionMain.isEnabled = isClickable
        btnSelectActionMain.isClickable = isClickable
        menuTint.intValue = if (isClickable) primaryTextColor else disabledColor
        ivMenuMore.isEnabled = isClickable
        ivMenuMore.isClickable = isClickable
        if (!isClickable) {
            modernMenuPopup?.dismiss()
            modernMenuPopup = null
        }
    }

    interface CallBack {

        fun selectAll(selectAll: Boolean)

        fun revertSelection()

        fun onClickSelectBarMainAction() {}
    }
}


/** An XML-native menu anchor with one passive Compose artwork child only while
 * attached and actually shown. The original FrameLayout retains all actions,
 * background/pressed state, geometry, label and focus; the glyph owns none. */
class NativeMenuArtworkHost @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {
    private var boundArtwork: ComposeView? = null
    private var artworkParams: ViewGroup.LayoutParams? = null
    private var artworkContent: (@Composable () -> Unit)? = null
    private var attachedToHierarchy = false
    private var changingArtwork = false
    private var pageArtworkAllowed = true
    private var pageInteractionAllowed = true

    /** Optional containing page lease. Existing standalone anchors stay unmanaged. */
    internal fun setPageAdmission(render: Boolean, interactive: Boolean) {
        if (pageArtworkAllowed == render && pageInteractionAllowed == interactive) return
        pageArtworkAllowed = render
        pageInteractionAllowed = interactive
        if (!interactive) {
            isPressed = false
            cancelPendingInputEvents()
        }
        syncArtworkVisibility()
    }

    init {
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        isFocusable = true
    }

    fun bindArtwork(artwork: ComposeView, content: @Composable () -> Unit) {
        check(boundArtwork == null && artwork.parent === this)
        artwork.isClickable = false
        artwork.isFocusable = false
        artwork.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        artwork.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        artworkParams = artwork.layoutParams
        artworkContent = content
        // The XML child provides binding IDs and geometry, not eager composition.
        removeView(artwork)
        boundArtwork = artwork
        syncArtworkVisibility()
    }

    private fun syncArtworkVisibility() {
        val artwork = boundArtwork ?: return
        if (changingArtwork) return
        changingArtwork = true
        try {
            if (pageArtworkAllowed && attachedToHierarchy && isAttachedToWindow && isShown && windowVisibility == View.VISIBLE) {
                if (artwork.parent == null) {
                    // Only mount/setContent under the actual visible native owner.
                    artwork.setContent(checkNotNull(artworkContent))
                    addView(artwork, checkNotNull(artworkParams))
                }
            } else {
                releaseArtwork()
            }
        } finally {
            changingArtwork = false
        }
    }

    private fun releaseArtwork() {
        val artwork = boundArtwork ?: return
        if (artwork.parent === this) {
            artwork.disposeComposition()
            removeView(artwork)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attachedToHierarchy = true
        syncArtworkVisibility()
    }

    override fun onDetachedFromWindow() {
        attachedToHierarchy = false
        releaseArtwork()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncArtworkVisibility()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        syncArtworkVisibility()
    }

    // A passive child must never acquire the native menu anchor's pointer stream.
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean =
        pageInteractionAllowed && super.dispatchTouchEvent(ev)

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean =
        pageInteractionAllowed && super.dispatchKeyEvent(event)

    override fun performClick(): Boolean = pageInteractionAllowed && super.performClick()
    override fun performLongClick(): Boolean = pageInteractionAllowed && super.performLongClick()
    override fun performLongClick(x: Float, y: Float): Boolean = pageInteractionAllowed && super.performLongClick(x, y)

    override fun getAccessibilityClassName(): CharSequence = "android.widget.ImageButton"
}
