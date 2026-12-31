package io.legado.app.ui.widget

import io.legado.app.ui.widget.compose.AppDialogSurfaceRole
import io.legado.app.ui.widget.compose.setLegadoContent
import android.content.Context
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.annotation.MenuRes
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect as ComposeRect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiCorner
import io.legado.app.ui.widget.compose.LegadoMiuixChoiceRow
import io.legado.app.ui.widget.compose.installViewTreeOwnersFrom
import io.legado.app.ui.widget.compose.rememberAppDialogStyle
import io.legado.app.ui.widget.compose.toMiuixPalette
import io.legado.app.utils.activity
import io.legado.app.utils.dpToPx

/** Strict Compose owner only; existing native popup dismissal is unchanged. */
enum class StrictPopupCloseReason { Cancelled, Detached, Selected }

internal fun shouldRestoreStrictPopupFocus(reason: StrictPopupCloseReason,
    wasFocused: Boolean, currentOwner: Boolean, sameFocusedWindow: Boolean): Boolean =
    reason == StrictPopupCloseReason.Cancelled && wasFocused && currentOwner && sameFocusedWindow

object ModernActionPopup {

    private const val MIN_WIDTH_DP = 124
    private const val MAX_WIDTH_DP = 244
    private const val ROW_HEIGHT_DP = 44

    data class Action(
        val title: String,
        val description: String? = null,
        val iconName: String? = null,
        val checked: Boolean = false,
        val enabled: Boolean = true,
        val persistent: Boolean = false,  // true = 点击不关闭弹窗，就地更新状态
        val invoke: () -> Unit
    )

    class Handle internal constructor(
        private val visibleState: MutableState<Boolean>,
        private val overlay: ComposeView,
        private val host: ViewGroup,
        private val backCallback: OnBackPressedCallback?,
        private val anchor: View,
        private val anchorDetachListener: View.OnAttachStateChangeListener,
        private val hostDetachListener: View.OnAttachStateChangeListener,
        private val snapDismiss: Boolean? = null,
        private val onClosed: ((StrictPopupCloseReason) -> Unit)? = null,
        private val strictActionOwner: (() -> Boolean)? = null,
    ) {
        private val strictDispatch = strictActionOwner?.let { StrictPopupDispatch() }
        private var dismissed = false
        val isShowing: Boolean
            get() = !dismissed && overlay.parent != null

        /** A scoped navigation owner can distinguish a dismissed popup
         * from its still-attached exit animation, without changing dismissal. */
        val hasAttachedOverlay: Boolean
            get() = overlay.parent === host

        private fun retire() {
            dismissed = true
            visibleState.value = false
            backCallback?.remove()
            anchor.removeOnAttachStateChangeListener(anchorDetachListener)
            host.removeOnAttachStateChangeListener(hostDetachListener)
        }

        fun dismiss() = dismiss(StrictPopupCloseReason.Cancelled)

        internal fun dismissForDetach() = dismiss(StrictPopupCloseReason.Detached)

        private fun dismiss(reason: StrictPopupCloseReason) {
            if (dismissed || strictDispatch?.cancel() == false) return
            retire()
            val delay = if (snapDismiss ?: AppConfig.isEInkMode) 0L else 170L
            val removeOverlay = Runnable {
                if (overlay.parent === host) host.removeView(overlay)
                onClosed?.invoke(reason)
            }
            // A Compose caller's close lease must complete even when its host
            // already detached; legacy posted-removal semantics remain intact.
            if (onClosed != null) {
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(removeOverlay, delay)
            } else overlay.postDelayed(removeOverlay, delay)
        }

        /** One queued action for this exact strict owner. Back/detach can
         * cancel until dispatch begins. The owner lease remains held through
         * the callback, even though its overlay is already removed. */
        internal fun dispatchStrict(action: Action) {
            val dispatch = strictDispatch ?: return
            val owner = strictActionOwner ?: return
            if (dismissed || !action.enabled || action.persistent || !owner() || !dispatch.claim()) return
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (!owner() || !isShowing) {
                    dismissForDetach()
                    return@post
                }
                if (!dispatch.begin()) return@post
                retire()
                var reason = StrictPopupCloseReason.Detached
                try {
                    if (overlay.parent === host) host.removeView(overlay)
                    if (owner()) {
                        reason = StrictPopupCloseReason.Selected
                        action.invoke()
                    }
                } finally {
                    dispatch.finish()
                    onClosed?.invoke(reason)
                }
            }
        }
    }

    private data class AnchorSnapshot(
        val anchorLeft: Int,
        val anchorTop: Int,
        val anchorRight: Int,
        val anchorBottom: Int,
        val hostWidth: Int,
        val hostHeight: Int,
        val maxWidthPx: Int,
        val maxHeightPx: Int,
        val fallbackWidthPx: Int,
        val fallbackHeightPx: Int
    )

    fun show(
        anchor: View,
        actions: List<Action>,
        previousPopup: Handle? = null,
        maxHeightRatio: Float = 0.62f,
        bottomGapDp: Int = 8
    ): Handle? {
        if (actions.isEmpty()) return previousPopup
        val host = anchor.rootView as? ViewGroup
            ?: anchor.activity?.window?.decorView as? ViewGroup
            ?: return previousPopup
        val snapshot = calculateAnchorSnapshot(anchor, host, actions, maxHeightRatio, bottomGapDp)
        return showOnHost(anchor, host, snapshot, actions, previousPopup,
            anchor.activity?.onBackPressedDispatcher, null, false, null)
    }

    /**
     * A genuine Compose child has bounds, not a platform ImageButton. Anchor
     * in the actual LocalView's window/root, including nested dialogs, with
     * the real view-tree back owner (never the parent Activity decor guess).
     */
    fun show(
        anchorHost: View,
        anchorBoundsInWindow: IntRect,
        actions: List<Action>,
        previousPopup: Handle? = null,
        maxHeightRatio: Float = 0.62f,
        bottomGapDp: Int = 8,
        onClosed: (StrictPopupCloseReason) -> Unit,
        canDispatch: () -> Boolean,
    ): Handle? {
        // Strict reduced menus only contain one-shot rows. Keep the legacy
        // persistent-menu implementations at their original owners.
        if (actions.isEmpty() || actions.any { it.persistent } || !anchorHost.isAttachedToWindow) return null
        val host = anchorHost.rootView as? ViewGroup ?: return null
        if (!host.isAttachedToWindow || host.windowToken != anchorHost.windowToken) return null
        val backOwner = anchorHost.findViewTreeOnBackPressedDispatcherOwner() ?: return null
        val windowToken = anchorHost.windowToken ?: return null
        val location = IntArray(2).also(host::getLocationInWindow)
        val bounds = popupAnchorInHost(anchorBoundsInWindow, location[0], location[1],
            host.width, host.height) ?: return null
        val snapshot = calculateAnchorSnapshotFromCoords(bounds.left, bounds.top, bounds.right, bounds.bottom,
            host, actions, maxHeightRatio, bottomGapDp)
        return showOnHost(anchorHost, host, snapshot, actions, previousPopup,
            backOwner.onBackPressedDispatcher,
            snapMotion = true, strictComposeOwner = true, onClosed = onClosed,
            strictActionOwner = {
                anchorHost.isAttachedToWindow && host.isAttachedToWindow &&
                    anchorHost.rootView === host && anchorHost.windowToken == windowToken &&
                    host.windowToken == windowToken &&
                    anchorHost.findViewTreeOnBackPressedDispatcherOwner() === backOwner &&
                    canDispatch()
            })
    }

    private fun showOnHost(
        anchor: View,
        host: ViewGroup,
        snapshot: AnchorSnapshot,
        actions: List<Action>,
        previousPopup: Handle?,
        backDispatcher: OnBackPressedDispatcher?,
        snapMotion: Boolean?,
        strictComposeOwner: Boolean,
        onClosed: ((StrictPopupCloseReason) -> Unit)?,
        strictActionOwner: (() -> Boolean)? = null,
    ): Handle? {
        previousPopup?.dismiss()
        val visibleState = mutableStateOf(false)
        var handle: Handle? = null
        val overlay = ComposeView(host.context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            installViewTreeOwnersFrom(anchor, host.context)
            isFocusable = true
            isFocusableInTouchMode = true
            setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    handle?.dismiss()
                    true
                } else {
                    false
                }
            }
        }
        val anchorDetachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                handle?.dismissForDetach()
            }
        }
        val hostDetachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                handle?.dismissForDetach()
            }
        }
        anchor.addOnAttachStateChangeListener(anchorDetachListener)
        host.addOnAttachStateChangeListener(hostDetachListener)
        val backCallback = backDispatcher?.let { dispatcher ->
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    handle?.dismiss()
                }
            }.also { dispatcher.addCallback(it) }
        }
        val created = Handle(
            visibleState = visibleState,
            overlay = overlay,
            host = host,
            backCallback = backCallback,
            anchor = anchor,
            anchorDetachListener = anchorDetachListener,
            hostDetachListener = hostDetachListener,
            snapDismiss = snapMotion,
            onClosed = onClosed,
            strictActionOwner = strictActionOwner,
        )
        handle = created
        if (strictComposeOwner) {
            overlay.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) {
                    // External host/overlay removal also retires the real lease.
                    created.dismissForDetach()
                }
            })
        }
        overlay.setLegadoContent {
            ModernActionPopupOverlay(
                snapshot = snapshot,
                actions = actions,
                visible = visibleState.value,
                onDismiss = created::dismiss,
                snapMotion = snapMotion,
                strictAction = if (strictComposeOwner) created::dispatchStrict else null
            )
        }
        host.addView(
            overlay,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        overlay.requestFocus()
        overlay.post {
            if (!strictComposeOwner || created.isShowing) visibleState.value = true
        }
        return created
    }

    fun showFromMenu(
        anchor: View,
        @MenuRes menuRes: Int,
        previousPopup: Handle? = null,
        maxHeightRatio: Float = 0.62f,
        bottomGapDp: Int = 8,
        prepare: (Menu.() -> Unit)? = null,
        onClick: (MenuItem) -> Boolean
    ): Handle? {
        val popupMenu = PopupMenu(anchor.context, anchor)
        popupMenu.inflate(menuRes)
        prepare?.invoke(popupMenu.menu)
        val actions = mutableListOf<Action>()
        for (index in 0 until popupMenu.menu.size()) {
            val item = popupMenu.menu.getItem(index)
            if (item.isVisible) {
                actions.add(
                    Action(
                        title = item.title.toString(),
                        checked = item.isChecked,
                        enabled = item.isEnabled
                    ) {
                        onClick(item)
                    }
                )
            }
        }
        return show(anchor, actions, previousPopup, maxHeightRatio, bottomGapDp)
    }

    /**
     * 多态重载：通过 Compose 坐标显示弹出菜单，不需要 View 锚点
     * @param context 上下文
     * @param anchorLeft 锚点左边界（相对于 host 的像素坐标）
     * @param anchorTop 锚点上边界
     * @param anchorRight 锚点右边界
     * @param anchorBottom 锚点下边界
     * @param actions 菜单项列表
     */
    fun show(
        context: Context,
        anchorLeft: Int,
        anchorTop: Int,
        anchorRight: Int,
        anchorBottom: Int,
        actions: List<Action>,
        previousPopup: Handle? = null,
        maxHeightRatio: Float = 0.62f,
        bottomGapDp: Int = 8
    ): Handle? {
        if (actions.isEmpty()) return previousPopup
        val host = (context as? android.app.Activity)
            ?.window?.decorView as? ViewGroup
            ?: return previousPopup
        val snapshot = calculateAnchorSnapshotFromCoords(
            anchorLeft, anchorTop, anchorRight, anchorBottom,
            host, actions, maxHeightRatio, bottomGapDp
        )
        previousPopup?.dismiss()
        val visibleState = mutableStateOf(false)
        var handle: Handle? = null
        val overlay = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            installViewTreeOwnersFrom(host, context)
            isFocusable = true
            isFocusableInTouchMode = true
            setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    handle?.dismiss()
                    true
                } else {
                    false
                }
            }
        }
        val hostDetachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                handle?.dismiss()
            }
        }
        host.addOnAttachStateChangeListener(hostDetachListener)
        val backCallback = (context as? androidx.activity.ComponentActivity)?.let { activity ->
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    handle?.dismiss()
                }
            }.also { activity.onBackPressedDispatcher.addCallback(it) }
        }
        // 创建一个不可见的锚点 View 用于生命周期管理
        val dummyAnchor = View(context)
        handle = Handle(
            visibleState = visibleState,
            overlay = overlay,
            host = host,
            backCallback = backCallback,
            anchor = dummyAnchor,
            anchorDetachListener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) = Unit
            },
            hostDetachListener = hostDetachListener
        )
        overlay.setLegadoContent {
            ModernActionPopupOverlay(
                snapshot = snapshot,
                actions = actions,
                visible = visibleState.value,
                onDismiss = handle::dismiss
            )
        }
        host.addView(
            overlay,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        overlay.requestFocus()
        overlay.post {
            visibleState.value = true
        }
        return handle
    }

    /**
     * 多态重载：通过 Compose 坐标显示菜单（从菜单资源）
     */
    fun showFromMenu(
        context: Context,
        anchorLeft: Int,
        anchorTop: Int,
        anchorRight: Int,
        anchorBottom: Int,
        @MenuRes menuRes: Int,
        previousPopup: Handle? = null,
        maxHeightRatio: Float = 0.62f,
        bottomGapDp: Int = 8,
        prepare: (Menu.() -> Unit)? = null,
        onClick: (MenuItem) -> Boolean
    ): Handle? {
        val popupMenu = PopupMenu(context, null)
        popupMenu.inflate(menuRes)
        prepare?.invoke(popupMenu.menu)
        val actions = mutableListOf<Action>()
        for (index in 0 until popupMenu.menu.size()) {
            val item = popupMenu.menu.getItem(index)
            if (item.isVisible) {
                actions.add(
                    Action(
                        title = item.title.toString(),
                        checked = item.isChecked,
                        enabled = item.isEnabled
                    ) {
                        onClick(item)
                    }
                )
            }
        }
        return show(context, anchorLeft, anchorTop, anchorRight, anchorBottom, actions, previousPopup, maxHeightRatio, bottomGapDp)
    }

    private fun calculateAnchorSnapshotFromCoords(
        anchorLeft: Int,
        anchorTop: Int,
        anchorRight: Int,
        anchorBottom: Int,
        host: ViewGroup,
        actions: List<Action>,
        maxHeightRatio: Float,
        bottomGapDp: Int
    ): AnchorSnapshot {
        val gap = 8.dpToPx()
        val bottomGap = bottomGapDp.dpToPx()
        val hostWidth = host.width.takeIf { it > 0 } ?: host.rootView.width
        val hostHeight = host.height.takeIf { it > 0 } ?: host.rootView.height
        val safeHostHeight = host.safePopupHostHeight(hostHeight)
        val belowSpace = safeHostHeight - anchorBottom - gap - bottomGap
        val aboveSpace = anchorTop - gap
        val usableHeight = (safeHostHeight - gap * 2 - bottomGap).coerceAtLeast(1)
        val minimumHeight = minOf(72.dpToPx(), usableHeight).coerceAtLeast(1)
        val anchorSpace = maxOf(belowSpace, aboveSpace).coerceIn(
            minOf(48.dpToPx(), usableHeight).coerceAtLeast(1),
            usableHeight
        )
        val ratio = maxHeightRatio.coerceIn(0.35f, 0.9f)
        val ratioHeight = (usableHeight * ratio).toInt().coerceAtLeast(minimumHeight)
        val maxHeight = minOf(anchorSpace, ratioHeight)
            .coerceAtLeast(minimumHeight)
            .coerceAtMost(usableHeight)
        val maxWidth = (hostWidth - gap * 2).coerceAtLeast(1)
        val fallbackWidth = estimatePanelWidthPx(actions, maxWidth)
        val rowHeight = ROW_HEIGHT_DP.dpToPx()
        val fallbackHeight = minOf(
            maxHeight,
            (actions.size * rowHeight + 12.dpToPx()).coerceAtLeast(minimumHeight)
        )
        return AnchorSnapshot(
            anchorLeft = anchorLeft,
            anchorTop = anchorTop,
            anchorRight = anchorRight,
            anchorBottom = anchorBottom,
            hostWidth = hostWidth,
            hostHeight = safeHostHeight,
            maxWidthPx = maxWidth,
            maxHeightPx = maxHeight,
            fallbackWidthPx = fallbackWidth,
            fallbackHeightPx = fallbackHeight
        )
    }

    @Composable
    private fun ModernActionPopupOverlay(
        snapshot: AnchorSnapshot,
        actions: List<Action>,
        visible: Boolean,
        onDismiss: () -> Unit,
        snapMotion: Boolean? = null,
        strictAction: ((Action) -> Unit)? = null,
    ) {
        val style = rememberAppDialogStyle(AppDialogSurfaceRole.Menu)
        val palette = style.toMiuixPalette()
        val panelShape = RoundedCornerShape(style.panelRadius)
        val context = LocalContext.current
        // 仅当主题确实设置了面板边框色才画边框；无边框主题不应再显描边线。
        val hasPanelBorder = UiCorner.panelBorderColor(context) != null
        // 跟踪 persistent 项的 checked 状态
        var checkedStates by remember { mutableStateOf(actions.map { it.checked }) }
        val density = LocalDensity.current
        val maxHeightDp = with(density) { snapshot.maxHeightPx.toDp() }
        var panelSize by remember { mutableStateOf(IntSize.Zero) }
        var panelBounds by remember { mutableStateOf<ComposeRect?>(null) }
        val panelWidth = panelSize.width.takeIf { it > 0 } ?: snapshot.fallbackWidthPx
        val panelHeight = panelSize.height.takeIf { it > 0 } ?: snapshot.fallbackHeightPx
        val panelOffset = calculatePanelOffset(snapshot, panelWidth, panelHeight)
        val panelTransformOrigin = calculateTransformOrigin(snapshot, panelOffset, panelWidth, panelHeight)
        val progress by animateFloatAsState(
            targetValue = if (visible) 1f else 0f,
            animationSpec = tween(
                durationMillis = if (snapMotion ?: AppConfig.isEInkMode) 0 else 150,
                easing = FastOutSlowInEasing
            ),
            label = "modernActionPopup"
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(panelBounds) {
                    detectTapGestures { tap ->
                        val bounds = panelBounds
                        if (bounds == null || !bounds.contains(tap)) {
                            onDismiss()
                        }
                    }
                }
        ) {
            CompositionLocalProvider(
                LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = style.bodyFontFamily)
            ) {
                Surface(
                    modifier = Modifier
                        .offset { panelOffset }
                        .width(with(density) { snapshot.fallbackWidthPx.toDp() })
                        .heightIn(max = maxHeightDp)
                        .onSizeChanged { panelSize = it }
                        .onGloballyPositioned { panelBounds = it.boundsInRoot() }
                        .graphicsLayer {
                            alpha = progress
                            transformOrigin = panelTransformOrigin
                            scaleX = 0.96f + 0.04f * progress
                            scaleY = 0.96f + 0.04f * progress
                            translationY = (if (panelOffset.y >= snapshot.anchorBottom) -6f else 6f) *
                                (1f - progress)
                        }
                        // 边框放在 graphicsLayer 之后，随弹出动画一起淡入，不再先于动画整条显示。
                        .then(
                            if (hasPanelBorder) Modifier.border(1.dp, style.stroke, panelShape)
                            else Modifier
                        ),
                    shape = panelShape,
                    color = style.surface,
                    contentColor = style.primaryText,
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .heightIn(max = maxHeightDp)
                            .padding(6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        itemsIndexed(
                            items = actions,
                            key = { index, action -> "${action.title}#$index" }
                        ) { index, action ->
                            val isChecked = if (action.persistent) {
                                checkedStates.getOrElse(index) { action.checked }
                            } else {
                                action.checked
                            }
                            LegadoMiuixChoiceRow(
                                text = action.title,
                                selected = isChecked,
                                palette = palette,
                                onClick = {
                                    if (!action.enabled) return@LegadoMiuixChoiceRow
                                    if (strictAction != null) {
                                        strictAction(action)
                                        return@LegadoMiuixChoiceRow
                                    }
                                    if (action.persistent) {
                                        // 不关闭弹窗，就地更新状态
                                        checkedStates = checkedStates.toMutableList().apply {
                                            set(index, !isChecked)
                                        }
                                        anchorPostAction(action.invoke)
                                    } else {
                                        onDismiss()
                                        anchorPostAction(action.invoke)
                                    }
                                },
                                minHeight = 42.dp,
                                compact = true,
                                showSelectedMark = action.checked || action.persistent,
                                enabled = action.enabled,
                                description = action.description,
                                leadingIconName = action.iconName,
                                textAlign = TextAlign.Start
                            )
                        }
                    }
                }
            }
        }
    }

    private fun anchorPostAction(action: () -> Unit) {
        android.os.Handler(android.os.Looper.getMainLooper()).post(action)
    }

    private fun calculateAnchorSnapshot(
        anchor: View,
        host: ViewGroup,
        actions: List<Action>,
        maxHeightRatio: Float,
        bottomGapDp: Int
    ): AnchorSnapshot {
        val gap = 8.dpToPx()
        val bottomGap = bottomGapDp.dpToPx()
        val hostLocation = IntArray(2)
        val anchorLocation = IntArray(2)
        host.getLocationOnScreen(hostLocation)
        anchor.getLocationOnScreen(anchorLocation)
        val hostWidth = host.width.takeIf { it > 0 } ?: anchor.rootView.width
        val hostHeight = host.height.takeIf { it > 0 } ?: anchor.rootView.height
        val safeHostHeight = host.safePopupHostHeight(hostHeight)
        val anchorLeft = anchorLocation[0] - hostLocation[0]
        val anchorTop = anchorLocation[1] - hostLocation[1]
        val anchorRight = anchorLeft + anchor.width
        val anchorBottom = anchorTop + anchor.height
        val belowSpace = safeHostHeight - anchorBottom - gap - bottomGap
        val aboveSpace = anchorTop - gap
        val usableHeight = (safeHostHeight - gap * 2 - bottomGap).coerceAtLeast(1)
        val minimumHeight = minOf(72.dpToPx(), usableHeight).coerceAtLeast(1)
        val anchorSpace = maxOf(belowSpace, aboveSpace).coerceIn(
            minOf(48.dpToPx(), usableHeight).coerceAtLeast(1),
            usableHeight
        )
        val ratio = maxHeightRatio.coerceIn(0.35f, 0.9f)
        val ratioHeight = (usableHeight * ratio).toInt().coerceAtLeast(minimumHeight)
        val maxHeight = minOf(anchorSpace, ratioHeight)
            .coerceAtLeast(minimumHeight)
            .coerceAtMost(usableHeight)
        val maxWidth = (hostWidth - gap * 2).coerceAtLeast(1)
        val fallbackWidth = estimatePanelWidthPx(actions, maxWidth)
        val rowHeight = ROW_HEIGHT_DP.dpToPx()
        val fallbackHeight = minOf(
            maxHeight,
            (actions.size * rowHeight + 12.dpToPx()).coerceAtLeast(minimumHeight)
        )
        return AnchorSnapshot(
            anchorLeft = anchorLeft,
            anchorTop = anchorTop,
            anchorRight = anchorRight,
            anchorBottom = anchorBottom,
            hostWidth = hostWidth,
            hostHeight = safeHostHeight,
            maxWidthPx = maxWidth,
            maxHeightPx = maxHeight,
            fallbackWidthPx = fallbackWidth,
            fallbackHeightPx = fallbackHeight
        )
    }

    private fun calculatePanelOffset(
        snapshot: AnchorSnapshot,
        panelWidth: Int,
        panelHeight: Int
    ): IntOffset {
        val gap = 4.dpToPx()
        val desiredX = snapshot.anchorRight - panelWidth
        val x = desiredX.coerceIn(
            gap,
            (snapshot.hostWidth - panelWidth - gap).coerceAtLeast(gap)
        )
        val belowY = snapshot.anchorBottom + gap
        val aboveY = snapshot.anchorTop - panelHeight - gap
        val hasRoomBelow = belowY + panelHeight <= snapshot.hostHeight - gap
        val y = if (hasRoomBelow || aboveY < gap) {
            belowY
        } else {
            aboveY
        }.coerceIn(
            gap,
            (snapshot.hostHeight - panelHeight - gap).coerceAtLeast(gap)
        )
        return IntOffset(x, y)
    }

    private fun calculateTransformOrigin(
        snapshot: AnchorSnapshot,
        panelOffset: IntOffset,
        panelWidth: Int,
        panelHeight: Int
    ): TransformOrigin {
        val anchorCenterX = (snapshot.anchorLeft + snapshot.anchorRight) / 2f
        val anchorCenterY = (snapshot.anchorTop + snapshot.anchorBottom) / 2f
        val pivotX = ((anchorCenterX - panelOffset.x) / panelWidth.coerceAtLeast(1))
            .coerceIn(0f, 1f)
        val pivotY = ((anchorCenterY - panelOffset.y) / panelHeight.coerceAtLeast(1))
            .coerceIn(0f, 1f)
        return TransformOrigin(pivotX, pivotY)
    }

    private fun estimatePanelWidthPx(actions: List<Action>, maxWidthPx: Int): Int {
        val longest = actions.maxOfOrNull { it.title.length } ?: 0
        val estimatedDp = (56 + longest.coerceAtMost(14) * 13)
            .coerceIn(MIN_WIDTH_DP, MAX_WIDTH_DP)
        return minOf(estimatedDp.dpToPx(), maxWidthPx).coerceAtLeast(1)
    }

    private fun View.safePopupHostHeight(hostHeight: Int): Int {
        val navigationBottom = ViewCompat.getRootWindowInsets(this)
            ?.getInsets(WindowInsetsCompat.Type.navigationBars())
            ?.bottom ?: 0
        return (hostHeight - navigationBottom).coerceAtLeast(1)
    }
}

/** Translate actual window-relative Compose bounds into the same host's local
 * rectangle. Reject empty/detached geometry before showing any popup. */
internal fun popupAnchorInHost(bounds: IntRect, hostWindowX: Int, hostWindowY: Int,
    hostWidth: Int, hostHeight: Int): IntRect? {
    if (hostWidth <= 0 || hostHeight <= 0 || bounds.right <= bounds.left || bounds.bottom <= bounds.top) return null
    fun local(value: Int, origin: Int, extent: Int): Int =
        (value.toLong() - origin).coerceIn(0L, extent.toLong()).toInt()
    val left = local(bounds.left, hostWindowX, hostWidth)
    val top = local(bounds.top, hostWindowY, hostHeight)
    val right = local(bounds.right, hostWindowX, hostWidth)
    val bottom = local(bounds.bottom, hostWindowY, hostHeight)
    return if (right > left && bottom > top) IntRect(left, top, right, bottom) else null
}

/** Strict popup's main-thread action claim; no second dispatch and no
 * action after pre-dispatch cancellation. Overlay and lease owners close
 * separately so callbacks retain the lease until completion. */
internal class StrictPopupDispatch {
    private enum class State { Active, Pending, Dispatching, Closed }
    private var state = State.Active
    fun claim(): Boolean {
        if (state != State.Active) return false
        state = State.Pending
        return true
    }
    fun begin(): Boolean {
        if (state != State.Pending) return false
        state = State.Dispatching
        return true
    }
    fun cancel(): Boolean {
        if (state == State.Dispatching || state == State.Closed) return false
        state = State.Closed
        return true
    }
    fun finish() { check(state == State.Dispatching); state = State.Closed }
}
