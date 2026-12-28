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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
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
import io.legado.app.lib.theme.UiGlassSurface
import io.legado.app.lib.theme.UiGlassSurfaceSettings
import android.content.SharedPreferences
import io.legado.app.model.AudioPlay
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.audio.AudioPlayerClock
import io.legado.app.ui.book.audio.AudioPlayerScreen
import io.legado.app.ui.book.audio.AudioPlayerUiState
import io.legado.app.ui.book.read.config.AudioResourceManagementActivity
import io.legado.app.ui.book.read.config.ReaderSheetStyle
import io.legado.app.ui.book.read.config.RatePopupOpticsDiagnosticsKey
import io.legado.app.ui.book.read.config.RatePopupOpticsSnapshot
import io.legado.app.ui.book.read.config.RatePopupInlineScrimAlphaKey
import io.legado.app.help.readaloud.speech.SpeechRoute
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
    private val playerSurfaceKeys = listOf(UiGlassSurface.PLAYER_DOCK, UiGlassSurface.PLAYER_SHEET)
        .flatMap { listOf(UiDesignPreferences.surfaceStrengthKey(it), UiDesignPreferences.surfaceOpacityKey(it)) }
    private fun playerSurfacePrefs(prefs: SharedPreferences): Map<String, *> =
        prefs.all.filterKeys { it in playerSurfaceKeys }
    private fun restorePlayerSurfacePrefs(prefs: SharedPreferences, saved: Map<String, *>) {
        prefs.edit().apply {
            playerSurfaceKeys.forEach { key ->
                remove(key)
                when (val value = saved[key]) {
                    is String -> putString(key, value)
                    is Int -> putInt(key, value)
                    is Boolean -> putBoolean(key, value)
                    is Long -> putLong(key, value)
                    is Float -> putFloat(key, value)
                    else -> Unit
                }
            }
        }.apply()
    }
    private fun resetPlayerSurfaces() {
        UiDesignPreferences.resetGlassSurface(app, UiGlassSurface.PLAYER_DOCK)
        UiDesignPreferences.resetGlassSurface(app, UiGlassSurface.PLAYER_SHEET)
    }
    private fun setPlayerOpacity(value: Int) {
        listOf(UiGlassSurface.PLAYER_DOCK, UiGlassSurface.PLAYER_SHEET).forEach { surface ->
            val current = UiDesignPreferences.readGlassSurface(app, surface)
            UiDesignPreferences.writeGlassSurface(app, surface, current.copy(opacityPercent = value))
        }
    }

    // Stable historical method IDs; reader-only local-lens content was
    // intentionally superseded by the visible native primary block.
    @Test fun ttsMaterialActualPrimaryOpticsAndCallbacks() = exercise(true, UiDesignEngine.MATERIAL_EXPRESSIVE, false)
    @Test fun audioMiuixActualPrimaryOpticsAndCallbacks() = exercise(false, UiDesignEngine.MIUIX, true)
    @Test fun ttsMaterialIllustratedCoverPrimaryOpticsAndCallbacks() =
        exercise(true,UiDesignEngine.MATERIAL_EXPRESSIVE,false,illustrated=true)
    @Test fun audioMiuixIllustratedCoverPrimaryOpticsAndCallbacks() =
        exercise(false,UiDesignEngine.MIUIX,true,illustrated=true)

    // New hardware diagnostics, independent of the existing nine release gates.
    @Test fun ttsMaterialLightActualGlobalRateSamplesReaderText() =
        exerciseRateModal(UiDesignEngine.MATERIAL_EXPRESSIVE, false, "player-speed-global")
    @Test fun ttsMiuixDarkActualCorrectionRateSamplesReaderText() =
        exerciseRateModal(UiDesignEngine.MIUIX, true, "player-speed-correction")
    // Separate focused actual device evidence; existing optical methods unchanged.
    @Test fun ttsMiuixLightActualRoundedDockAndSheetContinuity() =
        exerciseRateModal(UiDesignEngine.MIUIX, false, "player-speed-global", roundedDockOnly = true)

    // Separate, explicitly disposable high-DPI receipt/whole-display probe.
    // This does not replace the strict PixelCopy optical acceptance methods.
    @Test fun ttsMiuixLightActualHighDpiAdaptiveLeadingBand() {
        require(app.packageName=="io.legado.app.tts.test" && app.applicationInfo.uid==android.os.Process.myUid())
        require(InstrumentationRegistry.getArguments().getString("adaptive_feather_fixture")=="disposable-emulator-only")
        require(Build.VERSION.SDK_INT==36 && (Build.FINGERPRINT.lowercase().contains("generic") ||
            Build.MODEL.lowercase().contains("sdk")))
        check(featherOffline())
        check(!BaseReadAloudService.isRun && !io.legado.app.service.AudioPlayService.isRun &&
            io.legado.app.model.ReadBook.book==null)
        assertEquals(560,app.resources.displayMetrics.densityDpi)
        exerciseRateModal(UiDesignEngine.MIUIX,false,"player-speed-global",
            roundedDockOnly=true,adaptiveFeatherOnly=true)
    }

    // Diagnostic only: retain all observed invalid/held mask and source states.
    // It does not replace either the existing strict optical or adaptive-budget gate.
    @Test fun ttsMiuixLightActualDockAcquisitionDiagnostic() {
        require(app.packageName=="io.legado.app.tts.test" && app.applicationInfo.uid==android.os.Process.myUid())
        require(InstrumentationRegistry.getArguments().getString("dock_acquisition_fixture")=="disposable-emulator-only")
        require(Build.VERSION.SDK_INT==36 && (Build.FINGERPRINT.lowercase().contains("generic") ||
            Build.MODEL.lowercase().contains("sdk")))
        check(featherOffline())
        check(!BaseReadAloudService.isRun && !io.legado.app.service.AudioPlayService.isRun &&
            io.legado.app.model.ReadBook.book==null)
        assertEquals(560,app.resources.displayMetrics.densityDpi)
        exerciseRateModal(UiDesignEngine.MIUIX,false,"player-speed-global",
            roundedDockOnly=true,adaptiveFeatherOnly=true,acquisitionDiagnosticOnly=true)
    }

    // Same real player scene; exercise actual pointer opening/closing events
    // and retain pre-click/committed draw trace. Diagnostic, not acceptance.
    @Test fun ttsMiuixLightActualDockPopupTransitionDiagnostic() {
        require(app.packageName=="io.legado.app.tts.test" && app.applicationInfo.uid==android.os.Process.myUid())
        require(InstrumentationRegistry.getArguments().getString("dock_transition_fixture")=="disposable-emulator-only")
        require(Build.VERSION.SDK_INT==36 && (Build.FINGERPRINT.lowercase().contains("generic") ||
            Build.MODEL.lowercase().contains("sdk")))
        check(featherOffline())
        check(!BaseReadAloudService.isRun && !io.legado.app.service.AudioPlayService.isRun &&
            io.legado.app.model.ReadBook.book==null)
        assertEquals(560,app.resources.displayMetrics.densityDpi)
        assertTrue(android.animation.ValueAnimator.areAnimatorsEnabled())
        exerciseRateModal(UiDesignEngine.MIUIX,false,"player-speed-global",
            roundedDockOnly=true,adaptiveFeatherOnly=true,acquisitionDiagnosticOnly=true,transitionDiagnosticOnly=true)
    }

    private fun <T> featherBounded(label:String,block:()->T):T {
        val task=java.util.concurrent.FutureTask(java.util.concurrent.Callable{block()})
        Thread(task,"adaptive-feather-"+label).apply{isDaemon=true;start()}
        try{return task.get(10,TimeUnit.SECONDS)}
        catch(f:java.util.concurrent.ExecutionException){throw(f.cause?:f)}
        catch(_:java.util.concurrent.TimeoutException){task.cancel(true);throw AssertionError("Adaptive feather deadline: "+label)}
    }
    private fun featherOffline():Boolean {
        val pipes=instrumentation.uiAutomation.executeShellCommandRw("/system/bin/sh")
        try {
            return featherBounded("offline"){
                val script="set -eu\n" +
                    "airplane=\$(settings get global airplane_mode_on)\n" +
                    "route4=\$(ip -4 route show default)\n" +
                    "route6=\$(ip -6 route show default)\n" +
                    "test \"\$airplane\" = 1\n" +
                    "test -z \"\$route4\"\n" +
                    "test -z \"\$route6\"\n" +
                    "printf 'FEATHER_OFFLINE_OK\\n'\n"
                android.os.ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use{it.write(script.toByteArray(Charsets.UTF_8))}
                android.os.ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use{
                    val bytes=ByteArray(32);var n=0
                    while(n<bytes.size){val count=it.read(bytes,n,bytes.size-n);if(count<0)break;if(count>0)n+=count}
                    n<bytes.size&&String(bytes,0,n,Charsets.UTF_8)=="FEATHER_OFFLINE_OK\n"
                }
            }
        }finally{pipes.forEach{runCatching{it.close()}}}
    }

    private data class ModalObservation(val frame:IntRect, val exclusions:List<IntRect>,
        val optics:RatePopupOpticsSnapshot?, val sourceInside:Boolean, val modalOutside:Boolean,
        val ownerNames:List<String>, val nestedRawConsumer:Boolean, val density:Float)

    private fun observeRateModal(activity:AudioResourceManagementActivity):ModalObservation? {
        for (root in roots(activity.window.decorView)) {
            val nodes=root.semanticsOwner.getAllSemanticsNodes(false)
            fun tag(value:String)=nodes.firstOrNull{it.config.getOrNull(SemanticsProperties.TestTag)==value}
            val frame=tag("speed-popup-frame") ?: continue
            val source=checkNotNull(tag("player-rate-modal-source"))
            fun inside(node:SemanticsNode, parent:SemanticsNode)=generateSequence(node.parent){it.parent}.any{it.id==parent.id}
            val loc=IntArray(2);root.view.getLocationInWindow(loc)
            fun rect(node:SemanticsNode):IntRect {
                val b=node.boundsInRoot
                return IntRect(loc[0]+b.left.roundToInt(),loc[1]+b.top.roundToInt(),
                    loc[0]+b.right.roundToInt(),loc[1]+b.bottom.roundToInt())
            }
            val foreground=nodes.filter{inside(it,frame) && (
                it.config.getOrNull(SemanticsProperties.Text)!=null ||
                it.config.getOrNull(SemanticsProperties.ContentDescription)!=null ||
                it.config.getOrNull(SemanticsProperties.TestTag)?.contains("slider")==true ||
                it.config.getOrNull(SemanticsActions.OnClick)!=null)}
                .map(::rect).filter{it.width>0 && it.height>0}
            return ModalObservation(rect(frame),foreground,
                frame.config.getOrNull(RatePopupOpticsDiagnosticsKey)?.invoke(),
                inside(checkNotNull(tag("player-cover-atmosphere")),source)&&
                    !inside(checkNotNull(tag("player-control-dock")),source)&&
                    nodes.any{inside(it,source)&&it.config.getOrNull(SemanticsProperties.Text)
                        ?.any{t->t.text.contains("國國國")||t.text.contains("一一一")}==true},
                !inside(frame,source)&&!inside(checkNotNull(tag("speed-popup-inline-host")),source),
                nodes.mapNotNull{it.config.getOrNull(PlayerBackdropOwnerKey)},
                nodes.any{inside(it,source)&&it.config.getOrNull(PlayerLensDiagnosticsKey)!=null},
                activity.resources.displayMetrics.density)
        }
        return null
    }

    private fun exerciseRateModal(engine:UiDesignEngine,dark:Boolean,chip:String,roundedDockOnly:Boolean=false,
        adaptiveFeatherOnly:Boolean=false, acquisitionDiagnosticOnly:Boolean=false,transitionDiagnosticOnly:Boolean=false) {
        assertEquals("io.legado.app.tts.test",app.packageName)
        assertTrue(Build.VERSION.SDK_INT>=33)
        val name=if(transitionDiagnosticOnly)"dock-popup-transition" else if(acquisitionDiagnosticOnly)"dock-acquisition" else if(adaptiveFeatherOnly)"adaptive-feather" else if(roundedDockOnly)"rounded-dock-MIUIX-light" else "rate-modal-"+engine.name+"-"+chip
        val out=if(adaptiveFeatherOnly)File(app.filesDir,"visual-device-instrumentation/"+name).apply{
            check(!exists()&&mkdirs())
        }else this.out
        val featherReceipts=if(adaptiveFeatherOnly&&!acquisitionDiagnosticOnly)org.json.JSONArray() else null
        val acquisitionReceipts=if(acquisitionDiagnosticOnly&&!transitionDiagnosticOnly)org.json.JSONArray() else null
        val transitionReceipts=if(transitionDiagnosticOnly)org.json.JSONArray() else null
        val prefs=app.defaultSharedPreferences
        val oldTheme=AppConfig.themeMode;val oldThemePref=prefs.getString(PreferKey.themeMode,null)
        val oldInk=AppConfig.isEInkMode;val oldDesign=UiDesignPreferences.read(app)
        val oldBlur=UiDesignPreferences.readGlassBlur(app)
        val oldRate=AppConfig.ttsSpeechRatePercent
        val oldPlayerSurfaces=playerSurfacePrefs(prefs)
        File(out,"$name-metrics.txt").delete()
        val runField=BaseReadAloudService::class.java.getDeclaredField("isRun").apply{isAccessible=true}
        val pauseField=BaseReadAloudService::class.java.getDeclaredField("pause").apply{isAccessible=true}
        val wasRunning=runField.getBoolean(null);val wasPaused=pauseField.getBoolean(null)
        val cover=File(app.cacheDir,"$name-cover.png")
        if(adaptiveFeatherOnly)check(!cover.exists())
        Bitmap.createBitmap(800,1200,Bitmap.Config.ARGB_8888).let{b->
            try{drawIllustratedCover(Canvas(b));cover.outputStream().use{assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,it))}}
            finally{b.recycle()}
        }
        val saved=mutableListOf<Bitmap>()
        try{
            instrumentation.runOnMainSync{
                val mode=if(dark)"2" else "1"
                prefs.edit().putString(PreferKey.themeMode,mode).commit()
                AppConfig.themeMode=mode;AppConfig.isEInkMode=false
                UiDesignPreferences.write(app,oldDesign.copy(engine=engine,colorMode=UiDesignColorMode.SEED,
                    seedArgb=if(roundedDockOnly)0xffa92525.toInt() else 0xff808080.toInt(),
                    paletteStyle=if(roundedDockOnly)"TONAL_SPOT" else "NEUTRAL",glass=true,uiFontScale=10))
                UiDesignPreferences.writeGlassBlur(app,UiGlassBlurStrength.HIGH)
                resetPlayerSurfaces()
            }
            ActivityScenario.launch<AudioResourceManagementActivity>(
                Intent(app,AudioResourceManagementActivity::class.java)).use{scenario->
                var player:ReadAloudPlayerPanel?=null
                val getter=ReadAloudPlayerPanel::class.java.getDeclaredMethod("getUiState").apply{isAccessible=true}
                val setter=ReadAloudPlayerPanel::class.java.getDeclaredMethod("setUiState",ReadAloudPlayerPanel.PlayerUiState::class.java).apply{isAccessible=true}
                fun bind(alternate:Boolean){
                    scenario.onActivity{
                        val panel=checkNotNull(player)
                        val current=getter.invoke(panel) as ReadAloudPlayerPanel.PlayerUiState
                        // Same real CJK text layout, alternating broad blocks and fine glyph
                        // density; cover, route, active cue and foreground modal stay fixed.
                        val dense="國".repeat(12);val thin="一".repeat(12)
                        val rows=List(6){i->if((i<3) != alternate)dense else thin}
                        val text=rows.joinToString("\n")
                        val cues=(0..4).map{i->
                            val body=if(i==2)text else if((i%2==0)!=alternate)dense else thin
                            ReadAloudPlayerPanel.TextCueUi(i+1,body,i==2,"rate-fixture-$i",i,i*20)
                        }
                        setter.invoke(panel,current.copy(bookName="Local fixture",chapterTitle="Chapter 1",
                            coverUrl=cover.absolutePath,coverForcePath=true,coverAllowNameOverlay=false,
                            playing=false,serviceRunning=true,foregroundActive=true,expanded=true,
                            panelPhase=ReadAloudPlayerPanel.PanelPhase.Expanded,
                            mode=ReadAloudPlayerPanel.DisplayMode.Text,multiRoleEnabled=true,
                            paragraphCount=5,paragraphIndex=2,paragraphText=text,paragraphKey="rate-fixture-2",
                            chapterKey="rate-fixture",chapterCount=2,chapterIndexText="1/2",currentCueIndex=2,
                            textCues=cues,focusText=ReadAloudPlayerPanel.FocusTextUi("rate-fixture-2",2,text),
                            speechRate=100,followSystemSpeechRate=false,voiceSpeedCorrection=1f,
                            actualRoute=SpeechRoute(engineType=SpeechRoute.ENGINE_HTTP,engineValue="local-rate-fixture"),
                            actualEngineName="Local fixture engine"))
                    }
                }
                fun click(tag:String){
                    var clicked=false
                    scenario.onActivity{activity->
                        for(root in roots(activity.window.decorView)){
                            val n=root.semanticsOwner.getAllSemanticsNodes(false)
                                .firstOrNull{it.config.getOrNull(SemanticsProperties.TestTag)==tag} ?: continue
                            clicked=checkNotNull(n.config.getOrNull(SemanticsActions.OnClick)?.action)()
                            break
                        }
                    }
                    assertTrue("Actual control $tag",clicked)
                }
                fun modal(label:String,check:(ModalObservation)->Boolean):ModalObservation{
                    val deadline=SystemClock.uptimeMillis()+15_000
                    var latest:ModalObservation?=null
                    while(SystemClock.uptimeMillis()<deadline){
                        scenario.onActivity{latest=observeRateModal(it)}
                        latest?.takeIf(check)?.let{return it}
                        SystemClock.sleep(80)
                    }
                    throw AssertionError("Actual modal $label: $latest")
                }
                fun closeModal(label:String, dockReady:(Observation)->Boolean):Observation {
                    click("speed-popup-close")
                    // No optical handle is expected even while an OFF/100% modal
                    // remains mounted. Wait within the same existing 15s bound
                    // for actual host/frame disposal and ownership release, in
                    // the same main-thread observation as the retained dock.
                    val deadline=SystemClock.uptimeMillis()+15_000
                    var latest:Observation?=null
                    var modalTags:List<String> = emptyList()
                    var owners:List<String> = emptyList()
                    while(SystemClock.uptimeMillis()<deadline){
                        var closed:Observation?=null
                        scenario.onActivity{activity->
                            latest=observe(activity,"player-transport-play")
                            val nodes=roots(activity.window.decorView).flatMap{
                                it.semanticsOwner.getAllSemanticsNodes(true)
                            }
                            modalTags=nodes.mapNotNull{it.config.getOrNull(SemanticsProperties.TestTag)}
                                .filter{it=="speed-popup-frame"||it=="speed-popup-inline-host"}
                            owners=nodes.mapNotNull{it.config.getOrNull(PlayerBackdropOwnerKey)}
                            val dock=latest
                            if(dock!=null&&dockReady(dock)&&modalTags.isEmpty()&&"MODAL" !in owners){
                                assertNull(observeRateModal(activity))
                                closed=dock
                            }
                        }
                        closed?.let{return it}
                        SystemClock.sleep(80)
                    }
                    throw AssertionError("Actual modal did not close ($label): dock=$latest, tags=$modalTags, owners=$owners")
                }
                fun real(label:String)=snapshot(scenario,"$name-$label").also{saved+=it}
                fun requireOptics(o:ModalObservation){
                    val d=checkNotNull(o.optics)
                    assertTrue(o.sourceInside && o.modalOutside)
                    assertEquals(listOf("MODAL"),o.ownerNames)
                    assertFalse("No recursive dock primary consumer",o.nestedRawConsumer)
                    assertTrue(d.rendered&&d.currentStatic&&d.captures>0&&d.consumerDraws>0)
                    val recorded=checkNotNull(d.recordedSize)
                    val rect=checkNotNull(d.captureRect)
                    assertTrue(rect.width>=o.frame.width-2&&rect.height>=o.frame.height-2)
                    assertTrue(recorded.width>0&&recorded.height>0&&
                        recorded.width.toLong()*recorded.height<=d.captureBudget&&d.captureBudget<=1_600_000)
                    val tint=Color(checkNotNull(d.tintArgb))
                    assertTrue(tint.alpha<1f)
                    for(ink in d.foregrounds.map{Color(it)})for(bg in listOf(Color.Black,Color.White)){
                        val surface=tint.compositeOver(bg)
                        val fg=ink.compositeOver(surface).luminance();val back=surface.luminance()
                        assertTrue("Actual modal role AA on either source extreme",(maxOf(fg,back)+.05f)/(minOf(fg,back)+.05f)>=4.5f)
                    }
                }
                try{
                    scenario.onActivity{activity->
                        runField.setBoolean(null,true);pauseField.setBoolean(null,true)
                        player=ReadAloudPlayerPanel(activity).apply{
                            visibility=View.GONE
                            attach(activity,object:ReadAloudPlayerPanel.CallBack{
                                override fun showMenuBar(){}
                                override fun openChapterList(){}
                                override fun onClickReadAloud(){}
                                override fun finish(){}
                                override fun openBookCharacters(){}
                                override fun onReadAloudPlayerVisibilityChanged(visible:Boolean){}
                            })
                        }
                        val panel=checkNotNull(player)
                        activity.setContentView(FrameLayout(activity).apply{addView(panel,FrameLayout.LayoutParams(-1,-1))})
                        panel.setForegroundActive(true);panel.openFromBottom(force=true)
                    }
                    await(scenario,"player-transport-play","actual player mount"){true}
                    bind(false)
                    await(scenario,"player-transport-play","real local cover and colored primary"){it.coverReady&&it.sample==null&&it.block!=null}
                    if(roundedDockOnly) {
                        data class DockEvidence(val rect:IntRect,val policy:PlayerDockPresentationSnapshot,
                            val owners:List<String>,val block:PrimaryBlockObservation?,val mask:Boolean,val external:Boolean,val density:Float,
                            val regions:List<PlayerBackdropRegionReceipt>,val blockOccluders:List<PrimaryBlockOccluder>?)
                        fun dock(label:String,check:(DockEvidence)->Boolean):DockEvidence {
                            val deadline=SystemClock.uptimeMillis()+15_000
                            var last:DockEvidence?=null
                            var stable:DockEvidence?=null
                            var stableSince=0L
                            while(SystemClock.uptimeMillis()<deadline) {
                                last=null
                                scenario.onActivity{activity->
                                    for(root in roots(activity.window.decorView)) {
                                        val nodes=root.semanticsOwner.getAllSemanticsNodes(false)
                                        val node=nodes.firstOrNull{it.config.getOrNull(SemanticsProperties.TestTag)=="player-control-dock"} ?: continue
                                        val policy=node.config.getOrNull(PlayerDockPresentationKey) ?: continue
                                        val pos=IntArray(2);root.view.getLocationInWindow(pos)
                                        val b=node.boundsInRoot
                                        val screen=IntArray(2);root.view.getLocationOnScreen(screen)
                                        val primary=nodes.filter{it.config.getOrNull(SemanticsProperties.TestTag)=="player-transport-play"}.singleOrNull()
                                        fun screenRect(node:SemanticsNode):IntRect{
                                            val r=node.boundsInRoot
                                            return IntRect(screen[0]+r.left.roundToInt(),screen[1]+r.top.roundToInt(),
                                                screen[0]+r.right.roundToInt(),screen[1]+r.bottom.roundToInt())
                                        }
                                        val blockRect=primary?.let(::screenRect)
                                        last=DockEvidence(IntRect(pos[0]+b.left.roundToInt(),pos[1]+b.top.roundToInt(),
                                            pos[0]+b.right.roundToInt(),pos[1]+b.bottom.roundToInt()),policy,
                                            nodes.mapNotNull{it.config.getOrNull(PlayerBackdropOwnerKey)},
                                            primaryBlock(activity,primary,blockRect),
                                            nodes.any{it.config.getOrNull(SemanticsProperties.TestTag)=="player-dock-underlap-material"},
                                            nodes.any{it.config.getOrNull(SemanticsProperties.TestTag)=="player-dock-transition-strip"},
                                            activity.resources.displayMetrics.density,
                                            nodes.firstNotNullOfOrNull { it.config.getOrNull(PlayerBackdropRegionsKey)?.invoke() }.orEmpty(),
                                            primaryBlockOccluders(nodes,::screenRect))
                                        break
                                    }
                                }
                                val current=last?.takeIf { check(it) && it.regions.isNotEmpty() &&
                                    it.regions.all { r -> r.currentStatic && r.recordedPixels>0 } }
                                val now=SystemClock.uptimeMillis()
                                if (current==null || current!=stable) {
                                    stable=current
                                    stableSince=now
                                } else if (now-stableSince>=1000L) {
                                    // Require a genuinely quiescent source before
                                    // submitting the existing non-retriable PixelCopy.
                                    // A producer receipt alone can precede a queued
                                    // HWUI render/buffer fence on a contended guest.
                                    if(!adaptiveFeatherOnly)File(out,"$name-metrics.txt").appendText("stable $label since=$stableSince observed=$now $current\n")
                                    // The measured local blend is charged before source allocation.
                                    // A hardware fixture with this supported geometry must actually
                                    // draw the leading raw-detail fade, not just report a request.
                                    val dockRegion=current.regions.first()
                                    if(current.mask) {
                                        // Derive the exact admitted whole-row band independently
                                        // from the live consumer receipt, including shared LOW budgets.
                                        val width=current.rect.width
                                        assertTrue(width>0&&current.rect.height>0)
                                        val budget=dockRegion.budgetPixels.toLong()
                                        assertTrue(budget in 1L..1_600_000L)
                                        val band=minOf((18*current.density).roundToInt(),current.rect.height,
                                            minOf(100_000L,budget/4).toInt()/width)
                                        assertEquals(width*band,dockRegion.featherReservedPixels)
                                        assertEquals("Actual bounded leading-detail blend",dockRegion.featherReservedPixels,
                                            dockRegion.featherDrawnPixels)
                                        assertTrue(dockRegion.featherDrawnPixels>0)
                                    }
                                    assertTrue("Source plus actual feather stays within allocated region",
                                        current.regions.all { r ->
                                            r.recordedPixels.toLong()+r.featherReservedPixels<=r.budgetPixels &&
                                                r.featherDrawnPixels<=r.featherReservedPixels })
                                    assertTrue("Sheet has no extra leading layer",current.regions.drop(1).all{
                                        it.featherReservedPixels==0&&it.featherDrawnPixels==0})
                                    return current
                                }
                                SystemClock.sleep(80)
                            }
                            throw AssertionError("Actual rounded dock $label: $last")
                        }
                        fun scene(alternate:Boolean){
                            scenario.onActivity{
                                val panel=checkNotNull(player)
                                val current=getter.invoke(panel) as ReadAloudPlayerPanel.PlayerUiState
                                // One long actual dialogue bubble crosses the dock in either
                                // layout, not an invented optical source. Alternating sides
                                // change actual bubble pixels while cover/source stays fixed.
                                val segments=(0..2).map { i ->
                                    val line=if(alternate)
                                        "暮色将近，湖面上的波纹逐渐平静。远处的灯火在雨幕中缓缓亮起。"
                                    else
                                        "雨落在旧城的屋檐上，清晨的小路还没有完全醒来。钟声从薄雾里传来。"
                                    val text=when(i){0->List(12){line}.joinToString("\n");2->"Fixture final cue";else->line}
                                    ReadAloudPlayerPanel.SceneSegmentUi(i,"rounded-dock-$i",text,"character",
                                        1L,"Fixture actor","","",!alternate,false,i==0,i*20)
                                }
                                setter.invoke(panel,current.copy(mode=ReadAloudPlayerPanel.DisplayMode.Scene,
                                    chapterKey="rounded-dock-fixture-$alternate",currentCueIndex=0,paragraphIndex=0,
                                    sceneSegments=segments,voiceBookUrl="fixture://rounded-dock-local"))
                            }
                        }
                        if(acquisitionDiagnosticOnly) {
                            scenario.onActivity{
                                for(surface in listOf(UiGlassSurface.PLAYER_DOCK,UiGlassSurface.PLAYER_SHEET)){
                                    val setting=UiGlassSurfaceSettings(UiGlassBlurStrength.LOW,39)
                                    UiDesignPreferences.writeGlassSurface(app,surface,setting)
                                    assertEquals(setting,UiDesignPreferences.readGlassSurface(app,surface))
                                }
                            }
                            data class Probe(val owner:String?, val rect:IntRect, val roi:IntRect,
                                val count:Int,val acquisition:PlayerAcquisitionSnapshot?,val presentation:PlayerDockPresentationSnapshot?,
                                val raw:Boolean,val block:PrimaryBlockObservation?,val mask:Boolean,val regions:List<PlayerBackdropRegionReceipt>,
                                val blockOccluders:List<PrimaryBlockOccluder>?,
                                val density:Float,val animatorsEnabled:Boolean,val eInk:Boolean,
                                val glyphLayouts:Int,val glyphs:Int,val glyphHits:Int, val overlayOverlap:Boolean?,
                                val drawMatches:Int,val draw:PlayerAcquisitionDrawSnapshot?,val palette:PlayerDockPaletteSnapshot?,
                                val scrimMatches:Int,val scrimAlpha:Float?,
                                val occluderStates:List<PrimaryBlockOccluderState>?) {
                                fun innerReady(expected:Int)=regions.size==expected&&regions.all{it.currentStatic&&it.recordedPixels>0}&&
                                    regions.firstOrNull()?.let{it.featherDrawnPixels>0&&it.featherDrawnPixels==it.featherReservedPixels}==true
                                fun json(time:Long):org.json.JSONObject {
                                    val a=acquisition
                                    val result=org.json.JSONObject().put("timeMs",time).put("present",true)
                                        .put("owner",owner?:org.json.JSONObject.NULL)
                                        .put("rect",org.json.JSONArray(listOf(rect.left,rect.top,rect.right,rect.bottom)))
                                        .put("roi",org.json.JSONArray(listOf(roi.left,roi.top,roi.right,roi.bottom)))
                                        .put("density",density.toDouble()).put("animatorsEnabled",animatorsEnabled).put("eInk",eInk)
                                        .put("acquisitionMatches",count)
                                        .put("acquisition",a?.let{org.json.JSONObject().put("live",it.live)
                                            .put("generation",it.generation).put("maskAlpha",it.maskAlpha.toDouble())}?:org.json.JSONObject.NULL)
                                        .put("presentation",presentation?.let{org.json.JSONObject().put("underlapDp",it.underlapDp.toDouble())
                                            .put("modalContinuity",it.modalContinuity).put("surfaceArgb",it.surfaceArgb)
                                            .put("continuityArgb",it.continuityArgb)}?:org.json.JSONObject.NULL)
                                        .put("raw",raw).put("primaryBlock",block?.json()?:org.json.JSONObject.NULL)
                                        .put("primaryBlockOccluders",primaryBlockOccludersJson(blockOccluders))
                                        .put("maskTag",mask).put("glyphLayouts",glyphLayouts)
                                        .put("glyphs",glyphs).put("glyphHits",glyphHits)
                                        .put("overlayOverlap",overlayOverlap?:org.json.JSONObject.NULL)
                                    val list=org.json.JSONArray()
                                    regions.forEach{r->list.put(org.json.JSONObject().put("budget",r.budgetPixels)
                                        .put("recorded",r.recordedPixels).put("reserved",r.featherReservedPixels)
                                        .put("drawn",r.featherDrawnPixels).put("captures",r.captureCount).put("static",r.currentStatic)
                                        .put("regionReceipt",r.toString()))}
                                    if(transitionDiagnosticOnly){
                                        result.put("primaryOccluderStates",org.json.JSONArray(checkNotNull(occluderStates).map{it.json()}))
                                            .put("drawMatches",drawMatches)
                                            .put("actualDraw",draw?.let{d->org.json.JSONObject().put("sequence",d.sequence)
                                                .put("atMs",d.atMs).put("hardware",d.hardware).put("valid",d.valid)
                                                .put("rendered",d.rendered).put("overlayAlpha",d.overlayAlpha.toDouble())
                                                .put("opaqueReplacement",d.opaqueReplacement).put("generation",d.generation)
                                                .put("live",d.live).put("budget",d.budget).put("captures",d.captures)
                                                .put("handleToken",d.handleToken).put("divisor",d.divisor?:org.json.JSONObject.NULL)
                                                .put("requestedOpacity",d.requestedOpacity?:org.json.JSONObject.NULL)
                                                .put("surfaceArgb",d.surfaceArgb?:org.json.JSONObject.NULL)
                                                .put("candidateTintArgb",d.candidateTintArgb?:org.json.JSONObject.NULL)
                                                .put("sourceState",d.sourceState)}?:org.json.JSONObject.NULL)
                                            .put("palette",palette?.let{p->org.json.JSONObject().put("primaryArgb",p.primaryArgb)
                                                .put("secondaryArgb",p.secondaryArgb).put("accentArgb",p.accentArgb)}?:org.json.JSONObject.NULL)
                                            .put("scrimMatches",scrimMatches).put("scrimAlpha",scrimAlpha?.toDouble()?:org.json.JSONObject.NULL)
                                    }
                                    return result.put("regions",list)
                                }
                            }
                            fun intersects(a:IntRect,b:IntRect)=a.left<b.right&&a.right>b.left&&a.top<b.bottom&&a.bottom>b.top
                            fun observe(includeGlyphs:Boolean,expectedOwners:Int,onActivity:AudioResourceManagementActivity?=null):Probe? {
                                var found:Probe?=null
                                fun sample(activity:AudioResourceManagementActivity){
                                    for(root in roots(activity.window.decorView)){
                                        // false = unmerged tree: retain actual material and Text nodes,
                                        // matching the existing hardware dock fixture.
                                        val nodes=root.semanticsOwner.getAllSemanticsNodes(false)
                                        val dockNode=nodes.firstOrNull{it.config.getOrNull(SemanticsProperties.TestTag)=="player-control-dock"}?:continue
                                        val screen=IntArray(2);root.view.getLocationOnScreen(screen)
                                        fun screenRect(node:SemanticsNode):IntRect{
                                            val b=node.boundsInRoot
                                            return IntRect(screen[0]+b.left.roundToInt(),screen[1]+b.top.roundToInt(),
                                                screen[0]+b.right.roundToInt(),screen[1]+b.bottom.roundToInt())
                                        }
                                        fun inside(node:SemanticsNode,parent:SemanticsNode)=
                                            node.id==parent.id||generateSequence(node.parent){it.parent}.any{it.id==parent.id}
                                        val rect=screenRect(dockNode)
                                        val density=activity.resources.displayMetrics.density
                                        val margin=(32*density).roundToInt()
                                        val band=if(rect.width>0)minOf((18*density).roundToInt(),rect.height,
                                            minOf(100_000,(800_000/expectedOwners)/4)/rect.width) else 0
                                        val roi=IntRect(rect.left+margin,rect.top+4,rect.right-margin,rect.top+band-4)
                                        val materials=nodes.filter{inside(it,dockNode)&&it.config.getOrNull(SemanticsProperties.TestTag)=="player-dock-underlap-material"}
                                        val acquisitionNodes=nodes.filter{node->
                                            inside(node,dockNode)&&node.config.getOrNull(PlayerAcquisitionKey)!=null
                                        }
                                        val acquisition=acquisitionNodes.singleOrNull()?.takeIf{candidate->
                                            materials.singleOrNull()?.let{inside(candidate,it)||inside(it,candidate)}==true
                                        }?.config?.getOrNull(PlayerAcquisitionKey)?.invoke()
                                        val drawNodes=if(transitionDiagnosticOnly)nodes.filter{node->
                                            inside(node,dockNode)&&node.config.getOrNull(PlayerAcquisitionDrawKey)!=null
                                        }else emptyList()
                                        val draw=drawNodes.singleOrNull()?.takeIf{candidate->
                                            materials.singleOrNull()?.let{inside(candidate,it)||inside(it,candidate)}==true
                                        }?.config?.getOrNull(PlayerAcquisitionDrawKey)?.invoke()
                                        val palette=if(transitionDiagnosticOnly)dockNode.config.getOrNull(PlayerDockPaletteKey) else null
                                        val scrims=if(transitionDiagnosticOnly)nodes.filter{
                                            it.config.getOrNull(RatePopupInlineScrimAlphaKey)!=null
                                        }else emptyList()
                                        val scrim=scrims.singleOrNull()?.takeIf{
                                            it.config.getOrNull(SemanticsProperties.TestTag)=="speed-popup-inline-host"
                                        }?.config?.getOrNull(RatePopupInlineScrimAlphaKey)
                                        val presentation=dockNode.config.getOrNull(PlayerDockPresentationKey)
                                        val owners=nodes.mapNotNull{it.config.getOrNull(PlayerBackdropOwnerKey)}
                                        val regions=nodes.firstNotNullOfOrNull{it.config.getOrNull(PlayerBackdropRegionsKey)?.invoke()}.orEmpty()
                                        var layouts=0;var glyphs=0;var glyphHits=0
                                        var overlap:Boolean?=null
                                        if(includeGlyphs){
                                            // Real actual dialogue TextLayoutResult, without logging content.
                                            // If semantics unavailable, report unknown rather than invent crossing.
                                            for(node in nodes){
                                                val text=node.config.getOrNull(SemanticsProperties.Text)?.any{
                                                    it.text.contains("雨落在旧城的屋檐上")||it.text.contains("暮色将近，湖面上的波纹")
                                                }==true
                                                if(!text||inside(node,dockNode))continue
                                                val action=node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?:continue
                                                val values=mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                                                if(runCatching{action(values)}.getOrDefault(false)){
                                                    for(layout in values){
                                                        val measured=runCatching{
                                                            val origin=node.positionInRoot
                                                            var count=0;var hits=0
                                                            for(i in 0 until layout.layoutInput.text.length.coerceAtMost(4096)){
                                                                if(layout.layoutInput.text[i].isWhitespace())continue
                                                                val b=layout.getBoundingBox(i);count++
                                                                val r=IntRect((screen[0]+origin.x+b.left).roundToInt(),
                                                                    (screen[1]+origin.y+b.top).roundToInt(),(screen[0]+origin.x+b.right).roundToInt(),
                                                                    (screen[1]+origin.y+b.bottom).roundToInt())
                                                                if(intersects(r,roi))hits++
                                                            }
                                                            count to hits
                                                        }.getOrNull() ?: continue
                                                        layouts++;glyphs+=measured.first;glyphHits+=measured.second
                                                    }
                                                }
                                            }
                                            val overlayTags=buildList{
                                                if(expectedOwners>=2)add("player-catalog-viewport")
                                                if(expectedOwners>=3)add("speed-popup-frame")
                                            }
                                            val overlays=overlayTags.map{tag->
                                                nodes.filter{it.config.getOrNull(SemanticsProperties.TestTag)==tag}
                                            }
                                            // Exact actual chapter content and rate popup bounds.
                                            // Missing/ambiguous overlay geometry remains unknown.
                                            overlap=if(overlays.all{it.size==1})overlays.flatten().any{
                                                intersects(screenRect(it),roi)
                                            }else null
                                        }
                                        val primary=nodes.filter{inside(it,dockNode)&&it.config.getOrNull(SemanticsProperties.TestTag)=="player-transport-play"}.singleOrNull()
                                        val occluderStates=if(transitionDiagnosticOnly) primaryBlockOccluderStates(nodes,::screenRect) else null
                                        val occluders=if(occluderStates==null) primaryBlockOccluders(nodes,::screenRect)
                                            else if(occluderStates.any{it.state=="UNMEASURED"||it.state=="AMBIGUOUS"}) null
                                            else occluderStates.mapNotNull{it.occluder}
                                        found=Probe(owners.singleOrNull(),rect,roi,acquisitionNodes.size,acquisition,presentation,
                                            nodes.any{it.config.getOrNull(PlayerLensDiagnosticsKey)?.invoke()?.sampleAvailable==true},
                                            primaryBlock(activity,primary,primary?.let(::screenRect)),
                                            materials.isNotEmpty(),regions,occluders,
                                            density,android.animation.ValueAnimator.areAnimatorsEnabled(),
                                            AppConfig.isEInkMode,layouts,glyphs,glyphHits,overlap,drawNodes.size,draw,palette,scrims.size,scrim,occluderStates)
                                        break
                                    }
                                }
                                if(onActivity!=null)sample(onActivity) else scenario.onActivity{sample(it)}
                                return found
                            }
                            if(transitionDiagnosticOnly) {
                                val receipts=checkNotNull(transitionReceipts)
                                val handler=Handler(Looper.getMainLooper())
                                lateinit var activity:AudioResourceManagementActivity
                                lateinit var rootView:View
                                scenario.onActivity{activity=it;rootView=it.window.decorView}
                                fun probeJson(p:Probe?,time:Long):org.json.JSONObject =
                                    p?.json(time)?:org.json.JSONObject().put("timeMs",time).put("present",false)
                                // A fixed ROI band derived from the most restrictive
                                // three-region allocation permits direct comparisons.
                                fun sample()=observe(false,3)
                                fun onMain(block:()->Unit){
                                    scenario.onActivity{block()}
                                }
                                fun snapshot(label:String,onCaptured:(()->Unit)?=null){
                                    val b=featherBounded("transition-display"){checkNotNull(instrumentation.uiAutomation.takeScreenshot())}
                                    try{
                                        // Bracket the actual screenshot, not subsequent PNG encoding.
                                        onCaptured?.invoke()
                                        assertEquals(1440,b.width);assertEquals(3168,b.height)
                                        File(out,label+".png").outputStream().use{assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,it))}
                                    }finally{b.recycle()}
                                }
                                fun owner(label:String,expected:String,count:Int):Probe{
                                    val deadline=SystemClock.uptimeMillis()+8_000L
                                    var last:Probe?=null;var key:List<String>?=null;var stableSince=0L
                                    do{
                                        val p=sample()
                                        if(p!=null&&p.owner==expected){
                                            last=p
                                            val next=p.takeIf{it.innerReady(count)&&it.acquisition?.let{a->a.live&&a.maskAlpha==0f}==true}
                                                ?.regions?.map{it.toString()}
                                            val now=SystemClock.uptimeMillis()
                                            if(next==null||next!=key)stableSince=now
                                            else if(now-stableSince>=300L)return p
                                            key=next
                                        }else{key=null;stableSince=0L}
                                        SystemClock.sleep(50)
                                    }while(SystemClock.uptimeMillis()<deadline)
                                    // A real mismatch is diagnostic evidence, not a
                                    // reason to fabricate a settled ready receipt.
                                    return checkNotNull(last){"Actual owner did not reach "+label}
                                }
                                fun point(tag:String):Pair<Int,Int>{
                                    val matches=mutableListOf<Pair<Int,Int>>()
                                    onMain{
                                        for(root in roots(activity.window.decorView)){
                                            val nodes=root.semanticsOwner.getAllSemanticsNodes(false)
                                            val offset=IntArray(2);root.view.getLocationOnScreen(offset)
                                            for(node in nodes.filter{it.config.getOrNull(SemanticsProperties.TestTag)==tag}){
                                                val b=node.boundsInRoot
                                                if(b.width>0&&b.height>0)matches+=
                                                    (offset[0]+b.center.x.roundToInt()) to (offset[1]+b.center.y.roundToInt())
                                            }
                                        }
                                    }
                                    assertEquals("Exact actual touch target "+tag,1,matches.size)
                                    return matches.single().also{assertTrue(it.first in 0..1439&&it.second in 0..3167)}
                                }
                                fun touch(down:Long,action:Int,x:Int,y:Int){
                                    val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x.toFloat(),y.toFloat(),0)
                                    event.source=InputDevice.SOURCE_TOUCHSCREEN
                                    try{assertTrue(featherBounded("actual popup touch"){instrumentation.uiAutomation.injectInputEvent(event,true)})}
                                    finally{event.recycle()}
                                }
                                fun event(label:String,tag:String,from:String,fromCount:Int,to:String,toCount:Int){
                                    val before=owner(label+" before",from,fromCount)
                                    val beforeTime=SystemClock.uptimeMillis()
                                    val p=point(tag)
                                    snapshot(label+"-before")
                                    val frames=mutableListOf<org.json.JSONObject>()
                                    val active=java.util.concurrent.atomic.AtomicBoolean(true)
                                    val latest=java.util.concurrent.atomic.AtomicReference<org.json.JSONObject?>()
                                    val pending=java.util.concurrent.atomic.AtomicBoolean(false)
                                    var lastProbeAt=0L
                                    val listener=android.view.ViewTreeObserver.OnPreDrawListener{
                                        val current=SystemClock.uptimeMillis()
                                        // Coalesce expensive hierarchy probes and never run one directly in
                                        // a frame-commit callback. Keep actual raw callback timestamps.
                                        if(active.get()&&frames.size<180&&current-lastProbeAt>=50L&&pending.compareAndSet(false,true)){
                                            val t=SystemClock.uptimeMillis()
                                            // Avoid traversing all semantics before a real draw.
                                            // The baseline is already sampled; preMs is actual
                                            // callback timing, not a fake pre-draw optic sample.
                                            val pre=probeJson(null,t)
                                            rootView.viewTreeObserver.registerFrameCommitCallback{
                                                val commit=SystemClock.uptimeMillis()
                                                val deliver={
                                                    try {
                                                        if(active.get()&&frames.size<180){
                                                            val observed=observe(false,3,activity)
                                                            val now=SystemClock.uptimeMillis()
                                                            val post=probeJson(observed,now)
                                                            frames+=org.json.JSONObject().put("preMs",t).put("commitMs",commit)
                                                                .put("observedMs",now).put("pre",pre).put("post",post)
                                                            latest.set(post)
                                                            lastProbeAt=now
                                                        }
                                                    } finally { pending.set(false) }
                                                    Unit
                                                }
                                                handler.post{deliver()}
                                            }
                                        }
                                        true
                                    }
                                    val record=org.json.JSONObject().put("label",label).put("tag",tag)
                                        .put("from",from).put("fromCount",fromCount).put("to",to).put("toCount",toCount)
                                        .put("touch",org.json.JSONArray(listOf(p.first,p.second)))
                                        .put("before",before.json(beforeTime))
                                    receipts.put(record)
                                    fun persist(){File(out,"transition.json").writeText(receipts.toString()+"\n")}
                                    persist()
                                    onMain{rootView.viewTreeObserver.addOnPreDrawListener(listener)}
                                    try{
                                        val down=SystemClock.uptimeMillis()
                                        record.put("downMs",down)
                                        touch(down,MotionEvent.ACTION_DOWN,p.first,p.second)
                                        val downEnd=SystemClock.uptimeMillis()
                                        record.put("downEndMs",downEnd)
                                        // No file I/O between the actual DOWN and UP;
                                        // preserve the original short press duration.
                                        SystemClock.sleep(35)
                                        val up=SystemClock.uptimeMillis()
                                        record.put("upMs",up)
                                        touch(down,MotionEvent.ACTION_UP,p.first,p.second)
                                        val upEnd=SystemClock.uptimeMillis()
                                        // Retain the actual click even if a following sample,
                                        // screen capture, or owner transition fails.
                                        record.put("upEndMs",upEnd)
                                        // No JSON I/O between the physical UP and the screenshot.
                                        val earlyBefore=latest.get()
                                        val earlyStart=SystemClock.uptimeMillis()
                                        record.put("earlyStartMs",earlyStart)
                                            .put("earlyBefore",earlyBefore?:org.json.JSONObject.NULL)
                                        var earlyEnd=0L
                                        snapshot(label+"-early") {
                                            val earlyAfter=latest.get()
                                            earlyEnd=SystemClock.uptimeMillis()
                                            record.put("earlyEndMs",earlyEnd)
                                                .put("earlyAfter",earlyAfter?:org.json.JSONObject.NULL)
                                        }
                                        check(earlyEnd>=earlyStart)
                                        val remaining=up+300L-earlyEnd
                                        if(remaining>0)SystemClock.sleep(remaining)
                                        // Stop additional expensive probes immediately,
                                        // then remove the listener on main. Keep actual
                                        // post-commit timestamps; a missing early sample
                                        // is explicitly null, never fabricated.
                                        active.set(false)
                                        onMain{rootView.viewTreeObserver.removeOnPreDrawListener(listener)}
                                        record.put("frames",org.json.JSONArray(frames));persist()
                                        val settled=owner(label+" after",to,toCount)
                                        val settledTime=SystemClock.uptimeMillis()
                                        snapshot(label+"-settled")
                                        record.put("settled",settled.json(settledTime))
                                        assertEquals(from,before.owner);assertEquals(to,settled.owner)
                                    }finally{
                                        active.set(false)
                                        onMain{rootView.viewTreeObserver.removeOnPreDrawListener(listener)}
                                        record.put("frames",org.json.JSONArray(frames))
                                        persist()
                                    }
                                    assertTrue("Bounded actual committed-frame timeline",frames.size in 1..179)
                                }
                                scene(false)
                                event("sheet-open","player-feature-chapter","DOCK",1,"SHEET",2)
                                // The actual outside-sheet pointer layer consumes a
                                // dock-position tap to dismiss the sheet. Never use
                                // a semantics-only click to open an obscured pill.
                                event("sheet-close","player-feature-chapter","SHEET",2,"DOCK",1)
                                event("modal-open","player-speed-global","DOCK",1,"MODAL",2)
                                event("modal-close","speed-popup-close","MODAL",2,"DOCK",1)
                                assertEquals(oldRate,AppConfig.ttsSpeechRatePercent)
                                check(featherOffline())
                                return@use
                            }
                            data class Captured(val rect:IntRect,val roi:IntRect,val pixels:IntArray,val record:org.json.JSONObject)
                            fun capture(label:String,owner:String,count:Int):Captured {
                                val timeline=org.json.JSONArray()
                                val start=SystemClock.uptimeMillis()
                                val deadline=start+8_000L
                                var readySince:Long?=null
                                var lastKey:List<String>?=null
                                do {
                                    val probe=observe(false,count)
                                    val now=SystemClock.uptimeMillis()
                                    timeline.put(probe?.json(now)?:org.json.JSONObject().put("timeMs",now).put("present",false))
                                    val key=probe?.takeIf{it.owner==owner&&it.innerReady(count)}
                                        ?.regions?.map{"${it.captureCount}:${it.recordedPixels}:${it.featherReservedPixels}:${it.featherDrawnPixels}:${it.budgetPixels}"}
                                    if(key==null||key!=lastKey)readySince=if(key==null)null else now
                                    lastKey=key
                                    if(readySince?.let{now-it>=1500L}==true)break
                                    SystemClock.sleep(100)
                                }while(SystemClock.uptimeMillis()<deadline)
                                val record=org.json.JSONObject().put("label",label).put("expectedOwner",owner).put("expectedCount",count)
                                    .put("startMs",start).put("timeline",timeline).put("readySinceMs",readySince?:org.json.JSONObject.NULL)
                                val receipts=checkNotNull(acquisitionReceipts)
                                receipts.put(record)
                                File(out,"diagnostic.json").writeText(receipts.toString(2)+"\n")
                                val before=checkNotNull(observe(true,count)) {"Actual dock unavailable for "+label}
                                val beforeTime=SystemClock.uptimeMillis()
                                assertEquals("Actual owner route for "+label,owner,before.owner)
                                assertTrue(before.rect.width>0&&before.rect.height>0&&before.roi.width>0&&before.roi.height>0)
                                assertEquals(3.5f,before.density,0.001f)
                                val bitmap=featherBounded("acquisition-display"){checkNotNull(instrumentation.uiAutomation.takeScreenshot())}
                                val pixels=try{
                                    assertEquals(1440,bitmap.width);assertEquals(3168,bitmap.height)
                                    val r=before.roi
                                    assertTrue(r.left>=0&&r.top>=0&&r.right<=bitmap.width&&r.bottom<=bitmap.height)
                                    File(out,"$label.png").outputStream().use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
                                    IntArray(r.width*r.height).also{bitmap.getPixels(it,0,r.width,r.left,r.top,r.width,r.height)}
                                }finally{bitmap.recycle()}
                                val after=checkNotNull(observe(true,count))
                                val afterTime=SystemClock.uptimeMillis()
                                val stable=before.rect==after.rect&&before.roi==after.roi&&before.owner==after.owner&&
                                    before.acquisition==after.acquisition&&before.presentation==after.presentation&&before.regions==after.regions
                                record.put("before",before.json(beforeTime)).put("after",after.json(afterTime))
                                    .put("stableAcrossScreenshot",stable)
                                    .put("samplePixels",pixels.size)
                                    .put("continuityExactPixels",before.presentation?.let{p->
                                        pixels.count{(it and 0xffffff)==(p.continuityArgb and 0xffffff)}
                                    }?:org.json.JSONObject.NULL)
                                    .put("surfaceExactPixels",before.presentation?.let{p->
                                        pixels.count{(it and 0xffffff)==(p.surfaceArgb and 0xffffff)}
                                    }?:org.json.JSONObject.NULL)
                                File(out,"diagnostic.json").writeText(receipts.toString(2)+"\n")
                                return Captured(before.rect,before.roi,pixels,record)
                            }
                            fun compare(first:Captured,other:Captured):org.json.JSONObject?{
                                if(first.rect!=other.rect||first.roi!=other.roi||first.pixels.size!=other.pixels.size)return null
                                var changed=0;var over8=0;var sum=0L
                                for(i in first.pixels.indices){
                                    val a=first.pixels[i];val b=other.pixels[i]
                                    val d=maxOf(abs(AndroidColor.red(a)-AndroidColor.red(b)),
                                        abs(AndroidColor.green(a)-AndroidColor.green(b)),abs(AndroidColor.blue(a)-AndroidColor.blue(b)))
                                    if(d>0)changed++;if(d>8)over8++;sum+=d
                                }
                                return org.json.JSONObject().put("pixels",first.pixels.size).put("changed",changed)
                                    .put("over8",over8).put("sumMaxChannelDelta",sum)
                            }
                            fun runOwner(prefix:String,owner:String,count:Int){
                                scene(false)
                                val a=capture("$prefix-a",owner,count)
                                val idle=capture("$prefix-idle",owner,count)
                                scene(true)
                                val b=capture("$prefix-b",owner,count)
                                b.record.put("idleDelta",compare(a,idle)?:org.json.JSONObject.NULL)
                                    .put("sourceDelta",compare(a,b)?:org.json.JSONObject.NULL)
                                File(out,"diagnostic.json").writeText(checkNotNull(acquisitionReceipts).toString(2)+"\n")
                            }
                            runOwner("single","DOCK",1)
                            click("player-feature-chapter")
                            runOwner("dual","SHEET",2)
                            click("player-speed-global")
                            runOwner("triple","MODAL",3)
                            click("speed-popup-close")
                            // Await the real modal dismissal before closing the sheet.
                            val closeDeadline=SystemClock.uptimeMillis()+15_000L
                            while(SystemClock.uptimeMillis()<closeDeadline&&observe(false,2)?.owner!="SHEET")SystemClock.sleep(100)
                            assertEquals("Actual chapter sheet remains after modal close","SHEET",observe(false,2)?.owner)
                            click("player-feature-chapter")
                            val restoreDeadline=SystemClock.uptimeMillis()+15_000L
                            while(SystemClock.uptimeMillis()<restoreDeadline&&observe(false,1)?.owner!="DOCK")SystemClock.sleep(100)
                            assertEquals("Actual dock route restored","DOCK",observe(false,1)?.owner)
                            assertEquals(oldRate,AppConfig.ttsSpeechRatePercent)
                            check(featherOffline())
                            return@use
                        }
                        if(adaptiveFeatherOnly) {
                            // Actual low strength in all three independent live handles.
                            scenario.onActivity{
                                for(surface in listOf(UiGlassSurface.PLAYER_DOCK,UiGlassSurface.PLAYER_SHEET)){
                                    val setting=UiGlassSurfaceSettings(UiGlassBlurStrength.LOW,39)
                                    UiDesignPreferences.writeGlassSurface(app,surface,setting)
                                    assertEquals(setting,UiDesignPreferences.readGlassSurface(app,surface))
                                }
                            }
                            scene(false)
                            fun ready(label:String,count:Int,owner:String):DockEvidence =
                                dock(label){it.owners==listOf(owner)&&it.block!=null&&it.mask&&!it.external&&
                                    !it.policy.modalContinuity&&it.policy.underlapDp>18f&&it.regions.size==count&&
                                    it.regions.all{r->r.currentStatic&&r.recordedPixels>0}}
                            fun whole(label:String,count:Int,owner:String,expectedReduced:Boolean):DockEvidence {
                                val before=ready(label,count,owner)
                                assertEquals(3.5f,before.density,0.001f)
                                val wanted=minOf((18*before.density).roundToInt(),before.rect.height)
                                val actual=before.regions.first().featherDrawnPixels/before.rect.width
                                assertTrue(actual>0)
                                if(expectedReduced)assertTrue("High-DPI shared budget must shorten the actual band",actual<wanted)
                                else assertEquals(wanted,actual)
                                var screenOffsetX=0;var screenOffsetY=0;var foundDock=false
                                scenario.onActivity{activity->
                                    val root=roots(activity.window.decorView).firstOrNull{candidate->
                                        candidate.semanticsOwner.getAllSemanticsNodes(false).any{it.config.getOrNull(SemanticsProperties.TestTag)=="player-control-dock"}
                                    } ?: error("Actual dock root lost")
                                    val win=IntArray(2);val screen=IntArray(2)
                                    root.view.getLocationInWindow(win);root.view.getLocationOnScreen(screen)
                                    screenOffsetX=screen[0]-win[0];screenOffsetY=screen[1]-win[1];foundDock=true
                                    if(owner=="MODAL") {
                                        val modal=checkNotNull(observeRateModal(activity))
                                        val optics=checkNotNull(modal.optics)
                                        assertTrue(modal.modalOutside&&!modal.nestedRawConsumer&&modal.ownerNames==listOf("MODAL")&&
                                            optics.rendered&&optics.currentStatic&&optics.captures>0&&optics.consumerDraws>0)
                                    }
                                }
                                assertTrue(foundDock)
                                val bitmap=featherBounded("whole-display"){checkNotNull(instrumentation.uiAutomation.takeScreenshot())}
                                try{
                                    assertEquals(1440,bitmap.width);assertEquals(3168,bitmap.height)
                                    assertTrue(before.rect.left+screenOffsetX>=0&&before.rect.top+screenOffsetY>=0&&
                                        before.rect.right+screenOffsetX<=bitmap.width&&before.rect.bottom+screenOffsetY<=bitmap.height)
                                    File(out,"$label.png").outputStream().use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
                                }finally{bitmap.recycle()}
                                val after=ready("$label after display capture",count,owner)
                                assertEquals("Actual draw/geometry/recording unchanged across whole-display capture",before,after)
                                val regions=org.json.JSONArray()
                                before.regions.forEachIndexed{index,r->
                                    val expectedBudget=800_000/count
                                    assertEquals(expectedBudget.toLong(),r.budgetPixels.toLong())
                                    assertTrue(r.recordedPixels.toLong()+r.featherReservedPixels<=expectedBudget)
                                    assertTrue(r.captureCount>0&&r.currentStatic)
                                    if(index==0) {
                                        val expectedBand=minOf(wanted,minOf(100_000,expectedBudget/4)/before.rect.width)
                                        assertEquals(before.rect.width*expectedBand,r.featherReservedPixels)
                                        assertEquals(r.featherReservedPixels,r.featherDrawnPixels)
                                    }else assertEquals(0,r.featherReservedPixels+r.featherDrawnPixels)
                                    regions.put(org.json.JSONObject().put("budget",r.budgetPixels).put("recorded",r.recordedPixels)
                                        .put("reserved",r.featherReservedPixels).put("drawn",r.featherDrawnPixels)
                                        .put("captures",r.captureCount).put("static",r.currentStatic))
                                }
                                assertTrue(before.regions.sumOf{it.budgetPixels.toLong()}<=800_000L)
                                val receipt=org.json.JSONObject().put("stage",label).put("owner",owner).put("density",before.density.toDouble())
                                    .put("left",before.rect.left+screenOffsetX).put("top",before.rect.top+screenOffsetY)
                                    .put("width",before.rect.width).put("height",before.rect.height).put("wantedBand",wanted)
                                    .put("actualBand",actual).put("wholeDisplayStable",true).put("regions",regions)
                                    .put("primaryBlock",checkNotNull(before.block).json())
                                    .put("primaryBlockOccluders",primaryBlockOccludersJson(before.blockOccluders))
                                val receipts=checkNotNull(featherReceipts)
                                receipts.put(receipt)
                                File(out,"receipts.json").writeText(receipts.toString(2)+"\n")
                                return before
                            }
                            val single=whole("single",1,"DOCK",false)
                            click("player-feature-chapter")
                            val dual=whole("dual",2,"SHEET",false)
                            assertEquals(single.rect,dual.rect)
                            // Actual UI path: selecting global rate must leave the chapter
                            // sheet open and admit a third real (not simulated) consumer.
                            click("player-speed-global")
                            val triple=whole("triple",3,"MODAL",true)
                            assertEquals(single.rect,triple.rect)
                            scene(true)
                            val changed=whole("triple-changed",3,"MODAL",true)
                            assertEquals(triple.rect,changed.rect)
                            assertTrue(changed.regions.zip(triple.regions).all{(now,old)->now.captureCount>old.captureCount})
                            click("speed-popup-close")
                            val dualRestored=whole("dual-restored",2,"SHEET",false)
                            assertEquals(single.rect,dualRestored.rect)
                            click("player-feature-chapter")
                            val singleRestored=whole("single-restored",1,"DOCK",false)
                            assertEquals(single.rect,singleRestored.rect)
                            assertEquals("Opening/closing real rate modal did not change speech rate",oldRate,AppConfig.ttsSpeechRatePercent)
                            check(featherOffline())
                            return@use
                        }
                        scene(false)
                        val aDock=dock("actual scene with inside mask"){it.owners==listOf("DOCK")&&
                            it.policy.underlapDp>18f&&abs(it.policy.underlapDp*it.density-it.rect.height)<=2f&&it.mask&&!it.external&&it.block!=null&&
                            it.regions.size==1&&it.regions.all{r->r.currentStatic&&r.recordedPixels>0}}
                        val aFrame=real("scene-a")
                        val idleFrame=real("scene-a-idle")
                        scene(true)
                        val bDock=dock("alternate actual scene"){it.owners==listOf("DOCK")&&it.mask&&!it.external&&it.block!=null&&
                            it.regions.size==1&&it.regions.single().currentStatic&&it.regions.single().captureCount>aDock.regions.single().captureCount}
                        assertEquals(aDock.rect,bDock.rect)
                        val bFrame=real("scene-b")
                        val r=aDock.rect
                        val margin=(32*aDock.density).roundToInt()
                        val y0=r.top+(3*aDock.density).roundToInt()
                        val y1=r.top+(15*aDock.density).roundToInt()
                        var changed=0L;var noise=0L
                        fun colorDelta(x:Int,y:Int,first:Bitmap,second:Bitmap):Int {
                            val z=first.getPixel(x,y);val q=second.getPixel(x,y)
                            return maxOf(abs(AndroidColor.red(z)-AndroidColor.red(q)),
                                abs(AndroidColor.green(z)-AndroidColor.green(q)),abs(AndroidColor.blue(z)-AndroidColor.blue(q)))
                        }
                        assertTrue(r.width>margin*2&&y1>y0)
                        for(y in y0 until y1)for(x in r.left+margin until r.right-margin){
                            changed+=colorDelta(x,y,aFrame,bFrame)
                            noise+=colorDelta(x,y,aFrame,idleFrame)
                        }
                        File(out,"$name-metrics.txt").appendText("actual body under dock ROI=$changed idleNoise=$noise rect=$r\n")
                        assertTrue("Real dialogue variation visible INSIDE top dock, beyond same-state noise",changed>noise&&changed>0)
                        // Scroll the real vertical scene list, not a manufactured
                        // cue. Its last visible/actionable cue must clear the dock.
                        scenario.onActivity { activity ->
                            val lists=roots(activity.window.decorView).flatMap { root ->
                                root.semanticsOwner.getAllSemanticsNodes(false)
                            }.filter { node -> node.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)!=null &&
                                node.config.getOrNull(SemanticsActions.ScrollToIndex)?.action!=null }
                            val list=lists.single()
                            assertTrue(checkNotNull(list.config.getOrNull(SemanticsActions.ScrollToIndex)?.action)(2))
                        }
                        val finalDeadline=SystemClock.uptimeMillis()+15_000
                        var finalClear=false
                        while(SystemClock.uptimeMillis()<finalDeadline&&!finalClear) {
                            scenario.onActivity { activity ->
                                for(root in roots(activity.window.decorView)) {
                                    val nodes=root.semanticsOwner.getAllSemanticsNodes(false)
                                    val last=nodes.firstOrNull { node ->
                                        node.config.getOrNull(SemanticsProperties.Text)?.any{it.text=="Fixture final cue"}==true
                                    } ?: continue
                                    val dockNode=nodes.firstOrNull{it.config.getOrNull(SemanticsProperties.TestTag)=="player-control-dock"} ?: continue
                                    val target=generateSequence(last){it.parent}.firstOrNull {
                                        it.config.getOrNull(SemanticsActions.OnClick)?.action!=null
                                    }
                                    finalClear=last.boundsInRoot.height>0f&&last.boundsInRoot.bottom<=dockNode.boundsInRoot.top+1f&&
                                        target!=null&&SemanticsProperties.Disabled !in target.config
                                }
                            }
                            if(!finalClear)SystemClock.sleep(80)
                        }
                        assertTrue("Real final dialogue can scroll fully clear and remains actionable",finalClear)
                        val scrolled=dock("real list scroll source"){ it.block!=null&&it.regions.size==1&&
                            it.regions.single().currentStatic&&it.regions.single().captureCount>bDock.regions.single().captureCount }
                        File(out,"$name-metrics.txt").appendText("scrollRegion=${scrolled.regions.single()}\n")
                        fun sheet(feature:String,label:String){
                            scene(true)
                            dock("$label base settled before opening"){it.owners==listOf("DOCK")&&it.block!=null&&it.mask&&
                                it.regions.size==1&&it.regions.single().currentStatic}
                            click(feature)
                            val shown=dock("$label live dock"){it.owners==listOf("SHEET")&&
                                !it.policy.modalContinuity&&it.block!=null&&it.mask&&!it.external&&it.regions.size==2&&
                                it.regions.all{r->r.currentStatic&&r.recordedPixels>0}}
                            assertEquals(r,shown.rect)
                            assertTrue("Combined recorded pixels charged to previous one-region budget",
                                shown.regions.sumOf { it.budgetPixels }<=aDock.regions.sumOf { it.budgetPixels }&&
                                shown.regions.all { it.recordedPixels.toLong()+it.featherReservedPixels<=it.budgetPixels })
                            val frame=real(label)
                            // Exercise a real base text revision while the sheet
                            // is visible; the unobscured dock must still use its
                            // own current optical region rather than a static tint.
                            scene(false)
                            val changedDock=dock("$label new source"){it.block!=null&&!it.policy.modalContinuity&&it.regions.size==2&&
                                it.regions.zip(shown.regions).all{(now,old)->now.currentStatic&&now.captureCount>old.captureCount}}
                            val changedFrame=real("$label-changed")
                            var liveDelta=0L
                            for(y in y0 until y1)for(x in r.left+margin until r.right-margin)
                                liveDelta+=colorDelta(x,y,frame,changedFrame)
                            File(out,"$name-metrics.txt").appendText("$label liveDockSourceDelta=$liveDelta regions=${changedDock.regions}\n")
                            assertTrue("Actual visible dock responds to new real text under active sheet",liveDelta>noise&&liveDelta>0)
                            click(feature)
                            val closed=dock("$label release"){it.owners==listOf("DOCK")&&!it.policy.modalContinuity&&it.block!=null}
                            assertEquals(r,closed.rect)
                        }
                        sheet("player-feature-characters","role-open")
                        sheet("player-feature-chapter","catalog-open")
                        real("closed")
                        // Independent real default strength and requested tint;
                        // preserve all HIGH captures above and the same actual
                        // native scene/geometry for a visual comparison.
                        scenario.onActivity {
                            for(surface in listOf(UiGlassSurface.PLAYER_DOCK,UiGlassSurface.PLAYER_SHEET)) {
                                val setting=UiGlassSurfaceSettings(UiGlassBlurStrength.LOW,39)
                                UiDesignPreferences.writeGlassSurface(app,surface,setting)
                                assertEquals(setting,UiDesignPreferences.readGlassSurface(app,surface))
                            }
                        }
                        scene(false)
                        val lowDock=dock("default LOW39 real scene A"){it.owners==listOf("DOCK")&&
                            it.block!=null&&it.mask&&!it.external&&it.regions.size==1&&
                            it.regions.single().currentStatic&&it.policy.underlapDp>18f}
                        assertEquals(r,lowDock.rect)
                        val lowA=real("default-low39-scene-a")
                        val lowIdle=real("default-low39-scene-a-idle")
                        scene(true)
                        val lowChanged=dock("default LOW39 real scene B"){it.owners==listOf("DOCK")&&
                            it.block!=null&&it.mask&&it.regions.size==1&&it.regions.single().currentStatic&&
                            it.regions.single().captureCount>lowDock.regions.single().captureCount}
                        assertEquals(r,lowChanged.rect)
                        val lowB=real("default-low39-scene-b")
                        var lowDelta=0L;var lowNoise=0L
                        for(y in y0 until y1)for(x in r.left+margin until r.right-margin){
                            lowDelta+=colorDelta(x,y,lowA,lowB)
                            lowNoise+=colorDelta(x,y,lowA,lowIdle)
                        }
                        File(out,"$name-metrics.txt").appendText("default LOW39 actual leading ROI=$lowDelta idleNoise=$lowNoise rect=$r\n")
                        assertTrue("Default LOW39 actually reveals a changing real source",lowDelta>lowNoise&&lowDelta>0)
                        return@use
                    }
                    SystemClock.sleep(450)
                    val rawA=real("unobscured-a")
                    bind(true);SystemClock.sleep(450)
                    val rawB=real("unobscured-b")
                    bind(false);SystemClock.sleep(450)
                    click(chip)
                    val a=modal("real static capture A"){it.optics?.let{d->d.rendered&&d.currentStatic}==true}
                    requireOptics(a)
                    val aOptics=checkNotNull(a.optics)
                    val opticalA=real("blur-a")
                    SystemClock.sleep(500)
                    val idle=modal("idle stable capture"){it.optics?.currentStatic==true}
                    assertEquals(aOptics.captures,checkNotNull(idle.optics).captures)
                    val repeatA=real("blur-a-idle")
                    bind(true)
                    val b=modal("new real static capture B"){it.optics?.let{d->d.rendered&&d.currentStatic&&d.captures>aOptics.captures}==true}
                    requireOptics(b)
                    assertEquals(a.frame,b.frame)
                    assertEquals(aOptics.tintArgb,checkNotNull(b.optics).tintArgb)
                    val opticalB=real("blur-b")
                    // Player surface opacity is independent of blur or lens strength. 100
                    // retires the source handle, not an opaque cover over live glass.
                    scenario.onActivity{setPlayerOpacity(100)}
                    val solid=modal("explicit 100% no modal optical owner handle"){it.optics==null}
                    assertEquals(listOf("MODAL"),solid.ownerNames)
                    assertTrue(solid.sourceInside&&solid.modalOutside&&!solid.nestedRawConsumer)
                    assertEquals(UiGlassBlurStrength.HIGH,UiDesignPreferences.readGlassBlur(app))
                    real("explicit-opacity-100")
                    val solidDock=closeModal("explicit 100% no dock raw sampler"){
                        it.sample==null&&it.block!=null&&!it.localScrim&&it.ordinaryScrim
                    }
                    assertNull(solidDock.sample)
                    click(chip)
                    assertNull(modal("reopened solid popup"){it.optics==null}.optics)
                    scenario.onActivity{setPlayerOpacity(0)}
                    val minimum=modal("explicit 0% still contrast safe"){it.optics?.let{d->d.rendered&&d.currentStatic}==true}
                    requireOptics(minimum)
                    real("explicit-opacity-0-safe")
                    scenario.onActivity{setPlayerOpacity(99)}
                    val high=modal("explicit 99% actual high-opacity capture"){it.optics?.let{d->
                        d.rendered&&d.currentStatic&&d.tintArgb?.let{argb->AndroidColor.alpha(argb)>=253}==true
                    }==true}
                    requireOptics(high)
                    assertEquals(checkNotNull(minimum.optics).captures,checkNotNull(high.optics).captures)
                    real("explicit-opacity-99")
                    scenario.onActivity{resetPlayerSurfaces()}
                    val reset=modal("reset recovers exact inherited player tint"){it.optics?.let{d->
                        d.rendered&&d.currentStatic&&d.tintArgb==aOptics.tintArgb
                    }==true}
                    requireOptics(reset)
                    assertEquals(checkNotNull(high.optics).captures,checkNotNull(reset.optics).captures)
                    assertEquals(UiGlassBlurStrength.HIGH,UiDesignPreferences.readGlassBlur(app))
                    real("explicit-opacity-reset-legacy")
                    scenario.onActivity{UiDesignPreferences.writeGlassBlur(app,UiGlassBlurStrength.OFF)}
                    modal("genuine ordinary fallback"){it.optics==null}
                    val offB=real("off-b")
                    bind(false);SystemClock.sleep(450)
                    assertNull(modal("ordinary no capture on source update"){it.optics==null}.optics)
                    val offA=real("off-a")
                    proveRateModalSource(a,rawA,rawB,opticalA,repeatA,opticalB,offA,offB,name)
                    closeModal("real player retained after modal close"){it.sample==null&&it.block!=null}
                    assertEquals("Opening/closing actual popup never changes global speech rate",oldRate,AppConfig.ttsSpeechRatePercent)
                }finally{scenario.onActivity{player?.setForegroundActive(false)}}
            }
        }finally{
            saved.forEach{it.recycle()}
            instrumentation.runOnMainSync{
                runField.setBoolean(null,wasRunning);pauseField.setBoolean(null,wasPaused)
                prefs.edit().also{if(oldThemePref==null)it.remove(PreferKey.themeMode)else it.putString(PreferKey.themeMode,oldThemePref)}.commit()
                AppConfig.themeMode=oldTheme;AppConfig.isEInkMode=oldInk
                UiDesignPreferences.write(app,oldDesign);UiDesignPreferences.writeGlassBlur(app,oldBlur)
                restorePlayerSurfacePrefs(prefs,oldPlayerSurfaces)
            }
            if(adaptiveFeatherOnly){
                check(cover.delete())
                check(featherOffline())
                assertEquals(oldThemePref,prefs.getString(PreferKey.themeMode,null))
                assertEquals(oldTheme,AppConfig.themeMode);assertEquals(oldInk,AppConfig.isEInkMode)
                assertEquals(oldDesign,UiDesignPreferences.read(app));assertEquals(oldBlur,UiDesignPreferences.readGlassBlur(app))
                assertEquals(oldPlayerSurfaces,playerSurfacePrefs(prefs));assertEquals(oldRate,AppConfig.ttsSpeechRatePercent)
                assertEquals(wasRunning,runField.getBoolean(null));assertEquals(wasPaused,pauseField.getBoolean(null))
            }else cover.delete()
        }
        if(transitionDiagnosticOnly){
            assertEquals(4,checkNotNull(transitionReceipts).length())
            File(out,"cleanup.txt").writeText("DOCK_POPUP_TRANSITION_OFFLINE_SCOPED_CLEANUP=PASS\n")
        }else if(acquisitionDiagnosticOnly){
            assertEquals(9,checkNotNull(acquisitionReceipts).length())
            File(out,"cleanup.txt").writeText("DOCK_ACQUISITION_OFFLINE_SCOPED_CLEANUP=PASS\n")
        }else if(adaptiveFeatherOnly){
            assertEquals(6,checkNotNull(featherReceipts).length())
            File(out,"cleanup.txt").writeText("ADAPTIVE_FEATHER_OFFLINE_SCOPED_CLEANUP=PASS\n")
        }
    }

    private fun proveRateModalSource(o:ModalObservation,rawA:Bitmap,rawB:Bitmap,
        modalA:Bitmap,idle:Bitmap,modalB:Bitmap,offA:Bitmap,offB:Bitmap,name:String){
        val images=listOf(rawA,rawB,modalA,idle,modalB,offA,offB)
        assertTrue(images.all{it.width==rawA.width&&it.height==rawA.height})
        val frame=o.frame
        val margin=(20*o.density).roundToInt()
        val step=(12*o.density).roundToInt().coerceAtLeast(4)
        val d=checkNotNull(o.optics)
        val tint=checkNotNull(d.tintArgb)
        val keep=1-AndroidColor.alpha(tint)/255.0
        // Reconstructed control from each actual unobscured PixelCopy image,
        // clearly marked analytical, not a hardware no-blur render.
        for((label,raw) in listOf("a" to rawA,"b" to rawB)){
            val reference=raw.copy(Bitmap.Config.ARGB_8888,true)
            try{
                Canvas(reference).drawRect(frame.left.toFloat(),frame.top.toFloat(),
                    frame.right.toFloat(),frame.bottom.toFloat(),Paint().apply{color=tint})
                File(out,"$name-analytical-tint-only-$label.png").outputStream().use{
                    assertTrue(reference.compress(Bitmap.CompressFormat.PNG,100,it))
                }
            }finally{reference.recycle()}
        }
        fun luma(color:Int)=.2126*AndroidColor.red(color)+.7152*AndroidColor.green(color)+.0722*AndroidColor.blue(color)
        fun diff(a:Bitmap,b:Bitmap,x:Int,y:Int)=luma(a.getPixel(x,y))-luma(b.getPixel(x,y))
        fun usable(x:Int,y:Int)=o.exclusions.none{r->x>=r.left-2&&x<r.right+2&&y>=r.top-2&&y<r.bottom+2}
        assertTrue(frame.left+margin>=0&&frame.top+margin>=0&&frame.right-margin<=rawA.width&&frame.bottom-margin<=rawA.height)
        val referenceBlocks=mutableListOf<Double>();val modalBlocks=mutableListOf<Double>()
        var n=0;var noise=0.0;var opaqueNoise=0.0;var fineRef=0.0;var fineModal=0.0;var fineN=0
        for(y0 in frame.top+margin until frame.bottom-margin step step)for(x0 in frame.left+margin until frame.right-margin step step){
            var ref=0.0;var shown=0.0;var count=0
            for(y in y0 until minOf(y0+step,frame.bottom-margin))for(x in x0 until minOf(x0+step,frame.right-margin)){
                if(!usable(x,y))continue
                val predicted=keep*diff(rawA,rawB,x,y)
                val actual=diff(modalA,modalB,x,y)
                ref+=predicted;shown+=actual;count++;n++
                noise+=abs(diff(modalA,idle,x,y));opaqueNoise+=abs(diff(offA,offB,x,y))
                if(x+1<frame.right-margin&&usable(x+1,y)){
                    fineRef+=abs(predicted-keep*diff(rawA,rawB,x+1,y))
                    fineModal+=abs(actual-diff(modalA,modalB,x+1,y));fineN++
                }
            }
            if(count>=step*step/4){referenceBlocks+=ref/count;modalBlocks+=shown/count}
        }
        assertTrue("Predeclared unoccluded ROI must be large",n>=1000&&referenceBlocks.size>=8&&fineN>0)
        val refBroad=referenceBlocks.map{abs(it)}.average()
        val actualBroad=modalBlocks.map{abs(it)}.average()
        val refMean=referenceBlocks.average();val actualMean=modalBlocks.average()
        val numerator=referenceBlocks.indices.sumOf{(referenceBlocks[it]-refMean)*(modalBlocks[it]-actualMean)}
        val den=sqrt(referenceBlocks.sumOf{(it-refMean)*(it-refMean)}*modalBlocks.sumOf{(it-actualMean)*(it-actualMean)})
        val corr=if(den>0)numerator/den else 0.0
        val broadTransfer=actualBroad/refBroad.coerceAtLeast(.001)
        val fineTransfer=fineModal/fineRef.coerceAtLeast(.001)
        val msg="ROI=$n blocks=${referenceBlocks.size} tint=${tint.toUInt().toString(16)} refBroad=$refBroad actualBroad=$actualBroad corr=$corr broadTransfer=$broadTransfer fineTransfer=$fineTransfer idleNoise=${noise/n} offNoise=${opaqueNoise/n} capture=$d"
        File(out,"$name-metrics.txt").writeText(msg+"\n")
        android.util.Log.i("LegadoPlayerOptics",msg)
        // This analytical same-tint reference is intentionally not claimed as
        // a real no-blur-rendered control; that debug hook is a separate gate.
        assertTrue("Actual unobscured synthetic text has nontrivial broad+fine evidence",refBroad>=3.0&&fineRef/fineN>=.3)
        assertTrue("Actual modal samples changing source beyond repeated-frame noise",actualBroad>maxOf(3.0,3*noise/n)&&corr>.5)
        assertTrue("Actual fine source edges attenuated more than broad source variation",fineTransfer*2<=broadTransfer)
        assertTrue("Glass off does not sample changing text",opaqueNoise/n<=maxOf(1.0,3*noise/n))
    }

    private data class PrimaryBlockOccluder(val tag:String,val rect:IntRect) {
        fun json()=org.json.JSONObject().put("tag",tag)
            .put("rect",org.json.JSONArray(listOf(rect.left,rect.top,rect.right,rect.bottom)))
    }
    private data class PrimaryBlockOccluderState(val tag:String,val state:String,val count:Int,
        val occluder:PrimaryBlockOccluder?=null) {
        fun json()=org.json.JSONObject().put("tag",tag).put("state",state).put("count",count)
            .put("rect",occluder?.json()?.getJSONArray("rect")?:org.json.JSONObject.NULL)
    }
    private fun primaryBlockOccluderStates(nodes:List<SemanticsNode>,rect:(SemanticsNode)->IntRect):List<PrimaryBlockOccluderState> =
        listOf("player-catalog-viewport","speed-popup-frame").map{tag->
            val matches=nodes.filter{it.config.getOrNull(SemanticsProperties.TestTag)==tag}
            when {
                matches.isEmpty()->PrimaryBlockOccluderState(tag,"ABSENT",0)
                matches.size!=1->PrimaryBlockOccluderState(tag,"AMBIGUOUS",matches.size)
                else->{
                    val r=rect(matches.single())
                    if(r.width<=0||r.height<=0||r.left<0||r.top<0||r.right>1440||r.bottom>3168)
                        PrimaryBlockOccluderState(tag,"UNMEASURED",1)
                    else PrimaryBlockOccluderState(tag,"MEASURED",1,PrimaryBlockOccluder(tag,r))
                }
            }
        }
    /** Actual existing overlay nodes, independent of expected owner/ROI. */
    private fun primaryBlockOccluders(nodes:List<SemanticsNode>,rect:(SemanticsNode)->IntRect):List<PrimaryBlockOccluder>? {
        val result=mutableListOf<PrimaryBlockOccluder>()
        for(tag in listOf("player-catalog-viewport","speed-popup-frame")) {
            val matches=nodes.filter{it.config.getOrNull(SemanticsProperties.TestTag)==tag}
            if(matches.size>1)return null
            val node=matches.singleOrNull()?:continue
            val r=rect(node)
            if(r.width<=0||r.height<=0)return null
            result+=PrimaryBlockOccluder(tag,r)
        }
        return result
    }

    private fun primaryBlockOccludersJson(values:List<PrimaryBlockOccluder>?):Any =
        values?.let{org.json.JSONArray(it.map(PrimaryBlockOccluder::json))}?:org.json.JSONObject.NULL

    private data class PrimaryBlockObservation(val value:PlayerPrimaryBlockSnapshot,val rect:IntRect) {
        fun json()=org.json.JSONObject().put("themeAccentArgb",value.themeAccentArgb)
            .put("fillArgb",value.fillArgb).put("inkArgb",value.inkArgb)
            .put("rect",org.json.JSONArray(listOf(rect.left,rect.top,rect.right,rect.bottom)))
    }

    /** Separate real native action receipt, never a pretend local raw sample. */
    private fun primaryBlock(activity:AudioResourceManagementActivity,node:SemanticsNode?,rect:IntRect?):PrimaryBlockObservation? {
        if(node==null||rect==null||rect.width<=0||rect.height<=0||
            node.config.getOrNull(PlayerLensDiagnosticsKey)!=null)return null
        val b=node.config.getOrNull(PlayerPrimaryBlockKey)?:return null
        val palette=ReaderSheetStyle.resolve(activity)
        val theme=playerColorsForPalette(palette)
        val expected=PlayerControlTones.accentBlock(theme.accent.toArgb(),theme.accentText.toArgb())
        if(b.themeAccentArgb!=theme.accent.toArgb()||b.fillArgb!=expected.first||b.inkArgb!=expected.second||
            (b.fillArgb ushr 24)!=255||(b.inkArgb ushr 24)!=255||PlayerControlTones.contrast(b.inkArgb,b.fillArgb)<4.5)return null
        return PrimaryBlockObservation(b,rect)
    }

    private data class Observation(val button: IntRect, val sample: PlayerLensDeviceSnapshot?, val coverReady: Boolean,val coverUnavailable:Boolean, val localScrim:Boolean,val ordinaryScrim:Boolean,
        val screenOffsetX: Int, val screenOffsetY: Int, val coverFallbackRequested: Boolean,
        val block:PrimaryBlockObservation?=null)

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
                nodes.any { it.config.getOrNull(PlayerCoverFallbackRequestedKey) == true },
                primaryBlock(activity,hit,rect))
        }
        return null
    }

    private fun await(scenario: ActivityScenario<AudioResourceManagementActivity>, tag: String, label: String,
        deadline: Long = SystemClock.uptimeMillis() + 15_000,
        predicate: (Observation) -> Boolean): Observation {
        var observation: Observation? = null
        while (SystemClock.uptimeMillis() < deadline) {
            scenario.onActivity { observation = observe(it, tag) }
            observation?.takeIf(predicate)?.let { return it }
            SystemClock.sleep(80)
        }
        throw AssertionError("Actual player did not reach $label: $observation")
    }

    private fun snapshot(scenario: ActivityScenario<AudioResourceManagementActivity>, name: String,
        save: Boolean = true, receiptTag: String? = null,
        receipt: ((Observation?,Observation?) -> Unit)? = null): Bitmap {
        lateinit var window: Window
        lateinit var copyActivity: AudioResourceManagementActivity
        var copyBefore: Observation? = null
        var copyAfter: Observation? = null
        lateinit var decor: View
        lateinit var observer: android.view.ViewTreeObserver
        var width = 0; var height = 0
        val frame = CountDownLatch(1)
        val commitAt = AtomicLong(-1L)
        val commitCallback = Runnable {
            commitAt.set(SystemClock.uptimeMillis())
            frame.countDown()
        }
        val mainHandler = Handler(Looper.getMainLooper())
        // IdleSync does not establish a RenderThread buffer submission. Ask
        // the actual same window for one fresh hardware frame and observe its
        // commit before requesting compositor pixels; no fixed sleep or replay.
        instrumentation.waitForIdleSync()
        var requestedAt = -1L
        scenario.onActivity {
            window = it.window
            decor = window.decorView
            assertTrue("Actual attached hardware window required", decor.isAttachedToWindow && decor.isHardwareAccelerated)
            width = decor.width; height = decor.height
            assertTrue(width > 0 && height > 0)
            observer = decor.viewTreeObserver
            assertTrue("Actual frame observer is alive", observer.isAlive)
            requestedAt = SystemClock.uptimeMillis()
            observer.registerFrameCommitCallback(commitCallback)
            decor.invalidate()
        }
        try {
            val committed = frame.await(3, TimeUnit.SECONDS)
            android.util.Log.i("LegadoPlayerOptics","snapshot=$name frameRequested=$requestedAt " +
                "frameCommitted=${commitAt.get()} observed=${SystemClock.uptimeMillis()} size=${width}x$height")
            assertTrue("Actual hardware frame commit prerequisite: $name",committed)
        } finally {
            // One-shot callback is removed by the platform when delivered.
            // If it timed out, unregister from that same observer on Main;
            // no duplicate registration, polling or second capture.
            mainHandler.post {
                if (observer.isAlive) observer.unregisterFrameCommitCallback(commitCallback)
            }
        }
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val done = CountDownLatch(1)
        val result = AtomicInteger(-1)
        val copyAt = AtomicLong(-1L)
        var startedAt = -1L
        var requested = false
        var success = false
        try {
            scenario.onActivity {
                assertSame("Frame and copy must share the exact Window",window,it.window)
                assertSame("Frame and copy must share the exact decor",decor,window.decorView)
                assertTrue("Committed Window remains attached and hardware accelerated",decor.isAttachedToWindow&&decor.isHardwareAccelerated)
                assertEquals("Window width changed after frame commit",width,decor.width)
                assertEquals("Window height changed after frame commit",height,decor.height)
                copyActivity=it
                if(receiptTag!=null)copyBefore=observe(it,receiptTag)
            }
            // Keep the original instrumentation-thread copy request (the
            // legacy PixelCopy call may block in the native copy before it
            // posts its listener). Never commandeer the UI thread for it.
            startedAt=SystemClock.uptimeMillis()
            requested=true
            PixelCopy.request(window, bitmap, { status ->
                result.set(status)
                copyAt.set(SystemClock.uptimeMillis())
                try {
                    if(status==PixelCopy.SUCCESS&&receiptTag!=null)
                        copyAfter=runCatching{observe(copyActivity,receiptTag)}.getOrNull()
                }finally{done.countDown()}
            }, mainHandler)
            // Preserve the original 8s PixelCopy callback deadline; an actual
            // native ERROR_TIMEOUT (2) is still a hard failure, not retried.
            val completed = done.await(8, TimeUnit.SECONDS)
            android.util.Log.i("LegadoPlayerOptics","snapshot=$name copyStarted=$startedAt " +
                "copyCompleted=${copyAt.get()} observed=${SystemClock.uptimeMillis()} " +
                "result=${result.get()} frameCommitted=${commitAt.get()}")
            assertTrue("Actual PixelCopy deadline: $name",completed)
            assertEquals("Actual PixelCopy result: $name",PixelCopy.SUCCESS,result.get())
            receipt?.invoke(copyBefore,copyAfter)
            if(save)saveSnapshot(name,bitmap)
            success=true
            return bitmap
        } finally {
            // Do not recycle an in-flight destination on callback timeout.
            // Completed failed requests (and requests never issued) can release
            // their own bitmap immediately; no failed image is published.
            if (!success && (!requested || done.count == 0L)) bitmap.recycle()
        }
    }

    private fun saveSnapshot(name:String,bitmap:Bitmap) {
        File(out,"$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
    }

    /** Actual visible colored ring, excludes the centered play/pause glyph. */
    private fun provePrimaryBlockPixels(bitmap:Bitmap,rect:IntRect,fill:Int) {
        assertTrue(rect.left>=0&&rect.top>=0&&rect.right<=bitmap.width&&rect.bottom<=bitmap.height)
        var pixels=0;var matching=0
        for(y in rect.top until rect.bottom)for(x in rect.left until rect.right){
            val nx=(x+.5f-(rect.left+rect.right)/2f)/rect.width
            val ny=(y+.5f-(rect.top+rect.bottom)/2f)/rect.height
            val r2=nx*nx+ny*ny
            if(r2<.30f*.30f||r2>.40f*.40f)continue
            pixels++
            val actual=bitmap.getPixel(x,y)
            val delta=maxOf(abs(AndroidColor.red(actual)-AndroidColor.red(fill)),
                abs(AndroidColor.green(actual)-AndroidColor.green(fill)),
                abs(AndroidColor.blue(actual)-AndroidColor.blue(fill)))
            if(delta<=3)matching++
        }
        assertTrue("Actual native primary colored ring must be present: "+matching+"/"+pixels,
            pixels>=100&&matching*100L>=pixels*90L)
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
            val control="${if(name.startsWith("tts-")) "OFFSET_NEUTRAL_CONTROL" else "CENTERED_CONTROL"} chromaticPixels=$fringe originalPositiveThreshold=${maxOf(2,roi/1000)} positiveGate=NOT_APPLICABLE"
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
            if(illustrated || name.startsWith("tts-"))assertTrue(
                "Actual positive-test cover must have off-axis optical-edge overlap",strong>=24&&quadrants.size>=2)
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
        val oldPlayerSurfaces=playerSurfacePrefs(prefs)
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
                    // The TTS neutral centered split is a physical null: its
                    // sampled angular ROI had zero source-gradient overlap.
                    // Keep a simple neutral half-plane, but offset/slant its
                    // boundary to excite real off-axis edges (not a shader
                    // fixture or repeated pixel grid). Audio keeps its prior control.
                    if(reader) {
                        val edge=Path().apply {
                            moveTo(0f,0f);lineTo(330f,0f);lineTo(440f,1200f)
                            lineTo(0f,1200f);close()
                        }
                        c.drawPath(edge,paint)
                    } else c.drawRect(0f,0f,400f,1200f,paint)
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
                    seedArgb = if(reader)0xffa92525.toInt() else 0xff808080.toInt(),
                    paletteStyle = if(reader)"TONAL_SPOT" else "NEUTRAL", glass = true, uiFontScale = 10))
                UiDesignPreferences.writeGlassBlur(app, UiGlassBlurStrength.HIGH)
                if(reader) resetPlayerSurfaces()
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
                    if(reader) {
                        // The reader's former local chromatic/pressure lens was
                        // deliberately replaced by an opaque theme primary. Keep
                        // actual dock hardware/source proof and native callbacks.
                        // The audio-only branch below retains its original lens
                        // and long-press acceptance, without reinterpretation.
                        data class RouteBlock(val primary:PrimaryBlockObservation,val occluders:List<PrimaryBlockOccluder>,
                            val owner:String,val regions:List<PlayerBackdropRegionReceipt>)
                        fun routeBlock(want:String,glass:Boolean):RouteBlock {
                            val deadline=SystemClock.uptimeMillis()+15_000
                            var last:RouteBlock?=null
                            while(SystemClock.uptimeMillis()<deadline){
                                last=null
                                scenario.onActivity{activity->
                                    for(root in roots(activity.window.decorView)){
                                        val nodes=root.semanticsOwner.getAllSemanticsNodes(false)
                                        val dock=nodes.singleOrNull{it.config.getOrNull(SemanticsProperties.TestTag)=="player-control-dock"}?:continue
                                        val node=nodes.singleOrNull{it.config.getOrNull(SemanticsProperties.TestTag)==tag}?:continue
                                        if(node.id!=dock.id&&!generateSequence(node.parent){it.parent}.any{it.id==dock.id})continue
                                        val win=IntArray(2);root.view.getLocationInWindow(win)
                                        fun rect(n:SemanticsNode):IntRect{
                                            val r=n.boundsInRoot
                                            return IntRect(win[0]+r.left.roundToInt(),win[1]+r.top.roundToInt(),
                                                win[0]+r.right.roundToInt(),win[1]+r.bottom.roundToInt())
                                        }
                                        val block=primaryBlock(activity,node,rect(node))?:continue
                                        val overlays=primaryBlockOccluders(nodes,::rect)?:continue
                                        val owner=nodes.mapNotNull{it.config.getOrNull(PlayerBackdropOwnerKey)}.singleOrNull()?:continue
                                        val regions=nodes.firstNotNullOfOrNull{it.config.getOrNull(PlayerBackdropRegionsKey)?.invoke()}.orEmpty()
                                        last=RouteBlock(block,overlays,owner,regions)
                                        break
                                    }
                                }
                                val current=last
                                val regionCount=if(want=="DOCK")1 else 2
                                val valid=current!=null&&current.owner==want&&(if(glass)current.regions.size==regionCount&&
                                    current.regions.all{it.currentStatic&&it.captureCount>0&&it.recordedPixels>0&&
                                        it.recordedPixels.toLong()+it.featherReservedPixels<=it.budgetPixels}
                                    else current.regions.isEmpty())
                                if(valid&&current!=null&&when(want){
                                    "DOCK"->current.occluders.isEmpty()
                                    "SHEET"->current.occluders.any{it.tag=="player-catalog-viewport"}
                                    "MODAL"->current.occluders.any{it.tag=="speed-popup-frame"}
                                    else->false
                                })return current
                                SystemClock.sleep(80)
                            }
                            throw AssertionError("Actual primary block route not ready: "+want)
                        }
                        fun tapTag(target:String){
                            val hit=await(scenario,target,"real native popup target"){true}
                            val down=SystemClock.uptimeMillis()
                            pointer(hit,down,MotionEvent.ACTION_DOWN)
                            pointer(hit,down,MotionEvent.ACTION_UP)
                        }
                        fun intersects(a:IntRect,b:IntRect)=a.left<b.right&&a.right>b.left&&a.top<b.bottom&&a.bottom>b.top
                        fun captureBlock(label:String,state:RouteBlock,baseline:PlayerPrimaryBlockSnapshot,baselineRect:IntRect?=null){
                            assertEquals("Reader's actual block palette must remain unchanged",baseline,state.primary.value)
                            baselineRect?.let{assertEquals("Popup must preserve exact native primary bounds",it,state.primary.rect)}
                            val bitmap=snapshot(scenario,"$name-$label")
                            try{
                                val after=routeBlock(state.owner,state.regions.isNotEmpty())
                                assertEquals("Primary block unchanged across actual frame copy",state.primary,after.primary)
                                assertEquals("Actual occluders unchanged across frame copy",state.occluders,after.occluders)
                                val rect=state.primary.rect
                                // A physically occluded control is not an
                                // optical failure or a visible color proof.
                                val visible=!state.occluders.any{intersects(it.rect,rect)}
                                if(visible) provePrimaryBlockPixels(bitmap,rect,baseline.fillArgb)
                                val receipt=org.json.JSONObject().put("primaryBlock",state.primary.json())
                                    .put("primaryBlockOccluders",primaryBlockOccludersJson(state.occluders))
                                File(out,"$name-metrics.txt").appendText(
                                    "primaryBlockRoute=$label owner="+state.owner+" visiblePixelProof="+visible+" "+receipt+"\n")
                            }finally{bitmap.recycle()}
                        }
                        val startBlock=await(scenario,tag,"actual native primary and real local cover"){
                            it.coverReady&&!it.coverFallbackRequested&&it.localScrim&&!it.ordinaryScrim&&it.sample==null&&it.block!=null
                        }
                        val initial=routeBlock("DOCK",true)
                        val stablePalette=initial.primary.value
                        captureBlock("primary-colored",initial,stablePalette)
                        tapTag("player-feature-chapter")
                        captureBlock("primary-sheet-open",routeBlock("SHEET",true),stablePalette,initial.primary.rect)
                        tapTag("player-feature-chapter")
                        captureBlock("primary-sheet-close",routeBlock("DOCK",true),stablePalette,initial.primary.rect)
                        tapTag("player-speed-global")
                        captureBlock("primary-modal-open",routeBlock("MODAL",true),stablePalette,initial.primary.rect)
                        tapTag("speed-popup-close")
                        captureBlock("primary-modal-close",routeBlock("DOCK",true),stablePalette,initial.primary.rect)
                        assertEquals("Popup actions cannot trigger playback",0,play.get())
                        val target=await(scenario,tag,"actual primary after popup close"){it.sample==null&&it.block?.value==stablePalette}
                        val d=SystemClock.uptimeMillis()
                        pointer(target,d,MotionEvent.ACTION_DOWN)
                        pointer(target,d,MotionEvent.ACTION_CANCEL)
                        instrumentation.waitForIdleSync()
                        assertEquals("Cancelled pointer cannot play",0,play.get())
                        tapTag(tag)
                        instrumentation.waitForIdleSync()
                        assertEquals("One native primary action",1,play.get())
                        assertEquals(0,stop.get())
                        scenario.onActivity{UiDesignPreferences.writeGlassBlur(app,UiGlassBlurStrength.OFF)}
                        await(scenario,tag,"OFF keeps opaque primary and ordinary source"){
                            it.sample==null&&it.block?.value==stablePalette&&it.ordinaryScrim&&!it.localScrim
                        }
                        captureBlock("glass-off",routeBlock("DOCK",false),stablePalette)
                        scenario.onActivity{AppConfig.isEInkMode=true;UiDesignPreferences.writeGlassBlur(app,UiGlassBlurStrength.HIGH)}
                        await(scenario,tag,"eInk keeps opaque primary and no lens"){
                            it.sample==null&&it.block?.value==stablePalette&&it.ordinaryScrim&&!it.localScrim
                        }
                        captureBlock("eink",routeBlock("DOCK",false),stablePalette)
                        assertTrue(startBlock.block!=null)
                        File(out,"$name-metrics.txt").appendText("READER_PRIMARY_COLORED_BLOCK_NATIVE_CALLBACKS_PASS\n")
                        return@use
                    }
                    await(scenario, tag, "real cover, measured local source and initial raw sample") {
                        it.coverReady && !it.coverFallbackRequested && it.localScrim && !it.ordinaryScrim && it.sample?.sampleAvailable == true
                    }
                    // The reader's source can legitimately advance while a
                    // native frame is queued; establish an actual stationary
                    // copy/toggle transaction instead of counting work after
                    // PNG compression/preflight as part of the neutral frame.
                    fun stableBefore(deadline:Long):Observation {
                        var stableSource: Pair<Int,String>? = null
                        var stableSince = 0L
                        return await(scenario, tag, "stable source and actual chromatic-off sample",deadline) {
                            val sample=it.sample
                            val ready=it.coverReady&&sample?.let{d->d.sampleAvailable&&d.actualChromatic==false}==true
                            if(!reader)ready else {
                                val signature=sample?.takeIf{ready&&it.sourceCurrentStatic}
                                    ?.let{d->d.canonicalCaptures to d.sourceCaptureState}
                                val now=SystemClock.uptimeMillis()
                                if(signature==null||signature!=stableSource) {
                                    stableSource=signature
                                    stableSince=now
                                    false
                                } else now-stableSince>=1000L
                            }
                        }
                    }
                    fun revision(o:Observation):Int=checkNotNull(
                        Regex("source=(\\d+)").find(checkNotNull(o.sample).sourceCaptureState)
                    ).groupValues[1].toInt()
                    fun sameSource(reference:Observation,actual:Observation):Boolean {
                        val first=checkNotNull(reference.sample);val next=checkNotNull(actual.sample)
                        return actual.coverReady&&next.sampleAvailable&&next.sourceCurrentStatic&&
                            first.canonicalCaptures==next.canonicalCaptures&&
                            first.sourceCaptureState==next.sourceCaptureState&&
                            rawRect(actual)==rawRect(reference)
                    }
                    data class ReaderNeutral(val before:Observation,val request:Observation,
                        val copied:Observation,val preToggle:Observation,val frame:Bitmap)
                    fun acquireReaderNeutral():ReaderNeutral {
                        val deadline=SystemClock.uptimeMillis()+15_000
                        var rejected=0
                        while(SystemClock.uptimeMillis()<deadline) {
                            val first=stableBefore(deadline)
                            assertTrue(first.localScrim&&!first.ordinaryScrim)
                            var request:Observation?=null
                            var copied:Observation?=null
                            val frame=snapshot(scenario,"$name-chromatic-off",save=false,receiptTag=tag) {a,b->
                                request=a;copied=b
                            }
                            var accepted=false
                            try {
                                val pre=checkNotNull(request){"Missing actual neutral copy request receipt"}
                                val post=checkNotNull(copied){"Missing actual neutral PixelCopy callback receipt"}
                                var toggle:Observation?=null
                                scenario.onActivity { activity->
                                    toggle=observe(activity,tag)
                                    val current=checkNotNull(toggle){"Missing actual pre-toggle receipt"}
                                    val observations=listOf(pre,post,current)
                                    assertTrue("Neutral transaction uses the exact mounted control",
                                        observations.all { o->o.coverReady&&rawRect(o)==rawRect(first)&&
                                            o.sample?.actualChromatic==false })
                                    if(observations.all{sameSource(first,it)}) {
                                        assertTrue("Neutral copy transaction must close within original 15s",
                                            SystemClock.uptimeMillis()<=deadline)
                                        PlayerLensDeviceProbe.setChromatic(true)
                                        accepted=true
                                    }
                                }
                                if(accepted) return ReaderNeutral(first,pre,post,checkNotNull(toggle),frame)
                                val last=checkNotNull(toggle)
                                // Only an observed monotonic real source revision
                                // BEFORE the chromatic toggle invalidates a baseline.
                                // No PixelCopy error or A/B effect failure is retried.
                                val revs=listOf(first,pre,post,last).map(::revision)
                                val counts=listOf(first,pre,post,last).map{checkNotNull(it.sample).canonicalCaptures}
                                assertTrue("Invalid neutral receipt must be a known real upstream source revision, not an optical failure",
                                    revs.zipWithNext().all{(x,y)->y>=x}&&revs.last()>revs.first()&&
                                        counts.zipWithNext().all{(x,y)->y>=x})
                                rejected++
                                File(out,"$name-metrics.txt").appendText(
                                    "rejected-neutral-source-precondition attempt=$rejected revisions=$revs captures=$counts beforeAnyToggle=true\n")
                            }finally{if(!accepted)frame.recycle()}
                        }
                        throw AssertionError("Actual neutral source never stationary through PixelCopy and pre-toggle within original 15s; rejected=$rejected")
                    }
                    if(!reader)SystemClock.sleep(250)
                    val readerBaseline=if(reader)acquireReaderNeutral() else null
                    val before=readerBaseline?.before ?: stableBefore(SystemClock.uptimeMillis()+15_000)
                    val rect=rawRect(before)
                    assertTrue(before.localScrim&&!before.ordinaryScrim)
                    fun verifyColors()=scenario.onActivity { activity ->
                        val baseColors=playerColorsForPalette(ReaderSheetStyle.resolve(activity))
                        val opacity=if(reader)UiDesignPreferences.readGlassSurface(app,UiGlassSurface.PLAYER_DOCK).opacityPercent else null
                        val colors=if(opacity!=null)playerRealGlassControlColors(baseColors,opacity) else baseColors
                        val bounds=if(reader) listOf(Color.Black,Color.White) else playerAtmosphereSourceBounds(colors,exposedDock=true)
                        val tint=safeBackdropTint(colors.panelStrong,listOf(colors.primaryText,colors.secondaryText),
                            .44f,listOf(colors.accent),bounds,opacity)
                        assertNotNull("Actual local source requires readable optical material",tint)
                        val sample=checkNotNull(before.sample)
                        val material=Color(sample.materialFillArgb)
                        val ink=Color(sample.materialInkArgb)
                        val localTint=checkNotNull(safeBackdropTint(material,emptyList(),if(engine==UiDesignEngine.MIUIX).25f else .35f,
                            listOf(ink),bounds,opacity))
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
                                listOf(Color(sample.ordinaryInkArgb)),bounds,opacity)
                            assertTrue("Same-polarity real material must not require more tint than inverse native fill",
                                ordinaryTint==null||localTint.alpha<=ordinaryTint.alpha)
                        }else assertEquals(sample.ordinaryFillArgb,sample.materialFillArgb)
                        val msg="realDockTintAlpha=${tint!!.alpha} realLocalTintAlpha=${localTint.alpha} sourceBounds=${bounds.map{it.toArgb().toUInt().toString(16)}} localFill=${sample.materialFillArgb.toUInt().toString(16)} localInk=${sample.materialInkArgb.toUInt().toString(16)}"
                        File(out,"$name-metrics.txt").appendText("$msg\n")
                    }
                    if(!reader) {
                        verifyColors()
                        android.util.Log.i("LegadoPlayerOptics","$name neutral ready $before")
                        println("PLAYER-RAW-OPTICS $name neutral ready $before")
                        System.out.flush()
                    }
                    val off = readerBaseline?.frame ?: snapshot(scenario, "$name-chromatic-off")
                    try {
                        if(!reader)coverGradientPreflight(cover,off.width,off.height,rect,illustrated,name)
                        val offObserved = readerBaseline?.copied ?: await(scenario, tag, "unchanged actual neutral shader baseline") {
                            it.coverReady && it.sample?.let { sample -> sample.sampleAvailable && sample.actualChromatic == false } == true
                        }
                        // Persist both actual producer receipts BEFORE any baseline assertion.
                        // sourceCaptureState already reports the real source/captured revisions,
                        // current plan and deferred/cause flags; do not trigger another draw.
                        val neutralReceipt="neutral-baseline-before=$before\nneutral-baseline-after-copy=$offObserved"
                        if(!reader){
                            File(out,"$name-metrics.txt").appendText("$neutralReceipt\n")
                            android.util.Log.i("LegadoPlayerOptics","$name $neutralReceipt")
                        }
                        assertEquals(false,offObserved.sample!!.actualChromatic)
                        assertEquals(rect, rawRect(offObserved))
                        assertEquals(before.sample!!.canonicalCaptures, offObserved.sample!!.canonicalCaptures)
                        if(!reader)scenario.onActivity { PlayerLensDeviceProbe.setChromatic(true) }
                        val ready = await(scenario, tag, "real new local optical draw") {
                            it.sample?.let { d -> d.sampleAvailable && d.actualChromatic == true && d.localDraws > checkNotNull(offObserved.sample).localDraws } == true
                        }
                        var onRequest:Observation?=null
                        var onCopied:Observation?=null
                        val on = if(reader)snapshot(scenario,"$name-chromatic-on",save=false,receiptTag=tag){a,b->
                            onRequest=a;onCopied=b
                        } else snapshot(scenario,"$name-chromatic-on")
                        try {
                            val after = if(reader)checkNotNull(onCopied){"Missing actual chromatic PixelCopy callback receipt"}
                            else await(scenario, tag, "actual chromatic-on sample after PixelCopy") {
                                it.sample?.let { sample -> sample.sampleAvailable && sample.actualChromatic == true } == true
                            }
                            assertEquals(true,after.sample!!.actualChromatic)
                            if(reader) {
                                val request=checkNotNull(onRequest){"Missing actual chromatic copy request receipt"}
                                // Native copy has completed, so these writes cannot
                                // affect the observed source receipts. Retain both
                                // originals even for a genuine failed A/B.
                                saveSnapshot("$name-chromatic-off",off)
                                saveSnapshot("$name-chromatic-on",on)
                                val neutral=checkNotNull(readerBaseline)
                                val transactionReceipt="$neutralReceipt\nneutral-copy-request=${neutral.request}\n"+
                                    "neutral-pre-toggle=${neutral.preToggle}\nchromatic-transaction-ready=$ready\n"+
                                    "chromatic-copy-request=$request\nchromatic-copy-callback=$after\n"
                                File(out,"$name-metrics.txt").appendText(transactionReceipt)
                                android.util.Log.i("LegadoPlayerOptics","$name $transactionReceipt")
                                assertTrue("The one chromatic A/B pair retains the exact neutral source at request and callback",
                                    listOf(ready,request,after).all{sameSource(before,it)&&it.sample?.actualChromatic==true})
                                coverGradientPreflight(cover,off.width,off.height,rect,illustrated,name)
                                verifyColors()
                            }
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
                            // Re-read actual ordinary target after the preceding outside drag.
                            // Measure delivered events at the real window, without consuming or
                            // substituting them; the native gesture detector remains unchanged.
                            data class TouchReceipt(val action:Int,val eventTime:Long,val downTime:Long,
                                val dispatchAt:Long,val dispatchReturnedAt:Long,
                                val x:Float,val y:Float,val handled:Boolean)
                            val receipts=mutableListOf<TouchReceipt>()
                            lateinit var heldTarget:Observation
                            lateinit var originalCallback:Window.Callback
                            lateinit var observedCallback:Window.Callback
                            scenario.onActivity { activity ->
                                heldTarget=checkNotNull(observe(activity,tag))
                                assertEquals("Ordinary target did not move after cancelled drag",eink.button,heldTarget.button)
                                assertTrue(heldTarget.sample==null&&heldTarget.ordinaryScrim&&!heldTarget.localScrim)
                                originalCallback=checkNotNull(activity.window.callback)
                                observedCallback=object : Window.Callback by originalCallback {
                                    override fun dispatchTouchEvent(event:MotionEvent):Boolean {
                                        val at=SystemClock.uptimeMillis()
                                        val action=event.actionMasked;val time=event.eventTime;val start=event.downTime
                                        val x=event.x;val y=event.y
                                        val handled=originalCallback.dispatchTouchEvent(event)
                                        receipts+=TouchReceipt(action,time,start,at,SystemClock.uptimeMillis(),x,y,handled)
                                        return handled
                                    }
                                }
                                activity.window.callback=observedCallback
                            }
                            val d=SystemClock.uptimeMillis()
                            val dx=nativeSlop*.25f
                            var downSent=false
                            var release=false
                            try{
                                assertTrue("Intentional movement is nonzero and below native slop",dx>0f&&dx<nativeSlop)
                                downSent=true
                                pointer(heldTarget,d,MotionEvent.ACTION_DOWN)
                                val moved=pointer(heldTarget,d,MotionEvent.ACTION_MOVE,dx,0f)
                                val returned=SystemClock.uptimeMillis()
                                assertTrue("Within-slop motion precedes native long-press deadline",moved-d in 0 until longTimeout)
                                SystemClock.sleep(longTimeout+100L)
                                val observationDeadline=SystemClock.uptimeMillis()
                                val initialStop=stop.get()
                                val initialStoppedAt=stoppedAt.get()
                                // Thread state is a point observation, not proof of the cause of a delay.
                                // No frame callback, additional frame or Main barrier is inserted here.
                                val mainStateAtObservation=android.os.Looper.getMainLooper().thread.state
                                // Sample Main only after the original observation missed its deadline.
                                // This is diagnostic-only; neither timestamp nor acceptance is recalculated.
                                val mainStackAfterMiss=if(initialStop!=oldStop+1 ||
                                    initialStoppedAt !in (d+longTimeout)..observationDeadline) {
                                    runCatching { android.os.Looper.getMainLooper().thread.stackTrace
                                        .take(24).joinToString(" | ") }.getOrDefault("unavailable")
                                } else "not sampled (on time)"
                                // No extended hold or polling for a passing count: synchronize
                                // the original observation with the real Main queue, then require
                                // the callback timestamp to have met the original deadline.
                                var mainAt=0L
                                var heldStop=0;var heldPlay=0;var actualStopAt=-1L
                                var delivered=emptyList<TouchReceipt>()
                                scenario.onActivity {
                                    mainAt=SystemClock.uptimeMillis()
                                    heldStop=stop.get();heldPlay=play.get();actualStopAt=stoppedAt.get()
                                    delivered=receipts.toList()
                                }
                                val message="within-slop down=$d move=$moved returned=$returned " +
                                    "dx=$dx slop=$nativeSlop timeout=$longTimeout observed=$observationDeadline " +
                                    "mainAt=$mainAt mainBarrierDelay=${mainAt-observationDeadline} " +
                                    "mainStateAtObservation=$mainStateAtObservation stoppedAt=$actualStopAt " +
                                    "initialStop=$initialStop initialStoppedAt=$initialStoppedAt " +
                                    "mainStackAfterMiss=$mainStackAfterMiss " +
                                    "stopCount=$heldStop receipts=$delivered"
                                File(out,"$name-metrics.txt").appendText("$message\n")
                                android.util.Log.i("LegadoPlayerOptics","$name $message")
                                val actualDown=checkNotNull(delivered.firstOrNull{it.action==MotionEvent.ACTION_DOWN}) {
                                    "Real window receives fresh DOWN" }
                                val actualMove=checkNotNull(delivered.firstOrNull{it.action==MotionEvent.ACTION_MOVE}) {
                                    "Real window receives within-slop MOVE" }
                                assertTrue("Real DOWN was handled by the existing window",actualDown.handled)
                                assertEquals(d,actualDown.downTime)
                                assertEquals(d,actualMove.downTime)
                                val actualTravel=sqrt((actualMove.x-actualDown.x)*(actualMove.x-actualDown.x)+
                                    (actualMove.y-actualDown.y)*(actualMove.y-actualDown.y))
                                assertTrue("Real delivered movement is nonzero and within native slop: $actualTravel",
                                    actualTravel>0f&&actualTravel<nativeSlop)
                                assertEquals("Within-slop intentional long press stops once",oldStop+1,heldStop)
                                assertTrue("Actual long stop occurred by original held observation (not after Main barrier)",
                                    actualStopAt in (d+longTimeout)..observationDeadline)
                                assertEquals(oldPlay,heldPlay)
                                release=true
                            }finally{
                                try {
                                    if(downSent)pointer(heldTarget,d,
                                        if(release)MotionEvent.ACTION_UP else MotionEvent.ACTION_CANCEL,dx,0f)
                                }finally {
                                    var finalMessage=""
                                    scenario.onActivity { activity ->
                                        finalMessage="within-slop-final released=$release stopCount=${stop.get()} " +
                                            "playCount=${play.get()} stoppedAt=${stoppedAt.get()} receipts=$receipts"
                                        if(activity.window.callback===observedCallback)activity.window.callback=originalCallback
                                    }
                                    File(out,"$name-metrics.txt").appendText("$finalMessage\n")
                                    android.util.Log.i("LegadoPlayerOptics","$name $finalMessage")
                                }
                            }
                            instrumentation.waitForIdleSync()
                            assertEquals(oldPlay,play.get());assertEquals(oldStop+1,stop.get())
                        }
                        if(opticalFailures.isNotEmpty()){
                            val failure=opticalFailures.first()
                            opticalFailures.drop(1).forEach(failure::addSuppressed)
                            throw failure
                        }
                    } finally {
                        // A failed actual ON capture is not retried; preserve
                        // the successfully copied neutral frame for diagnosis.
                        try {
                            if(reader&&!File(out,"$name-chromatic-off.png").isFile)
                                saveSnapshot("$name-chromatic-off",off)
                        }finally{off.recycle()}
                    }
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
                if(reader)restorePlayerSurfacePrefs(prefs,oldPlayerSurfaces)
            }
            cover.delete()
        }
    }
}
