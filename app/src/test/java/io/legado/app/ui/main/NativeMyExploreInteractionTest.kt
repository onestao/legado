package io.legado.app.ui.main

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
import io.legado.app.constant.PreferKey
import io.legado.app.databinding.ItemFindBookBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.ui.main.explore.bindClassicSourceCard
import io.legado.app.ui.main.my.*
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
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeMyExploreInteractionTest {
    @Before fun nativeOnly() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
    }
    @Test fun materialRealGroupedRows() = verifyMy(UiDesignEngine.MATERIAL_EXPRESSIVE,false)
    @Test fun miuixRealGroupedRowsDark() = verifyMy(UiDesignEngine.MIUIX,true)
    private fun verifyMy(engine:UiDesignEngine, night:Boolean) {
        val owner=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity=owner.get()
        val oldMode=AppConfig.themeMode; val oldInk=AppConfig.isEInkMode
        val prefs=activity.defaultSharedPreferences
        val keys=UiDesignPreferences.keys+PreferKey.themeMode
        val saved=prefs.all.filterKeys {it in keys}
        val host=ComposeView(activity); val root=FrameLayout(activity)
        root.addView(host,FrameLayout.LayoutParams(420,720)); activity.setContentView(root)
        val calls=mutableListOf<String>()
        val query=mutableStateOf("")
        val web=mutableStateOf(MyWebServiceUiState(false,"Off"))
        val sections=listOf(
            MySettingsSectionModel("Rules", listOf(MySettingsRowModel("bookSourceManage","Sources"),MySettingsRowModel("dictRuleManage","Dictionary"))),
            MySettingsSectionModel("Services",listOf(MySettingsRowModel("webService","Web","",MySettingsRowKind.WebService))),
            MySettingsSectionModel("Additional", listOf(MySettingsRowModel("rssSourceManage","RSS source"), MySettingsRowModel("ai_setting","AI options"))),
        )
        val search=listOf(MySettingsSubSearchItem("bookSourceManage","Unique nested result","","target","owner"))
        try {
            val mode=if(night) "2" else "1"
            prefs.edit().putString(PreferKey.themeMode,mode).commit()
            AppConfig.themeMode=mode; AppConfig.isEInkMode=false
            UiDesignPreferences.write(activity,UiDesignPreferences.read(activity).copy(engine=engine,
                colorMode=UiDesignColorMode.SEED,seedArgb=0xff6750a4.toInt(),glass=false))
            host.setContent { LegadoComposeTheme {
                MySettingsScreen(sections,search,query.value,"Light",web.value,MyWebServiceUiState(false,"Off"),
                    {},{calls+="switch";web.value=web.value.copy(checked=it)},{calls+="details"},
                    {},{}, {key,target->calls+="$key:${target?.key ?: ""}"})
            }}
            fun settle() {repeat(12){
                Snapshot.sendApplyNotifications();shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                root.measure(View.MeasureSpec.makeMeasureSpec(420,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(720,View.MeasureSpec.EXACTLY));root.layout(0,0,420,720)
            }}
            fun nodeTag(tag:String)=checkNotNull(findRoot(host)).semanticsOwner.getAllSemanticsNodes(true)
                .firstOrNull{it.config.getOrNull(SemanticsProperties.TestTag)==tag}
            fun click(tag:String) {
                val node=checkNotNull(nodeTag(tag)){"Missing real node $tag"}
                assertTrue(node.boundsInRoot.width>0f)
                val action=checkNotNull(node.config.getOrNull(SemanticsActions.OnClick)?.action)
                assertTrue(action())
                settle()
            }
            settle()
            assertNotNull(nodeTag("my-section:0")); assertNotNull(nodeTag("my-section:1"))
            frame(root,"my-${engine.name}-${if(night) "dark" else "light"}")
            click("my-row:bookSourceManage"); click("my-row:webService"); click("my-switch:webService")
            assertEquals(listOf("bookSourceManage:","details","switch"),calls)
            assertTrue(web.value.checked)
            query.value="Unique nested result";settle()
            assertNull(nodeTag("my-row:webService"))
            click("my-row:bookSourceManage")
            assertEquals("bookSourceManage:target",calls.last())
            query.value="";settle()
            assertNotNull(nodeTag("my-row:webService"))
            query.value="RSS source"; settle()
            assertTrue(checkNotNull(nodeTag("my-row:rssSourceManage")).boundsInRoot.width > 0f)
            frame(root,"my-rss-${engine.name}")
            query.value="AI options"; settle()
            assertTrue(checkNotNull(nodeTag("my-row:ai_setting")).boundsInRoot.width > 0f)
            frame(root,"my-ai-${engine.name}")
        } finally {
            host.disposeComposition();owner.pause().stop().destroy()
            AppConfig.themeMode=oldMode;AppConfig.isEInkMode=oldInk
            prefs.edit().also { e -> keys.forEach {e.remove(it)}
                saved.forEach{(k,v)->when(v){
                    is String->e.putString(k,v);is Int->e.putInt(k,v);is Boolean->e.putBoolean(k,v)
                    is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*>->e.putStringSet(k,v.filterIsInstance<String>().toSet())
                    else->Unit
                }}
            }.commit()
        }
    }
    @Test fun realClassicSourceBindingResetsRecycledArrow() {
        val owner=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity=owner.get(); val oldInk=AppConfig.isEInkMode
        try {
            AppConfig.isEInkMode=true // deterministic native immediate rendering
            val binding=ItemFindBookBinding.inflate(activity.layoutInflater)
            activity.setContentView(binding.root)
            binding.root.setPadding(16,10,16,0)
            binding.tvName.text="Source A"
            bindClassicSourceCard(binding,activity,"A",false)
            assertEquals(0f,binding.ivStatus.rotation,0f)
            val first=binding.root.background
            bindClassicSourceCard(binding,activity,"A",true)
            assertEquals(90f,binding.ivStatus.rotation,0f)
            assertNotSame(first,binding.root.background)
            assertEquals(16,binding.root.paddingLeft)
            binding.root.measure(View.MeasureSpec.makeMeasureSpec(420,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(240,View.MeasureSpec.EXACTLY))
            binding.root.layout(0,0,420,240)
            frame(binding.root,"classic-source-expanded")
            bindClassicSourceCard(binding,activity,"B",false)
            assertEquals(0f,binding.ivStatus.rotation,0f)
            assertEquals("B",binding.ivStatus.tag)
            assertEquals(10,binding.root.paddingTop)
        } finally {AppConfig.isEInkMode=oldInk;owner.pause().stop().destroy()}
    }
    private fun findRoot(v:View):ViewRootForTest? {
        if(v is ViewRootForTest)return v
        if(v is ViewGroup)for(i in 0 until v.childCount)findRoot(v.getChildAt(i))?.let{return it}
        return null
    }
    private fun frame(view:View,name:String){
        val out=System.getProperty("native.qa.preview.dir")?.let(::File)?:return
        out.mkdirs()
        val bmp=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
        try {view.draw(Canvas(bmp));File(out,"$name.png").outputStream().use{assertTrue(bmp.compress(Bitmap.CompressFormat.PNG,100,it))}}
        finally{bmp.recycle()}
    }
}
