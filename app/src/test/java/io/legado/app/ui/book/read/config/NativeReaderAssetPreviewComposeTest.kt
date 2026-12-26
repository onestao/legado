package io.legado.app.ui.book.read.config

import android.app.Application
import android.content.Intent
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.help.reader.ReaderAsset
import io.legado.app.help.reader.ReaderAssetReferences
import io.legado.app.help.reader.ReaderAssets
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.utils.defaultSharedPreferences
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowWebView
import org.robolectric.util.ReflectionHelpers.ClassParameter
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx
import java.io.File
import java.security.MessageDigest
import java.time.Duration

/** Actual preview Activity/Compose chrome/native WebView, synthetic local assets.
 * Does not claim that Robolectric renders Chromium image/font content as a device does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28], qualifiers="zh-rCN-w390dp-h820dp-mdpi", application=Application::class, manifest=Config.NONE,
    shadows=[ReaderAssetPreviewGeometryShadow::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeReaderAssetPreviewComposeTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val image = java.util.Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAGAAAABACAYAAADlNHIOAAAAvElEQVR4nO3RQQ3DQBAEwQNiOgYTQkFhSsaSgLjHadX12HfvqNb73L+duz7frav31+kH6n0AANp9AADafQAA2n0AANp9AADafQAA2n0AANr9NX3A9D4AAO0+AADtPgAA7T4AAO0+AADtPgAA7T4AAO0+gNMA0wdM7wMA0O4DANDuAwDQ7gMA0O4DANDuAwDQ7gMA0O4DOA0wfcD0PgAA7T4AAO0+AADtPgAA7T4AAO0+AADtPgAA7T6Aw/0/zYHXZzzw1lcAAAAASUVORK5CYII=")
    private val otherImage = java.util.Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGM446L0HwAFRAIySgkJDAAAAABJRU5ErkJggg==")

    @Before fun nativeOnly() {
        check(System.getProperty("native.qa.resources.enabled") == "true")
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val fixture=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if(fixture.signatures.isNullOrEmpty())fixture.signatures=arrayOf(Signature(byteArrayOf(11,12,14)))
    }

    private fun configure(engine:UiDesignEngine,dark:Boolean,fontScale:Int=10) {
        val mode=if(dark)"2" else "1"
        assertTrue(app.defaultSharedPreferences.edit().putString(PreferKey.themeMode,mode).commit())
        AppConfig.themeMode=mode
        AppConfig.isEInkMode=false
        UiDesignPreferences.write(app, UiDesignPreferences.read(app).copy(engine=engine,
            colorMode=UiDesignColorMode.SEED,seedArgb=0xff983b42.toInt(),uiFontScale=fontScale,glass=false))
    }
    private fun hash(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString(""){"%02x".format(it)}
    private fun importFixture(bytes:ByteArray,name:String):ReaderAsset {
        val id=hash(bytes)
        assertNull("Fixture asset must not preexist",ReaderAssets.store.find(id))
        return ReaderAssets.store.import(bytes.inputStream(),name,id)
    }
    private fun views(v:View):List<View> = listOf(v) +
        if(v is ViewGroup)(0 until v.childCount).flatMap{views(v.getChildAt(it))} else emptyList()
    private fun settle(root:View,width:Int,height:Int) {
        repeat(4){
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
            root.layout(0,0,width,height)
        }
    }
    private fun await(label:String,root:View,width:Int,height:Int,check:()->Boolean) {
        repeat(120){settle(root,width,height);if(check())return;Thread.sleep(20)}
        fail("Missing real $label; native views=" + views(root).filterIsInstance<WebView>().map { "${it.width}x${it.height}; measured=${it.measuredWidth}x${it.measuredHeight}; attached=${it.isAttachedToWindow}" })
    }
    private fun capture(root:View,width:Int,height:Int,name:String) {
        System.getProperty("native.qa.preview.dir")?.let{path->
            val bmp=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
            try{
                root.draw(Canvas(bmp))
                File(path).mkdirs()
                File(path,"$name.png").outputStream().use{assertTrue(bmp.compress(Bitmap.CompressFormat.PNG,100,it))}
            }finally{bmp.recycle()}
        }
    }
    private fun request(url:String,method:String="GET")=object:WebResourceRequest{
        override fun getUrl():Uri=Uri.parse(url)
        override fun isForMainFrame()=false
        override fun isRedirect()=false
        override fun hasGesture()=false
        override fun getMethod()=method
        override fun getRequestHeaders():MutableMap<String,String> = hashMapOf()
    }
    private fun assertSafeWebView(web:WebView,asset:ReaderAsset,expected:ByteArray) {
        assertFalse(web.settings.javaScriptEnabled)
        assertFalse(web.settings.allowFileAccess)
        assertFalse(web.settings.allowContentAccess)
        assertTrue(web.settings.blockNetworkLoads)
        val holder=checkNotNull(web.parent as? View)
        assertTrue("Actual Compose interop holder is laid out: ${holder.width}x${holder.height}",
            holder.width>0&&holder.height>0)
        assertTrue("Actual native WebView is laid out: ${web.width}x${web.height}, measured=${web.measuredWidth}x${web.measuredHeight}",
            web.width>0&&web.height>0)
        assertTrue("WebView stays inside its Compose holder",web.width<=holder.width&&web.height<=holder.height)
        val local=ReaderAssetReferences.url(asset.id)
        val client=checkNotNull(web.webViewClient)
        val response=checkNotNull(client.shouldInterceptRequest(web,request(local)))
        assertEquals(asset.mimeType,response.mimeType)
        assertArrayEquals(expected,checkNotNull(response.data).use{it.readBytes()})
        val head=checkNotNull(client.shouldInterceptRequest(web,request(local,"HEAD")))
        assertArrayEquals(byteArrayOf(),checkNotNull(head.data).use{it.readBytes()})
        for(req in listOf(request(local,"POST"),request("https://fixture.invalid/external"),
            request(local+"?query=not-allowed"),request("file:///fixture-private"))){
            val blocked=checkNotNull(client.shouldInterceptRequest(web,req))
            assertArrayEquals(byteArrayOf(),checkNotNull(blocked.data).use{it.readBytes()})
        }
        assertTrue(client.shouldOverrideUrlLoading(web,request("https://fixture.invalid/nav")))
    }
    private fun nodes(root:View)=views(root).filterIsInstance<ViewRootForTest>().flatMap{it.semanticsOwner.getAllSemanticsNodes(false)}
    private fun checkInfo(root:View,info:String, title:String) {
        assertTrue("Actual asset title visible",nodes(root).any{
            it.config.getOrNull(SemanticsProperties.Text)?.any{it.text==title}==true
        })
        val node=nodes(root)
            .singleOrNull{it.config.getOrNull(SemanticsProperties.TestTag)=="reader-asset-preview-info"}
        assertNotNull("Actual Compose metadata present",node)
        assertTrue(node!!.config.getOrNull(SemanticsProperties.Text)?.any{it.text.contains(info)}==true)
    }

    @Test fun materialImagePreviewExactLocalResourceAndRecreateReleasesOldRenderer() {
        configure(UiDesignEngine.MATERIAL_EXPRESSIVE,false)
        val asset=importFixture(image,"Synthetic <image>")
        val other=importFixture(otherImage,"Different fixture image")
        val owner=Robolectric.buildActivity(ReaderAssetPreviewActivity::class.java,
            Intent(app,ReaderAssetPreviewActivity::class.java).putExtra("assetId",asset.id)).setup()
        var activity=owner.get()
        var root=activity.findViewById<ViewGroup>(android.R.id.content)
        try {
            await("image preview",root,390,820){views(root).filterIsInstance<WebView>().singleOrNull()?.let { it.tag is String && it.width>0 && it.height>0 } == true}
            assertNotNull(activity.findViewById<View>(R.id.compose_root))
            val first=views(root).filterIsInstance<WebView>().single()
            checkInfo(root,"96 × 64",asset.name)
            assertTrue((first.tag as String).contains(ReaderAssetReferences.url(asset.id)))
            val doc=Jsoup.parse(first.tag as String)
            assertEquals(asset.name,doc.select("img").single().attr("alt"))
            assertTrue(doc.select("script").isEmpty())
            assertSafeWebView(first,asset,image)
            val blocked=checkNotNull(checkNotNull(first.webViewClient).shouldInterceptRequest(first,
                request(ReaderAssetReferences.url(other.id))))
            assertArrayEquals(byteArrayOf(),checkNotNull(blocked.data).use{it.readBytes()})
            capture(root,390,820,"reader-asset-preview-material-image")
            owner.recreate()
            activity=owner.get();root=activity.findViewById(android.R.id.content)
            await("recreated image preview",root,390,820){views(root).filterIsInstance<WebView>().singleOrNull()?.let { it.tag is String && it.width>0 && it.height>0 } == true}
            assertTrue("Old native WebView released",shadowOf(first).wasDestroyCalled())
            val second=views(root).filterIsInstance<WebView>().single()
            assertNotSame(first,second)
            assertSafeWebView(second,asset,image)
            assertArrayEquals(image,ReaderAssets.store.verifiedBytes(asset.id))
        } finally {
            owner.pause().stop().destroy()
            ReaderAssets.store.delete(asset.id);ReaderAssets.store.delete(other.id)
        }
    }

    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-mdpi")
    fun miuixDarkNarrowFontPreviewKeepsNativeSampleAndSafeLocalWebView() {
        configure(UiDesignEngine.MIUIX,true,14)
        val font=File("src/main/assets/font/number.ttf").readBytes()
        val asset=importFixture(font,"Synthetic font preview")
        val owner=Robolectric.buildActivity(ReaderAssetPreviewActivity::class.java,
            Intent(app,ReaderAssetPreviewActivity::class.java).putExtra("assetId",asset.id)).setup()
        val activity=owner.get();val root=activity.findViewById<ViewGroup>(android.R.id.content)
        try {
            await("font preview",root,320,640){views(root).filterIsInstance<WebView>().singleOrNull()?.let { it.tag is String && it.width>0 && it.height>0 } == true}
            val web=views(root).filterIsInstance<WebView>().single()
            checkInfo(root,activity.getString(R.string.reader_assets_fonts),asset.name)
            val html=web.tag as String
            assertTrue(html.contains(ReaderAssetReferences.fontFamily(asset.id)))
            assertTrue(html.contains(ReaderAssetReferences.url(asset.id)))
            assertTrue(html.contains(activity.getString(R.string.reader_assets_font_sample).substringBefore('\n')))
            assertSafeWebView(web,asset,font)
            capture(root,320,640,"reader-asset-preview-miuix-font")
            // Miuix labels the actual child Icon and owns OnClick on the
            // native IconButton parent. Resolve that exact labeled control,
            // never substitute Activity back/finish or an arbitrary action.
            val label=activity.getString(R.string.back)
            val labeled=nodes(root).filter{
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label)==true
            }
            val back=labeled.flatMap{node->generateSequence(node){it.parent}.toList()}
                .filter{it.config.getOrNull(SemanticsActions.OnClick)!=null}.distinctBy{it.id}
                .singleOrNull()
            assertNotNull("Actual labeled Miuix back IconButton",back)
            assertTrue("Actual back touch target has positive geometry",back!!.touchBoundsInRoot.width>0&&back.touchBoundsInRoot.height>0)
            assertTrue(checkNotNull(back.config.getOrNull(SemanticsActions.OnClick)?.action)())
            settle(root,320,640)
            assertTrue(activity.isFinishing)
            assertArrayEquals(font,ReaderAssets.store.verifiedBytes(asset.id))
        } finally {owner.pause().stop().destroy();ReaderAssets.store.delete(asset.id)}
    }

    @Test fun missingAssetFinishesWithoutNativeRendererOrStoreMutation() {
        configure(UiDesignEngine.MATERIAL_EXPRESSIVE,false)
        val absent="f".repeat(64)
        assertNull(ReaderAssets.store.find(absent))
        val before=ReaderAssets.store.library()
        // onCreate genuinely starts the lifecycle-owned, IO-backed asset
        // lookup. A missing resource may finish before the window resumes;
        // never force that already-finishing host through visible()/resize.
        val owner=Robolectric.buildActivity(ReaderAssetPreviewActivity::class.java,
            Intent(app,ReaderAssetPreviewActivity::class.java).putExtra("assetId",absent)).create()
        val activity=owner.get()
        val root=activity.findViewById<ViewGroup>(android.R.id.content)
        try{
            System.err.println("Missing asset preview: created; waiting for actual onCreate lookup")
            assertNotNull(activity.findViewById<View>(R.id.compose_root))
            val main=shadowOf(Looper.getMainLooper())
            for(attempt in 0 until 120){
                assertTrue("Missing asset never attaches a renderer",views(root).filterIsInstance<WebView>().isEmpty())
                if(activity.isFinishing)break
                Snapshot.sendApplyNotifications()
                repeat(4){ if(!activity.isFinishing) main.runOneTask() }
                Thread.sleep(20)
            }
            assertTrue("Missing asset must finish its actual Activity without test-driven finish",activity.isFinishing)
            assertTrue(views(root).filterIsInstance<WebView>().isEmpty())
            assertNull(ReaderAssets.store.find(absent))
            assertEquals(before,ReaderAssets.store.library())
            System.err.println("Missing asset preview: verified real finish before window resume and unchanged store")
        }finally{owner.destroy()}
    }
}


/** Robolectric lacks a Chromium provider to implement native measure/frame calls.
 * Same geometry-only bridge as PagingWebViewShadow; no renderer, network, client,
 * security setting, HTML, or destroy callback is supplied or altered by this shadow.
 * The parent AndroidView still measures and places this actual view. */
@Implements(WebView::class)
class ReaderAssetPreviewGeometryShadow : ShadowWebView() {
    @RealObject private lateinit var realWebView:WebView

    @Implementation
    protected fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int) {
        View::class.java.getDeclaredMethod("setMeasuredDimension",Int::class.javaPrimitiveType,Int::class.javaPrimitiveType)
            .apply { isAccessible=true }.invoke(realWebView,
                View.MeasureSpec.getSize(widthMeasureSpec), View.MeasureSpec.getSize(heightMeasureSpec))
    }

    @Implementation
    protected fun setFrame(left:Int,top:Int,right:Int,bottom:Int):Boolean =
        Shadow.directlyOn(realWebView,View::class.java,"setFrame",
            ClassParameter.from(Int::class.javaPrimitiveType!!,left),
            ClassParameter.from(Int::class.javaPrimitiveType!!,top),
            ClassParameter.from(Int::class.javaPrimitiveType!!,right),
            ClassParameter.from(Int::class.javaPrimitiveType!!,bottom))
}
