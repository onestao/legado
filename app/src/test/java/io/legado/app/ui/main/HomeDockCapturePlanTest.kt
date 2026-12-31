package io.legado.app.ui.main

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.ui.widget.compose.LegadoBackdropPolicy
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

/** Uses the actual production capture-plan/coverage policy; a separate
 * device counter test is still needed for actual source draw scheduling. */
class HomeDockCapturePlanTest {
    @Test fun actualFixedSourcePlanAndPixelBudgetCoverMovingLensAndBodyAcrossPressure() {
        val motion=HomeDockMotionPolicy
        val capture=LegadoBackdropPolicy
        for(density in listOf(1f,2.75f,4f)) for(screenWidth in listOf(360f,432f,720f)) {
            for(search in listOf(false,true)) {
                val anchorWidth=screenWidth-12f-14f-if(search)64f else 0f
                val anchorHeight=67f
                val screenHeight=800f
                val anchor=IntSize((anchorWidth*density).roundToInt(),(anchorHeight*density).roundToInt())
                val screen=IntSize((screenWidth*density).roundToInt(),(screenHeight*density).roundToInt())
                val origin=Offset((12f*density).roundToInt().toFloat(),
                    ((screenHeight-10f-anchorHeight)*density).roundToInt().toFloat())
                val strength=UiGlassBlurStrength.LOW
                val margin=((strength.blurDp+strength.lensDp+4f)*density).roundToInt()
                val budget=capture.captureBudget(strength,lowRam=true)/if(search)3 else 2
                val initial=checkNotNull(capture.plan(screen,origin,anchor,margin,budget))
                assertTrue(initial.recorded.width.toLong()*initial.recorded.height<=budget)
                val rowWidth=motion.resting(anchorWidth,motion.WIDTH_GAIN)
                val rowHeight=motion.resting(anchorHeight,motion.HEIGHT_GAIN)
                val rowX=(anchorWidth-rowWidth)/2f
                val rowY=(anchorHeight-rowHeight)/2f
                repeat(181) { frame ->
                    val pressure=if(frame<=90)frame/90f else (180-frame)/90f
                    val lens=checkNotNull(motion.lens(rowWidth/4f,rowWidth,rowHeight,rowWidth*frame/180f,pressure))
                    val x=origin.x+(rowX*density).roundToInt()+(lens.x*density).roundToInt()
                    val y=origin.y+(rowY*density).roundToInt()+(lens.y*density).roundToInt()
                    val w=(lens.width*density).roundToInt()
                    val h=(lens.height*density).roundToInt()
                    // Same actual capture geometry, not the shrinking/growing lens.
                    assertEquals(initial,capture.plan(screen,origin,anchor,margin,budget))
                    assertTrue(capture.covers(x-initial.rect.left,y,w,h,
                        initial.rect.width,initial.rect.top,initial.rect.height))
                }
                // A true layout move or shared budget shrink changes requested
                // plan; a fixed-glyph motion changes neither.
                assertNotEquals(initial,capture.plan(screen,origin.copy(y=origin.y-20f*density),
                    anchor,margin,budget))
                assertFalse(capture.usableSharedPlan(initial,initial,0,0,false,false,true))
            }
        }
    }
}
