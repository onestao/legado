package io.legado.app.ui.book.read

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.IntRect
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.constant.Status
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.model.AudioPlay
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.audio.AudioPlayerClock
import io.legado.app.ui.book.audio.AudioPlayerScreen
import io.legado.app.ui.book.audio.AudioPlayerUiState
import io.legado.app.ui.book.read.config.AudioResourceManagementActivity
import io.legado.app.ui.book.read.config.ReaderSheetStyle
import io.legado.app.ui.widget.compose.safeBackdropTint
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.utils.defaultSharedPreferences
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.atan2
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Actual hardware window and production renderers with offline synthetic state,
 * NOT a TTS engine/audio service/physical OnePlus claim. */
@RunWith(AndroidJUnit4::class)
class PlayerRawOpticsDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val out = File(app.filesDir, "visual-device-instrumentation/player-optics").apply { mkdirs() }

    @Test fun ttsMaterialActualPrimaryOpticsAndCallbacks() = exercise(true, UiDesignEngine.MATERIAL_EXPRESSIVE, false)
    @Test fun audioMiuixActualPrimaryOpticsAndCallbacks() = exercise(false, UiDesignEngine.MIUIX, true)
    @Test fun ttsMaterialIllustratedCoverPrimaryOpticsAndCallbacks() =
        exercise(true,UiDesignEngine.MATERIAL_EXPRESSIVE,false,illustrated=true)
    @Test fun audioMiuixIllustratedCoverPrimaryOpticsAndCallbacks() =
        exercise(false,UiDesignEngine.MIUIX,true,illustrated=true)

    private data class Observation(val button: IntRect, val sample: PlayerLensDeviceSnapshot?, val coverReady: Boolean,val coverUnavailable:Boolean, val localScrim:Boolean,val ordinaryScrim:Boolean,
        val screenOffsetX: Int, val screenOffsetY: Int, val coverFallbackRequested: Boolean)

    private fun roots(view: View): List<ViewRootForTest> = buildList {
        if (view is ViewRootForTest) add(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) addAll(roots(view.getChildAt(i)))
    }

    private fun observe(activity: AudioResourceManagementActivity, tag: String): Observation? {
        for (root in roots(activity.window.decorView)) {
            val nodes = root.semanticsOwner.getAllSemanticsNodes(true)
            val hit = nodes.firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag } ?: continue
            val location = IntArray(2); root.view.getLocationInWindow(location)
            val screen = IntArray(2); root.view.getLocationOnScreen(screen)
            val b = hit.boundsInRoot
            val rect = IntRect(location[0] + b.left.roundToInt(), location[1] + b.top.roundToInt(),
                location[0] + b.right.roundToInt(), location[1] + b.bottom.roundToInt())
            return Observation(rect, hit.config.getOrNull(PlayerLensDiagnosticsKey)?.invoke(),
                nodes.any { it.config.getOrNull(SemanticsProperties.TestTag) == "player-cover-blur:ready" },
                nodes.any { it.config.getOrNull(SemanticsProperties.TestTag) == "player-cover-blur:unavailable" },
                nodes.any { it.config.getOrNull(SemanticsProperties.TestTag) == "player-atmosphere-scrim:local" },
                nodes.any { it.config.getOrNull(SemanticsProperties.TestTag) == "player-atmosphere-scrim:ordinary" },
                screen[0] - location[0], screen[1] - location[1],
                nodes.any { it.config.getOrNull(PlayerCoverFallbackRequestedKey) == true })
        }
        return null
    }

    private fun await(scenario: ActivityScenario<AudioResourceManagementActivity>, tag: String, label: String,
        predicate: (Observation) -> Boolean): Observation {
        val deadline = SystemClock.uptimeMillis() + 15_000
        var observation: Observation? = null
        while (SystemClock.uptimeMillis() < deadline) {
            scenario.onActivity { observation = observe(it, tag) }
            observation?.takeIf(predicate)?.let { return it }
            SystemClock.sleep(80)
        }
        throw AssertionError("Actual player did not reach $label: $observation")
    }

    private fun snapshot(scenario: ActivityScenario<AudioResourceManagementActivity>, name: String): Bitmap {
        lateinit var window: Window
        var width = 0; var height = 0
        scenario.onActivity {
            window = it.window
            val decor = window.decorView
            assertTrue("Actual hardware window required", decor.isHardwareAccelerated)
            width = decor.width; height = decor.height
        }
        assertTrue(width > 0 && height > 0)
        instrumentation.waitForIdleSync()
        SystemClock.sleep(120)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val done = CountDownLatch(1)
        var result = -1
        PixelCopy.request(window, bitmap, { result = it; done.countDown() }, Handler(Looper.getMainLooper()))
        assertTrue("Actual PixelCopy deadline", done.await(8, TimeUnit.SECONDS))
        assertEquals(PixelCopy.SUCCESS, result)
        File(out, "$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        return bitmap
    }

    private fun rawRect(observation: Observation): IntRect {
        val sample = checkNotNull(observation.sample)
        assertTrue("Canonical real background sampled", sample.canonicalCaptures > 0)
        assertTrue("Actual raw local draws", sample.localDraws > 0 && sample.sampleAvailable)
        val rect = checkNotNull(sample.sampleWindowBounds)
        assertTrue("One bounded actual primary hit", rect.width > 0 && rect.height > 0 &&
            rect.width.toLong() * rect.height <= 120_000)
        val b = observation.button
        assertTrue("Same actual physical button and local sample: $b vs $rect",
            abs(b.left - rect.left) <= 2 && abs(b.top - rect.top) <= 2 &&
                abs(b.right - rect.right) <= 2 && abs(b.bottom - rect.bottom) <= 2)
        return rect
    }

    /** Fixed idle A/B: no glyph center, press ripple, or different source. */
    private fun proveFringe(off: Bitmap, on: Bitmap, rect: IntRect, name: String, illustrated:Boolean) {
        assertEquals(off.width, on.width); assertEquals(off.height, on.height)
        assertTrue(rect.left >= 0 && rect.top >= 0 && rect.right <= on.width && rect.bottom <= on.height)
        var roi = 0; var changed = 0; var fringe = 0
        var maxChromaticDelta = 0
        for (y in rect.top until rect.bottom) for (x in rect.left until rect.right) {
            val nx = (x + .5f - (rect.left + rect.right) / 2f) / rect.width
            val ny = (y + .5f - (rect.top + rect.bottom) / 2f) / rect.height
            val rr = nx * nx + ny * ny
            if (rr < .30f * .30f || rr > .475f * .475f) continue
            roi++
            val a = off.getPixel(x, y); val b = on.getPixel(x, y)
            val dr = AndroidColor.red(b) - AndroidColor.red(a)
            val dg = AndroidColor.green(b) - AndroidColor.green(a)
            val db = AndroidColor.blue(b) - AndroidColor.blue(a)
            val spread = maxOf(dr, dg, db) - minOf(dr, dg, db)
            if (maxOf(abs(dr), abs(dg), abs(db)) >= 2) changed++
            if (spread >= 3) fringe++
            maxChromaticDelta = maxOf(maxChromaticDelta, spread)
        }
        val evidence="rect=$rect roi=$roi changed=$changed chromaticDeltaPixels=$fringe maxChromaticDelta=$maxChromaticDelta"
        File(out, "$name-metrics.txt").appendText("$evidence\n")
        android.util.Log.i("LegadoPlayerOptics","$name $evidence")
        println("PLAYER-RAW-OPTICS $name $evidence")
        System.out.flush()
        // The original centered neutral half-plane is its own physical control:
        // chromatic shift is nearly zero at its symmetry axis. It cannot satisfy
        // a positive fringe gate. Retain exact numerical metrics, and require
        // the original full strict fringe threshold for BOTH illustrated covers.
        if(!illustrated) {
            val control="CENTERED_CONTROL chromaticPixels=$fringe originalPositiveThreshold=${maxOf(2,roi/1000)} positiveGate=NOT_APPLICABLE"
            File(out,"$name-metrics.txt").appendText("$control\n")
            android.util.Log.i("LegadoPlayerOptics","$name $control")
        }
        assertTrue("Actual idle optical rim must change, not a counter-only pass", changed >= maxOf(4, roi / 500))
        if(illustrated)assertTrue("Chromatic mode must change rim RGB non-uniformly", fringe >= maxOf(2, roi / 1000))
    }

    private fun pointer(o: Observation, down: Long, action: Int, offsetX: Float = 0f,offsetY:Float=0f):Long {
        val b = o.button
        val eventTime=SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(down, eventTime, action,
            (b.left + b.right) / 2f + o.screenOffsetX + offsetX,
            (b.top + b.bottom) / 2f + o.screenOffsetY+offsetY, 0)
        try { event.source = InputDevice.SOURCE_TOUCHSCREEN; instrumentation.sendPointerSync(event) }
        finally { event.recycle() }
        return eventTime
    }

    /** Deterministic neutral illustrated COVER (not a production source or
     * optical pattern). Natural irregular riverbanks/rocks/branches provide
     * out-of-axis edges at the bottom; the ordinary title/sky remain visible. */
    private fun drawIllustratedCover(canvas:Canvas) {
        val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        fun path(gray:Int,draw:Path.()->Unit){
            paint.color=AndroidColor.rgb(gray,gray,gray);paint.style=Paint.Style.FILL
            val shape=Path().apply(draw);canvas.drawPath(shape,paint)
        }
        canvas.drawColor(AndroidColor.rgb(231,231,231))
        paint.color=AndroidColor.rgb(180,180,180);canvas.drawCircle(580f,300f,78f,paint)
        path(138){moveTo(0f,670f);lineTo(190f,405f);lineTo(310f,585f);lineTo(450f,395f)
            lineTo(800f,700f);lineTo(800f,1200f);lineTo(0f,1200f);close()}
        path(63){moveTo(0f,760f);lineTo(140f,575f);lineTo(310f,773f);lineTo(545f,605f)
            lineTo(800f,770f);lineTo(800f,1200f);lineTo(0f,1200f);close()}
        // Irregular pale winding river, with two distinct banks crossing
        // diagonally separated actual optical corners after the same CenterCrop.
        path(250){moveTo(520f,732f);cubicTo(492f,820f,338f,882f,365f,950f)
            cubicTo(394f,985f,347f,1016f,372f,1060f);cubicTo(385f,1120f,302f,1162f,270f,1200f)
            lineTo(630f,1200f);cubicTo(543f,1125f,467f,1104f,443f,1048f)
            cubicTo(411f,1018f,465f,987f,431f,953f);cubicTo(416f,898f,557f,827f,545f,732f);close()}
        path(12){moveTo(0f,927f);cubicTo(157f,910f,278f,927f,369f,965f)
            lineTo(390f,989f);lineTo(347f,1008f);lineTo(384f,1041f);lineTo(322f,1070f)
            lineTo(0f,1140f);close()}
        path(22){moveTo(800f,850f);cubicTo(684f,900f,530f,892f,446f,938f)
            lineTo(421f,960f);lineTo(457f,984f);lineTo(419f,1010f);lineTo(472f,1052f)
            lineTo(800f,1110f);close()}
        // Natural small rock silhouettes on different riverbanks, not a repeated grid.
        path(32){moveTo(382f,1004f);lineTo(405f,984f);lineTo(428f,1000f)
            lineTo(420f,1026f);lineTo(391f,1030f);close()}
        path(74){moveTo(369f,1070f);lineTo(398f,1046f);lineTo(419f,1078f)
            lineTo(406f,1095f);lineTo(375f,1091f);close()}
        paint.color=AndroidColor.rgb(30,30,30);paint.typeface=Typeface.create("serif",Typeface.BOLD)
        paint.textSize=54f;canvas.drawText("MOONLIT RIDGE",75f,150f,paint)
        paint.typeface=Typeface.create("serif",Typeface.NORMAL);paint.textSize=24f
        canvas.drawText("A quiet valley",78f,194f,paint)
    }

    /** Read actual local fixture pixels, map the real measured button into the
     * center-cropped cover, and report the source edge/angular overlap before
     * requiring genuine on-screen optics. This is not a GPU result. */
    private fun coverGradientPreflight(file:File,windowWidth:Int,windowHeight:Int,rect:IntRect,
        illustrated:Boolean,name:String) {
        val bitmap=checkNotNull(BitmapFactory.decodeFile(file.path))
        try {
            val scale=maxOf(windowWidth.toFloat()/bitmap.width,windowHeight.toFloat()/bitmap.height)
            val offsetX=(windowWidth-bitmap.width*scale)/2f
            val offsetY=(windowHeight-bitmap.height*scale)/2f
            fun gray(x:Int,y:Int):Int {
                val c=bitmap.getPixel(x.coerceIn(0,bitmap.width-1),y.coerceIn(0,bitmap.height-1))
                return (AndroidColor.red(c)+AndroidColor.green(c)+AndroidColor.blue(c))/3
            }
            var probes=0;var strong=0;var maxGradient=0;val quadrants=mutableSetOf<Int>()
            for(y in rect.top until rect.bottom)for(x in rect.left until rect.right){
                val nx=(x+.5f-(rect.left+rect.right)/2f)/rect.width
                val ny=(y+.5f-(rect.top+rect.bottom)/2f)/rect.height
                val rr=nx*nx+ny*ny
                if(rr<.36f*.36f||rr>.475f*.475f||abs(nx*ny)<.045f)continue
                val sx=((x-offsetX)/scale).roundToInt();val sy=((y-offsetY)/scale).roundToInt()
                val gradient=maxOf(abs(gray(sx-8,sy)-gray(sx+8,sy)),abs(gray(sx,sy-8)-gray(sx,sy+8)))
                probes++;maxGradient=maxOf(maxGradient,gradient)
                if(gradient>=96){strong++;quadrants+= (if(nx>0)1 else 0)+(if(ny>0)2 else 0)}
            }
            val evidence="coverGradientPreflight illustrated=$illustrated scale=$scale probes=$probes strong=$strong quadrants=$quadrants maxGradient=$maxGradient"
            File(out,"$name-metrics.txt").appendText("$evidence\n");android.util.Log.i("LegadoPlayerOptics","$name $evidence")
            if(illustrated)assertTrue("Actual illustrated cover must have off-axis optical-edge overlap",strong>=24&&quadrants.size>=2)
        }finally{bitmap.recycle()}
    }

    /** Actual rim-only directional change, not a glyph, flat tint or an
     * asserted shader counter. Two held frames use the existing Kyant
     * Highlight.Default and different real parent pointer light directions. */
    private fun proveDirectionalRim(a:Bitmap,b:Bitmap,rect:IntRect,miuix:Boolean,name:String,stage:String){
        val half=rect.width/2f
        val radius=if(miuix)half*18f/28f else half
        val sectorSum=DoubleArray(8);val sectorCount=IntArray(8)
        var changed=0
        fun gray(c:Int)=(AndroidColor.red(c)+AndroidColor.green(c)+AndroidColor.blue(c))/3.0
        for(y in rect.top until rect.bottom)for(x in rect.left until rect.right){
            val px=x+.5f-(rect.left+rect.right)/2f;val py=y+.5f-(rect.top+rect.bottom)/2f
            val qx=abs(px)-half+radius;val qy=abs(py)-half+radius
            val sd=minOf(maxOf(qx,qy),0f)+sqrt(maxOf(qx,0f)*maxOf(qx,0f)+maxOf(qy,0f)*maxOf(qy,0f))-radius
            if(sd>0f||sd< -4f)continue
            val delta=gray(b.getPixel(x,y))-gray(a.getPixel(x,y))
            val sector=((atan2(py,px)+Math.PI)/(Math.PI/4)).toInt().coerceIn(0,7)
            sectorSum[sector]+=delta;sectorCount[sector]++
            if(abs(delta)>=2)changed++
        }
        val sectors=sectorSum.indices.map{sectorSum[it]/sectorCount[it].coerceAtLeast(1)}
        val spread=sectors.maxOrNull()!!-sectors.minOrNull()!!
        val line="realSpecular stage=$stage changedRim=$changed sectorLumaDelta=$sectors directionalSpread=$spread"
        File(out,"$name-metrics.txt").appendText("$line\n");android.util.Log.i("LegadoPlayerOptics","$name $line")
        assertTrue("Actual specular rim visibly changes",changed>=12)
        assertTrue("Real directional rather than uniform material change",spread>=.75)
    }
    private fun angleDistance(a:Float,b:Float):Float=abs(((a-b)%360f+540f)%360f-180f)

    private fun exercise(reader: Boolean, engine: UiDesignEngine, dark: Boolean,illustrated:Boolean=false) {
        assertEquals("io.legado.app.tts.test", app.packageName)
        assertTrue("Real API33+ device required", Build.VERSION.SDK_INT >= 33)
        val name = (if (reader) "tts" else "audio") + "-" + engine.name + "-" + (if (dark) "dark" else "light")+
            if(illustrated)"-illustrated" else ""
        File(out, "$name-metrics.txt").delete()
        val oldTheme = AppConfig.themeMode
        val prefs = app.defaultSharedPreferences
        val oldThemePref = prefs.getString(PreferKey.themeMode, null)
        val oldInk = AppConfig.isEInkMode
        val oldDesign = UiDesignPreferences.read(app)
        val oldBlur = UiDesignPreferences.readGlassBlur(app)
        val runField = BaseReadAloudService::class.java.getDeclaredField("isRun").apply { isAccessible = true }
        val pauseField = BaseReadAloudService::class.java.getDeclaredField("pause").apply { isAccessible = true }
        val wasRunning = runField.getBoolean(null); val wasPaused = pauseField.getBoolean(null)
        val play = AtomicInteger(); val stop = AtomicInteger()
        val stoppedAt=AtomicLong(-1L)
        val clock = mutableStateOf(AudioPlayerClock(11_000, 60_000, 25_000))
        val cover = File(app.cacheDir, "$name-static-cover.png")
        val audioCover=mutableStateOf(PlayerCoverIdentity("Local fixture", "", cover.absolutePath, null, true, false))
        // Actual existing BookCover/Glide blur sees local neutral half-plane,
        // not an artificial raw source or any user media.
        Bitmap.createBitmap(800, 1200, Bitmap.Config.ARGB_8888).let { bitmap ->
            try {
                val c = Canvas(bitmap)
                if(illustrated)drawIllustratedCover(c)
                else {
                    c.drawColor(AndroidColor.WHITE)
                    val paint = Paint().apply { color = AndroidColor.BLACK }
                    c.drawRect(0f,0f,400f,1200f,paint)
                }
                cover.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
        }
        try {
            instrumentation.runOnMainSync {
                val mode = if (dark) "2" else "1"
                prefs.edit().putString(PreferKey.themeMode, mode).commit()
                AppConfig.themeMode = mode; AppConfig.isEInkMode = false
                UiDesignPreferences.write(app, oldDesign.copy(engine = engine, colorMode = UiDesignColorMode.SEED,
                    seedArgb = 0xff808080.toInt(), paletteStyle = "NEUTRAL", glass = true, uiFontScale = 10))
                UiDesignPreferences.writeGlassBlur(app, UiGlassBlurStrength.HIGH)
                PlayerLensDeviceProbe.setChromatic(false)
            }
            ActivityScenario.launch<AudioResourceManagementActivity>(
                Intent(app, AudioResourceManagementActivity::class.java)).use { scenario ->
                var player: ReadAloudPlayerPanel? = null
                lateinit var actualHost:View
                val opticalFailures=mutableListOf<AssertionError>()
                fun recordOpticalFailure(check:()->Unit){
                    try{check()}catch(failure:AssertionError){
                        opticalFailures+=failure
                        android.util.Log.e("LegadoPlayerOptics","$name optical assertion failed; retaining independent screenshots",failure)
                    }
                }
                fun updateReaderCover(path:String?) {
                    val panel=checkNotNull(player)
                    val getter=ReadAloudPlayerPanel::class.java.getDeclaredMethod("getUiState").apply{isAccessible=true}
                    val setter=ReadAloudPlayerPanel::class.java.getDeclaredMethod("setUiState",ReadAloudPlayerPanel.PlayerUiState::class.java).apply{isAccessible=true}
                    val current=getter.invoke(panel) as ReadAloudPlayerPanel.PlayerUiState
                    setter.invoke(panel,current.copy(coverUrl=path,coverForcePath=true,coverAllowNameOverlay=false))
                }
                try {
                    scenario.onActivity { activity ->
                        if (reader) {
                            runField.setBoolean(null, true); pauseField.setBoolean(null, true)
                            val panel = ReadAloudPlayerPanel(activity).apply {
                                visibility = View.GONE
                                attach(activity, object : ReadAloudPlayerPanel.CallBack {
                                    override fun showMenuBar() {}
                                    override fun openChapterList() {}
                                    override fun onClickReadAloud() { play.incrementAndGet() }
                                    override fun finish() {}
                                    override fun openBookCharacters() {}
                                    override fun onReadAloudPlayerVisibilityChanged(visible: Boolean) {}
                                })
                            }
                            player = panel
                            actualHost=panel
                            activity.setContentView(FrameLayout(activity).apply {
                                addView(panel, FrameLayout.LayoutParams(-1, -1))
                            })
                            panel.setForegroundActive(true)
                            panel.openFromBottom(force = true)
                        } else {
                            actualHost=ComposeView(activity).apply {
                            setContent {
                                LegadoComposeTheme {
                                    AudioPlayerScreen(AudioPlayerUiState(
                                        bookUrl = "fixture://book", title = "Local fixture", chapterTitle = "Chapter 1",
                                        chapterUrl = "fixture://chapter/1", chapterIndex = 0, realChapterCount = 2, simulatedCount = 2,
                                        cover = audioCover.value,
                                        status = Status.PAUSE, ready = true, serviceRunning = true, mode = AudioPlay.PlayMode.LIST_END_STOP,
                                        cacheTotal = 2), clock, {},
                                        { play.incrementAndGet() }, { stoppedAt.set(SystemClock.uptimeMillis());stop.incrementAndGet() }, {}, {}, { _, _ -> }, {},
                                        "List stop", { emptyList() }, {}, {}, { _, _ -> }, {}, {}, { _, _ -> })
                                }
                            }
                            }
                            activity.setContentView(FrameLayout(activity).apply {
                                addView(actualHost,FrameLayout.LayoutParams(-1,-1))
                            })
                        }
                    }
                    val tag = if (reader) "player-transport-play" else "audio-transport-play"
                    var nativeSlop=0
                    scenario.onActivity { nativeSlop=ViewConfiguration.get(it).scaledTouchSlop }
                    val longTimeout=ViewConfiguration.getLongPressTimeout().toLong()
                    fun movementProof(downTime:Long,moveTime:Long,dx:Float,dy:Float,stage:String){
                        val distance=sqrt(dx*dx+dy*dy)
                        val message="$stage down=$downTime move=$moveTime returned=${SystemClock.uptimeMillis()} distance=$distance nativeSlop=$nativeSlop longTimeout=$longTimeout stoppedAt=${stoppedAt.get()} stopCount=${stop.get()}"
                        File(out,"$name-metrics.txt").appendText("$message\n")
                        android.util.Log.i("LegadoPlayerOptics","$name $message")
                        assertTrue("Movement genuinely exceeds native slop",distance>nativeSlop)
                        assertTrue("Move is dispatched before actual long-press deadline",moveTime-downTime in 0 until longTimeout)
                    }
                    // Same real transport, without the glass observer. A held
                    // beyond-slop move followed by UP must not tap or stop.
                    fun ordinaryDrag(o:Observation,stage:String,outside:Boolean){
                        val oldPlay=play.get();val oldStop=stop.get()
                        val d=SystemClock.uptimeMillis()
                        val dx=if(outside)o.button.width.toFloat() else o.button.width*.24f
                        val dy=if(outside)0f else o.button.height*.20f
                        pointer(o,d,MotionEvent.ACTION_DOWN)
                        var released=false
                        try{
                            val moved=pointer(o,d,MotionEvent.ACTION_MOVE,dx,dy)
                            movementProof(d,moved,dx,dy,stage)
                            assertEquals("No early stop after real move",oldStop,stop.get())
                            SystemClock.sleep(longTimeout+100L)
                            assertEquals("Held cancelled transport cannot stop",oldStop,stop.get())
                            pointer(o,d,MotionEvent.ACTION_UP,dx,dy)
                            released=true
                        }finally{if(!released)pointer(o,d,MotionEvent.ACTION_CANCEL,dx,dy)}
                        instrumentation.waitForIdleSync()
                        assertEquals("Cancelled gesture cannot play",oldPlay,play.get())
                        assertEquals("Cancelled gesture cannot stop",oldStop,stop.get())
                    }

                    if (reader) {
                        await(scenario, tag, "actual reader panel mount") { true }
                        scenario.onActivity {
                            val panel = checkNotNull(player)
                            val getter = ReadAloudPlayerPanel::class.java.getDeclaredMethod("getUiState").apply { isAccessible = true }
                            val setter = ReadAloudPlayerPanel::class.java.getDeclaredMethod("setUiState", ReadAloudPlayerPanel.PlayerUiState::class.java).apply { isAccessible = true }
                            val current = getter.invoke(panel) as ReadAloudPlayerPanel.PlayerUiState
                            setter.invoke(panel, current.copy(bookName = "Local fixture", chapterTitle = "Chapter 1",
                                coverUrl = cover.absolutePath, coverForcePath = true, coverAllowNameOverlay = false,
                                playing = false, serviceRunning = true, foregroundActive = true, expanded = true,
                                panelPhase = ReadAloudPlayerPanel.PanelPhase.Expanded, paragraphCount = 2,
                                progress = .5f, progressText = "1/2", chapterIndexText = "1/2", chapterCount = 2,
                                paragraphText = "Local neutral fixture",
                                focusText = ReadAloudPlayerPanel.FocusTextUi("fixture", 0, "Local neutral fixture")))
                        }
                    }
                    await(scenario, tag, "real cover, measured local source and initial raw sample") {
                        it.coverReady && !it.coverFallbackRequested && it.localScrim && !it.ordinaryScrim && it.sample?.sampleAvailable == true
                    }
                    // Allow the actual rate-limited final cover decode recording
                    // to settle, then prove the baseline didn't change during PixelCopy.
                    SystemClock.sleep(250)
                    val before = await(scenario, tag, "stable source and actual chromatic-off sample") {
                        it.coverReady && it.sample?.let { sample -> sample.sampleAvailable && sample.actualChromatic == false } == true
                    }
                    val rect = rawRect(before)
                    assertTrue(before.localScrim && !before.ordinaryScrim)
                    scenario.onActivity { activity ->
                        val colors=playerColorsForPalette(ReaderSheetStyle.resolve(activity))
                        val bounds=playerAtmosphereSourceBounds(colors,exposedDock=true)
                        val tint=safeBackdropTint(colors.panelStrong,listOf(colors.primaryText,colors.secondaryText),
                            .44f,listOf(colors.accent),bounds)
                        assertNotNull("Actual local source requires readable optical material",tint)
                        val sample=checkNotNull(before.sample)
                        val material=Color(sample.materialFillArgb)
                        val ink=Color(sample.materialInkArgb)
                        val localTint=checkNotNull(safeBackdropTint(material,emptyList(),if(engine==UiDesignEngine.MIUIX).25f else .35f,
                            listOf(ink),bounds))
                        assertEquals(localTint.alpha,checkNotNull(sample.materialTintAlpha),0.0001f)
                        for(source in bounds){
                            val bg=localTint.compositeOver(source)
                            val l1=ink.compositeOver(bg).luminance();val l2=bg.luminance()
                            assertTrue("Actual local icon contrast", (maxOf(l1,l2)+.05f)/(minOf(l1,l2)+.05f)>=3f)
                        }
                        if(engine==UiDesignEngine.MIUIX){
                            assertEquals(colors.selectedSurface.toArgb(),sample.materialFillArgb)
                            assertEquals(colors.selectedInk.toArgb(),sample.materialInkArgb)
                            assertNotEquals(sample.ordinaryFillArgb,sample.materialFillArgb)
                            val ordinaryTint=safeBackdropTint(Color(sample.ordinaryFillArgb),emptyList(),.35f,
                                listOf(Color(sample.ordinaryInkArgb)),bounds)
                            assertTrue("Same-polarity real material must not require more tint than inverse native fill",
                                ordinaryTint==null||localTint.alpha<=ordinaryTint.alpha)
                        }else assertEquals(sample.ordinaryFillArgb,sample.materialFillArgb)
                        val msg="realDockTintAlpha=${tint!!.alpha} realLocalTintAlpha=${localTint.alpha} sourceBounds=${bounds.map{it.toArgb().toUInt().toString(16)}} localFill=${sample.materialFillArgb.toUInt().toString(16)} localInk=${sample.materialInkArgb.toUInt().toString(16)}"
                        File(out,"$name-metrics.txt").appendText("$msg\n")
                    }
                    android.util.Log.i("LegadoPlayerOptics","$name neutral ready $before")
                    println("PLAYER-RAW-OPTICS $name neutral ready $before")
                    System.out.flush()
                    val off = snapshot(scenario, "$name-chromatic-off")
                    try {
                        coverGradientPreflight(cover,off.width,off.height,rect,illustrated,name)
                        val offObserved = await(scenario, tag, "unchanged actual neutral shader baseline") {
                            it.coverReady && it.sample?.let { sample -> sample.sampleAvailable && sample.actualChromatic == false } == true
                        }
                        assertEquals(false,offObserved.sample!!.actualChromatic)
                        assertEquals(rect, rawRect(offObserved))
                        assertEquals(before.sample!!.canonicalCaptures, offObserved.sample!!.canonicalCaptures)
                        scenario.onActivity { PlayerLensDeviceProbe.setChromatic(true) }
                        val ready = await(scenario, tag, "real new local optical draw") {
                            it.sample?.let { d -> d.sampleAvailable && d.actualChromatic == true && d.localDraws > checkNotNull(offObserved.sample).localDraws } == true
                        }
                        val on = snapshot(scenario, "$name-chromatic-on")
                        try {
                            val after = await(scenario, tag, "actual chromatic-on sample after PixelCopy") {
                                it.sample?.let { sample -> sample.sampleAvailable && sample.actualChromatic == true } == true
                            }
                            assertEquals(true,after.sample!!.actualChromatic)
                            assertEquals(rect, rawRect(ready)); assertEquals(rect, rawRect(after))
                            assertEquals("Control-only change must not re-record the source", before.sample!!.canonicalCaptures, after.sample!!.canonicalCaptures)
                            val modes="before=$before\nafter=$after"
                            File(out, "$name-metrics.txt").appendText("$modes\n")
                            android.util.Log.i("LegadoPlayerOptics","$name $modes")
                            println("PLAYER-RAW-OPTICS $name $modes")
                            System.out.flush()
                            recordOpticalFailure{proveFringe(off,on,rect,name,illustrated)}
                        } finally { on.recycle() }

                        if (!reader) {
                            scenario.onActivity { clock.value = AudioPlayerClock(12_000, 60_000, 28_000) }
                            snapshot(scenario, "$name-clock-only").recycle()
                            val tick = await(scenario, tag, "valid material after clock tick") { it.sample?.sampleAvailable == true }
                            assertEquals(rect, rawRect(tick))
                            assertEquals("Time-only tick cannot re-record cover", before.sample!!.canonicalCaptures, tick.sample!!.canonicalCaptures)
                        }

                        val preTouch = await(scenario, tag, "real pre-touch sample") { it.sample?.sampleAvailable == true }
                        var down = SystemClock.uptimeMillis()
                        if(illustrated)recordOpticalFailure{
                            val idleFrame=snapshot(scenario,"$name-idle-before-press")
                            val dx=rect.width*.24f;val dy=rect.height*.20f
                            down=SystemClock.uptimeMillis()
                            pointer(before,down,MotionEvent.ACTION_DOWN)
                            try {
                                // Real movement beyond native long-press slop;
                                // remains in the hit target and ends in CANCEL.
                                val moved=pointer(before,down,MotionEvent.ACTION_MOVE,-dx,dy)
                                movementProof(down,moved,-dx,dy,"illustrated-move")
                                assertEquals("No stop after the real initial movement",0,stop.get())
                                val first=await(scenario,tag,"held real pressure and first light direction"){
                                    it.sample?.let{d->d.sampleAvailable&&d.pressure>=.8f&&d.localDraws>preTouch.sample!!.localDraws}==true
                                }
                                val held=snapshot(scenario,"$name-pressed")
                                try {
                                    assertEquals(rect,rawRect(first));assertEquals(before.sample!!.canonicalCaptures,first.sample!!.canonicalCaptures)
                                    recordOpticalFailure{proveDirectionalRim(idleFrame,held,rect,!reader,name,"press")}
                                    pointer(before,down,MotionEvent.ACTION_MOVE,dx,-dy)
                                    val second=await(scenario,tag,"drag changes actual light direction"){
                                        it.sample?.let{d->d.sampleAvailable&&d.pressure>=.8f&&
                                            angleDistance(d.lightAngle,first.sample!!.lightAngle)>=10f&&d.localDraws>first.sample!!.localDraws}==true
                                    }
                                    val drag=snapshot(scenario,"$name-dragged")
                                    try{
                                        assertEquals(rect,rawRect(second));assertEquals(before.sample!!.canonicalCaptures,second.sample!!.canonicalCaptures)
                                        recordOpticalFailure{proveDirectionalRim(held,drag,rect,!reader,name,"drag")}
                                        File(out,"$name-metrics.txt").appendText("realHeld=$first\nrealDrag=$second\n")
                                    }finally{drag.recycle()}
                                    if(!reader){
                                        val remaining=(down+longTimeout+100L-SystemClock.uptimeMillis()).coerceAtLeast(0L)
                                        SystemClock.sleep(remaining)
                                        assertEquals("Held in-bounds drag cannot stop before CANCEL",0,stop.get())
                                    }
                                }finally{held.recycle()}
                            }finally{
                                pointer(before,down,MotionEvent.ACTION_CANCEL,dx,-dy)
                                idleFrame.recycle()
                            }
                        }else{
                        pointer(before, down, MotionEvent.ACTION_DOWN)
                        try {
                            pointer(before, down, MotionEvent.ACTION_MOVE, 4f)
                            if (reader) {
                                // No TTS long-click action, so a held actual pointer
                                // can present the local pressure/flow frame safely.
                                val held = snapshot(scenario, "$name-pressed")
                                try {
                                    val press = await(scenario, tag, "real held local material") { it.sample?.sampleAvailable == true }
                                    assertEquals(rect, rawRect(press))
                                    assertEquals(before.sample!!.canonicalCaptures, press.sample!!.canonicalCaptures)
                                    assertTrue(press.sample!!.localDraws > preTouch.sample!!.localDraws)
                                } finally { held.recycle() }
                            }
                        } finally { pointer(before, down, MotionEvent.ACTION_CANCEL, 4f) }
                        }
                        instrumentation.waitForIdleSync()
                        assertEquals("Cancelled native pointer no action", 0, play.get()); assertEquals("Cancelled native pointer no stop; last stop=${stoppedAt.get()}",0,stop.get())

                        down = SystemClock.uptimeMillis()
                        pointer(before, down, MotionEvent.ACTION_DOWN)
                        pointer(before, down, MotionEvent.ACTION_UP)
                        instrumentation.waitForIdleSync()
                        assertEquals("One native play action", 1, play.get()); assertEquals(0, stop.get())

                        if (!reader) {
                            val preLongPress = await(scenario, tag, "actual before audio long press") { it.sample?.sampleAvailable == true }
                            down = SystemClock.uptimeMillis()
                            pointer(before, down, MotionEvent.ACTION_DOWN)
                            var release = false
                            try {
                                SystemClock.sleep(longTimeout + 100L)
                                snapshot(scenario, "$name-long-pressed").recycle()
                                val pressed = await(scenario, tag, "actual held audio local material") { it.sample?.sampleAvailable == true }
                                assertEquals(rect, rawRect(pressed))
                                assertEquals(before.sample!!.canonicalCaptures, pressed.sample!!.canonicalCaptures)
                                assertTrue(pressed.sample!!.localDraws > preLongPress.sample!!.localDraws)
                                release = true
                            } finally {
                                pointer(before, down, if (release) MotionEvent.ACTION_UP else MotionEvent.ACTION_CANCEL)
                            }
                            instrumentation.waitForIdleSync()
                            assertEquals("Audio long press only stops", 1, play.get()); assertEquals(1, stop.get())
                        }
                        snapshot(scenario, "$name-after-pointer").recycle()
                        val idle = await(scenario, tag, "valid idle sample again") {
                            it.sample?.let{d->d.sampleAvailable&&(!illustrated||d.pressure<=.1f&&angleDistance(d.lightAngle,45f)<5f)}==true
                        }
                        assertEquals(rect, rawRect(idle))
                        assertEquals("Pointer-only change cannot re-record source", before.sample!!.canonicalCaptures, idle.sample!!.canonicalCaptures)
                        if(illustrated)snapshot(scenario,"$name-released").recycle()

                        // Actual narrow client layout and absent supplied cover.
                        // The app may use its legitimate default image; this is
                        // not a claim of absent pixels or a fake optically rich source.
                        scenario.onActivity { activity ->
                            val narrow=(320*activity.resources.displayMetrics.density).roundToInt()
                                .coerceAtMost(actualHost.width-1)
                            assertTrue(narrow>0)
                            actualHost.layoutParams=actualHost.layoutParams.apply{width=narrow}
                        }
                        val narrow=await(scenario,tag,"real narrower dock and local profile"){
                            it.localScrim&&it.sample?.sampleAvailable==true&&it.button.right<rect.right
                        }
                        rawRect(narrow)
                        snapshot(scenario,"$name-narrow").recycle()
                        scenario.onActivity {
                            actualHost.layoutParams=actualHost.layoutParams.apply{width=-1}
                            if(reader)updateReaderCover(null)else audioCover.value=audioCover.value.copy(path=null)
                        }
                        val noCover=await(scenario,tag,"no user cover, restored full dock"){
                            it.localScrim&&it.button==before.button&&it.coverFallbackRequested&&(it.coverReady||it.coverUnavailable)&&it.sample?.sampleAvailable==true
                        }
                        rawRect(noCover)
                        // Observe the real default image, not the static placeholder
                        // left by a failed/null primary request. Require the actual
                        // no-path request, restored geometry, decoded image and current
                        // static capture. The previous fixed delay admitted a legal
                        // final thumbnail decode during the supposedly idle window.
                        val narrowCaptures=checkNotNull(narrow.sample).canonicalCaptures
                        val noCoverStable=await(scenario,tag,"decoded default and current static fallback source"){
                            it.localScrim&&it.button==before.button&&it.coverFallbackRequested&&
                                it.coverReady&&!it.coverUnavailable&&it.sample?.let { d ->
                                d.sampleAvailable&&d.sourceCurrentStatic&&d.canonicalCaptures>narrowCaptures
                            }==true
                        }
                        File(out,"$name-metrics.txt").appendText("paused transition=$noCover baseline=$noCoverStable\n")
                        snapshot(scenario,"$name-default-cover-paused").recycle()
                        val still=await(scenario,tag,"idle fallback source"){it.localScrim&&it.sample?.sampleAvailable==true}
                        File(out,"$name-metrics.txt").appendText("paused first=$still\n")
                        recordOpticalFailure {
                            assertEquals("Paused source not continually recorded",noCoverStable.sample!!.canonicalCaptures,still.sample!!.canonicalCaptures)
                            assertTrue("Paused source stays current",still.sample!!.sourceCurrentStatic)
                            assertTrue("Actual decoded default remains ready",still.coverFallbackRequested&&still.coverReady&&!still.coverUnavailable)
                        }
                        // Keep the very first exact equality; sample two additional independent
                        // idle windows rather than letting a failure hide the OFF/eInk checks.
                        repeat(2){ index ->
                            SystemClock.sleep(500)
                            val observed=await(scenario,tag,"paused fallback observation ${index+1}"){it.localScrim&&it.sample?.sampleAvailable==true}
                            File(out,"$name-metrics.txt").appendText("paused subsequent=$observed\n")
                            recordOpticalFailure {
                                assertEquals("Paused static sample remains unchanged",noCoverStable.sample!!.canonicalCaptures,observed.sample!!.canonicalCaptures)
                                assertTrue("Paused source stays current",observed.sample!!.sourceCurrentStatic)
                                assertTrue("Actual decoded default remains ready",observed.coverFallbackRequested&&observed.coverReady&&!observed.coverUnavailable)
                            }
                        }
                        scenario.onActivity { UiDesignPreferences.writeGlassBlur(app, UiGlassBlurStrength.OFF) }
                        val ordinary=await(scenario, tag, "ordinary OFF button, no reader") {
                            it.sample == null && it.ordinaryScrim && !it.localScrim
                        }
                        val ordinaryFrame=snapshot(scenario,"$name-glass-off")
                        try{
                            val bounds=ordinary.button
                            val pixel=ordinaryFrame.getPixel(bounds.left+(bounds.width*.20f).roundToInt(),
                                (bounds.top+bounds.bottom)/2)
                            val expected=before.sample!!.ordinaryFillArgb
                            val delta=maxOf(abs(AndroidColor.red(pixel)-AndroidColor.red(expected)),
                                abs(AndroidColor.green(pixel)-AndroidColor.green(expected)),
                                abs(AndroidColor.blue(pixel)-AndroidColor.blue(expected)))
                            File(out,"$name-metrics.txt").appendText("ordinaryFallbackPixel=${pixel.toUInt().toString(16)} expected=${expected.toUInt().toString(16)} delta=$delta\n")
                            assertTrue("Ordinary fallback uses the original native opaque fill",delta<=3)
                            assertTrue("Ordinary native icon contrast",
                                PlayerControlTones.contrast(before.sample!!.ordinaryInkArgb,expected)>=4.5)
                        }finally{ordinaryFrame.recycle()}
                        if(!reader&&illustrated)ordinaryDrag(ordinary,"glass-off-in-bounds",outside=false)
                        scenario.onActivity {
                            AppConfig.isEInkMode = true
                            UiDesignPreferences.writeGlassBlur(app, UiGlassBlurStrength.HIGH)
                        }
                        val eink=await(scenario, tag, "ordinary eInk button, no reader") { it.sample == null && it.ordinaryScrim && !it.localScrim }
                        snapshot(scenario, "$name-eink").recycle()
                        if(!reader&&illustrated){
                            ordinaryDrag(eink,"eink-outside",outside=true)
                            // Real motion below slop still permits an intentional
                            // long press; the prior stationary long press is retained.
                            val oldPlay=play.get();val oldStop=stop.get()
                            val d=SystemClock.uptimeMillis()
                            val dx=nativeSlop*.25f
                            pointer(eink,d,MotionEvent.ACTION_DOWN)
                            try{
                                pointer(eink,d,MotionEvent.ACTION_MOVE,dx,0f)
                                SystemClock.sleep(longTimeout+100L)
                                assertEquals("Within-slop intentional long press stops once",oldStop+1,stop.get())
                            }finally{pointer(eink,d,MotionEvent.ACTION_UP,dx,0f)}
                            instrumentation.waitForIdleSync()
                            assertEquals(oldPlay,play.get());assertEquals(oldStop+1,stop.get())
                        }
                        if(opticalFailures.isNotEmpty()){
                            val failure=opticalFailures.first()
                            opticalFailures.drop(1).forEach(failure::addSuppressed)
                            throw failure
                        }
                    } finally { off.recycle() }
                } finally {
                    scenario.onActivity { player?.setForegroundActive(false) }
                }
            }
        } finally {
            instrumentation.runOnMainSync {
                PlayerLensDeviceProbe.setChromatic(null)
                runField.setBoolean(null, wasRunning); pauseField.setBoolean(null, wasPaused)
                prefs.edit().also { if (oldThemePref == null) it.remove(PreferKey.themeMode) else it.putString(PreferKey.themeMode, oldThemePref) }.commit()
                AppConfig.themeMode = oldTheme; AppConfig.isEInkMode = oldInk
                UiDesignPreferences.write(app, oldDesign); UiDesignPreferences.writeGlassBlur(app, oldBlur)
            }
            cover.delete()
        }
    }
}
