package io.legado.app.ui.book.search

import android.animation.ValueAnimator
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.legado.app.data.entities.SearchBook
import io.legado.app.constant.PreferKey
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.ui.main.bookshelf.compose.rememberBookshelfListRenderConfig
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.PredictiveBackEdge
import io.legado.app.ui.widget.compose.PredictiveBackPreview
import io.legado.app.ui.widget.compose.SearchBookPreviewOverlay
import io.legado.app.ui.widget.compose.SearchBookPreviewState
import io.legado.app.ui.widget.compose.SearchPreviewBackKey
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
import org.robolectric.shadows.ShadowChoreographer
import splitties.init.injectAsAppCtx
import java.time.Duration

/** Actual search result UI and its native overlay, synthetic dispatcher events.
 * Real OS edge gestures are a separate device acceptance gate. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h700dp-mdpi", application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeSearchBookPreviewBackTest {
    @Test fun materialRealSearchPreviewCancelReverseAndCommit() =
        verify(UiDesignEngine.MATERIAL_EXPRESSIVE)
    @Test fun miuixRealSearchPreviewCancelReverseAndCommit() =
        verify(UiDesignEngine.MIUIX)
    @Test fun einkRealSearchPreviewHasNoProgressMotion() =
        verify(UiDesignEngine.MIUIX, eink = true)
    @Test fun replacedRealPreviewSameUrlDoesNotReceiveStaleBack() =
        verify(UiDesignEngine.MATERIAL_EXPRESSIVE, replace = true)

    @Test fun actualSearchPreviewEmptyRefillConsumesStaleTerminal() =
        verify(UiDesignEngine.MATERIAL_EXPRESSIVE, emptyRefill = true)

    private fun verify(engine: UiDesignEngine, eink: Boolean = false, replace: Boolean = false,
        emptyRefill: Boolean = false) {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val prefs = activity.defaultSharedPreferences
        val touchedPrefs = UiDesignPreferences.keys + setOf(PreferKey.coverCollectionDay,PreferKey.coverCollectionNight)
        val savedPrefs = prefs.all.filterKeys { it in touchedPrefs }
        val oldDesign = UiDesignPreferences.read(activity)
        val oldEInk = AppConfig.isEInkMode
        val oldCover = AppConfig.useDefaultCover
        val setter = ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType)
        val oldDuration = ValueAnimator::class.java.getMethod("getDurationScale").invoke(null) as Float
        val oldFramePaused = ShadowChoreographer.isPaused()
        val oldFrameDelay = ShadowChoreographer.getFrameDelay()
        val oldAnimatorSetting = Settings.Global.getString(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE)
        val host = ComposeView(activity)
        val root = FrameLayout(activity)
        val width = 360
        val height = 700
        val fixture = SearchBook(bookUrl = "fixture://search/one", origin = "fixture://local",
            name = "Synthetic search result", author = "Fixture author", intro = "Local fixture only.")
        val replacement = fixture.copy(name = "Replacement of same URL")
        val searchBooks = mutableStateOf(listOf(fixture))
        val searchGeneration = mutableStateOf(0)
        val actual = mutableStateOf<SearchBookPreviewState?>(SearchBookPreviewState(fixture), referentialEqualityPolicy())
        var parentBack = 0
        var opens = 0
        var loads = 0
        var dismissals = 0
        val dispatcher = activity.onBackPressedDispatcher
        try {
            // The Compose window's time-driven animator observes the actual
            // global setting; the platform ValueAnimator switch alone is not
            // a deterministic window-recomposer duration-scale fixture.
            assertTrue(Settings.Global.putFloat(activity.contentResolver,Settings.Global.ANIMATOR_DURATION_SCALE,1f))
            setter.invoke(null, 1f)
            // PAUSED looper alone doesn't define vsync cadence. Use the same
            // explicit frame scheduling as the existing native player visual
            // fixtures; each settle iteration advances one 16ms interval.
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            AppConfig.isEInkMode = eink
            prefs.edit().remove(PreferKey.coverCollectionDay).remove(PreferKey.coverCollectionNight).commit()
            AppConfig.useDefaultCover = true // no Glide/network cover request
            UiDesignPreferences.write(activity, oldDesign.copy(engine = engine, glass = false))
            dispatcher.addCallback(activity, object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() { parentBack++ }
            })
            root.addView(host, FrameLayout.LayoutParams(width,height))
            activity.setContentView(root)
            host.setContent {
                Box(Modifier.fillMaxSize().background(Color(0xffb8c8d8))) {
                    if (replace) LegadoComposeTheme {
                        SearchBookPreviewOverlay(actual.value, rememberBookshelfListRenderConfig(), null,
                            activity.lifecycle, onDismissed = { dismissals++; actual.value = null },
                            onOpen = { opens++ }, predictiveBack = true)
                    } else SearchResultScreen(books = searchBooks.value, isLoading = false, hasMore = false,
                        scrollToTopSignal = searchGeneration.value, bookshelfTick = 0, isInBookshelf = { false },
                        lifecycle = activity.lifecycle, onBookClick = { opens++ }, onLoadMore = { loads++ })
                }
            }
            fun find(v: View): ViewRootForTest? {
                if (v is ViewRootForTest) return v
                if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
                return null
            }
            fun settle(frames: Int = 30) {
                repeat(frames) {
                    Snapshot.sendApplyNotifications()
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                    (find(host) as? View)?.requestLayout()
                    host.forceLayout()
                    root.forceLayout()
                    root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                    root.layout(0, 0, width, height)
                }
            }
            fun nodes() = checkNotNull(find(host)).semanticsOwner.getAllSemanticsNodes(true)
            fun node(label: String) = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == label }
            fun visual() = checkNotNull(checkNotNull(node("search-book-preview")).config.getOrNull(SearchPreviewBackKey))
            fun event(p: Float, edge: Int = BackEventCompat.EDGE_LEFT) =
                BackEventCompat(1f,height / 2f,p,edge)
            fun open() {
                // Exactly one real long-clickable card in this local fixture.
                val card = nodes().single { it.config.getOrNull(SemanticsActions.OnLongClick)?.action != null }
                assertTrue(checkNotNull(card.config.getOrNull(SemanticsActions.OnLongClick)?.action)())
                settle()
                assertNotNull(node("search-book-preview"))
            }
            fun cornerRed(): Int {
                val bitmap = Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
                return try { host.draw(Canvas(bitmap)); android.graphics.Color.red(bitmap.getPixel(2,height-3)) }
                finally { bitmap.recycle() }
            }
            settle()
            if (!replace) open()
            assertEquals(PredictiveBackPreview.Idle, visual())
            val scrimStart = cornerRed()
            val initialCard = checkNotNull(node("search-book-preview-card")).boundsInRoot
            assertTrue(initialCard.width > 0f)
            dispatcher.dispatchOnBackStarted(event(0f))
            dispatcher.dispatchOnBackProgressed(event(.6f))
            settle()
            assertNotNull(node("search-book-preview"))
            assertEquals(0, parentBack)
            assertEquals(0, opens)
            if (emptyRefill) {
                assertTrue(visual().active)
                // Actual SearchActivity publishes an empty/replaced list and
                // increments its fresh-search scroll signal. The result subtree
                // disappears, but its same attached root dispatcher must not.
                searchBooks.value = emptyList()
                searchGeneration.value++
                settle()
                assertNull(node("search-book-preview"))
                searchBooks.value = listOf(replacement)
                settle()
                assertNull("The previous book preview must not revive on refill",node("search-book-preview"))
                dispatcher.onBackPressed()
                settle()
                assertEquals("Old terminal may not pop underlying search Activity",0,parentBack)
                assertEquals(0,opens)
                assertEquals(0,loads)

                // A current preview can be opened and closed by a fresh gesture.
                open()
                dispatcher.dispatchOnBackStarted(event(0f,BackEventCompat.EDGE_RIGHT))
                dispatcher.dispatchOnBackProgressed(event(.7f,BackEventCompat.EDGE_RIGHT))
                settle()
                assertTrue(visual().active)
                // Also prove the invalidated target cannot dismiss a newly
                // admitted preview if it opens before the old terminal.
                searchBooks.value = emptyList()
                searchGeneration.value++
                settle()
                searchBooks.value = listOf(fixture)
                settle()
                assertNull(node("search-book-preview"))
                open()
                dispatcher.onBackPressed()
                settle()
                assertNotNull(node("search-book-preview"))
                assertEquals(0,parentBack)
                dispatcher.onBackPressed()
                settle()
                assertNull(node("search-book-preview"))
                assertEquals(0,parentBack)
                dispatcher.onBackPressed()
                assertEquals(1,parentBack)
                assertEquals(0,opens)
                assertEquals(0,loads)
                return
            }
            if (replace) {
                // Actual different instance with same URL (SearchBook.equals
                // compares URL only). Old terminal may not dismiss this owner.
                actual.value = SearchBookPreviewState(replacement)
                settle()
                assertEquals(PredictiveBackPreview.Idle, visual())
                dispatcher.onBackPressed()
                settle()
                assertSame(replacement, actual.value?.book)
                assertEquals(0, dismissals)
                assertEquals(0, parentBack)
                dispatcher.dispatchOnBackStarted(event(0f,BackEventCompat.EDGE_RIGHT))
                dispatcher.dispatchOnBackProgressed(event(.7f,BackEventCompat.EDGE_RIGHT))
                settle()
                dispatcher.onBackPressed()
                settle()
                assertNull(actual.value)
                assertEquals(1,dismissals)
                assertEquals(0,parentBack)
                return
            }
            if (eink) {
                assertEquals(PredictiveBackPreview.Idle, visual())
                assertEquals(scrimStart,cornerRed())
            } else {
                assertEquals(PredictiveBackPreview(true,.6f,PredictiveBackEdge.LEFT), visual())
                assertTrue("Real underlying list region should brighten", cornerRed()>scrimStart)
                // The visible prior layer is not a second interaction target.
                val t = SystemClock.uptimeMillis()
                listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 40L).forEach { (action,dt) ->
                    MotionEvent.obtain(t,t+dt,action,2f,height-3f,0).let { ev ->
                        try { host.dispatchTouchEvent(ev) } finally { ev.recycle() }
                    }
                }
                settle()
                assertNotNull(node("search-book-preview"))
                assertEquals(0,opens)
                assertEquals(0,parentBack)
            }
            dispatcher.dispatchOnBackProgressed(event(.2f))
            settle()
            if (!eink) assertEquals(PredictiveBackPreview(true,.2f,PredictiveBackEdge.LEFT),visual())
            dispatcher.dispatchOnBackCancelled()
            settle()
            assertEquals(PredictiveBackPreview.Idle,visual())
            assertEquals(initialCard,checkNotNull(node("search-book-preview-card")).boundsInRoot)
            assertEquals(scrimStart,cornerRed())
            assertEquals(0,parentBack)
            assertEquals(0,opens)
            dispatcher.dispatchOnBackStarted(event(0f,BackEventCompat.EDGE_RIGHT))
            dispatcher.dispatchOnBackProgressed(event(.7f,BackEventCompat.EDGE_RIGHT))
            settle()
            dispatcher.onBackPressed()
            settle()
            assertNull(node("search-book-preview"))
            assertNotNull(node("search-book-preview-underlay"))
            assertEquals(0,parentBack)
            assertEquals(0,opens)
            assertEquals(0,loads)
            open()
            assertEquals("New ordinary preview has no stale predictive frame",PredictiveBackPreview.Idle,visual())
            val ordinaryCard = checkNotNull(node("search-book-preview-card")).boundsInRoot
            val ordinaryScrim = cornerRed()
            val ordinaryStart = SystemClock.uptimeMillis()
            dispatcher.onBackPressed() // regular Back, commit-only API
            if (!eink) {
                assertTrue("Ordinary non-eInk fixture enables animations",ValueAnimator.areAnimatorsEnabled())
                settle(3)
                val elapsed = SystemClock.uptimeMillis() - ordinaryStart
                val early = node("search-book-preview")
                println("SEARCH ordinary dismiss early elapsedMs=$elapsed present=${early != null} " +
                    "card=${node("search-book-preview-card")?.boundsInRoot} parentBack=$parentBack")
                assertTrue("Early sample must occur within the actual 190ms exit: $elapsed",elapsed in 1L until 190L)
                assertNotNull("Ordinary animated dismiss still exists before completion",early)
                assertEquals(0,parentBack)
                assertEquals(0,opens)
                assertEquals(PredictiveBackPreview.Idle,visual())
                assertNotEquals("Real card begins its ordinary geometry transition",
                    ordinaryCard,checkNotNull(node("search-book-preview-card")).boundsInRoot)
                assertTrue("Ordinary time-driven scrim clears",cornerRed()>ordinaryScrim)
            }
            settle()
            assertNull(node("search-book-preview"))
            assertEquals(0,parentBack)
            dispatcher.onBackPressed()
            assertEquals(1,parentBack)
            assertEquals(0,opens)
            assertEquals(0,loads)
        } finally {
            host.disposeComposition()
            controller.pause().stop().destroy()
            Settings.Global.putString(activity.contentResolver,Settings.Global.ANIMATOR_DURATION_SCALE,oldAnimatorSetting)
            setter.invoke(null,oldDuration)
            ShadowChoreographer.setFrameDelay(oldFrameDelay)
            ShadowChoreographer.setPaused(oldFramePaused)
            AppConfig.isEInkMode = oldEInk
            AppConfig.useDefaultCover = oldCover
            prefs.edit().also { editor ->
                touchedPrefs.forEach { editor.remove(it) }
                savedPrefs.forEach { (key,value) -> when (value) {
                    is String -> editor.putString(key,value)
                    is Int -> editor.putInt(key,value)
                    is Boolean -> editor.putBoolean(key,value)
                    is Long -> editor.putLong(key,value)
                    is Float -> editor.putFloat(key,value)
                    is Set<*> -> editor.putStringSet(key,value.filterIsInstance<String>().toSet())
                    else -> Unit
                } }
            }.commit()
        }
    }
}
