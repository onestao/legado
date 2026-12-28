package io.legado.app.ui.book.read

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.room.Room
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.testing.captureVerifiedNativeView
import io.legado.app.ui.book.read.config.ReaderSheetStyle
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.utils.defaultSharedPreferences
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
import kotlinx.coroutines.CompletableDeferred

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28], application=Application::class, manifest=Config.NONE, qualifiers="w360dp-h540dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeReadAloudChapterBrowseTest {
    @Test fun materialActualDaoPagesRemainIndependentOfPlayback() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE,false)
    @Test fun miuixActualDaoPagesRemainIndependentOfPlaybackDark() = verify(UiDesignEngine.MIUIX,true)

    private fun verify(engine: UiDesignEngine, night: Boolean) {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),AppDatabase::class.java)
            .allowMainThreadQueries().build()
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = owner.get()
        val prefs = activity.defaultSharedPreferences
        val savedDesign = UiDesignPreferences.read(activity)
        val oldTheme = AppConfig.themeMode
        val oldEInk = AppConfig.isEInkMode
        val beforeSize = prefs.all[ReadAloudPlayerDisplayPreferences.KEY]
        val book = mutableStateOf("fixture-book-a")
        val current = mutableStateOf(14)
        val token = mutableStateOf(1)
        val visible = mutableStateOf(true)
        var emptyPage = false
        val requests = mutableListOf<ReadAloudChapterPageRequest>()
        val selected = mutableListOf<Pair<String,Int>>()
        var full = 0
        var pendingPage: CompletableDeferred<Unit>? = null
        val host = ComposeView(activity)
        val frame = Bitmap.createBitmap(360,540,Bitmap.Config.ARGB_8888)
        try {
            AppConfig.themeMode = if (night) "2" else "1"
            AppConfig.isEInkMode = false
            UiDesignPreferences.write(activity,savedDesign.copy(engine=engine,glass=false))
            for (key in listOf("fixture-book-a","fixture-book-b")) {
                db.bookDao.insert(Book(bookUrl=key,name=key))
                db.bookChapterDao.insert(*(0..25).map { i ->
                    BookChapter(bookUrl=key,url="$key/$i",title="Chapter $i",index=i,isVolume=i==12)
                }.toTypedArray())
            }
            activity.setContentView(host)
            host.setContent {
                LegadoComposeTheme {
                    val colors = rememberPlayerColors(ReaderSheetStyle.resolve(activity))
                    ReadAloudChapterBrowseSheet(book.value,26,current.value,"Chapter "+current.value,visible.value,token.value,
                        colors, { full++ }, { b,i -> selected += b to i },
                        loadPage = { request ->
                            requests += request
                            pendingPage?.await()
                            if (emptyPage) emptyList() else db.bookChapterDao.getChapterList(request.bookUrl,request.range.first,request.range.last)
                                .map { ReadAloudChapterBrowseRow(it.bookUrl,it.index,it.title,it.isVolume) }
                        }, reserveViewport = true)
                }
            }
            fun root(v:View):ViewRootForTest? {
                if(v is ViewRootForTest)return v
                if(v is ViewGroup) for(i in 0 until v.childCount)root(v.getChildAt(i))?.let{return it}
                return null
            }
            fun settle() { repeat(12) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                host.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(540,View.MeasureSpec.EXACTLY))
                host.layout(0,0,360,540)
                host.draw(Canvas(frame))
            }}
            fun node(label:String)=checkNotNull(checkNotNull(root(host)).semanticsOwner.getAllSemanticsNodes(true)
                .firstOrNull{it.config.getOrNull(SemanticsProperties.TestTag)==label}) { "Missing real node $label" }
            fun click(label:String){
                val n=node(label)
                assertTrue(n.boundsInRoot.width>0 && n.boundsInRoot.height>0)
                assertTrue(checkNotNull(n.config.getOrNull(SemanticsActions.OnClick)?.action)())
                settle()
            }
            settle()
            assertEquals(12..23,requests.last().range)
            assertTrue(node("player-catalog-row:14").config.getOrNull(SemanticsProperties.Selected)==true)
            captureVerifiedNativeView(host, "native-chapter-browse-${engine.name}-$night-initial")
            // Browsing only; neither selection nor full-catalog side effect.
            val viewport = node("player-catalog-viewport").boundsInRoot
            val header = node("player-catalog-header").boundsInRoot
            pendingPage = CompletableDeferred()
            click("player-catalog-next")
            assertEquals(24..25,requests.last().range)
            assertTrue(node("player-catalog-loading").boundsInRoot.height > 0)
            assertEquals(viewport,node("player-catalog-viewport").boundsInRoot)
            assertEquals(header,node("player-catalog-header").boundsInRoot)
            pendingPage!!.complete(Unit);pendingPage = null
            settle()
            assertTrue(node("player-catalog-row:24").boundsInRoot.height > 0)
            assertEquals(viewport,node("player-catalog-viewport").boundsInRoot)
            assertEquals(header,node("player-catalog-header").boundsInRoot)
            assertTrue(selected.isEmpty())
            assertEquals(14,current.value)
            assertEquals(0,full)
            captureVerifiedNativeView(host, "native-chapter-browse-${engine.name}-$night-next-page")
            current.value=15
            settle()
            assertEquals(24..25,requests.last().range)
            click("player-catalog-prev")
            assertEquals(12..23,requests.last().range)
            assertNull(node("player-catalog-row:12").config.getOrNull(SemanticsActions.OnClick))
            click("player-catalog-row:13")
            assertEquals(listOf("fixture-book-a" to 13),selected)
            assertEquals(15,current.value)
            book.value="fixture-book-b"; current.value=25;token.value=2
            settle()
            assertEquals("fixture-book-b",requests.last().bookUrl)
            assertEquals(24..25,requests.last().range)
            captureVerifiedNativeView(host, "native-chapter-browse-${engine.name}-$night-reopened-book")
            click("player-catalog-full")
            assertEquals(1,full)
            assertEquals(1,selected.size)
            // Model the real AnimatedVisibility exit: the same subtree remains
            // composed with visible=false, without altering its last loaded page.
            fun absent(label: String) = checkNotNull(root(host)).semanticsOwner.getAllSemanticsNodes(true)
                .none { it.config.getOrNull(SemanticsProperties.TestTag) == label }
            fun disabled(label: String) = assertNotNull(
                "Outgoing input must be disabled: $label",
                node(label).config.getOrNull(SemanticsProperties.Disabled))
            fun showsEmpty(): Boolean {
                val empty = activity.getString(io.legado.app.R.string.read_aloud_catalog_empty)
                return checkNotNull(root(host)).semanticsOwner.getAllSemanticsNodes(true).any { n ->
                    n.boundsInRoot.height > 0 &&
                        n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == empty } == true
                }
            }
            val loadedRequests = requests.size
            val loadedViewport = node("player-catalog-viewport").boundsInRoot
            visible.value = false
            settle()
            assertEquals(loadedRequests, requests.size)
            assertTrue(absent("player-catalog-loading"))
            assertTrue(node("player-catalog-row:24").boundsInRoot.height > 0)
            assertEquals(loadedViewport, node("player-catalog-viewport").boundsInRoot)
            disabled("player-catalog-row:24")
            disabled("player-catalog-full")
            disabled("player-catalog-prev")
            assertEquals(1, full)
            assertEquals(1, selected.size)

            // Reopening the SAME book with a fresh token must not reuse the
            // outgoing page. Hold the new request to distinguish its loading
            // state, then exercise an actually empty loaded page at exit.
            pendingPage = CompletableDeferred()
            emptyPage = true
            token.value = 3
            visible.value = true
            settle()
            assertEquals(loadedRequests + 1, requests.size)
            assertEquals(3, requests.last().openToken)
            assertEquals("fixture-book-b", requests.last().bookUrl)
            assertTrue(node("player-catalog-loading").boundsInRoot.height > 0)
            assertTrue(absent("player-catalog-row:24"))
            pendingPage!!.complete(Unit); pendingPage = null
            settle()
            assertTrue(showsEmpty())
            assertTrue(absent("player-catalog-loading"))
            visible.value = false
            settle()
            assertTrue(showsEmpty())
            assertTrue(absent("player-catalog-loading"))
            disabled("player-catalog-full")
            disabled("player-catalog-prev")
            assertEquals(loadedRequests + 1, requests.size)

            emptyPage = false
            token.value = 4
            visible.value = true
            settle()
            assertEquals(loadedRequests + 2, requests.size)
            assertEquals(4, requests.last().openToken)
            assertTrue(node("player-catalog-row:24").boundsInRoot.height > 0)
            assertFalse(showsEmpty())
            assertTrue(absent("player-catalog-loading"))
            assertEquals(1, full)
            assertEquals(1, selected.size)
            // Backup restore uses this same real default-prefs key; no user data.
            ReadAloudPlayerDisplayPreferences.write(activity,70)
            assertEquals(70,ReadAloudPlayerDisplayPreferences.read(prefs))
            prefs.edit().putInt(ReadAloudPlayerDisplayPreferences.KEY,150).commit()
            assertEquals(150,ReadAloudPlayerDisplayPreferences.read(prefs))
            ReadAloudPlayerDisplayPreferences.write(activity,100)
            assertEquals(100,ReadAloudPlayerDisplayPreferences.read(prefs))
        } finally {
            pendingPage?.cancel()
            host.disposeComposition(); frame.recycle(); db.close()
            UiDesignPreferences.write(activity,savedDesign)
            AppConfig.themeMode=oldTheme
            AppConfig.isEInkMode=oldEInk
            val edit=prefs.edit()
            if(beforeSize is Int) edit.putInt(ReadAloudPlayerDisplayPreferences.KEY,beforeSize)
            else edit.remove(ReadAloudPlayerDisplayPreferences.KEY)
            edit.commit()
            owner.pause().stop().destroy()
        }
    }
}
