package io.legado.app.ui.book.read

import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import io.legado.app.ui.widget.ReaderGradientPoint
import io.legado.app.ui.widget.ReaderGradientRect
import io.legado.app.ui.widget.ReaderMenuDirectionalMotion
import io.legado.app.ui.widget.ReaderMenuDirectGradientConsumer
import io.legado.app.ui.widget.readerGradientPlacedRect
import kotlin.math.roundToInt

/** Actual match-parent card material node. The LayoutCoordinates are read
 * live at preparation AND draw, not just copied from the last layout event.
 * Draw-only directional translation stays outside this node. */
internal class ReaderMenuDirectLayerState(
    private val controller:ReaderMenuGlassController,
    private val slot:ReaderMenuGlassSlot,
    host:View,
    motion:ReaderMenuDirectionalMotion,
    epoch:Long,
    val blurPx:Float,
    private val readyChanged:(Boolean)->Unit
) {
    private var coordinates:LayoutCoordinates?=null
    private var invalidate:(()->Unit)?=null
    private val sourcePosition=IntArray(2)
    val consumer=ReaderMenuDirectGradientConsumer(host,
        if(slot==ReaderMenuGlassSlot.TOP)ReaderMenuDirectionalMotion.Slot.TOP else ReaderMenuDirectionalMotion.Slot.BOTTOM,
        motion,epoch,{source->actualTarget(source)},{invalidate?.invoke()},{if(invalidate!=null)readyChanged(it)})
    private fun actualTarget(source:ViewGroup):ReaderGradientRect? {
        val c=coordinates?.takeIf{it.isAttached}?:return null
        if(invalidate==null||!source.matrix.isIdentity||(source.parent as? View)?.matrix?.isIdentity!=true)return null
        val size=c.size
        if(size.width<=0||size.height<=0)return null
        fun point(offset:Offset):ReaderGradientPoint=c.localToWindow(offset).let{ReaderGradientPoint(it.x,it.y)}
        source.getLocationInWindow(sourcePosition)
        return readerGradientPlacedRect(size.width,size.height,point(Offset.Zero),
            point(Offset(size.width.toFloat(),0f)),point(Offset(0f,size.height.toFloat())),
            point(Offset(size.width.toFloat(),size.height.toFloat())),
            ReaderGradientPoint(sourcePosition[0].toFloat(),sourcePosition[1].toFloat()),source.width,source.height)
    }
    fun attach(invalidateDraw:()->Unit) {
        check(invalidate==null)
        invalidate=invalidateDraw
        controller.registerDirect(slot,this)
    }
    fun placed(value:LayoutCoordinates) {
        if(invalidate==null)return
        coordinates=value
        consumer.placementChanged()
        controller.noteDirectPlacement(slot,this)
    }
    fun detach() {
        coordinates=null;invalidate=null
        controller.unregisterDirect(slot,this)
    }
}

private data class DirectGlassElement(
    val state:ReaderMenuDirectLayerState,val opaque:Color
):ModifierNodeElement<DirectGlassNode>() {
    override fun create()=DirectGlassNode(state,opaque)
    override fun update(node:DirectGlassNode){node.update(state,opaque)}
    override fun InspectorInfo.inspectableProperties(){name="reader-menu-direct-gradient"}
}

private class DirectGlassNode(
    private var state:ReaderMenuDirectLayerState,private var opaque:Color
):Modifier.Node(),DrawModifierNode,GlobalPositionAwareModifierNode {
    private var coordinates:LayoutCoordinates?=null
    override fun onAttach(){state.attach{if(isAttached)invalidateDraw()}}
    override fun onDetach(){coordinates=null;state.detach()}
    fun update(next:ReaderMenuDirectLayerState,color:Color) {
        if(state!==next) {
            if(isAttached)state.detach()
            state=next
            if(isAttached) {
                state.attach{if(isAttached)invalidateDraw()}
                coordinates?.takeIf{it.isAttached}?.let(state::placed)
            }
        }
        opaque=color
        if(isAttached)invalidateDraw()
    }
    override fun onGloballyPositioned(coordinates:LayoutCoordinates){
        this.coordinates=coordinates;state.placed(coordinates)
    }
    override fun ContentDrawScope.draw() {
        // Same opaque underlay as StableLiquidGlassView; a stale or rejected
        // material cannot expose a sharp-page, tint-only false glass frame.
        drawRect(opaque.copy(alpha=1f))
        drawIntoCanvas{
            state.consumer.draw(it.nativeCanvas,size.width.roundToInt(),size.height.roundToInt())
        }
        drawContent()
    }
}

@Composable
internal fun BoxScope.ReaderMenuDirectGlassLayer(
    controller:ReaderMenuGlassController,slot:ReaderMenuGlassSlot,
    motion:ReaderMenuDirectionalMotion,epoch:Long,blurPx:Float,
    opaque:Color,tint:Color,ready:Boolean,
    onActualReady:((Boolean)->Unit)?,onReadyChanged:(Boolean)->Unit
) {
    val host=LocalView.current
    val latest=rememberUpdatedState(onReadyChanged)
    val actual=rememberUpdatedState(onActualReady)
    val state=remember(controller,slot,host,motion,epoch,blurPx){
        ReaderMenuDirectLayerState(controller,slot,host,motion,epoch,blurPx){value->
            latest.value(value);actual.value?.invoke(value)
        }
    }
    Box(Modifier.matchParentSize().testTag("reader-menu-direct-glass-${slot.name.lowercase()}")
        .then(DirectGlassElement(state,opaque)))
    Box(Modifier.matchParentSize().background(if(ready)tint else opaque.copy(alpha=1f)))
}
