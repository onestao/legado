package io.legado.app.ui.book.read.config

import android.app.Application
import android.content.Intent
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.help.book.highlight.HighlightRule
import io.legado.app.help.book.highlight.HighlightRules
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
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
@Config(sdk=[28], qualifiers="zh-rCN-w390dp-h820dp-mdpi", application=Application::class, manifest=Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeHighlightRuleEditComposeTest {
    private val app get() = RuntimeEnvironment.getApplication()
    @Before fun nativeOnly() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val fixture = checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if (fixture.signatures.isNullOrEmpty()) fixture.signatures = arrayOf(Signature(byteArrayOf(11,12,13)))
    }
    @Test fun materialSaveAndDraft() = exercise(UiDesignEngine.MATERIAL_EXPRESSIVE, false, 390, 820, true)
    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-mdpi")
    fun narrowMiuixCancel() = exercise(UiDesignEngine.MIUIX, true, 320, 640, false)

    private fun exercise(engine: UiDesignEngine, dark: Boolean, width: Int, height: Int, save: Boolean) {
        val mode=if(dark) "2" else "1"
        app.defaultSharedPreferences.edit().putString(PreferKey.themeMode, mode).commit()
        AppConfig.themeMode=mode
        AppConfig.isEInkMode=false
        UiDesignPreferences.write(app, UiDesignPreferences.read(app).copy(engine=engine,
            colorMode=UiDesignColorMode.SEED, seedArgb=0xff983b42.toInt(), uiFontScale=10, glass=false))
        val original=HighlightRule(id="fixture-highlight-edit",name="编辑测试",keyword="测试",global=false,bookUrl="fixture://book")
        val store=HighlightRules.store
        assertTrue(store.directory.absolutePath.startsWith(app.filesDir.absolutePath))
        store.put(original)
        val owner=Robolectric.buildActivity(HighlightRuleEditActivity::class.java,
            Intent(app,HighlightRuleEditActivity::class.java).putExtra("id",original.id)).setup()
        var activity=owner.get()
        var root=activity.findViewById<ViewGroup>(android.R.id.content)
        fun views(v:View):List<View> = listOf(v) + if(v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
        fun nodes()=views(root).filterIsInstance<ViewRootForTest>().flatMap { it.semanticsOwner.getAllSemanticsNodes(false) }
        fun tagged(tag:String)=nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag)==tag }
        fun settle() {
            repeat(4) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
                root.layout(0,0,width,height)
            }
        }
        fun await(label:String,check:()->Boolean) {
            repeat(100) { settle(); if(check()) return; Thread.sleep(20) }
            fail("Missing actual $label: ${nodes().map { it.config.toString() }}")
        }
        fun screenshot(name:String) {
            System.getProperty("native.qa.preview.dir")?.let { path ->
                val bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
                try {
                    root.draw(Canvas(bitmap))
                    File(path).mkdirs()
                    File(File(path),"$name-$engine-$width.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
                } finally { bitmap.recycle() }
            }
        }
        fun edit(tag:String,text:String) {
            val field = checkNotNull(tagged(tag))
            assertTrue(checkNotNull(field.config.getOrNull(SemanticsActions.SetText)?.action)(AnnotatedString(text)))
        }
        fun name()=tagged("highlight-name")?.config?.getOrNull(SemanticsProperties.EditableText)?.text
        try {
            await("original editable field") { name()==original.name && tagged("highlight-name")?.config?.getOrNull(SemanticsActions.SetText)!=null }
            assertNotNull(activity.findViewById<View>(R.id.compose_root))
            screenshot("actual-highlight-edit")
            edit("highlight-name","修改后")
            await("edited name") { name()=="修改后" }
            edit("highlight-name","x".repeat(513))
            settle()
            assertEquals("修改后",name())
            edit("highlight-keyword","替换测试")
            await("edited keyword") { tagged("highlight-keyword")?.config?.getOrNull(SemanticsProperties.EditableText)?.text=="替换测试" }
            assertEquals(original,store.all().single { it.id==original.id })
            val web=views(root).filterIsInstance<WebView>().single()
            assertFalse(web.settings.javaScriptEnabled)
            assertFalse(web.settings.allowFileAccess)
            assertFalse(web.settings.allowContentAccess)
            assertTrue(web.settings.blockNetworkLoads)
            if(save) {
                owner.recreate()
                activity=owner.get()
                root=activity.findViewById(android.R.id.content)
                await("draft restoration") { name()=="修改后" }
                screenshot("actual-highlight-restored")
                val saveNode=nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(app.getString(R.string.action_save))==true }
                assertNotNull("Save label present",saveNode)
                val center=saveNode!!.boundsInRoot.center
                assertTrue("Actual save target visible", center.x > 0 && center.y > 0)
                val dispatch=views(root).filterIsInstance<ViewRootForTest>().first().view
                val now=SystemClock.uptimeMillis()
                listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP).forEachIndexed { index, action ->
                    val event=MotionEvent.obtain(now,now+index*50L,action,center.x,center.y,0)
                    try { dispatch.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                await("actual update") { store.all().single { it.id==original.id }.name=="修改后" }
                val saved=store.all().single { it.id==original.id }
                assertEquals("替换测试",saved.keyword)
                assertEquals(original.bookUrl,saved.bookUrl)
                assertFalse(saved.global)
            } else {
                activity.finish()
                settle()
                assertEquals(original,store.all().single { it.id==original.id })
            }
        } finally { owner.pause().stop().destroy() }
    }
}
