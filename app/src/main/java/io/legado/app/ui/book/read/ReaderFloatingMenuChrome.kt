package io.legado.app.ui.book.read

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.widget.compose.AppDialogStyle

/** HapeLee/legado-with-MD3 b63553c9 ReaderMenuPrimitives: floating outline surface
 * and accessible dismissal. Existing owner still controls all motion, insets and lifecycle. */
@Composable
internal fun ReaderMenuDismissLayer(enabled:Boolean,onDismiss:()->Unit) {
    if(!enabled)return
    val label=stringResource(R.string.p2_reader_close_menu)
    val current by rememberUpdatedState(onDismiss)
    // Tap-only gesture: a swipe over the transparent layer must not become a click.
    Box(Modifier.fillMaxSize().semantics {
        contentDescription=label
        role=Role.Button
        onClick(label) { current(); true }
    }.pointerInput(Unit){ detectTapGestures { current() } })
}

@Composable
internal fun ReaderMenuScrollableBody(contentPadding:PaddingValues, spacing:Dp, content:@Composable ColumnScope.()->Unit) {
    // The host imposes the finite height; this inner column owns vertical scroll only.
    Column(Modifier.fillMaxWidth().testTag("reader-menu-scroll").verticalScroll(rememberScrollState()).padding(contentPadding),
        verticalArrangement=Arrangement.spacedBy(spacing),content=content)
}

@Composable
internal fun ReaderFloatingMenuSurface(
    style:AppDialogStyle,
    modifier:Modifier=Modifier,
    contentPadding:PaddingValues=PaddingValues(0.dp),
    onBounds:((LayoutCoordinates)->Unit)?=null,
    backdrop: (@Composable BoxScope.() -> Unit)? = null,
    foregroundModifier: Modifier = Modifier,
    content:@Composable ColumnScope.()->Unit
){
    val eink=AppConfig.isEInkMode
    val radius=if(eink) 0.dp else style.panelRadius.coerceIn(24.dp,32.dp)
    Surface(
        modifier=modifier.widthIn(max=720.dp).fillMaxWidth().then(
            if(onBounds==null) Modifier else Modifier.onGloballyPositioned(onBounds)),
        shape=RoundedCornerShape(radius),
        color=if(backdrop==null) style.surface else Color.Transparent,
        contentColor=style.primaryText,
        // Glass already has a defined optical edge; retain the outline for
        // no-backdrop solid mode and E-Ink only; do not toggle the rim on live readiness loss.
        border=if(backdrop==null || eink) BorderStroke(if(eink) 1.dp else .75.dp,style.stroke) else null,
        tonalElevation=0.dp,
        shadowElevation=if(eink) 0.dp else 6.dp
    ) {
        if (backdrop == null) {
            Column(Modifier.padding(contentPadding).then(foregroundModifier),content=content)
        } else {
            // Backdrop is matchParentSize-only; the existing content owns layout.
            Box {
                backdrop()
                Column(Modifier.padding(contentPadding).then(foregroundModifier),content=content)
            }
        }
    }
}
