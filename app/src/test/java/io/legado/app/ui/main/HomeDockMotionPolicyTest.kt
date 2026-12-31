package io.legado.app.ui.main

import org.junit.Assert.*
import org.junit.Test

class HomeDockMotionPolicyTest {
    @Test fun outerMaterialExpandsOnBothAxesWithinReservedLayoutAndReturnsToRest() {
        val width=320f
        val height=67f
        val restW=HomeDockMotionPolicy.resting(width,HomeDockMotionPolicy.WIDTH_GAIN)
        val restH=HomeDockMotionPolicy.resting(height,HomeDockMotionPolicy.HEIGHT_GAIN)
        val x=HomeDockMotionPolicy.expansion(1f,restW,width,HomeDockMotionPolicy.WIDTH_GAIN)
        val y=HomeDockMotionPolicy.expansion(1f,restH,height,HomeDockMotionPolicy.HEIGHT_GAIN)
        assertEquals(1.05f,x,.001f)
        assertEquals(1.07f,y,.001f)
        assertTrue(restW*x <= width+.001f && restH*y <= height+.001f)
        assertEquals(1f, HomeDockMotionPolicy.expansion(0f,restW,width,HomeDockMotionPolicy.WIDTH_GAIN),0f)
        assertEquals(1f, HomeDockMotionPolicy.expansion(0f,restH,height,HomeDockMotionPolicy.HEIGHT_GAIN),0f)
        assertEquals(x,HomeDockMotionPolicy.expansion(1.5f,restW,width,HomeDockMotionPolicy.WIDTH_GAIN),0f)
        assertEquals(1f,HomeDockMotionPolicy.expansion(Float.NaN,restW,width,HomeDockMotionPolicy.WIDTH_GAIN),0f)
        assertEquals(1f,HomeDockMotionPolicy.expansion(1f,width,width,HomeDockMotionPolicy.WIDTH_GAIN),0f)
    }

    @Test fun actualPressedLensProtrudesAndReturnsWithoutMovingTabCenter() {
        val dock=304f
        val height=63f
        val slot=76f
        val center=114f
        val rest=checkNotNull(HomeDockMotionPolicy.lens(slot,dock,height,center,0f))
        val held=checkNotNull(HomeDockMotionPolicy.lens(slot,dock,height,center,1f))
        assertEquals(1.36f,held.width/rest.width,.001f)
        assertEquals(1.36f,held.height/rest.height,.001f)
        assertTrue(held.y < 0f && held.y+held.height > height)
        assertEquals(center,held.x+held.width/2f,.001f)
        assertEquals(rest,HomeDockMotionPolicy.lens(slot,dock,height,center,0f))
        assertEquals(held,HomeDockMotionPolicy.lens(slot,dock,height,center,2f))
    }

    @Test fun edgeLensIsBoundedAcrossNarrowAndWideDestinationsAndRtl() {
        for (dock in listOf(96f,304f,680f)) {
            val slot=dock/4
            val left=checkNotNull(HomeDockMotionPolicy.lens(slot,dock,63f,slot/2,1f))
            val right=checkNotNull(HomeDockMotionPolicy.lens(slot,dock,63f,dock-slot/2,1f))
            assertTrue(left.x >= -10.001f)
            assertTrue(right.x+right.width <= dock+10.001f)
            assertEquals(left.width,right.width,.001f)
            assertEquals(dock,left.x+left.width/2+right.x+right.width/2,.001f)
        }
        assertNull(HomeDockMotionPolicy.lens(0f,304f,63f,0f,1f))
        assertNull(HomeDockMotionPolicy.lens(76f,304f,63f,Float.NaN,1f))
    }
    @Test fun fixedCaptureAnchorCoversTrueOuterAndLensGeometryDuringPressureAndRelease() {
        val policy=HomeDockMotionPolicy
        // LOW's actual route margin is 8 blur + 7 refraction + 4 = 19dp,
        // with 10dp max local lens protrusion. Geometry is checked in pixel
        // coordinates as capture plan rounds outward.
        for(density in listOf(1f,1.5f,2.75f,4f)) for(anchorW in listOf(192f,320f,640f)) {
            val anchorH=67f
            val margin=19f*density
            val rowW=policy.resting(anchorW,policy.WIDTH_GAIN)
            val rowH=policy.resting(anchorH,policy.HEIGHT_GAIN)
            val rowX=(anchorW-rowW)/2f
            val rowY=(anchorH-rowH)/2f
            repeat(181) { frame ->
                val p=if(frame<=90) frame/90f else (180-frame)/90f
                val x=rowW*policy.expansion(p,rowW,anchorW,policy.WIDTH_GAIN)
                val y=rowH*policy.expansion(p,rowH,anchorH,policy.HEIGHT_GAIN)
                assertTrue(x<=anchorW+.001f && y<=anchorH+.001f)
                val lens=checkNotNull(policy.lens(rowW/4f,rowW,rowH,rowW*frame/180f,p))
                val left=kotlin.math.floor((rowX+lens.x)*density)
                val right=kotlin.math.ceil((rowX+lens.x+lens.width)*density)
                val top=kotlin.math.floor((rowY+lens.y)*density)
                val bottom=kotlin.math.ceil((rowY+lens.y+lens.height)*density)
                assertTrue(left>=-margin && right<=kotlin.math.ceil(anchorW*density)+margin)
                assertTrue(top>=-margin && bottom<=kotlin.math.ceil(anchorH*density)+margin)
            }
        }
    }

    @Test fun glyphLayerBudgetAndCacheRemainBoundedDuringMotionOnlyFrames() {
        val p=HomeDockMotionPolicy
        assertTrue(p.glyphRecordingAllowed(1080,150))
        assertEquals(162_000L,1080L*150L)
        assertTrue(p.glyphRecordingAllowed(1440,252))
        assertFalse(p.glyphRecordingAllowed(1440,400))
        assertFalse(p.glyphRecordingAllowed(0,150))
        assertFalse(p.glyphRecordingAllowed(Int.MAX_VALUE,Int.MAX_VALUE))
        val gate=HomeDockMotionPolicy.GlyphCacheGate()
        val settled=HomeDockMotionPolicy.GlyphKey("same real glyphs",1080,150,"Ltr")
        assertTrue(gate.needsRecord(settled))
        gate.recordResult(settled,true)
        // Moving pressure and lens coordinate do not enter the real row key.
        repeat(180) { frame ->
            val pressure=(frame%60)/60f
            checkNotNull(p.lens(76f,304f,63f,76f+frame%152,pressure))
            assertFalse(gate.needsRecord(settled))
        }
        val neutral=settled.copy(content="confirmed optical mask neutral foreground")
        assertTrue(gate.needsRecord(neutral))
        gate.recordResult(neutral,true)
        assertFalse(gate.needsRecord(neutral))
        val resize=neutral.copy(width=840)
        assertTrue(gate.needsRecord(resize))
        gate.recordResult(resize,false)
        assertFalse(gate.needsRecord(resize))
        assertNull(gate.captured)
        gate.clear()
        assertTrue(gate.needsRecord(settled))
    }

    @Test fun opticalGestureWaitsForRealReadinessAndFailedActualDrawEndsOnlyThatGesture() {
        val policy=HomeDockMotionPolicy
        val gate=HomeDockMotionPolicy.GlyphCacheGate()
        val committed=HomeDockMotionPolicy.GlyphKey("committed filled bold accent",960,180,"Ltr")
        var phase=HomeDockMotionPolicy.OpticalPhase.Waiting
        var records=0
        var localDraws=0
        fun submit(pressure:Float,animate:Boolean,hasReader:Boolean,currentGlyph:Boolean,actualResult:Boolean?) {
            if(gate.needsRecord(committed)) {
                records++
                gate.recordResult(committed,true)
            }
            val active=policy.opticsActive(pressure,animate)
            if(policy.mountOptics(active,hasReader,currentGlyph,phase) && actualResult!=null) {
                localDraws++
                phase=policy.opticalResult(phase,actualResult)
            }
        }
        repeat(180) { submit(0f,true,true,true,null) }
        assertEquals(1,records)
        assertEquals(0,localDraws)
        // Initial false and unavailable current glyph do not count as failed
        // actual draws, and cannot permanently disable the upcoming gesture.
        repeat(60) { submit(1f,true,true,false,false) }
        assertEquals(HomeDockMotionPolicy.OpticalPhase.Waiting,phase)
        assertEquals(0,localDraws)
        submit(.9f,true,true,true,true)
        assertEquals(HomeDockMotionPolicy.OpticalPhase.Active,phase)
        assertEquals(1,localDraws)
        repeat(40) { submit(1f,true,true,true,true) }
        assertEquals(1,records)
        // One actual failure, even after success, is terminal for the held
        // gesture. The committed row is not re-recorded or depigmented.
        submit(1f,true,true,true,false)
        assertEquals(HomeDockMotionPolicy.OpticalPhase.TerminalFallback,phase)
        val drawCount=localDraws
        repeat(180) { frame -> submit(1f,true,frame%2==0,true,true) }
        assertEquals(drawCount,localDraws)
        assertEquals(1,records)
        // Release/idle/cancellation and reduced-motion have no live optics.
        repeat(180) { submit(0f,true,true,true,true) }
        submit(.014f,true,true,true,true)
        submit(1f,false,true,true,true)
        submit(Float.NaN,true,true,true,true)
        assertFalse(policy.opticsActive(.95f,true,gesturePermitted=false))
        assertFalse(policy.mountOptics(policy.opticsActive(.95f,true,false),true,true,
            HomeDockMotionPolicy.OpticalPhase.Active))
        assertEquals(drawCount,localDraws)
        // The next real gesture generation owns a fresh waiting phase. It
        // can succeed; the previous failed reader cannot re-enable itself.
        phase=HomeDockMotionPolicy.OpticalPhase.Waiting
        submit(1f,true,true,true,true)
        assertEquals(HomeDockMotionPolicy.OpticalPhase.Active,phase)
        assertEquals(drawCount+1,localDraws)
        assertEquals(1,records)
        assertEquals(HomeDockMotionPolicy.OpticalPhase.TerminalFallback,
            policy.opticalResult(HomeDockMotionPolicy.OpticalPhase.Waiting,false))
        assertEquals(HomeDockMotionPolicy.OpticalPhase.TerminalFallback,
            policy.opticalResult(HomeDockMotionPolicy.OpticalPhase.TerminalFallback,true))
    }

    @Test fun nonselectingFocusHoverAndFallbackPressStayIndependentOfOpticsAndDisabledTabs() {
        val p=HomeDockMotionPolicy
        val enabled=setOf(1,2,3)
        assertEquals(mapOf(1 to HomeDockMotionPolicy.Feedback.Focus,2 to HomeDockMotionPolicy.Feedback.Hover,
            3 to HomeDockMotionPolicy.Feedback.Press),p.feedbackTargets(1,2,3,false,enabled))
        assertEquals(mapOf(1 to HomeDockMotionPolicy.Feedback.Focus,2 to HomeDockMotionPolicy.Feedback.Hover),
            p.feedbackTargets(1,2,3,true,enabled))
        assertEquals(mapOf(1 to HomeDockMotionPolicy.Feedback.Focus),p.feedbackTargets(1,1,1,false,enabled))
        assertTrue(p.feedbackTargets(4,4,4,false,enabled).isEmpty())
        assertTrue(p.feedbackTargets(null,null,null,false,enabled).isEmpty())
    }

    @Test fun glyphTintHasExactNeutralAccentAndPreservesAlphaAndOppositePolarity() {
        val accent=floatArrayOf(.08f,.55f,.32f)
        for(light in listOf(false,true)) {
            val neutral=if(light) floatArrayOf(.92f,.90f,.91f) else floatArrayOf(.12f,.14f,.13f)
            val m=HomeDockMotionPolicy.glyphTintMatrix(neutral,accent,light)
            fun apply(color:FloatArray,channel:Int):Float =
                ((0..3).sumOf { (m[channel*5+it]*color[it]).toDouble() }.toFloat()+m[channel*5+4]/255f)
            for (channel in 0..2) {
                assertEquals(accent[channel],apply(neutral+floatArrayOf(.6f),channel),.001f)
                val anchor=if(light)0f else 1f
                assertEquals(anchor,apply(floatArrayOf(anchor,anchor,anchor,.6f),channel),.001f)
            }
            assertEquals(.6f,apply(neutral+floatArrayOf(.6f),3),.001f)
            assertEquals(0f,apply(neutral+floatArrayOf(0f),3),.001f)
        }
    }
}
