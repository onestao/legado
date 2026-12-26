package io.legado.app.ui.book.read

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.ui.book.read.config.ReaderSheetStyle
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.utils.defaultSharedPreferences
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeReadAloudModePagerTest {
    @Before fun resources(){assumeTrue(System.getProperty("native.qa.resources.enabled")=="true");RuntimeEnvironment.getApplication().injectAsAppCtx()}
    @Test fun materialModesSwipeAndRepeatScene()=verify(UiDesignEngine.MATERIAL_EXPRESSIVE,false,false)
    @Test fun miuixModesSwipeAndRepeatSceneDark()=verify(UiDesignEngine.MIUIX,true,false)
    @Test fun einkNoSwipeAndUnavailableScene()=verify(UiDesignEngine.MIUIX,false,true)
    @Test
    @Config(sdk=[28],qualifiers="w320dp-h540dp-mdpi",application=Application::class,manifest=Config.NONE)
    fun compactChromeNarrowMaterialLargeFont() = verifyCompactChrome(UiDesignEngine.MATERIAL_EXPRESSIVE,320,540,1.35f,false)

    @Test
    @Config(sdk=[28],qualifiers="w640dp-h320dp-mdpi",application=Application::class,manifest=Config.NONE)
    fun compactChromeLandscapeMiuix() = verifyCompactChrome(UiDesignEngine.MIUIX,640,320,1f,true)

    private fun verifyCompactChrome(engine: UiDesignEngine,width: Int,height: Int, fontScale: Float,night: Boolean) {
        val owner=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity=owner.get();val prefs=activity.defaultSharedPreferences
        val keys=UiDesignPreferences.keys+PreferKey.themeMode
        val saved=prefs.all.filterKeys{it in keys}
        val oldMode=AppConfig.themeMode;val oldInk=AppConfig.isEInkMode
        val oldConfig=android.content.res.Configuration(activity.resources.configuration)
        val host=ComposeView(activity);val root=FrameLayout(activity)
        val selected=mutableStateOf(ReadAloudPlayerPanel.DisplayMode.Scene)
        var sceneClicks=0;var globalClicks=0;var correctionClicks=0
        var closeClicks=0;var settingsClicks=0
        val seekCalls = mutableListOf<Float>()
        val progress = mutableStateOf(0f)
        try {
            @Suppress("DEPRECATION")
            activity.resources.updateConfiguration(android.content.res.Configuration(oldConfig).apply { this.fontScale=fontScale },activity.resources.displayMetrics)
            val mode=if(night)"2" else "1"
            prefs.edit().putString(PreferKey.themeMode,mode).commit()
            AppConfig.themeMode=mode;AppConfig.isEInkMode=false
            UiDesignPreferences.write(activity,UiDesignPreferences.read(activity).copy(engine=engine,colorMode=UiDesignColorMode.SEED,glass=false))
            root.addView(host,FrameLayout.LayoutParams(width,height));activity.setContentView(root)
            host.setContent { LegadoComposeTheme {
                val colors=rememberPlayerColors(ReaderSheetStyle.resolve(activity))
                Column {
                    // Mount the complete actual header (side controls AND modes)
                    // rather than approximating its center width in isolation.
                    MinimalHeader(selected.value,true,colors,{closeClicks++},{settingsClicks++}) {
                        if(it==ReadAloudPlayerPanel.DisplayMode.Scene)sceneClicks++
                        selected.value=it
                    }
                    QuickSpeedStrip(ReadAloudPlayerPanel.PlayerUiState(speechRate=160,followSystemSpeechRate=false,
                        voiceSpeedCorrection=1.05f),colors,
                        onOpenGlobalSpeed={globalClicks++},onOpenVoiceSpeed={correctionClicks++})
                    MinimalProgress(ReadAloudPlayerPanel.PlayerUiState(
                        progress=progress.value, paragraphCount=5, chapterKey="native-compact"),
                        colors) { seekCalls.add(it); progress.value = it }
                }
            } }
            fun settle(){repeat(20) {
                Snapshot.sendApplyNotifications();shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));root.layout(0,0,width,height)
            }}
            fun tag(name:String)=checkNotNull(checkNotNull(findRoot(host)).semanticsOwner
                // Native Button/Tab merge visual-only descendants for TalkBack.
                // Keep actual action/selected checks on merged nodes; inspect the
                // real unmerged visual descendant for the exact same layout bounds.
                .getAllSemanticsNodes(!name.endsWith(":visual"))
                .firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag)==name }) { "Missing real node $name" }
            settle()
            val density=activity.resources.displayMetrics.density
            val modeNames=listOf("Immersive","Scene","Text").map{"player-mode:$it"}
            val speedNames=listOf("player-speed-global","player-speed-correction")
            (modeNames+speedNames).forEach { key ->
                val hit=tag(key).boundsInRoot;val visual=tag("$key:visual").boundsInRoot
                assertTrue("$key touch height ${hit.height}",hit.height>=48*density-1f)
                assertTrue("$key touch width ${hit.width}",hit.width>=48*density-1f)
                assertTrue("$key visual is compact ${visual.height} vs ${hit.height}",visual.height<hit.height-3*density)
                assertTrue("$key compact visual upper bound ${visual.height}",visual.height <= maxOf(36f,18f*fontScale+12f)*density+1f)
                assertTrue("$key click available",tag(key).config.getOrNull(SemanticsActions.OnClick)?.action!=null)
            }
            assertEquals(1,modeNames.map{tag("$it:visual").boundsInRoot.height}.distinct().size)
            val modeVisual=tag("player-mode:Scene:visual").boundsInRoot
            for (key in listOf("player-header-collapse","player-header-settings")) {
                val hit=tag(key).boundsInRoot;val touch=tag(key).touchBoundsInRoot
                val visual=tag("$key:visual").boundsInRoot
                assertTrue("$key actual full hit",touch.width>=48*density-1f && touch.height>=48*density-1f)
                assertEquals("$key same visual height as mode pill",modeVisual.height,visual.height,1f)
                assertEquals("$key same vertical center as mode pill",modeVisual.center.y,visual.center.y,1f)
                assertEquals("$key centered artwork",hit.center.y,visual.center.y,1f)
                assertTrue("$key compact visual",visual.height<hit.height-3*density)
                assertTrue(checkNotNull(tag(key).config.getOrNull(SemanticsActions.OnClick)?.action)())
            }
            assertEquals(1,closeClicks);assertEquals(1,settingsClicks)
            assertEquals(true,tag("player-mode:Scene").config.getOrNull(SemanticsProperties.Selected))
            assertTrue(checkNotNull(tag("player-mode:Scene").config.getOrNull(SemanticsActions.OnClick)?.action)())
            assertEquals(1,sceneClicks)
            assertTrue(checkNotNull(tag("player-speed-global").config.getOrNull(SemanticsActions.OnClick)?.action)())
            assertTrue(checkNotNull(tag("player-speed-correction").config.getOrNull(SemanticsActions.OnClick)?.action)())
            assertEquals(1,globalClicks);assertEquals(1,correctionClicks)
            // Accessibility seek must complete one snapped cue, in either native
            // engine (Miuix 0.8.8's stock SetProgress does not call finish).
            val setProgress = checkNotNull(tag("player-progress").config.getOrNull(SemanticsActions.SetProgress)?.action)
            assertTrue(setProgress(0.68f))
            assertEquals(listOf(0.75f),seekCalls)
            settle()
            assertFalse(checkNotNull(tag("player-progress").config.getOrNull(SemanticsActions.SetProgress)?.action)(0.75f))
            assertEquals(1,seekCalls.size)
            // Real pointer input remains preview-only until finger release.
            val seekBounds = tag("player-progress").boundsInRoot
            val down = SystemClock.uptimeMillis()
            val dispatchView = checkNotNull(findRoot(host)).view
            fun touch(action: Int, fraction: Float, step: Long): Boolean {
                val event = MotionEvent.obtain(down, down + step, action,
                    seekBounds.left + seekBounds.width * fraction, seekBounds.center.y, 0)
                val handled = try { dispatchView.dispatchTouchEvent(event) } finally { event.recycle() }
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                return handled
            }
            assertTrue("Seek slider accepts actual touch",touch(MotionEvent.ACTION_DOWN,0.75f,0L))
            val moved1 = touch(MotionEvent.ACTION_MOVE,0.43f,16L)
            val moved2 = touch(MotionEvent.ACTION_MOVE,0.26f,32L)
            assertTrue("Seek slider accepts actual drag",moved1 || moved2)
            assertEquals("Never seek while dragging",1,seekCalls.size)
            assertTrue(touch(MotionEvent.ACTION_UP,0.26f,48L))
            settle()
            assertEquals("Exactly one committed seek on release",2,seekCalls.size)
            assertEquals(0.25f,seekCalls.last(),0.001f)
            System.getProperty("native.qa.preview.dir")?.let { dir ->
                val out=File(dir);out.mkdirs();val bmp=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
                try { root.draw(Canvas(bmp));File(out,"compact-chrome-${engine.name}-${width}x${height}.png").outputStream().use { assertTrue(bmp.compress(Bitmap.CompressFormat.PNG,100,it)) } }
                finally { bmp.recycle() }
            }
        } finally {
            host.disposeComposition();owner.pause().stop().destroy()
            @Suppress("DEPRECATION") activity.resources.updateConfiguration(oldConfig,activity.resources.displayMetrics)
            AppConfig.themeMode=oldMode;AppConfig.isEInkMode=oldInk
            prefs.edit().also{e->keys.forEach{e.remove(it)};saved.forEach{(k,v)->when(v){
                is String->e.putString(k,v);is Int->e.putInt(k,v);is Boolean->e.putBoolean(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*>->e.putStringSet(k,v.filterIsInstance<String>().toSet());else->Unit
            }}}.commit()
        }
    }

    private fun verify(engine:UiDesignEngine,night:Boolean,eink:Boolean){
        val owner=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity=owner.get();val prefs=activity.defaultSharedPreferences
        val keys=UiDesignPreferences.keys+PreferKey.themeMode
        val saved=prefs.all.filterKeys{it in keys}
        val oldMode=AppConfig.themeMode;val oldInk=AppConfig.isEInkMode
        val selected=mutableStateOf(ReadAloudPlayerPanel.DisplayMode.Immersive)
        val multi=mutableStateOf(!eink)
        val selectedEvents=mutableListOf<ReadAloudPlayerPanel.DisplayMode>()
        var repeatScene=0
        val fullscreen=mutableStateOf(false)
        var pagerCoordinates:LayoutCoordinates?=null
        val host=ComposeView(activity);val root=FrameLayout(activity)
        root.addView(host,FrameLayout.LayoutParams(360,480));activity.setContentView(root)
        try{
            val mode=if(night)"2" else "1"
            prefs.edit().putString(PreferKey.themeMode,mode).commit();AppConfig.themeMode=mode;AppConfig.isEInkMode=eink
            UiDesignPreferences.write(activity,UiDesignPreferences.read(activity).copy(engine=engine,colorMode=UiDesignColorMode.SEED,glass=false))
            host.setContent{LegadoComposeTheme{
                val colors=rememberPlayerColors(ReaderSheetStyle.resolve(activity))
                Column(Modifier.fillMaxSize()){
                    ModeSwitch(selected.value,multi.value,colors){it->
                        if(it==selected.value && it==ReadAloudPlayerPanel.DisplayMode.Scene){repeatScene++;fullscreen.value=true}
                        else {selectedEvents+=it;selected.value=it}
                    }
                    ReadAloudModePager(selected.value,multi.value,!eink&&!fullscreen.value,!eink,{selectedEvents+=it;selected.value=it},Modifier.weight(1f).onGloballyPositioned{pagerCoordinates=it}){Text(it.name)}
                }
            }}
            fun settle(){repeat(40){
                Snapshot.sendApplyNotifications();shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                root.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(480,View.MeasureSpec.EXACTLY));root.layout(0,0,360,480)
            }}
            fun nodes()=checkNotNull(findRoot(host)).semanticsOwner.getAllSemanticsNodes(true)
            fun tag(name:String)=nodes().firstOrNull{it.config.getOrNull(SemanticsProperties.TestTag)==name}
            fun click(name:String){
                val node=checkNotNull(tag(name));assertTrue(node.boundsInRoot.width>0f)
                assertTrue(checkNotNull(node.config.getOrNull(SemanticsActions.OnClick)?.action)());settle()
            }
            fun resolvePagerBounds(): Rect {
                repeat(6){
                    val matches=nodes().filter{it.config.getOrNull(SemanticsProperties.TestTag)=="player-mode-pager"}.map{it.boundsInRoot}.filter{it.width>0f && it.height>0f}
                    assertTrue("multiple visible pager nodes: $matches",matches.size<=1)
                    if(matches.size==1)return matches.single()
                    Snapshot.sendApplyNotifications();shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));root.requestLayout()
                    root.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(480,View.MeasureSpec.EXACTLY));root.layout(0,0,360,480)
                }
                val placed=checkNotNull(pagerCoordinates?.takeIf{it.isAttached}){"No attached actual pager layout"}
                val bounds=placed.boundsInRoot()
                assertTrue("actual pager layout unplaced or clipped: $bounds",bounds.width>0f && bounds.height>0f)
                return bounds
            }
            fun swipe(){
                val p=resolvePagerBounds()
                val view=checkNotNull(findRoot(host)).view
                assertTrue("actual pager bounds in dispatch view: $p",p.left>=-1f && p.top>=-1f && p.right<=view.width+1f && p.bottom<=view.height+1f)
                val expectedEnabled=!eink&&!fullscreen.value
                var downHandled=false;var moveHandled=false
                val t=SystemClock.uptimeMillis()
                for(i in 0..8){
                    val x=p.left+p.width*(.85f-.7f*i/8f);val y=p.center.y
                    val action=if(i==0)MotionEvent.ACTION_DOWN else if(i==8)MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE
                    val event=MotionEvent.obtain(t,t+40L*i,action,x,y,0)
                    try{val handled=view.dispatchTouchEvent(event);if(action==MotionEvent.ACTION_DOWN)downHandled=handled;if(action==MotionEvent.ACTION_MOVE&&handled)moveHandled=true}finally{event.recycle()}
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40))
                }
                if(expectedEnabled){
                    assertTrue("pager must accept real touch down at $p",downHandled)
                    assertTrue("pager must accept real touch move at $p",moveHandled)
                }
                settle()
            }
            settle()
            if(eink){
                assertNull(tag("player-mode:Scene"))
                swipe();assertEquals(ReadAloudPlayerPanel.DisplayMode.Immersive,selected.value)
                click("player-mode:Text");assertEquals(ReadAloudPlayerPanel.DisplayMode.Text,selected.value)
            }else{
                swipe();assertEquals(ReadAloudPlayerPanel.DisplayMode.Scene,selected.value)
                assertEquals(listOf(ReadAloudPlayerPanel.DisplayMode.Scene),selectedEvents)
                click("player-mode:Scene");assertEquals(1,repeatScene)
                swipe();assertEquals(ReadAloudPlayerPanel.DisplayMode.Scene,selected.value)
                fullscreen.value=false;settle()
                swipe();assertEquals(ReadAloudPlayerPanel.DisplayMode.Text,selected.value)
                click("player-mode:Immersive");assertEquals(ReadAloudPlayerPanel.DisplayMode.Immersive,selected.value)
                click("player-mode:Scene");assertEquals(ReadAloudPlayerPanel.DisplayMode.Scene,selected.value)
                val beforeDisable=selectedEvents.toList()
                multi.value=false;selected.value=ReadAloudPlayerPanel.DisplayMode.Immersive;settle()
                assertNull(tag("player-mode:Scene"));assertEquals(ReadAloudPlayerPanel.DisplayMode.Immersive,selected.value)
                assertEquals(beforeDisable,selectedEvents)
            }
            System.getProperty("native.qa.preview.dir")?.let{dir->
                val out=File(dir);out.mkdirs()
                val bmp=Bitmap.createBitmap(360,480,Bitmap.Config.ARGB_8888)
                try{root.draw(Canvas(bmp));File(out,"player-mode-${engine.name}-$eink.png").outputStream().use{assertTrue(bmp.compress(Bitmap.CompressFormat.PNG,100,it))}}finally{bmp.recycle()}
            }
        }finally{
            host.disposeComposition();owner.pause().stop().destroy()
            AppConfig.themeMode=oldMode;AppConfig.isEInkMode=oldInk
            prefs.edit().also{e->keys.forEach{e.remove(it)};saved.forEach{(k,v)->when(v){
                is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*>->e.putStringSet(k,v.filterIsInstance<String>().toSet());else->Unit
            }}}.commit()
        }
    }
    private fun findRoot(v:View):ViewRootForTest?{
        if(v is ViewRootForTest)return v
        if(v is ViewGroup)for(i in 0 until v.childCount)findRoot(v.getChildAt(i))?.let{return it}
        return null
    }
}
