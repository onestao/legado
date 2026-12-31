package io.legado.app.ui.main

/** Geometry only. The route still owns one body recorder and actual, fixed hit slots. */
internal object HomeDockMotionPolicy {
    const val WIDTH_GAIN = .05f
    const val HEIGHT_GAIN = .07f
    private const val LENS_GAIN = .36f
    private const val EDGE_OUTSET_DP = 10f
    // At actual 1080×150px the local glyph display list is ~162k logical
    // pixels. A 1440×252px high-density dock also fits; no full-screen layer.
    const val MAX_GLYPH_PIXELS = 384_000L
    // Idle and reduced-motion paths do not mount any optical consumer.
    fun opticsActive(pressure:Float,animate:Boolean,gesturePermitted:Boolean=true):Boolean =
        animate && gesturePermitted && pressure.isFinite() && pressure > .015f

    /** One actual draw result, not the initially false sample flag. A failed
     * real draw ends this gesture's optical work; the next down starts a new
     * session. The committed foreground never changes cache modes. */
    enum class OpticalPhase { Waiting, Active, TerminalFallback }
    fun opticalResult(phase:OpticalPhase,success:Boolean):OpticalPhase = when {
        phase==OpticalPhase.TerminalFallback -> phase
        success -> OpticalPhase.Active
        else -> OpticalPhase.TerminalFallback
    }
    fun mountOptics(active:Boolean,hasReader:Boolean,currentGlyph:Boolean,phase:OpticalPhase):Boolean =
        active && hasReader && currentGlyph && phase!=OpticalPhase.TerminalFallback

    /** Focus/hover/press outlines are actual interaction feedback, not route
     * selection. They are rendered outside the foreground recording. */
    enum class Feedback { Focus, Hover, Press }
    fun feedbackTargets(focused:Int?,hovered:Int?,pressed:Int?,actualOptical:Boolean,
        enabled:Set<Int>):Map<Int,Feedback> = buildMap {
        if(!actualOptical && pressed!=null && pressed in enabled) put(pressed,Feedback.Press)
        if(hovered!=null && hovered in enabled) put(hovered,Feedback.Hover)
        if(focused!=null && focused in enabled) put(focused,Feedback.Focus)
    }
    fun glyphRecordingAllowed(width: Int,height: Int): Boolean =
        width > 0 && height > 0 && width.toLong()*height <= MAX_GLYPH_PIXELS

    /** Cache admission tracks content/extent, never pressure or lens position.
     * One failed record is not retried on every draw. */
    data class GlyphKey(val content: Any,val width:Int,val height:Int,val direction:String)
    class GlyphCacheGate {
        private var attempted: GlyphKey?=null
        var captured: GlyphKey?=null
            private set
        fun needsRecord(key:GlyphKey):Boolean = captured!=key && attempted!=key
        fun recordResult(key:GlyphKey,success:Boolean) {
            attempted=key
            captured=if(success)key else null
        }
        fun clear() { attempted=null;captured=null }
    }

    /** Channel transform maps neutral glyph ink to selected accent, retaining
     * opposite polarity and alpha so badge/text contrast isn't flattened. */
    fun glyphTintMatrix(neutral:FloatArray,accent:FloatArray,lightForeground:Boolean):FloatArray {
        require(neutral.size==3 && accent.size==3 && (neutral+accent).all { it.isFinite() && it in 0f..1f })
        val anchor=if(lightForeground)0f else 1f
        val matrix=FloatArray(20)
        for(i in 0..2) {
            val denominator=anchor-neutral[i]
            val scale=if(kotlin.math.abs(denominator)<.0001f) 1f else (anchor-accent[i])/denominator
            val offset=if(kotlin.math.abs(denominator)<.0001f) 0f else 255f*(accent[i]-scale*neutral[i])
            matrix[i*5+i]=scale
            matrix[i*5+4]=offset
        }
        matrix[18]=1f
        return matrix
    }

    fun expansion(pressure: Float, resting: Float, maximum: Float, gain: Float): Float {
        if (!pressure.isFinite() || !resting.isFinite() || !maximum.isFinite() ||
            !gain.isFinite() || gain < 0f || resting <= 0f || maximum <= resting) return 1f
        return minOf(1f + gain * pressure.coerceIn(0f, 1f), maximum / resting)
    }

    fun resting(maximum: Float, gain: Float): Float =
        if (maximum.isFinite() && maximum > 0f && gain.isFinite() && gain >= 0f) maximum / (1f + gain)
        else 0f

    data class Lens(val x: Float, val y: Float, val width: Float, val height: Float)

    /** DP-space selected lens. Its visible extent may protrude a bounded amount
     * outside the actual dock; the row/hit slot never changes position or size. */
    fun lens(slotWidth: Float, dockWidth: Float, dockHeight: Float, center: Float,
             pressure: Float): Lens? {
        if (listOf(slotWidth,dockWidth,dockHeight,center,pressure).any { !it.isFinite() } ||
            slotWidth <= 0f || dockWidth <= 0f || dockHeight <= 0f) return null
        val p = pressure.coerceIn(0f,1f)
        val restWidth = minOf(slotWidth * .90f, dockWidth, 110f)
        val restHeight = dockHeight * .86f
        val outset = EDGE_OUTSET_DP * p
        val width = minOf(restWidth * (1f + LENS_GAIN * p), dockWidth + 2f * outset)
        val height = minOf(restHeight * (1f + LENS_GAIN * p), dockHeight + 2f * outset)
        val x = (center - width / 2f).coerceIn(-outset, maxOf(-outset,dockWidth + outset - width))
        return Lens(x,(dockHeight-height)/2f,width,height)
    }
}
