package io.legado.app.ui.widget.compose

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.EpubLoadingTemplate
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiDesignSettings
import io.legado.app.ui.config.EpubLoadingTemplateManageScreen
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE,
    qualifiers="en-w280dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativePackageManagementNarrowTest {
    @Test fun materialEnglishNarrowLarge()=verify(UiDesignEngine.MATERIAL_EXPRESSIVE)
    @Config(qualifiers="zh-rCN-w280dp-h844dp-night-mdpi")
    @Test fun miuixChineseNarrowLarge()=verify(UiDesignEngine.MIUIX)

    private fun verify(engine: UiDesignEngine) {
        assumeTrue(System.getProperty("native.qa.resources.enabled")=="true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val controller=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity=controller.get()
        val expectedAdd=if(engine==UiDesignEngine.MIUIX)"添加加载模板" else "Add loading template"
        assertEquals(expectedAdd,activity.getString(R.string.epub_loading_add))
        val old=UiDesignPreferences.read(activity);val oldMode=AppConfig.themeMode;val oldInk=AppConfig.isEInkMode
        val root=FrameLayout(activity);val host=ComposeView(activity).apply{id=View.generateViewId()}
        root.addView(host,FrameLayout.LayoutParams(280,844));activity.setContentView(root)
        val selected=mutableStateOf("");val night=mutableStateOf(false)
        var add=0;var apply=0;var preview=0;var more=0
        try {
            AppConfig.isEInkMode=false;AppConfig.themeMode=if(engine==UiDesignEngine.MIUIX)"2" else "1"
            UiDesignPreferences.write(activity,UiDesignSettings(engine=engine,
                colorMode=UiDesignColorMode.SEED,seedArgb=0xff983b42.toInt(),uiFontScale=14))
            host.setLegadoContent {
                EpubLoadingTemplateManageScreen(EpubLoadingTemplate.builtins,selected.value,night.value,
                    onNightChanged={night.value=it},onApply={selected.value=it.id;apply++},
                    onPreview={preview++},
                    onMoreActions={listOf(AppManagementMenuAction("Package test action",onClick={more++}))},
                    onAdd={add++})
            }
            fun settle(){repeat(30){
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                root.measure(View.MeasureSpec.makeMeasureSpec(280,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(844,View.MeasureSpec.EXACTLY))
                root.layout(0,0,280,844)
            }}
            fun nodes()=checkNotNull(findRoot(host)).semanticsOwner.getAllSemanticsNodes(true)
            fun action(label:String)=checkNotNull(nodes().firstOrNull{
                it.config.getOrNull(SemanticsProperties.Text)?.any{t->t.text==label}==true &&
                    SemanticsActions.OnClick in it.config
            })
            fun click(node:androidx.compose.ui.semantics.SemanticsNode) {
                val b=node.boundsInRoot;val touch=node.touchBoundsInRoot
                println("Visible $b; touch $touch")
                assertTrue(touch.width>=47f&&touch.height>=47f&&b.width>=47f)
                assertTrue(checkNotNull(node.config.getOrNull(SemanticsActions.OnClick)?.action)())
            }
            fun screenshot(name:String) {
                val dir=System.getProperty("native.qa.preview.dir")?:return
                val image=Bitmap.createBitmap(280,844,Bitmap.Config.ARGB_8888)
                root.draw(Canvas(image));File(dir).mkdirs()
                File(dir,"$name.png").outputStream().use{image.compress(Bitmap.CompressFormat.PNG,100,it)}
                image.recycle()
            }
            settle();screenshot("narrow-initial-"+engine.name)
            click(action(expectedAdd));assertEquals(1,add);settle()
            click(action(activity.getString(R.string.theme_apply)));assertEquals(1,apply);settle()
            val p=action(activity.getString(R.string.epub_loading_preview))
            click(p);assertEquals(1,preview);settle()
            val overflow=checkNotNull(nodes().firstOrNull{
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(activity.getString(R.string.more))==true &&
                    SemanticsActions.OnClick in it.config
            })
            click(overflow)
            fun popupItem()=windowViews().mapNotNull(::findRoot).flatMap{
                it.semanticsOwner.getAllSemanticsNodes(true)
            }.firstOrNull {
                it.config.getOrNull(SemanticsProperties.Text)?.any { t->t.text=="Package test action" } == true &&
                    SemanticsActions.OnClick in it.config
            }
            fun await(condition:()->Boolean) {
                repeat(400){Snapshot.sendApplyNotifications();shadowOf(Looper.getMainLooper()).runOneTask();if(condition())return}
                fail("Timed out waiting for native popup")
            }
            await{popupItem()!=null};assertTrue(checkNotNull(popupItem()!!.config.getOrNull(SemanticsActions.OnClick)?.action)())
            await{more==1&&popupItem()==null}
            settle();screenshot("narrow-actions-"+engine.name)
            click(action(activity.getString(R.string.theme_night)));settle();assertTrue(night.value)
            assertEquals(1,more)
        } finally {
            host.disposeComposition();controller.pause().stop().destroy()
            AppConfig.themeMode=oldMode;AppConfig.isEInkMode=oldInk;UiDesignPreferences.write(activity,old)
        }
    }
    private fun windowViews(): List<View> {
        val type=Class.forName("android.view.WindowManagerGlobal")
        val global=type.getMethod("getInstance").invoke(null)
        val views=type.getDeclaredField("mViews").apply{isAccessible=true}.get(global) as List<*>
        return views.filterIsInstance<View>()
    }
    private fun findRoot(view:View):ViewRootForTest? {
        if(view is ViewRootForTest)return view
        if(view is ViewGroup)for(i in 0 until view.childCount)findRoot(view.getChildAt(i))?.let{return it}
        return null
    }
}
