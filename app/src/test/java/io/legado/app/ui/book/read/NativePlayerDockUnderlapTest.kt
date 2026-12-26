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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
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
        assertEquals(24.dp, playerDockUnderlapHeight(false,false,false,true))
        assertEquals(0.dp, playerDockUnderlapHeight(true,false,false,true))
        assertEquals(0.dp, playerDockUnderlapHeight(false,true,false,true))
        assertEquals(0.dp, playerDockUnderlapHeight(false,false,true,true))
        assertEquals(0.dp, playerDockUnderlapHeight(false,false,false,false))
        assertFalse(playerCueHiddenByDock(175,200,24))
        assertTrue(playerCueHiddenByDock(176,200,24))
        assertFalse(playerCueHiddenByDock(200,200,0))
        assertEquals(0f, playerDockUnderlapStops.first().second,0f)
        assertEquals(1f, playerDockUnderlapStops.last().second,0f)
        assertTrue(playerDockUnderlapStops.zipWithNext().all { (a,b) -> a.first<b.first && a.second<b.second })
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
        var bodyTouches=0
        var controlTouches=0
        try {
            AppConfig.themeMode=if(dark)"2" else "1"
            UiDesignPreferences.write(activity,old.copy(engine=engine,glass=false))
            panelColor=playerColorsForPalette(ReaderSheetStyle.resolve(activity)).panelStrong.copy(alpha=1f)
            activity.setContentView(host)
            host.setContent { LegadoComposeTheme {
                val strip=if(enabled.value)24.dp else 0.dp
                Column(Modifier.fillMaxSize().background(panelColor)) {
                    Box(Modifier.fillMaxWidth().weight(1f).playerDockUnderlapBody(strip)) {
                        Box(Modifier.fillMaxSize().background(sourceColor).testTag("underlap-real-body")
                            .clickable { bodyTouches++ })
                    }
                    PlayerDockTransitionStrip(strip, 0.dp,panelColor)
                    Box(Modifier.fillMaxWidth().height(80.dp).background(panelColor).testTag("underlap-real-dock"),
                        contentAlignment=Alignment.Center) {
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
            val strip=node("player-dock-transition-strip")
            val bounds=strip.boundsInRoot
            assertEquals(originalDock,node("underlap-real-dock").boundsInRoot)
            assertEquals(originalControl,node("underlap-actual-control").boundsInRoot)
            assertEquals(originalDock.top,bounds.bottom,1f)
            assertEquals(24f,bounds.height,1.1f)
            assertNull(strip.config.getOrNull(SemanticsActions.OnClick))
            fun distance(a:Int,b:Int):Int = listOf(16,8,0).sumOf { abs((a shr it and 255)-(b shr it and 255)) }
            val x=bounds.center.x.toInt()
            val upper=bitmap.getPixel(x,bounds.top.toInt()+1)
            val middle=bitmap.getPixel(x,bounds.center.y.toInt())
            val lower=bitmap.getPixel(x,bounds.bottom.toInt()-1)
            val end=panelColor.toArgb()
            assertTrue("Real body color at strip top",distance(upper,sourceColor.toArgb())<distance(upper,end))
            assertTrue("Monotonic real-body fade to panel",distance(upper,end)>distance(middle,end) &&
                distance(middle,end)>distance(lower,end))
            captureVerifiedNativeView(host,"player-underlap-"+engine.name+"-"+dark)
            tap(bounds.center.x,bounds.center.y)
            assertEquals("Decorative strip is not a cue or control",0,bodyTouches)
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
