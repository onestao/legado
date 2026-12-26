package io.legado.app.ui.book.read

import android.animation.ValueAnimator
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.ReadAloudPlaybackState
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.service.BaseReadAloudService
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.ui.book.read.config.ReaderSheetStyle
import io.legado.app.ui.widget.compose.safeBackdropTint
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import splitties.init.injectAsAppCtx
import java.io.File
import java.time.Duration

/**
 * Actual player root, actual native widgets, local generated fixture cover and
 * simulated playback state. This is not a novel download, a mock screen, or GPU
 * glass proof. The Android inset fixture is supplied to the actual ComposeView.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],qualifiers="zh-rCN-w390dp-h844dp-mdpi",application=Application::class,manifest=Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeReadAloudVisualReviewTest {
    @Before fun resources() {
        assumeTrue(System.getProperty("native.qa.resources.enabled")=="true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
    }

    @Test fun materialRedLightFullPlayerAndInlineRateModals() = review(UiDesignEngine.MATERIAL_EXPRESSIVE,false)
    @Test fun materialRedDarkFullPlayerAndInlineRateModals() = review(UiDesignEngine.MATERIAL_EXPRESSIVE,true)
    @Test fun miuixLightFullPlayerAndInlineRateModals() = review(UiDesignEngine.MIUIX,false)
    @Test fun miuixDarkFullPlayerAndInlineRateModals() = review(UiDesignEngine.MIUIX,true)
    @Test fun materialActiveFluidDrawProbe() = review(UiDesignEngine.MATERIAL_EXPRESSIVE,false,true)

    private fun review(engine: UiDesignEngine, night: Boolean, motionProbe: Boolean = false) {
        val controller=Robolectric.buildActivity(VisualActivity::class.java).setup()
        val activity=controller.get()
        val prefs=activity.defaultSharedPreferences
        val oldSettings=UiDesignPreferences.read(activity)
        val oldTheme=AppConfig.themeMode
        val oldInk=AppConfig.isEInkMode
        val oldThemePref=prefs.getString(PreferKey.themeMode,null)
        val oldFollowSystemPref=prefs.getBoolean(PreferKey.ttsFollowSys,true)
        val hadFollowSystemPref=prefs.contains(PreferKey.ttsFollowSys)
        val previousTimerPref=prefs.all[PreferKey.ttsTimer]
        val running=BaseReadAloudService::class.java.getDeclaredField("isRun").apply { isAccessible=true }
        val pause=BaseReadAloudService::class.java.getDeclaredField("pause").apply { isAccessible=true }
        val wasRunning=running.getBoolean(null)
        val wasPause=pause.getBoolean(null)
        val durationSetter=ValueAnimator::class.java.getMethod("setDurationScale",Float::class.javaPrimitiveType)
        val durationGetter=ValueAnimator::class.java.getMethod("getDurationScale")
        val oldDuration=durationGetter.invoke(null) as Float
        val oldFramePaused=ShadowChoreographer.isPaused()
        val oldFrameDelay=ShadowChoreographer.getFrameDelay()
        val root=FrameLayout(activity)
        val player=ReadAloudPlayerPanel(activity).apply { visibility=View.GONE }
        val getter=ReadAloudPlayerPanel::class.java.getDeclaredMethod("getUiState").apply { isAccessible=true }
        val setter=ReadAloudPlayerPanel::class.java.getDeclaredMethod("setUiState",ReadAloudPlayerPanel.PlayerUiState::class.java).apply { isAccessible=true }
        fun state()=getter.invoke(player) as ReadAloudPlayerPanel.PlayerUiState
        val cover=File(activity.cacheDir,"native-visual-fixture-cover.png")
        val name="${engine.name}-${if(night)"dark" else "light"}"
        val out=System.getProperty("native.qa.preview.dir")?.let(::File)
        val inset=WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0,40,0,0))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0,0,0,24))
            .setVisible(WindowInsetsCompat.Type.statusBars(),true)
            .setVisible(WindowInsetsCompat.Type.navigationBars(),true)
            .build()
        try {
            val mode=if(night)"2" else "1"
            prefs.edit().putString(PreferKey.themeMode,mode).commit()
            AppConfig.themeMode=mode
            AppConfig.isEInkMode=false
            AppConfig.ttsFlowSys=false
            UiDesignPreferences.write(activity,oldSettings.copy(engine=engine,
                colorMode=UiDesignColorMode.SEED,
                seedArgb=if(engine==UiDesignEngine.MATERIAL_EXPRESSIVE)0xffa92525.toInt() else 0xff2868c6.toInt(),
                paletteStyle="TONAL_SPOT",glass=false,uiFontScale=10))
            // Software Bitmap Canvas cannot draw Kyant RuntimeShader. Explicitly
            // inspect actual native geometry/fallback, never claim GPU glass from PNG.
            println("VISUAL software-canvas fallback: glass disabled for screenshot fixture only")
            val nativePlayerColors = playerColorsForPalette(ReaderSheetStyle.resolve(activity))
            val sourceBounds = playerAtmosphereSourceBounds(nativePlayerColors)
            val textRoles = listOf(nativePlayerColors.primaryText, nativePlayerColors.secondaryText)
            val controlRoles = listOf(nativePlayerColors.accent)
            val genericTint = safeBackdropTint(nativePlayerColors.panelStrong, textRoles, .44f, controlRoles)
            val dockTint = safeBackdropTint(nativePlayerColors.panelStrong, textRoles, .44f,
                controlRoles, sourceBounds)
            assertEquals("Player source includes all independent RGB extremes",8,sourceBounds.size)
            assertNotNull("Actual bounded player atmosphere provides readable material",dockTint)
            assertTrue("Known material must be no more opaque than arbitrary-page guard",
                dockTint!!.alpha <= (genericTint?.alpha ?: 1f))
            val exposedBounds=playerAtmosphereSourceBounds(nativePlayerColors,exposedDock=true)
            val exposedTint=safeBackdropTint(nativePlayerColors.panelStrong,textRoles,.44f,controlRoles,exposedBounds)
            assertEquals(8,exposedBounds.size)
            assertNotNull("Actual theme still permits readable exposed dock material",exposedTint)
            for(source in exposedBounds){
                val bg=exposedTint!!.compositeOver(source)
                fun contrast(ink:androidx.compose.ui.graphics.Color):Float {
                    val a=ink.compositeOver(bg).luminance()
                    val b=bg.luminance()
                    return (maxOf(a,b)+.05f)/(minOf(a,b)+.05f)
                }
                for(ink in textRoles)assertTrue("Exposed real text contrast",contrast(ink)>=4.5f)
                for(ink in controlRoles)assertTrue("Exposed actual control contrast",contrast(ink)>=3f)
            }
            val region=checkNotNull(PlayerDockScrimRegion.from(1080,1920,32,1200,1016,600))
            val (top,end)=region.transition(63f)
            assertEquals(1200f/1920f,top,0.0001f)
            assertEquals(1263f/1920f,end,0.0001f)
            assertNotNull(PlayerDockScrimRegion.from(320,640,10,380,300,220))
            assertNull("Side-by-side reader text retains ordinary scrim",
                PlayerDockScrimRegion.from(1920,1080,1200,300,650,600))
            assertNull(PlayerDockScrimRegion.from(320,640,10,600,300,220))
            // Render the actual production native mask onto a transparent
            // synthetic viewport, not a screenshot approximation. Compare
            // ordinary alpha at each y, so its original gradient never
            // contaminates measured local feather values.
            val featherRegion=checkNotNull(PlayerDockScrimRegion.from(320,640,10,380,300,220))
            val colors=playerReadabilityScrim(nativePlayerColors)
            val ordinaryMask=Bitmap.createBitmap(320,640,Bitmap.Config.ARGB_8888)
            val localMask=Bitmap.createBitmap(320,640,Bitmap.Config.ARGB_8888)
            try {
                val normalShader=ordinaryPlayerScrimShader(colors,640)
                val localShader=checkNotNull(createPlayerDockScrimShader(colors,featherRegion,72f,36f,24f))
                Canvas(ordinaryMask).drawRect(0f,0f,320f,640f,android.graphics.Paint().apply { shader=normalShader })
                Canvas(localMask).drawRect(0f,0f,320f,640f,android.graphics.Paint().apply { shader=localShader })
                fun fraction(x:Int,y:Int):Float {
                    val b=android.graphics.Color.alpha(ordinaryMask.getPixel(x,y))
                    assertTrue("Ordinary scrim has actual alpha",b>0)
                    return android.graphics.Color.alpha(localMask.getPixel(x,y)).toFloat()/b
                }
                assertEquals(1f,fraction(160,379),.02f)
                assertEquals(1f,fraction(5,500),.02f)
                assertEquals(.844f,fraction(160,398),.04f)
                assertEquals(.5f,fraction(160,416),.04f)
                assertEquals(.156f,fraction(160,434),.04f)
                assertEquals(0f,fraction(160,458),.02f)
                assertEquals(.5f,fraction(28,500),.04f)
                assertEquals(0f,fraction(160,500),.02f)
                assertEquals(.5f,fraction(160,588),.04f)
                assertEquals(1f,fraction(160,602),.02f)
                println("VISUAL measured local scrim feather retained top/side/bottom outside dock and gradual alpha")
            } finally { ordinaryMask.recycle();localMask.recycle() }
            println("VISUAL exposed actual theme tintAlpha=${exposedTint!!.alpha} bounds=${exposedBounds.map{it.toArgb().toUInt().toString(16)}}")
            println("VISUAL real player material contrast $name tintAlpha=${dockTint.alpha} genericAlpha=${genericTint?.alpha} bounds=${sourceBounds.map { it.toArgb().toUInt().toString(16) }} panel=${nativePlayerColors.panelStrong.toArgb().toUInt().toString(16)}" +
                " primary=${nativePlayerColors.primaryText.toArgb().toUInt().toString(16)} secondary=${nativePlayerColors.secondaryText.toArgb().toUInt().toString(16)} accent=${nativePlayerColors.accent.toArgb().toUInt().toString(16)}" +
                " systemMask=${playerSystemBarTintAlpha(nativePlayerColors,true)}")
            durationSetter.invoke(null,0f)
            assertFalse(readerMotionEnabled(activity,true))
            WindowCompat.setDecorFitsSystemWindows(activity.window,false)
            activity.window.statusBarColor=android.graphics.Color.TRANSPARENT
            activity.window.navigationBarColor=android.graphics.Color.TRANSPARENT
            root.addView(player,FrameLayout.LayoutParams(-1,-1))
            activity.setContentView(root)
            val b=Bitmap.createBitmap(300,400,Bitmap.Config.ARGB_8888)
            try {
                val canvas=Canvas(b)
                val paint=Paint(Paint.ANTI_ALIAS_FLAG)
                paint.shader=LinearGradient(0f,0f,300f,400f,
                    intArrayOf(android.graphics.Color.BLACK,0xff163f4c.toInt(),0xff87b9b2.toInt(),0xffcb8460.toInt(),android.graphics.Color.WHITE),
                    floatArrayOf(0f,.15f,.48f,.85f,1f), Shader.TileMode.CLAMP)
                canvas.drawRect(0f,0f,300f,400f,paint)
                paint.shader=null;paint.color=0xfffff0dc.toInt();canvas.drawCircle(210f,105f,55f,paint)
                paint.color=0xff182d38.toInt();canvas.drawRect(24f,282f,276f,360f,paint)
                paint.color=android.graphics.Color.WHITE;paint.textSize=24f;paint.textAlign=Paint.Align.CENTER
                canvas.drawText("VISUAL FIXTURE",150f,329f,paint)
                cover.outputStream().use { assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,it)) }
            } finally { b.recycle() }
            running.setBoolean(null,true);pause.setBoolean(null,false)
            player.setForegroundActive(true);player.openFromBottom(force=true)
            settle(root)
            val compose=composeChildren(player).single()
            val host=checkNotNull(findRoot(compose))
            ViewCompat.dispatchApplyWindowInsets(root,inset)
            ViewCompat.dispatchApplyWindowInsets(compose,inset)
            ViewCompat.dispatchApplyWindowInsets(host.view,inset)
            val paragraphs=listOf(
                "清晨窗边的光渐渐变亮，远处传来风声。",
                "她把书合上，轻声说，今天也要有一点新的收获。",
                "窗外清风穿过树梢，朗读进度轻轻移动。此时他抬起头，望向宽阔的远方，继续沿着小径慢慢前行。",
                "他点点头：我们先把手边的事情做好吧。",
                "安静的午后，翻页声像渐渐远去的脚步。")
            val route=io.legado.app.help.readaloud.speech.SpeechRoute(engineType=io.legado.app.help.readaloud.speech.SpeechRoute.ENGINE_HTTP, engineValue="native-visual-local")
            val sample=state().copy(bookName="朗读视觉验收样本",author="本地测试数据",
                coverUrl=cover.absolutePath,coverForcePath=true,coverAllowNameOverlay=false,
                chapterTitle="第12章 清晨与远方",chapterIndexText="12/42",chapterIndex=11,chapterCount=42,
                playing=true,playbackPhase=ReadAloudPlaybackState.PHASE_PLAYING,serviceRunning=true,
                timerMinute=26,progress=.5f,progressText="3/5",paragraphIndex=2,paragraphCount=5,
                paragraphText=paragraphs[2],currentCueIndex=2,chapterKey="local-visual",paragraphKey="cue-2",
                paragraphSequence=2,focusText=ReadAloudPlayerPanel.FocusTextUi("cue-2",2,paragraphs[2]),
                textCues=paragraphs.mapIndexed { i,t -> ReadAloudPlayerPanel.TextCueUi(i,t,i==2,"cue-$i",i,i*20) },
                sceneSegments=paragraphs.mapIndexed { i,t ->
                    val narrator=i%2==0 && i!=2
                    ReadAloudPlayerPanel.SceneSegmentUi(i,"scene-$i",t,if(narrator)"narrator" else "character",
                        if(narrator)0L else if(i==1||i==2)1L else 2L,
                        if(narrator)"" else if(i==1||i==2)"示例角色甲" else "示例角色乙",
                        "","",i!=3,narrator,i==2,i*20)
                },
                multiRoleEnabled=true,followSystemSpeechRate=false,speechRate=100,
                voiceSpeedCorrection=1f,voiceSpeedFollowSystemBlocked=false,actualRoute=route,actualEngineName="本地验收音源",
                foregroundActive=true,expanded=true,panelPhase=ReadAloudPlayerPanel.PanelPhase.Expanded)
            fun bind(modeValue: ReadAloudPlayerPanel.DisplayMode) {
                setter.invoke(player,sample.copy(mode=modeValue))
                settle(root)
            }
            fun nodes()=host.semanticsOwner.getAllSemanticsNodes(true)
            fun tag(t:String)=checkNotNull(nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag)==t }) {
                "Missing actual full-player native node $t"
            }
            fun assertOwner(expected: PlayerBackdropOwner) {
                // Real full-player fallback hierarchy, not hardware/optical proof.
                val owners=nodes().mapNotNull { it.config.getOrNull(PlayerBackdropOwnerKey) }
                assertEquals(listOf(expected.name),owners)
            }
            fun drawFrame():Bitmap {
                host.view.requestLayout();compose.requestLayout();root.requestLayout()
                settle(root,4)
                return Bitmap.createBitmap(390,844,Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
            }
            fun save(frame:Bitmap,suffix:String) {
                out?.let { it.mkdirs();File(it,"$name-$suffix.png").outputStream().use { file ->
                    assertTrue(frame.compress(Bitmap.CompressFormat.PNG,100,file))
                } }
            }
            fun assertRenderedAtmosphereBounds(frame:Bitmap) {
                // Actual uncovered margins: no control, text or modal is in these columns.
                // Cover fixture includes pure black/white endpoints; motion test repeats this
                // while the real radial centers move. Guard the whole source range, not a
                // single favorable pixel. Native canvas may round 8-bit interpolation by one.
                val lr=sourceBounds.minOf { it.red }; val hr=sourceBounds.maxOf { it.red }
                val lg=sourceBounds.minOf { it.green }; val hg=sourceBounds.maxOf { it.green }
                val lb=sourceBounds.minOf { it.blue }; val hb=sourceBounds.maxOf { it.blue }
                var sampled=0
                for(x in listOf(3,386)) for(y in 0 until 844 step 2) {
                    val c=androidx.compose.ui.graphics.Color(frame.getPixel(x,y))
                    assertTrue("Actual atmosphere pixel outside conservative source bounds ($x,$y) $c range=$sourceBounds",
                        c.red>=lr-.005f&&c.red<=hr+.005f&&c.green>=lg-.005f&&c.green<=hg+.005f&&
                            c.blue>=lb-.005f&&c.blue<=hb+.005f)
                    sampled++
                }
                println("VISUAL actual atmosphere range verified on $sampled unobstructed native pixels")
            }
            fun assertGeometry(modeValue:ReadAloudPlayerPanel.DisplayMode,frame:Bitmap) {
                assertRenderedAtmosphereBounds(frame)
                assertOwner(PlayerBackdropOwner.DOCK)
                val top=tag("player-top-bar").boundsInRoot
                val body=tag("player-mode-pager").boundsInRoot
                val dock=tag("player-control-dock").boundsInRoot
                val progress=tag("player-progress").boundsInRoot
                val rate=tag("player-speed-global").boundsInRoot
                val correction=tag("player-speed-correction").boundsInRoot
                assertTrue("Actual safe top inset respected: $top",top.top>=39f)
                assertTrue("Top is above actual reading body",top.bottom<=body.top+1)
                // This fixture deliberately turns glass OFF. An opaque dock must
                // reserve its whole height, not obscure text under a fake strip.
                // The separate real-device optical suite verifies the full
                // rounded material and actual text underlap when glass is ON.
                assertTrue("Reading body is visible and never covered with glass OFF",
                    body.height>0f&&body.bottom<=dock.top+1f)
                assertFalse(nodes().any { it.config.getOrNull(SemanticsProperties.TestTag)=="player-dock-transition-strip" })
                assertNull("No underlap material when glass is OFF",nodes().firstOrNull {
                    it.config.getOrNull(SemanticsProperties.TestTag)=="player-dock-underlap-material" })
                assertEquals("No hidden underlap behind opaque material",0f,
                    checkNotNull(tag("player-control-dock").config.getOrNull(PlayerDockPresentationKey)).underlapDp,0f)
                assertTrue("Actual progress is before rate controls",progress.bottom<=minOf(rate.top,correction.top)+1)
                assertTrue("Bottom dock inside safe screen",dock.bottom<=821f&&dock.left>=0&&dock.right<=390)
                for(t in listOf("player-transport-play","player-feature-chapter","player-feature-timer",
                    "player-feature-engine","player-feature-characters","player-speed-global","player-speed-correction")) {
                    val n=tag(t);val hit=n.touchBoundsInRoot
                    assertTrue("$t actual action",n.config.getOrNull(SemanticsActions.OnClick)?.action!=null)
                    assertTrue("$t whole touch target $hit",hit.width>=47f&&hit.height>=47f &&
                        hit.left>=dock.left-1&&hit.right<=dock.right+1&&hit.top>=dock.top-1&&hit.bottom<=dock.bottom+1)
                }
                assertEquals(true,tag("player-mode:${modeValue.name}").config.getOrNull(SemanticsProperties.Selected))
                val front=if(modeValue==ReadAloudPlayerPanel.DisplayMode.Immersive) {
                    val n=tag("player-cover-front").boundsInRoot
                    assertTrue("Actual foreground cover remains visible $n",n.width>=76&&n.height>=100)
                    n.toString()
                } else "native text/scene"
                val atmosphere=tag("player-cover-atmosphere").boundsInRoot
                val fluid=tag("player-fluid-backdrop:static").boundsInRoot
                assertEquals("Atmosphere and fluid occupy same root",atmosphere,fluid)
                // Compare actual adjacent background pixels away from labels
                // and buttons at the status-inset and toolbar/body joins.
                // This catches the previous full-width opaque forehead even
                // though the mode controls themselves were laid out correctly.
                fun seam(y:Int):Int {
                    val before=(y-1).coerceIn(0,843);val after=y.coerceIn(0,843)
                    return listOf(3,386).maxOf { x ->
                        val a=frame.getPixel(x,before);val b=frame.getPixel(x,after)
                        maxOf(kotlin.math.abs(android.graphics.Color.red(a)-android.graphics.Color.red(b)),
                            kotlin.math.abs(android.graphics.Color.green(a)-android.graphics.Color.green(b)),
                            kotlin.math.abs(android.graphics.Color.blue(a)-android.graphics.Color.blue(b)))
                    }
                }
                val systemJoin=seam(top.top.toInt());val toolbarJoin=seam(top.bottom.toInt())
                assertTrue("No solid background discontinuity at status join: $systemJoin",systemJoin<30)
                assertTrue("No solid background discontinuity at toolbar join: $toolbarJoin",toolbarJoin<30)
                println("VISUAL $name $modeValue top=$top body=$body dock=$dock progress=$progress rate=$rate correction=$correction cover=$front atmosphere=$atmosphere statusSeam=$systemJoin toolbarSeam=$toolbarJoin")
            }
            fun click(t:String) {
                assertTrue(checkNotNull(tag(t).config.getOrNull(SemanticsActions.OnClick)?.action)())
                settle(root)
            }
            bind(ReadAloudPlayerPanel.DisplayMode.Immersive)
            // Both the foreground and the actual native BookCover.loadBlur result
            // now draw in Compose; the latter is the actual CustomTarget<Drawable>
            // and no longer an independent interop AndroidView. The renderer tag
            // reports ready only when Glide returned a real usable bitmap.
            fun blurState():String? = nodes().mapNotNull {
                it.config.getOrNull(SemanticsProperties.TestTag)
            }.firstOrNull { it.startsWith("player-cover-blur:") }
            fun toolkitFailureForActualCover():Boolean {
                val logs=org.robolectric.shadows.ShadowLog.getLogsForTag("Glide")
                return logs.any { it.msg.contains(cover.absolutePath) &&
                    it.throwable?.toString()?.contains("com.google.android.renderscript.Toolkit")==true }
            }
            fun foregroundFingerprint(frame:Bitmap):Boolean {
                val rect=tag("player-cover-front").boundsInRoot
                fun matches(x:Float,y:Float,expected:Int):Boolean {
                    val actual=frame.getPixel((rect.left+rect.width*x).toInt(),(rect.top+rect.height*y).toInt())
                    return listOf(
                        kotlin.math.abs(android.graphics.Color.red(actual)-android.graphics.Color.red(expected)),
                        kotlin.math.abs(android.graphics.Color.green(actual)-android.graphics.Color.green(expected)),
                        kotlin.math.abs(android.graphics.Color.blue(actual)-android.graphics.Color.blue(expected))
                    ).max()<=8
                }
                // Actual fixture circle centre and dark label-strip interior;
                // these independent exact colors cannot be the default cover.
                return matches(.70f,.2625f,0xfffff0dc.toInt()) &&
                    matches(.12f,.75f,0xff182d38.toInt())
            }
            var frontReady=false
            var actualBlurReady=false
            var knownNativeBlurLimit=false
            repeat(120) {
                if(!frontReady||(!actualBlurReady&&!knownNativeBlurLimit)) {
                    Thread.sleep(50)
                    settle(root,4)
                    val frame=drawFrame()
                    try { frontReady=foregroundFingerprint(frame) } finally { frame.recycle() }
                    actualBlurReady=blurState()=="player-cover-blur:ready"
                    knownNativeBlurLimit=blurState()=="player-cover-blur:unavailable"&&toolkitFailureForActualCover()
                }
            }
            assertTrue("Actual Compose foreground cover matches both fixture pixel fingerprints",frontReady)
            val actualTag=checkNotNull(blurState()) { "Actual BookCover.loadBlur Compose drawable state" }
            assertEquals("Actual blurred cover layer fills original atmosphere",
                tag("player-cover-atmosphere").boundsInRoot,tag(actualTag).boundsInRoot)
            if(actualBlurReady) {
                println("VISUAL actual native BookCover.loadBlur CustomTarget bitmap ready, drawn in Compose")
            } else {
                // Keep the precise platform JNI dependency failure visible, not
                // a generic pass on missing image or a substitute blur algorithm.
                println("VISUAL actual BookCover.loadBlur CustomTarget state=${blurState()}")
                org.robolectric.shadows.ShadowLog.getLogsForTag("Glide").takeLast(8).forEach {
                    println("VISUAL glide diagnostic: ${it.msg} ${it.throwable}")
                }
                assertTrue("Only the exact host Toolkit JNI failure may limit native blur QA",knownNativeBlurLimit)
                println("VISUAL LIMITATION: Android Toolkit unavailable in host JVM; real blur NOT validated here. Atmosphere bounds include absence of cover.")
            }
            println("VISUAL foreground fixture two exact pixel fingerprints confirmed")
            if(motionProbe) {
                val beforeStatic=drawFrame();beforeStatic.recycle()
                // Robolectric's automatic vsync can keep advancing virtual time
                // indefinitely for a legitimate infinite transition. Explicit
                // paused choreographer + 16ms stepped clock keeps actual frame
                // callbacks bounded; the production fluid is NOT disabled.
                ShadowChoreographer.setPaused(true)
                ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
                durationSetter.invoke(null,1f)
                assertTrue(readerMotionEnabled(activity,true))
                setter.invoke(player,sample.copy(playing=false,mode=ReadAloudPlayerPanel.DisplayMode.Immersive))
                settle(root,4)
                setter.invoke(player,sample.copy(playing=true,mode=ReadAloudPlayerPanel.DisplayMode.Immersive))
                settle(root,4)
                val first=drawFrame()
                try {
                    tag("player-fluid-backdrop:animated")
                    assertRenderedAtmosphereBounds(first)
                    repeat(24) { settle(root,4) }
                    val second=drawFrame()
                    try {
                        assertRenderedAtmosphereBounds(second)
                        var changed=0
                        for(x in 4..12 step 2)for(y in 80..520 step 4)
                            if(first.getPixel(x,y)!=second.getPixel(x,y))changed++
                        println("VISUAL active-fluid changedMarginPixels=$changed")
                        assertTrue("Actual animated backdrop draw changes over time",changed>0)
                        save(first,"fluid-frame-a");save(second,"fluid-frame-b")
                    } finally { second.recycle() }
                } finally { first.recycle() }
                return
            }
            for(m in ReadAloudPlayerPanel.DisplayMode.entries) {
                bind(m)
                val frame=drawFrame()
                try { assertGeometry(m,frame);save(frame,m.name.lowercase()) } finally { frame.recycle() }
            }
            bind(ReadAloudPlayerPanel.DisplayMode.Immersive)
            click("player-feature-timer")
            assertOwner(PlayerBackdropOwner.SHEET)
            drawFrame().recycle()
            // PlayerSheetPanel's outer clickable merges passive Text children
            // into the sheet owner. The nested timer action remains separately
            // actionable, so use the actual unmerged tree for the status tag,
            // never a global text search or the merged-only action-tag helper.
            fun assertTimerStatus(expectedText:String) {
                val unmerged=host.semanticsOwner.getAllSemanticsNodes(false)
                val statuses=unmerged.filter { it.config.getOrNull(SemanticsProperties.TestTag)=="player-timer-state" }
                assertEquals("Exactly one real TimerSheet status Text",1,statuses.size)
                val status=statuses.single()
                assertTrue("Real timer status must be displayed",
                    status.boundsInRoot.width>0f && status.boundsInRoot.height>0f)
                assertTrue("Exact real timer status label: $expectedText",
                    status.config.getOrNull(SemanticsProperties.Text)?.any { it.text==expectedText }==true)
                val off=unmerged.single { it.config.getOrNull(SemanticsProperties.TestTag)=="player-timer-off" }
                val sheetOwner=checkNotNull(generateSequence(status.parent) { it.parent }.firstOrNull {
                    it.config.getOrNull(SemanticsActions.OnClick)?.action!=null
                }) { "Status must belong to the real clickable sheet owner" }
                assertTrue("Status and timer-off action share the same actual sheet",
                    generateSequence(off.parent) { it.parent }.any { it.id==sheetOwner.id })
                val mergedOwner=checkNotNull(nodes().firstOrNull { it.id==sheetOwner.id }) {
                    "The real sheet owner must remain in merged semantics"
                }
                val mergedText=mergedOwner.config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty()
                println("VISUAL timer status mergedSheetId=${sheetOwner.id} expected=$expectedText merged=$mergedText bounds=${status.boundsInRoot}")
                assertTrue("Sheet's merged text exposes the same actual timer status",expectedText in mergedText)
            }
            assertTimerStatus(activity.getString(R.string.timer_m,state().timerMinute))
            val clear=tag("player-timer-off")
            assertTrue("Actual explicit timer-off action",
                clear.config.getOrNull(SemanticsProperties.Text)?.any { it.text==activity.getString(R.string.timer_turn_off) }==true)
            assertEquals(false,clear.config.getOrNull(SemanticsProperties.Selected))
            assertTrue(clear.touchBoundsInRoot.width>=47f&&clear.touchBoundsInRoot.height>=47f)
            // Real player callback updates the timer/persisted default. Suppress
            // actual service launch in this visual fixture; service behavior has
            // separate lifecycle tests.
            running.setBoolean(null,false)
            try {
                assertTrue(checkNotNull(clear.config.getOrNull(SemanticsActions.OnClick)?.action)())
            } finally { running.setBoolean(null,true) }
            settle(root)
            assertEquals(0,state().timerMinute)
            assertEquals(0,AppConfig.ttsTimer)
            assertEquals(true,tag("player-timer-off").config.getOrNull(SemanticsProperties.Selected))
            assertTimerStatus(activity.getString(R.string.timer_off_state))
            assertOwner(PlayerBackdropOwner.SHEET)
            activity.onBackPressedDispatcher.onBackPressed()
            settle(root)
            assertOwner(PlayerBackdropOwner.DOCK)
            // Use actual rate-chip semantics; D's new same-window inline panel
            // is in the same native semantics tree, not a mocked dialog.
            for((chip,suffix) in listOf("player-speed-global" to "global-rate",
                "player-speed-correction" to "voice-rate")) {
                click(chip)
                assertOwner(PlayerBackdropOwner.MODAL)
                // Actual source ownership: the full expanded text-bearing player
                // is an ancestor's descendant, while dock and modal controls are siblings.
                // This remains software geometry proof only, not a blur claim.
                val source=tag("player-rate-modal-source")
                fun insideSource(node: androidx.compose.ui.semantics.SemanticsNode):Boolean =
                    generateSequence(node.parent){ it.parent }.any{ it.id==source.id }
                assertTrue("Actual atmosphere is in the rate-modal source",insideSource(tag("player-cover-atmosphere")))
                assertFalse("Actual dock is outside the rate-modal source to prevent recursive capture",insideSource(tag("player-control-dock")))
                assertTrue("Actual player text is in the rate-modal source",nodes().any { node ->
                    insideSource(node) && node.config.getOrNull(SemanticsProperties.Text)
                        ?.any { it.text.contains(paragraphs[2]) }==true
                })
                assertFalse("Modal host is a sibling, never recorded",insideSource(tag("speed-popup-inline-host")))
                assertFalse("Modal effect frame is outside its source",insideSource(tag("speed-popup-frame")))
                val modal=drawFrame()
                try {
                    val frame=tag("speed-popup-frame").boundsInRoot
                    assertTrue("Actual nonzero inline modal contained in player root: $frame",
                        frame.width>=280&&frame.height>=160&&frame.width<=390&&
                        frame.height<=844&&frame.left>=0&&frame.right<=390&&frame.top>=0&&frame.bottom<=844)
                    val close=tag("speed-popup-close")
                    assertTrue("Actual dismiss control available",close.config.getOrNull(SemanticsActions.OnClick)?.action!=null)
                    assertTrue("Actual modal dismiss touch target",close.touchBoundsInRoot.width>=47&&close.touchBoundsInRoot.height>=47)
                    println("VISUAL actual inline $suffix frame=$frame closeHit=${close.touchBoundsInRoot}")
                    save(modal,suffix)
                } finally { modal.recycle() }
                click("speed-popup-close")
                assertOwner(PlayerBackdropOwner.DOCK)
                drawFrame().recycle()
                assertTrue(nodes().none { it.config.getOrNull(SemanticsProperties.TestTag)=="speed-popup-frame" })
                assertTrue(nodes().none { it.config.getOrNull(SemanticsProperties.TestTag)=="player-rate-modal-source" })
            }
            assertNotNull("Actual palette keeps a readable transparent dock for $name",dockTint)
        } finally {
            player.setForegroundActive(false)
            running.setBoolean(null,wasRunning);pause.setBoolean(null,wasPause)
            AppConfig.isEInkMode=oldInk;AppConfig.themeMode=oldTheme
            prefs.edit().also { if(oldThemePref==null)it.remove(PreferKey.themeMode) else it.putString(PreferKey.themeMode,oldThemePref) }.commit()
            prefs.edit().also { if(hadFollowSystemPref) it.putBoolean(PreferKey.ttsFollowSys,oldFollowSystemPref) else it.remove(PreferKey.ttsFollowSys) }.commit()
            prefs.edit().also { if(previousTimerPref is Int)it.putInt(PreferKey.ttsTimer,previousTimerPref)
                else it.remove(PreferKey.ttsTimer) }.commit()
            UiDesignPreferences.write(activity,oldSettings)
            durationSetter.invoke(null,oldDuration)
            ShadowChoreographer.setPaused(oldFramePaused)
            ShadowChoreographer.setFrameDelay(oldFrameDelay)
            controller.pause().stop().destroy()
            cover.delete()
        }
    }

    private fun settle(root:View,frames:Int=12) {
        repeat(frames) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            root.measure(View.MeasureSpec.makeMeasureSpec(390,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(844,View.MeasureSpec.EXACTLY));root.layout(0,0,390,844)
        }
    }
    private fun composeChildren(v:View):List<ComposeView> = when(v) {
        is ComposeView -> listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap { composeChildren(v.getChildAt(it)) }
        else -> emptyList()
    }
    private fun findRoot(v:View):ViewRootForTest? {
        if(v is ViewRootForTest)return v
        if(v is ViewGroup)for(i in 0 until v.childCount)findRoot(v.getChildAt(i))?.let{return it}
        return null
    }
    class VisualActivity:AppCompatActivity() {
        override fun onCreate(savedInstanceState:Bundle?) {
            setTheme(androidx.appcompat.R.style.Theme_AppCompat_DayNight_NoActionBar)
            super.onCreate(savedInstanceState)
            setContentView(FrameLayout(this))
        }
    }
}
