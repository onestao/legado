package io.legado.app.ui.book.audio

import android.app.Application
import android.content.Intent
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.legado.app.constant.BookType
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.model.AudioPlay
import io.legado.app.service.AudioPlayService
import io.legado.app.testing.captureVerifiedNativeView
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
import java.time.Duration

/** Actual Activity, actual local Room metadata/VM, no real playback or network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE,qualifiers="w360dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeAudioPlayActivityTest {
    @Test fun realMaterialActivityModeAndCatalogBrowseNoPlayback()=verify(UiDesignEngine.MATERIAL_EXPRESSIVE,false)
    @Test fun realMiuixActivityModeAndCatalogBrowseNoPlayback()=verify(UiDesignEngine.MIUIX,true)

    private fun verify(engine:UiDesignEngine,dark:Boolean) {
        assumeTrue(System.getProperty("native.qa.resources.enabled")=="true")
        val app=RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val packageInfo=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if(packageInfo.signatures.isNullOrEmpty())packageInfo.signatures=arrayOf(Signature(byteArrayOf(11,12,13)))
        val old=UiDesignPreferences.read(app)
        val oldTheme=AppConfig.themeMode;val oldInk=AppConfig.isEInkMode
        val book=Book(bookUrl="fixture://audio-play-ui",tocUrl="fixture://cached-toc",origin="fixture://no-source",
            name="Fixture audio",type=BookType.audio,totalChapterNum=26,durChapterIndex=0)
        appDb.bookDao.insert(book)
        appDb.bookChapterDao.insert(*(0..25).map { i->BookChapter(bookUrl=book.bookUrl,url="fixture://chapter/$i",title="Fixture episode $i",index=i,isVolume=i==12) }.toTypedArray())
        val oldBook=AudioPlay.book
        val oldMode=AudioPlay.playMode
        val oldIndex=AudioPlay.durChapterIndex
        val bitmap=Bitmap.createBitmap(360,720,Bitmap.Config.ARGB_8888)
        AppConfig.themeMode=if(dark)"2" else "1";AppConfig.isEInkMode=false
        UiDesignPreferences.write(app,old.copy(engine=engine,glass=false))
        val owner=Robolectric.buildActivity(AudioPlayActivity::class.java,
            Intent(app,AudioPlayActivity::class.java).putExtra("bookUrl",book.bookUrl)).setup()
        try {
            val activity=owner.get()
            val decor=activity.window.decorView
            fun root(v:View):ViewRootForTest? {
                if(v is ViewRootForTest)return v
                if(v is ViewGroup)for(i in 0 until v.childCount)root(v.getChildAt(i))?.let{return it}
                return null
            }
            fun frame(){
                Snapshot.sendApplyNotifications();shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                decor.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(720,View.MeasureSpec.EXACTLY))
                decor.layout(0,0,360,720);decor.draw(Canvas(bitmap))
            }
            fun node(tag:String)=root(decor)?.semanticsOwner?.getAllSemanticsNodes(true)
                ?.firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag)==tag }
            fun await(tag:String):androidx.compose.ui.semantics.SemanticsNode {
                repeat(180) {
                    frame()
                    val n=node(tag)
                    if(n!=null && n.boundsInRoot.width>0 && n.boundsInRoot.height>0 &&
                        AudioPlay.book?.bookUrl==book.bookUrl && AudioPlay.chapterSize==26) return n
                    Thread.sleep(10)
                }
                error("Actual Activity tag not placed: $tag")
            }
            fun click(tag:String){
                val n=await(tag)
                assertTrue(checkNotNull(n.config.getOrNull(SemanticsActions.OnClick)?.action)())
                repeat(12){frame()}
            }
            await("audio-player-top-bar");assertEquals(book.bookUrl,AudioPlay.book?.bookUrl)
            // The old actual mode logic is called; no play command is invoked.
            val initialMode=AudioPlay.playMode
            click("audio-player-mode")
            assertEquals(initialMode.next(),AudioPlay.playMode)
            assertFalse(AudioPlayService.isRun)
            captureVerifiedNativeView(decor, "native-audio-activity-${engine.name}-$dark-player")
            click("audio-feature-catalog")
            await("player-catalog-page")
            click("player-catalog-next")
            await("player-catalog-row:12")
            assertEquals(0,AudioPlay.durChapterIndex)
            assertFalse(AudioPlayService.isRun)
            captureVerifiedNativeView(decor, "native-audio-activity-${engine.name}-$dark-catalog")
            click("speed-popup-close")
            await("audio-control-dock")
            assertFalse(AudioPlayService.isRun)
            captureVerifiedNativeView(decor, "native-audio-activity-${engine.name}-$dark-returned")
        } finally {
            owner.pause().stop().destroy();bitmap.recycle()
            appDb.bookDao.delete(book)
            AudioPlay.book=oldBook;AudioPlay.playMode=oldMode;AudioPlay.durChapterIndex=oldIndex
            UiDesignPreferences.write(app,old);AppConfig.themeMode=oldTheme;AppConfig.isEInkMode=oldInk
        }
    }
}
