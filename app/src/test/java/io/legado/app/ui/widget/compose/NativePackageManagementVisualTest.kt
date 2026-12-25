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
import io.legado.app.help.config.ShareNoteTemplateManager
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiDesignSettings
import io.legado.app.ui.config.EpubLoadingTemplateManageScreen
import io.legado.app.ui.config.ShareNoteTemplateManageScreen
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

/** Two real callers of AppPackageManageScreen/AppPackageManageItemCard, using
 * actual built-in loading artworks and actual ShareNote model in a test host. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE,
    qualifiers="zh-rCN-w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativePackageManagementVisualTest {
    @Test fun materialActualEpubPackagePage()=verify(UiDesignEngine.MATERIAL_EXPRESSIVE,true)
    @Config(qualifiers="zh-rCN-w390dp-h844dp-night-mdpi")
    @Test fun miuixActualShareTemplatePage()=verify(UiDesignEngine.MIUIX,false)

    @Config(qualifiers="zh-rCN-w390dp-h844dp-night-mdpi")
    @Test fun miuixActualEpubPackagePage()=verify(UiDesignEngine.MIUIX,true)
    @Test fun materialActualShareTemplatePage()=verify(UiDesignEngine.MATERIAL_EXPRESSIVE,false)

    private fun verify(engine:UiDesignEngine,epub:Boolean) {
        assumeTrue(System.getProperty("native.qa.resources.enabled")=="true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val controller=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity=controller.get(); val root=FrameLayout(activity)
        // Native fixture is intentionally zh-CN. Catch accidental mismatched
        // generated R and resources APK instead of passing a wrong-word UI.
        assertEquals("应用", activity.getString(R.string.theme_apply))
        assertEquals("添加加载模板", activity.getString(R.string.epub_loading_add))
        assertEquals("夜间主题", activity.getString(R.string.theme_night))
        val host=ComposeView(activity).apply{id=View.generateViewId()}
        root.addView(host,FrameLayout.LayoutParams(-1,-1));activity.setContentView(root)
        val old=UiDesignPreferences.read(activity);val oldMode=AppConfig.themeMode;val oldInk=AppConfig.isEInkMode
        val selected=mutableStateOf("")
        val night=mutableStateOf(false)
        val shareStyle=mutableStateOf(ShareNoteTemplateManager.ShareStyle())
        val shareEntry=ShareNoteTemplateManager.Entry(ShareNoteTemplateManager.Meta(name="内置摘录模板"),ShareNoteTemplateManager.Source.BUILTIN,"builtin")
        var added=0;var previewed=0;var applied=0;var moreInvoked=0;var disabledInvoked=0;var changedStyle=0
        try{
            AppConfig.isEInkMode=false;AppConfig.themeMode=if(engine==UiDesignEngine.MIUIX)"2" else "1"
            UiDesignPreferences.write(activity,UiDesignSettings(engine=engine,colorMode=UiDesignColorMode.SEED,seedArgb=0xff983b42.toInt(),uiFontScale=10))
            host.setLegadoContent {
                val actions=listOf(
                    AppManagementMenuAction("管理模板", checked=true, onClick={moreInvoked++}),
                    AppManagementMenuAction("禁用操作", enabled=false, onClick={disabledInvoked++})
                )
                if(epub) EpubLoadingTemplateManageScreen(EpubLoadingTemplate.builtins,selected.value,night.value,
                    onNightChanged={night.value=it},onApply={selected.value=it.id;applied++},
                    onPreview={previewed++},onMoreActions={actions},onAdd={added++})
                else ShareNoteTemplateManageScreen(listOf(shareEntry),selected.value,shareStyle.value,emptyMap(),
                    onApply={selected.value=it.dirName;applied++},onStyleChange={shareStyle.value=it;changedStyle++},
                    onEdit={previewed++},onMoreActions={actions},onAddClick={added++})
            }
            fun settle(){repeat(24){
                Snapshot.sendApplyNotifications();shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                root.measure(View.MeasureSpec.makeMeasureSpec(390,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(844,View.MeasureSpec.EXACTLY))
                root.layout(0,0,390,844)
            }}
            settle()
            System.getProperty("native.qa.preview.dir")?.let{dir->
                val b=Bitmap.createBitmap(390,844,Bitmap.Config.ARGB_8888);root.draw(Canvas(b));File(dir).mkdirs()
                File(dir,if(epub)"actual-epub-packages.png" else "actual-share-template.png").outputStream().use{b.compress(Bitmap.CompressFormat.PNG,100,it)}
                b.recycle()
            }
            fun nodes()=checkNotNull(findRoot(host)).semanticsOwner.getAllSemanticsNodes(true)
            fun clickLabel(label:String){
                val hit=checkNotNull(nodes().firstOrNull{ n->n.config.getOrNull(SemanticsProperties.Text)?.any{it.text==label}==true&&n.config.getOrNull(SemanticsActions.OnClick)!=null}){"Missing live $label"}
                println("Actual $label visible=${hit.boundsInRoot} touch=${hit.touchBoundsInRoot}")
                run {
                    assertTrue(hit.touchBoundsInRoot.height>=47f)
                    assertTrue(hit.touchBoundsInRoot.width>=47f)
                }
                assertTrue(checkNotNull(hit.config.getOrNull(SemanticsActions.OnClick)?.action)());settle()
            }
            clickLabel(activity.getString(if(epub)R.string.epub_loading_add else R.string.theme_add));assertEquals(1,added)
            clickLabel(activity.getString(R.string.theme_apply));assertEquals(1,applied)
            val more = checkNotNull(nodes().firstOrNull {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(activity.getString(R.string.more)) == true &&
                    it.config.getOrNull(SemanticsActions.OnClick) != null
            })
            assertTrue(more.touchBoundsInRoot.height >= 47f)
            assertTrue(checkNotNull(more.config.getOrNull(SemanticsActions.OnClick)?.action)())
            fun popupNodes() = windowViews().mapNotNull(::findRoot).flatMap {
                it.semanticsOwner.getAllSemanticsNodes(true)
            }
            fun popupItem(label: String) = popupNodes().firstOrNull {
                it.config.getOrNull(SemanticsProperties.Text)?.any { value -> value.text == label } == true &&
                    it.config.getOrNull(SemanticsActions.OnClick) != null
            }
            fun await(condition: () -> Boolean) {
                repeat(400) {
                    Snapshot.sendApplyNotifications()
                    shadowOf(Looper.getMainLooper()).runOneTask()
                    if (condition()) return
                }
                fail("Package overflow did not reach expected state")
            }
            await { popupItem("管理模板") != null }
            assertTrue(SemanticsProperties.Disabled in checkNotNull(popupItem("禁用操作")).config)
            checkNotNull(popupItem("禁用操作")).config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
            assertEquals(0,disabledInvoked)
            val liveAction = checkNotNull(popupItem("管理模板"))
            assertEquals(true,liveAction.config.getOrNull(SemanticsProperties.Selected))
            assertTrue(checkNotNull(liveAction.config.getOrNull(SemanticsActions.OnClick)?.action)())
            await { moreInvoked == 1 && popupItem("管理模板") == null }
            assertEquals(1,moreInvoked)
            settle()
            if(!epub) {
                val next = ShareNoteTemplateManager.stylePalettes.first { it.id != shareStyle.value.paletteId }
                clickLabel(next.name)
                assertEquals(next.id, shareStyle.value.paletteId)
                assertEquals(1,changedStyle)
            }
            if(epub){clickLabel(activity.getString(R.string.epub_loading_preview));assertEquals(1,previewed)
                clickLabel(activity.getString(R.string.theme_night));assertTrue(night.value)}
        }finally{
            host.disposeComposition();controller.pause().stop().destroy()
            AppConfig.themeMode=oldMode;AppConfig.isEInkMode=oldInk;UiDesignPreferences.write(activity,old)
        }
    }

    private fun windowViews(): List<View> {
        val type = Class.forName("android.view.WindowManagerGlobal")
        val global = type.getMethod("getInstance").invoke(null)
        val views = type.getDeclaredField("mViews").apply { isAccessible = true }.get(global) as List<*>
        return views.filterIsInstance<View>()
    }

    private fun findRoot(view:View):ViewRootForTest?{
        if(view is ViewRootForTest)return view
        if(view is ViewGroup)repeat(view.childCount){i->findRoot(view.getChildAt(i))?.let{return it}}
        return null
    }
}
