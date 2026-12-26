package io.legado.app.ui.book.audio

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.room.Room
import io.legado.app.R
import io.legado.app.constant.Status
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.testing.captureVerifiedNativeView
import io.legado.app.ui.book.read.PlayerBackdropOwner
import io.legado.app.ui.book.read.PlayerBackdropOwnerKey
import io.legado.app.ui.book.read.PlayerCoverIdentity
import io.legado.app.ui.book.read.ReadAloudChapterBrowseRow
import io.legado.app.ui.book.read.ReadAloudChapterPageRequest
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import kotlinx.coroutines.CompletableDeferred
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

/** The real audiobook inline modal + actual Room DAO. A controlled suspension
 * exposes the formerly one-frame loading state for assertions. This test is
 * deliberately ordinary material / paused media; actual GPU optics are separate. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28], application=Application::class, manifest=Config.NONE, qualifiers="w360dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeAudioCatalogStabilityTest {
    @Test fun materialCatalogPagingKeepsFrameAndBackground() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE, false)
    @Test fun miuixCatalogPagingKeepsFrameAndBackground() = verify(UiDesignEngine.MIUIX, true)

    private fun verify(engine: UiDesignEngine, dark: Boolean) {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        val app = RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = owner.get()
        val oldDesign = UiDesignPreferences.read(activity)
        val oldTheme = AppConfig.themeMode
        val oldInk = AppConfig.isEInkMode
        val host = ComposeView(activity)
        val frame = Bitmap.createBitmap(360, 720, Bitmap.Config.ARGB_8888)
        val bookUrl = "fixture://catalog"
        val requests = mutableListOf<ReadAloudChapterPageRequest>()
        val selected = mutableListOf<ReadAloudChapterBrowseRow>()
        val media = mutableListOf<String>()
        var complete: CompletableDeferred<Unit>? = null
        var full = 0
        val state = mutableStateOf(AudioPlayerUiState(bookUrl=bookUrl,title="Fixture audio",
            chapterTitle="Chapter 13", chapterIndex=13, chapterUrl="$bookUrl/13",
            realChapterCount=26, simulatedCount=26, ready=true,status=Status.PAUSE,
            cover=PlayerCoverIdentity("Fixture audio","Fixture author",null,null,false,null)))
        val clock = mutableStateOf(AudioPlayerClock(15000,60000,30000))
        try {
            AppConfig.themeMode = if (dark) "2" else "1"
            AppConfig.isEInkMode = false
            UiDesignPreferences.write(activity,oldDesign.copy(engine=engine,colorMode=UiDesignColorMode.SEED,
                seedArgb=0xffa92525.toInt(),glass=false))
            db.bookDao.insert(Book(bookUrl=bookUrl,name="Fixture audio"))
            db.bookChapterDao.insert(*(0..25).map { i ->
                BookChapter(bookUrl=bookUrl,url="$bookUrl/$i",title="Chapter $i",index=i,isVolume=i==12)
            }.toTypedArray())
            activity.setContentView(host)
            host.setContent { LegadoComposeTheme {
                AudioPlayerScreen(state.value,clock,{}, { media+="play" }, { media+="stop" },
                    { media+="previous" }, { media+="next" }, { _,_ -> media+="seek" }, {}, "Fixture mode",
                    { emptyList() }, {}, {}, { _,_ -> }, { full++ }, { selected+=it }, { _,_ -> },
                    catalogPageLoader={ request ->
                        requests += request
                        complete?.await()
                        db.bookChapterDao.getChapterList(request.bookUrl,request.range.first,request.range.last)
                            .map { ReadAloudChapterBrowseRow(it.bookUrl,it.index,it.title,it.isVolume,it.url) }
                    })
            } }
            fun root(v: View): ViewRootForTest? {
                if (v is ViewRootForTest) return v
                if (v is ViewGroup) for (i in 0 until v.childCount)
                    root(v.getChildAt(i))?.let { return it }
                return null
            }
            fun nodes(merged:Boolean) = root(host)?.semanticsOwner?.getAllSemanticsNodes(merged).orEmpty()
            fun node(tag:String) = (nodes(true)+nodes(false)).firstOrNull {
                it.config.getOrNull(SemanticsProperties.TestTag)==tag
            }
            fun pump() {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                host.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(720,View.MeasureSpec.EXACTLY))
                host.layout(0,0,360,720)
                frame.eraseColor(Color.TRANSPARENT)
                host.draw(Canvas(frame))
                Snapshot.sendApplyNotifications()
            }
            fun settle(label:String, predicate:()->Boolean) {
                repeat(80) {
                    pump()
                    if (predicate()) { repeat(4) { pump() }; return }
                }
                fail("Missing actual $label")
            }
            fun click(tag:String) {
                val action=checkNotNull(node(tag)?.config?.getOrNull(SemanticsActions.OnClick)?.action) { tag }
                assertTrue(action())
            }
            fun bounds(tag:String): Rect = checkNotNull(node(tag)) { tag }.boundsInRoot
            fun assertModal() {
                assertEquals(listOf(PlayerBackdropOwner.MODAL.name),nodes(true).mapNotNull {
                    it.config.getOrNull(PlayerBackdropOwnerKey)
                })
                val headings=nodes(false).count { n ->
                    n.config.getOrNull(SemanticsProperties.Text)?.any { it.text==app.getString(R.string.chapter_list) }==true &&
                        generateSequence(n) { it.parent }.any { it.config.getOrNull(SemanticsProperties.TestTag)=="speed-popup-frame" }
                }
                assertEquals("Single outer catalog heading",1,headings)
                assertTrue(bounds("player-catalog-header").height>0)
                assertTrue(bounds("player-catalog-list").top>=bounds("player-catalog-header").bottom)
            }
            settle("actual audio catalog action") { node("audio-feature-catalog")!=null }
            click("audio-feature-catalog")
            settle("actual selected chapter") { node("player-catalog-row:13")!=null }
            assertModal()
            assertTrue(node("player-catalog-row:13")?.config?.getOrNull(SemanticsProperties.Selected)==true)
            assertEquals(12..23,requests.last().range)
            val initialFrame=bounds("speed-popup-frame")
            val initialViewport=bounds("player-catalog-viewport")
            val initialHeader=bounds("player-catalog-header")
            assertTrue(initialFrame.height>0 && initialViewport.height>0)
            // These side pixels are inside the popup material, outside all
            // content rows/buttons, and away from its rounded top/bottom.
            // Expect exact stationary ordinary material, not arbitrary tolerance.
            val sampleXs=listOf(initialFrame.left.toInt()+8,initialFrame.right.toInt()-9)
            val sampleYs=listOf(initialHeader.center.y.toInt(),initialViewport.bottom.toInt()-18)
            fun sample() = sampleYs.flatMap { y -> sampleXs.map { x -> frame.getPixel(x,y) } }
            val initialColors=sample()
            assertTrue(initialColors.all { Color.alpha(it)==255 })
            val headerX=initialHeader.left.toInt()+1
            assertEquals("Header uses the same surrounding material, not a second opaque card",
                frame.getPixel(sampleXs.first(),sampleYs.first()),frame.getPixel(headerX,sampleYs.first()))
            fun stable() {
                assertEquals(initialFrame,bounds("speed-popup-frame"))
                assertEquals(initialViewport,bounds("player-catalog-viewport"))
                assertEquals(initialHeader,bounds("player-catalog-header"))
                assertEquals(initialColors,sample())
                assertModal()
                assertEquals(13,state.value.chapterIndex)
                assertTrue(selected.isEmpty() && media.isEmpty())
                assertEquals(0,full)
            }
            captureVerifiedNativeView(host,"audio-catalog-${engine.name}-initial")
            complete=CompletableDeferred()
            click("player-catalog-next")
            settle("actual loading state") { node("player-catalog-loading")!=null && requests.lastOrNull()?.range==24..25 }
            repeat(6) { stable(); pump() }
            assertNull(node("player-catalog-row:13"))
            captureVerifiedNativeView(host,"audio-catalog-${engine.name}-loading")
            complete!!.complete(Unit);complete=null
            settle("actual short final page") { node("player-catalog-row:24")!=null && node("player-catalog-row:25")!=null }
            stable()
            captureVerifiedNativeView(host,"audio-catalog-${engine.name}-last-page")
            complete=CompletableDeferred()
            click("player-catalog-prev")
            settle("actual previous loading") { node("player-catalog-loading")!=null && requests.lastOrNull()?.range==12..23 }
            repeat(6) { stable(); pump() }
            complete!!.complete(Unit);complete=null
            settle("actual previous page") { node("player-catalog-row:13")!=null }
            stable()
            assertNull(node("player-catalog-row:12")?.config?.getOrNull(SemanticsActions.OnClick))
            assertTrue(node("player-catalog-row:13")?.config?.getOrNull(SemanticsProperties.Selected)==true)
            click("player-catalog-full")
            settle("actual full directory exit") { node("speed-popup-frame")==null }
            assertEquals(1,full);assertTrue(selected.isEmpty())
            click("audio-feature-catalog")
            settle("reopened exact selection") { node("player-catalog-row:13")!=null }
            click("player-catalog-row:13")
            settle("actual selected exit") { node("speed-popup-frame")==null }
            assertEquals(listOf(ReadAloudChapterBrowseRow(bookUrl,13,"Chapter 13",false,"$bookUrl/13")),selected)
            assertTrue(media.isEmpty());assertEquals(1,full)
        } finally {
            complete?.cancel()
            host.disposeComposition()
            frame.recycle(); db.close()
            UiDesignPreferences.write(activity,oldDesign)
            AppConfig.themeMode=oldTheme;AppConfig.isEInkMode=oldInk
            owner.pause().stop().destroy()
        }
    }
}
