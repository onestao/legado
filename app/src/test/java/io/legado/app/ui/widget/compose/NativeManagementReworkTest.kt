package io.legado.app.ui.widget.compose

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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.legado.app.constant.PreferKey
import io.legado.app.help.book.library.LibraryContainerConfig
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.BookInfoComponentConfig
import io.legado.app.help.config.BookInfoPageStyle
import io.legado.app.lib.cloud.S3Container
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiDesignSettings
import io.legado.app.ui.config.BookInfoManageScreen
import io.legado.app.ui.config.LibraryContainerManageScreen
import io.legado.app.utils.defaultSharedPreferences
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
import java.io.File
import java.time.Duration

/** Actual management pages and actual reorderable gesture + persisted existing preference.
 * Outer host is an isolated ComponentActivity, not the full production host. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28], application=Application::class,manifest=Config.NONE,
    qualifiers="zh-rCN-w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeManagementReworkTest {
    @Test fun materialBookInfoDrag()=verify(UiDesignEngine.MATERIAL_EXPRESSIVE, true)
    @Config(qualifiers="zh-rCN-w390dp-h844dp-night-mdpi")
    @Test fun miuixBookInfoDrag()=verify(UiDesignEngine.MIUIX,true)
    @Test fun materialLibraryAddAndExistingCard()=verify(UiDesignEngine.MATERIAL_EXPRESSIVE,false)
    @Config(qualifiers="zh-rCN-w390dp-h844dp-night-mdpi")
    @Test fun miuixLibraryAddAndExistingCard()=verify(UiDesignEngine.MIUIX,false)

    private fun verify(engine:UiDesignEngine,bookInfo:Boolean) {
        assumeTrue(System.getProperty("native.qa.resources.enabled")=="true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val controller=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity=controller.get()
        val root=FrameLayout(activity)
        val host=ComposeView(activity).apply{id=View.generateViewId()}
        root.addView(host,FrameLayout.LayoutParams(-1,-1)); activity.setContentView(root)
        val oldDesign=UiDesignPreferences.read(activity)
        val oldMode=AppConfig.themeMode;val oldInk=AppConfig.isEInkMode
        val prefs=activity.defaultSharedPreferences
        val savedBookComponents=prefs.getString(PreferKey.bookInfoComponents,null)
        val style=mutableStateOf(BookInfoPageStyle.CLASSIC)
        val components=mutableStateOf(BookInfoComponentConfig.load().toList())
        val moves=mutableListOf<Pair<Int,Int>>()
        var toggles=0;var adds=0;var items=0;var reset=0
        val sample=LibraryContainerConfig(container=S3Container(id="native-test",name="测试书库",bucket="books",prefix="chapters"))
        try{
            AppConfig.isEInkMode=false
            AppConfig.themeMode=if(engine==UiDesignEngine.MIUIX)"2" else "1"
            UiDesignPreferences.write(activity,UiDesignSettings(engine=engine,colorMode=UiDesignColorMode.SEED,
                seedArgb=0xff983b42.toInt(),uiFontScale=10))
            host.setLegadoContent {
                if(bookInfo) BookInfoManageScreen(style.value,components.value,
                    onStyleChanged={style.value=it},
                    onComponentToggle={i,enabled->toggles++;components.value=components.value.toMutableList().also{it[i]=it[i].copy(enabled=enabled)}},
                    onReset={reset++;BookInfoComponentConfig.reset();components.value=BookInfoComponentConfig.load()},
                    onMoveItem={from,to->
                        moves+=from to to
                        components.value=components.value.toMutableList().apply{add(to,removeAt(from))}
                        BookInfoComponentConfig.save(components.value)
                    })
                else LibraryContainerManageScreen(listOf(sample),onBack={},onAdd={adds++},onItemClick={if(it.id==sample.id)items++},
                    pageMenuActions={emptyList()},onMoreActions={emptyList()})
            }
            fun settle(frames:Int=24){repeat(frames){
                Snapshot.sendApplyNotifications();shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                root.measure(View.MeasureSpec.makeMeasureSpec(390,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(844,View.MeasureSpec.EXACTLY))
                root.layout(0,0,390,844)
            }}
            fun nodes()=checkNotNull(findRoot(host)).semanticsOwner.getAllSemanticsNodes(true)
            // The native ListItem merges its accessible text; locate actual
            // attached physical drag handles in the unmerged tree, not detached actions.
            fun tagged(t:String)=checkNotNull(checkNotNull(findRoot(host)).semanticsOwner.getAllSemanticsNodes(false)
                .firstOrNull{it.config.getOrNull(SemanticsProperties.TestTag)==t}) {"No live handle $t"}
            fun save(name:String){System.getProperty("native.qa.preview.dir")?.let{dir->
                val b=Bitmap.createBitmap(390,844,Bitmap.Config.ARGB_8888);root.draw(Canvas(b));File(dir).mkdirs()
                File(dir,name).outputStream().use{b.compress(Bitmap.CompressFormat.PNG,100,it)};b.recycle()
            }}
            settle()
            save(if(bookInfo)"bookinfo-native-${engine.name}.png" else "library-native-${engine.name}.png")
            if(bookInfo){
                val initial=components.value.map{it.type}
                val first=tagged("book-info-order-${initial[0].name}")
                val third=tagged("book-info-order-${initial[2].name}")
                val from=first.boundsInRoot.center;val to=third.boundsInRoot.center
                assertTrue(first.boundsInRoot.width>=47f && first.boundsInRoot.height>=47f)
                val downTime=SystemClock.uptimeMillis()
                fun send(action:Int,x:Float,y:Float){
                    val event=MotionEvent.obtain(downTime,SystemClock.uptimeMillis(),action,x,y,0)
                    root.dispatchTouchEvent(event);event.recycle()
                }
                send(MotionEvent.ACTION_DOWN,from.x,from.y);settle(4)
                repeat(18){step->
                    send(MotionEvent.ACTION_MOVE,from.x,from.y+(to.y-from.y)*(step+1)/18f)
                    settle(2)
                }
                send(MotionEvent.ACTION_UP,from.x,to.y);settle()
                assertTrue("Actual drag must reach onMoveItem, calls=$moves",moves.isNotEmpty())
                assertNotEquals(initial,components.value.map{it.type})
                assertEquals(components.value.map{it.type},BookInfoComponentConfig.load().map{it.type})
                assertEquals("Drag must not toggle switch",0,toggles)
                save("bookinfo-reordered-${engine.name}.png")
                val switch=checkNotNull(nodes().firstOrNull{n->n.config.getOrNull(SemanticsProperties.Role)==Role.Switch && n.config.getOrNull(SemanticsActions.OnClick)!=null})
                assertTrue(checkNotNull(switch.config.getOrNull(SemanticsActions.OnClick)?.action)())
                settle();assertEquals(1,toggles)
                println("Actual drag $engine moves=$moves persisted=${BookInfoComponentConfig.load().map{it.type}}")
            } else {
                val add=checkNotNull(nodes().firstOrNull{ n->n.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("添加书库容器")==true &&
                    n.config.getOrNull(SemanticsActions.OnClick)!=null }) { "No native add button" }
                assertTrue(add.touchBoundsInRoot.width>=47f && add.touchBoundsInRoot.height>=47f)
                assertTrue(checkNotNull(add.config.getOrNull(SemanticsActions.OnClick)?.action)());settle();assertEquals(1,adds)
                val card=checkNotNull(nodes().firstOrNull{n->
                    n.config.getOrNull(SemanticsProperties.Text)?.any{it.text.contains("测试书库")}==true &&
                    n.config.getOrNull(SemanticsActions.OnClick)!=null
                }) { "No actual existing container card" }
                assertTrue(checkNotNull(card.config.getOrNull(SemanticsActions.OnClick)?.action)());settle();assertEquals(1,items)
                println("Actual library native $engine add/card callbacks=$adds/$items")
            }
        }finally{
            host.disposeComposition();controller.pause().stop().destroy()
            prefs.edit().also{if(savedBookComponents==null)it.remove(PreferKey.bookInfoComponents)else it.putString(PreferKey.bookInfoComponents,savedBookComponents)}.commit()
            AppConfig.themeMode=oldMode;AppConfig.isEInkMode=oldInk;UiDesignPreferences.write(activity,oldDesign)
        }
    }

    private fun findRoot(view:View):ViewRootForTest? {
        if(view is ViewRootForTest)return view
        if(view is ViewGroup)repeat(view.childCount){i->findRoot(view.getChildAt(i))?.let{return it}}
        return null
    }
}
