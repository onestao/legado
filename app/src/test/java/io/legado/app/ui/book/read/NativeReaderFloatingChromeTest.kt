package io.legado.app.ui.book.read

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.toArgb
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.ui.widget.StableLiquidGlassView
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.rememberAppDialogStyle
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx
import java.io.File
import java.time.Duration
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeReaderFloatingChromeTest {
    @Before fun nativeOnly(){
        assumeTrue(System.getProperty("native.qa.resources.enabled")=="true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
    }
    @Test fun actualFloatingSurfaceAndActions() = verifyChrome(360,640,1f,false)
    @Test fun narrowShortLargeTextAllConfiguredActionsReachable() = verifyChrome(280,320,1.6f,true)
    @Test fun actualGlassLayerSoftwareFallbackPreservesActions() = verifyChrome(360,640,1f,false,true)
    private fun verifyChrome(width:Int,height:Int,fontScale:Float, allActions:Boolean, glassFallback:Boolean=false) {
        val owner=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity=owner.get()
        val root=FrameLayout(activity);val host=ComposeView(activity)
        val source=FrameLayout(activity)
        if(glassFallback) {
            source.setBackgroundColor(android.graphics.Color.RED)
            root.addView(source,FrameLayout.LayoutParams(width,height))
        }
        root.addView(host,FrameLayout.LayoutParams(width,height));activity.setContentView(root)
        val oldInk=AppConfig.isEInkMode
        val actions=mutableListOf<String>()
        var bounds:Rect?=null
        var expectedOpaque=0
        try {
            AppConfig.isEInkMode=false
            val buttons=listOf("search","autoPage","replaceRule","nightTheme","characters").map(ReadMenuButtonConfig::builtin)
            host.setContent{ LegadoComposeTheme {
                val style=rememberAppDialogStyle()
                expectedOpaque=style.surface.copy(alpha=1f).toArgb()
                val controller=remember { ReaderMenuGlassController() }
                val glassReady=remember { mutableStateOf(false) }
                if(glassFallback) {
                    SideEffect {
                        controller.configure(source, UiGlassBlurStrength.MEDIUM,
                            ReaderMenuGlassPlan.allocate(true,IntSize(width,80),IntSize(width,height),UiGlassBlurStrength.MEDIUM))
                    }
                    DisposableEffect(controller){ onDispose { controller.clear() } }
                }
                val nativeDensity=LocalDensity.current.density
                CompositionLocalProvider(LocalDensity provides Density(nativeDensity,fontScale)) {
                BoxWithConstraints(Modifier.fillMaxSize()){
                    val panelMax=maxHeight*.66f
                    ReaderMenuDismissLayer(true){actions+="dismiss"}
                    Box(Modifier.align(Alignment.BottomCenter).padding(horizontal=16.dp,vertical=12.dp)){
                        ReaderFloatingMenuSurface(style,Modifier.heightIn(max=panelMax),onBounds={bounds=it.boundsInRoot()},
                            backdrop=if(glassFallback) {
                                { ReaderMenuGlassLayer(controller, ReaderMenuGlassSlot.BOTTOM,
                                    UiGlassBlurStrength.MEDIUM,style.surface,style.surface.copy(alpha=.4f),style.panelRadius,
                                    glassReady.value) { glassReady.value=it } }
                            } else null){
                            ReaderMenuScrollableBody(PaddingValues(12.dp),6.dp){
                                ReadMenuSeekBarRow(2,10,true,true,true,style,{actions+="prev"},{actions+="next"},{},{actions+="seek:$it"})
                                ReadMenuButtonGrid(buttons,emptyList(),emptyMap(),false,false,style,{actions+=it.id},{false})
                            }
                        }
                    }
                }
            }}}
            fun pumpFrame() {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
                root.layout(0,0,width,height)
            }
            fun settle(){ repeat(30) { pumpFrame() } }
            settle()
            if(glassFallback) {
                val glass=checkNotNull(findGlass(host)) { "Missing actual passive native backdrop" }
                assertFalse(glass.glassReady)
                assertEquals("UNSUPPORTED_OR_SOFTWARE",glass.readerMenuCaptureStatus())
                assertEquals(expectedOpaque,(glass.background as ColorDrawable).color)
                assertFalse(glass.isClickable)
                assertFalse(glass.isFocusable)
                assertEquals(0,glass.nativeCapturePixels)
            }
            val panel=checkNotNull(bounds)
            assertTrue(panel.left>0f && panel.right<width && panel.bottom<height)
            assertTrue(panel.height>0f)
            val compose=checkNotNull(findRoot(host))
            fun nodes()=compose.semanticsOwner.getAllSemanticsNodes(true)
            fun tag(t:String)=checkNotNull(nodes().firstOrNull{it.config.getOrNull(SemanticsProperties.TestTag)==t}){"Missing actual node: $t"}
            // Semantics ScrollBy acknowledges scheduling, not completion of a
            // suspend/animated scroll. Observe the real scrolling node every
            // frame; don't assume a fixed number of layout passes is enough.
            data class Axis(val value: Float, val maximum: Float) {
                fun atEnd() = maximum.isFinite() && value >= maximum - .5f
            }
            fun axis(t: String, vertical: Boolean): Axis? {
                val node = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == t }
                val range = node?.config?.getOrNull(
                    if (vertical) SemanticsProperties.VerticalScrollAxisRange
                    else SemanticsProperties.HorizontalScrollAxisRange
                ) ?: return null
                return Axis(range.value(), range.maxValue())
            }
            fun page(): Pair<Int, Int>? {
                // Read the actual localized page indicator rendered by
                // ReadMenuButtonRow, not a guessed page from width or x pixels.
                val text = nodes().flatMap {
                    it.config.getOrNull(SemanticsProperties.Text).orEmpty()
                }.map { it.text }.toSet()
                return (2..buttons.size).asSequence().flatMap { total ->
                    (1..total).asSequence().map { current -> current to total }
                }.singleOrNull { (current, total) ->
                    activity.getString(R.string.p2_reader_menu_page, current, total) in text
                }
            }
            fun diagnostic(): String {
                val scroll = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == "reader-menu-scroll" }
                val pager = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == "reader-menu-pager" }
                val configured = nodes().mapNotNull { node ->
                    node.config.getOrNull(SemanticsProperties.TestTag)
                        ?.takeIf { it.startsWith("reader-action:") }?.let { tag -> "$tag=${node.boundsInRoot}" }
                }
                return "vertical=${axis("reader-menu-scroll", true)} scrollBounds=${scroll?.boundsInRoot} " +
                    "horizontal=${axis("reader-menu-pager", false)} page=${page()} pagerBounds=${pager?.boundsInRoot} " +
                    "actionBounds=$configured density=${activity.resources.displayMetrics.density}"
            }
            fun awaitScroll(t: String, vertical: Boolean, reason: String, reached: (Axis) -> Boolean) {
                var previous: Axis? = null
                var previousPage: Pair<Int, Int>? = null
                var stable = 0
                // 120 simulated frames, not wall-clock sleeps. Progress and
                // stability are observed independently from the acceptance flag.
                repeat(120) {
                    pumpFrame()
                    val now = axis(t, vertical)
                    val nowPage = if (vertical) null else page()
                    val old = previous
                    val samePosition = now != null && old != null && abs(now.value - old.value) < .01f &&
                        (now.maximum == old.maximum || abs(now.maximum - old.maximum) < .01f) &&
                        nowPage == previousPage
                    stable = if (now != null && reached(now)) {
                        if (samePosition) stable + 1 else 1
                    } else 0
                    previous = now
                    previousPage = nowPage
                    if (stable >= 4) {
                        println("Reader scroll settled $reason: ${diagnostic()}")
                        return
                    }
                }
                fail("Reader scroll did not settle $reason: ${diagnostic()}")
            }
            if(allActions) {
                checkNotNull(axis("reader-menu-scroll", true)) { diagnostic() }
                println("Reader vertical scroll before: ${diagnostic()}")
                val scroll=checkNotNull(tag("reader-menu-scroll").config.getOrNull(SemanticsActions.ScrollBy)?.action)
                // Preserve the original unconditional acceptance assertion;
                // when already at the end, remaining there is a valid result.
                assertTrue(scroll(0f,height.toFloat()*2))
                awaitScroll("reader-menu-scroll", true, "to bottom") { it.atEnd() }
            }
            val wanted=if(allActions)buttons.map{it.id} else listOf("search")
            for(id in wanted) {
                fun visible()=nodes().firstOrNull{it.config.getOrNull(SemanticsProperties.TestTag)=="reader-action:$id" && it.boundsInRoot.width>0f && it.boundsInRoot.height>0f}
                var button=visible()
                var moves=0
                while(button==null && moves++<buttons.size) {
                    val pager = tag("reader-menu-pager")
                    val before = checkNotNull(axis("reader-menu-pager", false)) { diagnostic() }
                    val beforePage = checkNotNull(page()) { "No actual page indicator: ${diagnostic()}" }
                    // Last page is allowed to stay put. Missing configured
                    // action here still fails the original assertion below.
                    if (beforePage.first == beforePage.second) break
                    assertTrue("Pager clipped to zero width: ${diagnostic()}", pager.boundsInRoot.width > 0f)
                    println("Reader horizontal scroll before $id: ${diagnostic()}")
                    val scroll=checkNotNull(pager.config.getOrNull(SemanticsActions.ScrollBy)?.action)
                    assertTrue(scroll(pager.boundsInRoot.width,0f))
                    awaitScroll("reader-menu-pager", false, "from page $beforePage for $id") { next ->
                        val actualPage = page()
                        actualPage != null && actualPage.second == beforePage.second &&
                            actualPage.first > beforePage.first &&
                            abs(next.value - before.value) > .01f
                    }
                    button=visible()
                }
                val actual=checkNotNull(button){"Configured action inaccessible: $id; ${diagnostic()}"}
                assertTrue(actual.boundsInRoot.width>=48f)
                assertTrue(checkNotNull(actual.config.getOrNull(SemanticsActions.OnClick)?.action)())
            }
            assertEquals(wanted,actions)
            val close=nodes().first{it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(activity.getString(R.string.p2_reader_close_menu))==true}
            assertTrue(checkNotNull(close.config.getOrNull(SemanticsActions.OnClick)?.action)())
            assertEquals(wanted+"dismiss",actions)
            System.getProperty("native.qa.preview.dir")?.let{ dir ->
                val out=File(dir);out.mkdirs()
                val bmp=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
                try{root.draw(Canvas(bmp));File(out,if(glassFallback)"reader-menu-glass-software-fallback.png" else "reader-floating-chrome-$width-$height.png").outputStream().use{assertTrue(bmp.compress(Bitmap.CompressFormat.PNG,100,it))}}finally{bmp.recycle()}
            }
        }finally{AppConfig.isEInkMode=oldInk;host.disposeComposition();owner.pause().stop().destroy()}
    }
    private fun findGlass(v:View):StableLiquidGlassView? {
        if(v is StableLiquidGlassView)return v
        if(v is ViewGroup)for(i in 0 until v.childCount)findGlass(v.getChildAt(i))?.let{return it}
        return null
    }
    private fun findRoot(v:View):ViewRootForTest? {
        if(v is ViewRootForTest)return v
        if(v is ViewGroup)for(i in 0 until v.childCount)findRoot(v.getChildAt(i))?.let{return it}
        return null
    }
}
