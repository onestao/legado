package io.legado.app.ui.book.read

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.ui.book.read.config.ReaderSheetStyle
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.testing.captureVerifiedNativeView
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx
import java.time.Duration
import kotlin.math.abs

/** Actual shared body/strip layout with one synthetic real body and real touch input.
 * Software canvas proves draw order and extent only, not optical glass. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],application=Application::class,manifest=Config.NONE,qualifiers="w360dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativePlayerDockUnderlapTest {
    @Test fun materialLightRealStripGeometryGradientAndTouch() = exercise(UiDesignEngine.MATERIAL_EXPRESSIVE,false)
    @Test fun miuixDarkRealStripGeometryGradientAndTouch() = exercise(UiDesignEngine.MIUIX,true)

    @Test fun underlapPolicyAndAccessibleClearViewportBoundaries() {
        assertEquals(18.dp, playerDockUnderlapHeight(false,false,false,true))
        assertEquals(208.dp, playerGlassBodyUnderlap(208.dp,false))
        assertEquals(0.dp, playerGlassBodyUnderlap(208.dp,true))
        assertEquals(0.dp, playerGlassBodyUnderlap(0.dp,false))
        assertEquals(0.dp, playerDockUnderlapHeight(true,false,false,true))
        assertEquals(0.dp, playerDockUnderlapHeight(false,true,false,true))
        assertEquals(0.dp, playerDockUnderlapHeight(false,false,true,true))
        assertEquals(0.dp, playerDockUnderlapHeight(false,false,false,false))
        assertFalse(playerCueHiddenByDock(175,200,24))
        assertTrue(playerCueHiddenByDock(176,200,24))
        assertFalse(playerCueHiddenByDock(200,200,0))
        assertEquals(.56f, playerDockUnderlapStops.first().second,0f)
        assertEquals(1f, playerDockUnderlapStops.last().second,0f)
        assertTrue(playerDockUnderlapStops.zipWithNext().all { (a,b) -> a.first<b.first && a.second<b.second })
        assertEquals(800_000,playerDockMaskBudget(1_600_000))
        assertEquals(300_000,playerDockMaskBudget(600_000))
        assertTrue(playerDockMaskFits(1000,700,800_000))
        assertFalse(playerDockMaskFits(1000,900,800_000))
        assertFalse(playerDockMaskFits(Int.MAX_VALUE,Int.MAX_VALUE,900_000))
        // At mdpi 1080x48 and high-density 1440x63 the full band charge
        // fits even two LOW consumers. A smaller budget admits only the
        // maximal whole-row band within the original cap; an impossible
        // single row falls back to live blur without the optional feather.
        val policy = io.legado.app.ui.widget.compose.LegadoBackdropPolicy
        assertEquals(51_840,policy.leadingFeatherPixels(1080,595,48,400_000))
        assertEquals(90_720,policy.leadingFeatherPixels(1440,750,63,400_000))
        // 75,000 pixel ceiling: exactly 52 rows fit (53 would exceed it).
        assertEquals(74_880,policy.leadingFeatherPixels(1440,750,63,300_000))
        assertEquals(0,policy.leadingFeatherPixels(1440,750,63,5_759))
        assertEquals(0,policy.leadingFeatherPixels(Int.MAX_VALUE,Int.MAX_VALUE,Int.MAX_VALUE,1_600_000))
        assertEquals(0,policy.leadingFeatherPixels(1080,595,0,400_000))
    }

    private fun exercise(engine: UiDesignEngine, dark: Boolean) {
        assumeTrue(System.getProperty("native.qa.resources.enabled")=="true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val controller=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity=controller.get()
        val old=UiDesignPreferences.read(activity)
        val oldTheme=AppConfig.themeMode
        val host=ComposeView(activity)
        val bitmap=Bitmap.createBitmap(360,720,Bitmap.Config.ARGB_8888)
        val enabled=mutableStateOf(false)
        val sourceColor=if(dark) Color(0xffeb9143) else Color(0xff7630b6)
        val panelColor: Color
        val surrounding = if(dark) Color(0xff263143) else Color(0xffd2e4e7)
        var bodyTouches=0
        var controlTouches=0
        try {
            AppConfig.themeMode=if(dark)"2" else "1"
            UiDesignPreferences.write(activity,old.copy(engine=engine,glass=false))
            val colors=playerColorsForPalette(ReaderSheetStyle.resolve(activity))
            panelColor=colors.panelStrong.copy(alpha=1f)
            val continuity=playerDockContinuityColor(colors,true)
            val safeTint=io.legado.app.ui.widget.compose.safeBackdropTint(panelColor,
                listOf(colors.primaryText,colors.secondaryText),.44f,listOf(colors.accent),
                playerAtmosphereSourceBounds(colors,exposedDock=true))
            if(safeTint!=null) {
                listOf(colors.primaryText,colors.secondaryText).forEach {
                    assertTrue("Static continuity keeps actual text contrast",
                        PlayerControlTones.contrast(it.compositeOver(continuity).toArgb(),continuity.toArgb())>=4.49)
                }
                assertTrue("Static continuity keeps actual control contrast",
                    PlayerControlTones.contrast(colors.accent.compositeOver(continuity).toArgb(),continuity.toArgb())>=2.99)
            }
            activity.setContentView(host)
            host.setContent { LegadoComposeTheme {
                val strip=if(enabled.value)18.dp else 0.dp
                Column(Modifier.fillMaxSize().background(surrounding)) {
                    Box(Modifier.fillMaxWidth().weight(1f).playerDockUnderlapBody(strip,24.dp)) {
                        Box(Modifier.fillMaxSize().background(sourceColor).testTag("underlap-real-body")
                            .clickable { bodyTouches++ })
                    }
                    Box(Modifier.fillMaxWidth().height(80.dp).testTag("underlap-real-dock"),
                        contentAlignment=Alignment.Center) {
                        Box(Modifier.matchParentSize().playerDockMaterialUnderlap(strip,900_000)
                            .background(panelColor,RoundedCornerShape(24.dp)))
                        Box(Modifier.size(48.dp).testTag("underlap-actual-control").clickable { controlTouches++ })
                    }
                }
            }}
            fun findRoot(view: View): ViewRootForTest? {
                if(view is ViewRootForTest)return view
                if(view is ViewGroup)for(i in 0 until view.childCount)findRoot(view.getChildAt(i))?.let{return it}
                return null
            }
            fun nodes()=checkNotNull(findRoot(host)).semanticsOwner.getAllSemanticsNodes(true)
            fun node(tag:String)=checkNotNull(nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag)==tag })
            fun settle() {
                repeat(12) {
                    Snapshot.sendApplyNotifications()
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                    host.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(720,View.MeasureSpec.EXACTLY))
                    host.layout(0,0,360,720)
                }
                bitmap.eraseColor(android.graphics.Color.TRANSPARENT)
                host.draw(Canvas(bitmap))
            }
            fun tap(x:Float,y:Float) {
                val view=checkNotNull(findRoot(host)).view
                val t=SystemClock.uptimeMillis()
                for((action,delta) in listOf(MotionEvent.ACTION_DOWN to 0L,MotionEvent.ACTION_UP to 40L)) {
                    val e=MotionEvent.obtain(t,t+delta,action,x,y,0)
                    try { view.dispatchTouchEvent(e) } finally { e.recycle() }
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                }
                settle()
            }
            settle()
            val originalDock=node("underlap-real-dock").boundsInRoot
            val originalControl=node("underlap-actual-control").boundsInRoot
            assertTrue(originalControl.width>=47f && originalControl.height>=47f)
            assertFalse(nodes().any { it.config.getOrNull(SemanticsProperties.TestTag)=="player-dock-transition-strip" })
            enabled.value=true
            settle()
            val material=node("player-dock-underlap-material")
            val bounds=material.boundsInRoot
            assertEquals(originalDock,node("underlap-real-dock").boundsInRoot)
            assertEquals(originalControl,node("underlap-actual-control").boundsInRoot)
            assertEquals("Fade belongs to actual rounded dock, no exterior rectangle",originalDock,bounds)
            assertNull(material.config.getOrNull(SemanticsActions.OnClick))
            assertFalse(nodes().any { it.config.getOrNull(SemanticsProperties.TestTag)=="player-dock-transition-strip" })
            fun distance(a:Int,b:Int):Int = listOf(16,8,0).sumOf { abs((a shr it and 255)-(b shr it and 255)) }
            val x=bounds.center.x.toInt()
            val upper=bitmap.getPixel(x,bounds.top.toInt()+1)
            val middle=bitmap.getPixel(x,bounds.top.toInt()+8)
            val lower=bitmap.getPixel(x,bounds.top.toInt()+19)
            val end=panelColor.toArgb()
            assertTrue("Real body contribution inside dock at top",distance(upper,end)>5)
            assertTrue("Monotonic real-body fade to panel within dock",distance(upper,end)>distance(middle,end) &&
                distance(middle,end)>distance(lower,end))
            assertTrue("Lower material returns to solid native surface",distance(lower,end)<=3)
            assertTrue("Rounded corner has no rectangular underlap/white band",
                distance(bitmap.getPixel(bounds.left.toInt()+1,bounds.top.toInt()+1),surrounding.toArgb())<=4)
            captureVerifiedNativeView(host,"player-underlap-"+engine.name+"-"+dark)
            tap(bounds.center.x,bounds.top+5)
            assertEquals("Material gap is not a cue or control",0,bodyTouches)
            assertEquals(0,controlTouches)
            tap(originalControl.center.x,originalControl.center.y)
            assertEquals("Actual transport tap unaffected",1,controlTouches)
            tap(bounds.center.x,bounds.top-40)
            assertEquals("Clear body tap unaffected",1,bodyTouches)
        } finally {
            bitmap.recycle()
            UiDesignPreferences.write(activity,old)
            AppConfig.themeMode=oldTheme
            controller.pause().stop().destroy()
        }
    }
}
