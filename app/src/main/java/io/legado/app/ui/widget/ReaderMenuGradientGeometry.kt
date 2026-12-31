package io.legado.app.ui.widget

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class ReaderGradientRect(val left:Int,val top:Int,val right:Int,val bottom:Int) {
    val width get()=right-left
    val height get()=bottom-top
    fun inside(width:Int,height:Int)=left>=0 && top>=0 && this.width>0 && this.height>0 &&
        right<=width && bottom<=height
}
internal data class ReaderGradientCapturePlan(
    val crop:ReaderGradientRect,val width:Int,val height:Int,val charge:Int,
    val scaleX:Float,val scaleY:Float
) {
    companion object {
        const val PLANES=4
        /** Same halo, reduced dimensions, floor and minimum as original native renderer. */
        fun create(target:ReaderGradientRect,sourceWidth:Int,sourceHeight:Int,blur:Float,
            budget:Int):ReaderGradientCapturePlan? {
            if(!target.inside(sourceWidth,sourceHeight)||!blur.isFinite()||blur<=0f||budget<PLANES)return null
            val halo=ceil(3f*blur).toInt()
            val crop=ReaderGradientRect((target.left.toLong()-halo).coerceAtLeast(0).toInt(),
                (target.top.toLong()-halo).coerceAtLeast(0).toInt(),
                (target.right.toLong()+halo).coerceAtMost(sourceWidth.toLong()).toInt(),
                (target.bottom.toLong()+halo).coerceAtMost(sourceHeight.toLong()).toInt())
            val scale=min(1.0,sqrt(budget.toDouble()/(PLANES.toDouble()*crop.width*crop.height)))
            val w=floor(crop.width*scale).toInt().coerceAtLeast(1)
            val h=floor(crop.height*scale).toInt().coerceAtLeast(1)
            val charge=PLANES.toLong()*w*h
            if(charge>budget)return null
            return ReaderGradientCapturePlan(crop,w,h,charge.toInt(),w.toFloat()/crop.width,h.toFloat()/crop.height)
        }
    }
}

/** An actual placed unit-coordinate rectangle, not a screen/config width or
 * stored previous layout. All four current corners are required to reject
 * scaled, rotated, sheared or fractional pixel placements. */
internal data class ReaderGradientPoint(val x:Float,val y:Float)
internal fun readerGradientPlacedRect(
    width:Int,height:Int,origin:ReaderGradientPoint,right:ReaderGradientPoint,
    bottom:ReaderGradientPoint,opposite:ReaderGradientPoint,
    sourceOrigin:ReaderGradientPoint,sourceWidth:Int,sourceHeight:Int
):ReaderGradientRect? {
    if(width<=0||height<=0)return null
    if(listOf(origin,right,bottom,opposite,sourceOrigin).any{!it.x.isFinite()||!it.y.isFinite()})return null
    fun equal(a:Float,b:Float)=abs(a-b)<=.01f
    if(!equal(right.x,origin.x+width)||!equal(right.y,origin.y)||
        !equal(bottom.x,origin.x)||!equal(bottom.y,origin.y+height)||
        !equal(opposite.x,origin.x+width)||!equal(opposite.y,origin.y+height))return null
    val x=origin.x-sourceOrigin.x;val y=origin.y-sourceOrigin.y
    if(!x.isFinite()||!y.isFinite()||x<0f||y<0f||x>sourceWidth||y>sourceHeight)return null
    val ix=x.roundToInt();val iy=y.roundToInt()
    if(!equal(x,ix.toFloat())||!equal(y,iy.toFloat())||
        ix.toLong()+width>sourceWidth||iy.toLong()+height>sourceHeight)return null
    return ReaderGradientRect(ix,iy,ix+width,iy+height).takeIf{it.inside(sourceWidth,sourceHeight)}
}

/** Identity and generation are part of a direct consumer's native recording
 * receipt; equal geometry or revision alone cannot revive a closed slot. */
internal data class ReaderGradientLease(
    val epoch:Long,val slotGeneration:Long,val sourceIdentity:Any,
    val target:ReaderGradientRect,val blur:Float,val budget:Int
) {
    fun accepts(current:ReaderGradientLease,producerRevision:Long?,recordedRevision:Long?,
        recordedCharge:Int,recordedOffset:Int?,currentOffset:Int):Boolean =
        epoch==current.epoch && slotGeneration==current.slotGeneration &&
            sourceIdentity===current.sourceIdentity && target==current.target &&
            blur==current.blur && budget==current.budget && producerRevision!=null &&
            producerRevision==recordedRevision && recordedCharge in ReaderGradientCapturePlan.PLANES..budget &&
            recordedCharge%ReaderGradientCapturePlan.PLANES==0 &&
            (recordedOffset==currentOffset || abs(currentOffset.toLong())==target.height.toLong())
}
