package io.legado.app.ui.main

import androidx.annotation.DrawableRes
import androidx.compose.material3.MaterialTheme
import android.view.View
import android.view.ViewTreeObserver
import android.graphics.Rect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import io.legado.app.R
import io.legado.app.help.config.NavigationBarIconConfig
import io.legado.app.ui.widget.compose.menuicon.MenuIcon
import io.legado.app.ui.widget.compose.menuicon.MenuIconColors
import io.legado.app.ui.widget.compose.menuicon.MenuIconLocalAsset
import io.legado.app.ui.widget.compose.menuicon.MenuIconResultState
import io.legado.app.ui.widget.compose.menuicon.MenuIconResultPhase
import io.legado.app.ui.widget.compose.menuicon.MenuIconScale
import io.legado.app.ui.widget.compose.menuicon.MenuIconView

/** Immutable selection data, no native Drawable state or disk work in composition. */
internal data class HomeMenuIconSpec(
    @DrawableRes val normalRes: Int,
    @DrawableRes val selectedRes: Int = normalRes,
    val normalAsset: MenuIconLocalAsset? = null,
    val selectedAsset: MenuIconLocalAsset? = null,
) {
    fun candidates(selected: Boolean): List<MenuIconLocalAsset> =
        (if (selected) listOfNotNull(selectedAsset, normalAsset) else listOfNotNull(normalAsset)).distinct()
    fun asset(selected: Boolean): MenuIconLocalAsset? = candidates(selected).firstOrNull()
}

internal fun homeMenuIconSpec(key: String, assets: Map<String, MenuIconLocalAsset>): HomeMenuIconSpec {
    val (normal, selected) = when (key) {
        "bookshelf" -> R.drawable.ic_bottom_books_e to R.drawable.ic_bottom_books_s
        "discovery" -> R.drawable.ic_bottom_explore_e to R.drawable.ic_bottom_explore_s
        "rss" -> R.drawable.ic_bottom_rss_feed_e to R.drawable.ic_bottom_rss_feed_s
        "readRecord" -> R.drawable.ic_bottom_read_record_e to R.drawable.ic_bottom_read_record_s
        "my" -> R.drawable.ic_bottom_person_e to R.drawable.ic_bottom_person_s
        "ai" -> R.drawable.ic_bottom_ai_assistant to R.drawable.ic_bottom_ai_assistant
        else -> R.drawable.ic_search to R.drawable.ic_search
    }
    return if (key == NavigationBarIconConfig.EXTRA_SEARCH) HomeMenuIconSpec(normal, selected,
        assets[NavigationBarIconConfig.singleIconAssetKey(key)])
    else HomeMenuIconSpec(normal,selected,assets[NavigationBarIconConfig.iconAssetKey(key,false)],
        assets[NavigationBarIconConfig.iconAssetKey(key,true)])
}

internal fun homeMenuIconKey(menuId: Int): String = when (menuId) {
    R.id.menu_bookshelf -> "bookshelf"
    R.id.menu_discovery -> "discovery"
    R.id.menu_rss -> "rss"
    R.id.menu_read_record -> "readRecord"
    R.id.menu_my_config -> "my"
    R.id.menu_ai -> "ai"
    else -> NavigationBarIconConfig.EXTRA_SEARCH
}

@Composable
internal fun HomeMenuIconView(spec: HomeMenuIconSpec, size: Dp, selected: Boolean, enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onResultChanged: ((MenuIconResultState) -> Unit)? = null, modifier: Modifier = Modifier,
    active: Boolean = LocalHomeMenuIconActive.current, onStockFallbackDrawn:(()->Unit)? = null) {
    val fallback = MenuIcon.Painted(painterResource(spec.normalRes), painterResource(spec.selectedRes))
    val candidates = remember(spec, selected, active) { if(active) spec.candidates(selected) else emptyList() }
    var attempt by remember(spec, selected, active) { mutableIntStateOf(0) }
    val currentAttempt = attempt
    val icon = candidates.getOrNull(currentAttempt)?.let { MenuIcon.Local(it, fallback) } ?: fallback
    // Actual draw witness, never a phase/lifecycle prediction. Only terminal
    // builtin drawing can remove the conservative custom candidate exclusion.
    val actualModifier=if(icon is MenuIcon.Builtin && candidates.isNotEmpty() && onStockFallbackDrawn!=null)
        modifier.drawWithContent { drawContent(); onStockFallbackDrawn() } else modifier
    MenuIconView(icon=icon,modifier=actualModifier,selected=selected,enabled=enabled,size=size,
        scale=if(icon is MenuIcon.Local) MenuIconScale.Inside else MenuIconScale.Fit,
        colors=MenuIconColors(tint,tint),onResultChanged=if(icon is MenuIcon.Local) { event ->
            onResultChanged?.invoke(event)
            if (event.phase == MenuIconResultPhase.Error && attempt == currentAttempt) attempt++
        } else null)
}


/** Recording changes only on a cold result transition or exact owner disposal. */
internal fun updateHomeDockIconResult(
    current: Map<Int, MenuIconResultState>,
    menuId: Int,
    event: MenuIconResultState
): Map<Int, MenuIconResultState> {
    val old = current[menuId]
    return when {
        event.phase == MenuIconResultPhase.Disposed ->
            if (old?.requestKey == event.requestKey) current - menuId else current
        event.phase == MenuIconResultPhase.Loading || old == event -> current
        else -> current + (menuId to event)
    }
}


internal val LocalHomeMenuIconActive = staticCompositionLocalOf { true }

/** One observer per real host (not one per glyph). A hidden/offscreen or
 * stopped host has no Coil composables and no Drawable animation callback. */
@Composable
internal fun rememberHomeMenuHostVisible(view:View):Boolean {
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val bounds=remember(view) { Rect() }
    fun visible()=homeMenuHostVisible(view,lifecycle,bounds)
    var active by remember(view,lifecycle) { mutableStateOf(visible()) }
    DisposableEffect(view,lifecycle) {
        fun update() { val next=visible(); if(active!=next) active=next }
        val draw=ViewTreeObserver.OnPreDrawListener { update(); true }
        var tree:ViewTreeObserver?=null
        fun connect() {
            tree?.takeIf { it.isAlive }?.removeOnPreDrawListener(draw)
            tree=view.viewTreeObserver.also { it.addOnPreDrawListener(draw) }
            update()
        }
        val attach=object:View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v:View)=connect()
            override fun onViewDetachedFromWindow(v:View) {
                tree?.takeIf { it.isAlive }?.removeOnPreDrawListener(draw)
                tree=null; active=false
            }
        }
        val observer=LifecycleEventObserver { _,_ -> update() }
        view.addOnAttachStateChangeListener(attach)
        lifecycle.addObserver(observer)
        if(view.isAttachedToWindow) connect()
        onDispose {
            tree?.takeIf { it.isAlive }?.removeOnPreDrawListener(draw)
            view.removeOnAttachStateChangeListener(attach)
            lifecycle.removeObserver(observer)
        }
    }
    return active
}


internal fun homeMenuHostVisible(view:View,lifecycle:Lifecycle,bounds:Rect):Boolean =
    view.isAttachedToWindow && view.isShown && view.windowVisibility==View.VISIBLE &&
        lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
        view.getGlobalVisibleRect(bounds) && !bounds.isEmpty


/** Explicit refresh never carries mutable legacy references into a new
 * asynchronous validation generation. */
internal fun retainedHomeMenuIconAssets(assets:Map<String,MenuIconLocalAsset>,
    managedKeys:Set<String>,exactCurrent:Boolean):Map<String,MenuIconLocalAsset> =
    if(exactCurrent)assets.filterKeys { it in managedKeys } else emptyMap()


/** Distinct recording identity for hidden stock versus active warm artwork. */
internal fun homeDockGlyphAdmission(active:Boolean,candidates:Set<Int>):Pair<Boolean,Set<Int>> =
    active to if(active)candidates else emptySet()
