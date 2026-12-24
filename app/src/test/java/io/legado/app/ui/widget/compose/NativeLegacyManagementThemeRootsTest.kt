package io.legado.app.ui.widget.compose

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.BookInfoComponentConfig
import io.legado.app.help.config.BookInfoPageStyle
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiDesignSettings
import io.legado.app.ui.config.BookInfoManageScreen
import io.legado.app.ui.config.LibraryContainerManageScreen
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

/** Real existing management screens, using the same setLegadoContent as the repaired Activities.
 * The surrounding test host is not a full production Activity. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE,
    qualifiers = "w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeLegacyManagementThemeRootsTest {
    @Test fun materialBookInfoComponents() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE, true)
    @Test fun miuixLibraryContainers() = verify(UiDesignEngine.MIUIX, false)

    private fun verify(engine: UiDesignEngine, bookInfo: Boolean) {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val controller=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity=controller.get()
        val root=FrameLayout(activity)
        val host=ComposeView(activity).apply { id=View.generateViewId() }
        root.addView(host,FrameLayout.LayoutParams(-1,-1))
        activity.setContentView(root)
        val old=UiDesignPreferences.read(activity)
        val oldMode=AppConfig.themeMode
        val oldInk=AppConfig.isEInkMode
        val style=mutableStateOf(BookInfoPageStyle.CLASSIC)
        var density=0f
        var add=0
        try {
            AppConfig.isEInkMode=false
            AppConfig.themeMode=if(bookInfo)"1" else "2"
            UiDesignPreferences.write(activity, UiDesignSettings(engine=engine,
                colorMode=UiDesignColorMode.SEED, uiFontScale=12))
            host.setLegadoContent {
                val scale=LocalDensity.current.fontScale
                SideEffect { density=scale }
                if(bookInfo) {
                    BookInfoManageScreen(style.value,BookInfoComponentConfig.load(),
                        onStyleChanged={style.value=it},onComponentToggle={_,_->},
                        onReset={},onMoveItem={_,_->})
                } else {
                    LibraryContainerManageScreen(emptyList(),onBack={},onAdd={add++},onItemClick={},
                        pageMenuActions={emptyList()},onMoreActions={emptyList()})
                }
            }
            fun settle(){repeat(30){
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                root.measure(View.MeasureSpec.makeMeasureSpec(390,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(844,View.MeasureSpec.EXACTLY))
                root.layout(0,0,390,844)
            }}
            settle()
            assertEquals(1.2f,density,.001f)
            System.getProperty("native.qa.preview.dir")?.let { dir ->
                val b=Bitmap.createBitmap(390,844,Bitmap.Config.ARGB_8888)
                root.draw(Canvas(b))
                File(dir).mkdirs()
                File(dir,if(bookInfo)"actual-bookinfo-config.png" else "actual-library-container-management.png")
                    .outputStream().use{b.compress(Bitmap.CompressFormat.PNG,100,it)}
                b.recycle()
            }
            val label=if(bookInfo)activity.getString(R.string.book_info_style_immersive) else "添加书库容器"
            val nodes=checkNotNull(findRoot(host)).semanticsOwner.getAllSemanticsNodes(true)
            val node=checkNotNull(nodes.firstOrNull {
                it.config.getOrNull(SemanticsProperties.Text)?.any{t->t.text==label}==true &&
                    it.config.getOrNull(SemanticsActions.OnClick)!=null
            }) { "No live action for "+label }
            assertTrue(checkNotNull(node.config.getOrNull(SemanticsActions.OnClick)?.action)())
            settle()
            if(bookInfo)assertEquals(BookInfoPageStyle.IMMERSIVE_COMPOSE,style.value) else assertEquals(1,add)
            println("Actual legacy management screen engine=$engine fontScale=$density; original action reached")
        } finally {
            host.disposeComposition();controller.pause().stop().destroy()
            AppConfig.themeMode=oldMode;AppConfig.isEInkMode=oldInk
            UiDesignPreferences.write(activity,old)
        }
    }

    private fun findRoot(view:View):ViewRootForTest? {
        if(view is ViewRootForTest)return view
        if(view is ViewGroup)repeat(view.childCount){i->findRoot(view.getChildAt(i))?.let{return it}}
        return null
    }
}
