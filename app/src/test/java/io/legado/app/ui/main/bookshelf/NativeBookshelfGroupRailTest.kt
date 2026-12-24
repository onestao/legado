package io.legado.app.ui.main.bookshelf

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
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.legado.app.R
import io.legado.app.ui.main.bookshelf.compose.BookshelfContentState
import io.legado.app.ui.main.bookshelf.compose.DailyPageLayoutPolicy
import io.legado.app.ui.main.bookshelf.compose.BookshelfGroupRail
import io.legado.app.ui.main.bookshelf.compose.ShelfGroupTab
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.help.config.AppConfig
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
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
@Config(sdk=[28], application=Application::class, manifest=Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeBookshelfGroupRailTest {
    @Test fun materialGroupRailDispatchesStableIdAndSelectedFrame() = verifyRail(UiDesignEngine.MATERIAL_EXPRESSIVE)
    @Test fun miuixGroupRailDispatchesStableIdAndSelectedFrame() = verifyRail(UiDesignEngine.MIUIX)
    @Test fun materialEmptyShelfRendersRealIcon() = verifyEmptyShelf(UiDesignEngine.MATERIAL_EXPRESSIVE)
    @Test fun miuixEmptyShelfRendersRealIcon() = verifyEmptyShelf(UiDesignEngine.MIUIX)
    private fun verifyEmptyShelf(engine: UiDesignEngine) {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = owner.get()
        val oldDesign = UiDesignPreferences.read(activity)
        val oldEInk = AppConfig.isEInkMode
        val view = ComposeView(activity)
        val root = FrameLayout(activity)
        try {
            AppConfig.isEInkMode = false
            UiDesignPreferences.write(activity, oldDesign.copy(engine = engine, glass = false))
            // Guard real resource type, not just source strings.
            listOf(R.drawable.ic_bottom_books_e,R.drawable.ic_bottom_rss_feed_e,
                R.drawable.ic_bottom_ai_e,R.drawable.ic_bottom_person_e).forEach { id ->
                activity.resources.getXml(id).use { parser ->
                    while (parser.eventType != org.xmlpull.v1.XmlPullParser.START_TAG &&
                        parser.eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) parser.next()
                    assertEquals("vector",parser.name)
                }
            }
            root.addView(view,FrameLayout.LayoutParams(420,720))
            activity.setContentView(root)
            view.setContent { LegadoComposeTheme {
                BookshelfContentState(DailyPageLayoutPolicy.ContentState.EMPTY,false,{}, {})
            } }
            repeat(16) {
                androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                root.measure(View.MeasureSpec.makeMeasureSpec(420,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(720,View.MeasureSpec.EXACTLY))
                root.layout(0,0,420,720)
            }
            fun find(v:View):ViewRootForTest? {
                if(v is ViewRootForTest)return v
                if(v is ViewGroup)for(i in 0 until v.childCount)find(v.getChildAt(i))?.let{return it}
                return null
            }
            val nodes=checkNotNull(find(view)).semanticsOwner.getAllSemanticsNodes(true)
            assertTrue(nodes.any { it.config.getOrNull(SemanticsProperties.Text)?.any { t ->
                t.text == activity.getString(R.string.bookshelf_empty)
            } == true && it.boundsInRoot.width > 0f })
            val bitmap=Bitmap.createBitmap(420,720,Bitmap.Config.ARGB_8888)
            try {
                root.draw(Canvas(bitmap))
                System.getProperty("native.qa.preview.dir")?.let(::File)?.let { dir ->
                    dir.mkdirs()
                    File(dir,"bookshelf-empty-${engine.name}.png").outputStream().use {
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))
                    }
                }
            } finally { bitmap.recycle() }
        } finally {
            view.disposeComposition()
            UiDesignPreferences.write(activity,oldDesign)
            AppConfig.isEInkMode=oldEInk
            owner.pause().stop().destroy()
        }
    }
    private fun verifyRail(engine: UiDesignEngine) {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = owner.get()
        val oldDesign = UiDesignPreferences.read(activity)
        val oldEInk = AppConfig.isEInkMode
        AppConfig.isEInkMode = false
        UiDesignPreferences.write(activity, oldDesign.copy(engine = engine))
        val root = FrameLayout(activity)
        val view = ComposeView(activity)
        val groups = listOf(ShelfGroupTab(11L,"All"),ShelfGroupTab(29L,"Reading"),ShelfGroupTab(44L,"Finished"))
        val selected = mutableStateOf<Long?>(11L)
        val events = mutableListOf<Long>()
        val density = activity.resources.displayMetrics.density
        val width = (360*density).toInt().coerceAtLeast(360)
        val height = (66*density).toInt().coerceAtLeast(66)
        root.addView(view, FrameLayout.LayoutParams(width,height))
        activity.setContentView(root)
        view.setContent { LegadoComposeTheme { BookshelfGroupRail(groups,selected.value,{ events += it; selected.value=it }) } }
        fun settle() { repeat(14) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
            root.layout(0,0,width,height)
        } }
        fun find(v: View): ViewRootForTest? {
            if (v is ViewRootForTest) return v
            if (v is ViewGroup) for(i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
            return null
        }
        fun frame()=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
        fun save(b:Bitmap,name:String) { val dir=System.getProperty("native.qa.preview.dir")?.let(::File) ?: return
            dir.mkdirs(); File(dir,name+".png").outputStream().use { assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,it)) } }
        try {
            settle()
            val composeRoot=checkNotNull(find(view))
            fun node(id:Long): androidx.compose.ui.semantics.SemanticsNode {
                val title = groups.single { it.id == id }.title
                val nodes = composeRoot.semanticsOwner.getAllSemanticsNodes(true)
                return if (engine == UiDesignEngine.MATERIAL_EXPRESSIVE) nodes.single {
                    it.config.getOrNull(SemanticsProperties.TestTag)=="shelf-group-$id"
                } else nodes.single {
                    it.config.getOrNull(SemanticsProperties.Role) == Role.Tab &&
                        it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == title } == true
                }
            }
            if (engine == UiDesignEngine.MATERIAL_EXPRESSIVE)
                assertEquals(true,node(11L).config.getOrNull(SemanticsProperties.Selected))
            val before=frame();save(before,"bookshelf-rail-${engine.name}-before")
            val bounds=node(29L).boundsInRoot
            assertTrue(bounds.width>0 && bounds.height>0)
            val time=SystemClock.uptimeMillis()
            for((action,offset) in listOf(MotionEvent.ACTION_DOWN to 0L,MotionEvent.ACTION_UP to 50L)) {
                val e=MotionEvent.obtain(time,time+offset,action,bounds.center.x,bounds.center.y,0)
                try { composeRoot.view.dispatchTouchEvent(e) } finally { e.recycle() }
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
            }
            settle()
            assertEquals(listOf(29L),events)
            if (engine == UiDesignEngine.MATERIAL_EXPRESSIVE) {
                assertEquals(true,node(29L).config.getOrNull(SemanticsProperties.Selected))
                assertEquals(false,node(11L).config.getOrNull(SemanticsProperties.Selected))
            }
            val after=frame();save(after,"bookshelf-rail-${engine.name}-after")
            assertFalse(before.sameAs(after))
            before.recycle();after.recycle()
        } finally {
            view.disposeComposition()
            UiDesignPreferences.write(activity, oldDesign)
            AppConfig.isEInkMode = oldEInk
            owner.pause().stop().destroy()
        }
    }
}
