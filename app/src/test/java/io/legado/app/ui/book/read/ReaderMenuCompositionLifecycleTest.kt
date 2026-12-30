package io.legado.app.ui.book.read

import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.LifecycleRegistry
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.book.searchContent.SearchResult
import io.legado.app.utils.activity
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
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
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class ReaderMenuCompositionLifecycleTest {
    @Before fun requireNativeResources() {
        assumeTrue("Requires -PnativeQaResources=true", System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
    }

    @Test fun hiddenHostAttachAndMeasureDoNotMountAndRepeatedMountsDisposeExactlyOnce() {
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val host = FrameLayout(owner.get()).apply { visibility = View.GONE }
        var created = 0
        var disposed = 0
        val composition = ReaderMenuComposition(host) {
            DisposableEffect(Unit) {
                created++
                onDispose { disposed++ }
            }
        }
        owner.get().setContentView(host)
        try {
            settle(host)
            assertEquals(0, host.childCount)
            assertEquals(0, created)
            // An invisible host participates in measure/layout; it still must not create a composition.
            host.visibility = View.INVISIBLE
            settle(host)
            assertEquals(0, host.childCount)
            val lifecycle = owner.get().lifecycle as LifecycleRegistry
            var closedObserverCount: Int? = null
            repeat(3) { index ->
                host.visibility = View.VISIBLE
                composition.mount()
                composition.mount()
                settle(host)
                assertEquals(1, host.childCount)
                assertTrue((host.getChildAt(0) as ComposeView).hasComposition)
                assertEquals(index + 1, created)
                host.visibility = View.INVISIBLE
                composition.unmount()
                composition.unmount()
                settle(host)
                assertEquals(0, host.childCount)
                assertEquals(index + 1, disposed)
                // The first mount may initialize owner-scoped infrastructure. Subsequent
                // completed closes must not leave an observer retaining each removed child.
                val afterClose = lifecycle.observerCount
                val expected = closedObserverCount
                if (expected == null) {
                    closedObserverCount = afterClose
                } else {
                    assertEquals("Lifecycle observers grew after close ${index + 1}", expected, afterClose)
                }
            }
            assertEquals(created, disposed)
        } finally {
            composition.unmount()
            owner.pause().stop().destroy()
        }
    }

    @Test fun actualSearchMenuIsEmptyOnBookAttachAndRetainsRouteShellWithoutDroppingResults() {
        val owner = Robolectric.buildActivity(SearchHostActivity::class.java).setup()
        val activity = owner.get()
        val oldEInk = AppConfig.isEInkMode
        AppConfig.isEInkMode = true // Use the real no-motion path so closure can be deterministically drained.
        val host = FrameLayout(activity)
        val menu = SearchMenu(activity).apply { visibility = View.GONE }
        assertSame("SearchMenu must resolve its actual AppCompat callback owner", activity, menu.activity)
        host.addView(menu, FrameLayout.LayoutParams(-1, -1))
        activity.setContentView(host)
        try {
            settle(host)
            assertEquals("Opening the reader must not allocate hidden search composition", 0, menu.childCount)
            val a = SearchResult(query = "query", resultText = "first", chapterIndex = 0)
            val b = SearchResult(query = "query", resultText = "second", chapterIndex = 1)
            menu.upSearchResultList(listOf(a, b))
            menu.updateSearchResultIndex(0)
            menu.updateSearchResultIndex(1)
            assertEquals(b, menu.selectedSearchResult)
            assertEquals(a, menu.previousSearchResult)
            var routeChild:View?=null
            repeat(3) {
                menu.runMenuIn()
                settle(host)
                assertEquals(1, menu.childCount)
                if(routeChild==null) routeChild=menu.getChildAt(0)
                else assertSame(routeChild,menu.getChildAt(0))
                assertTrue((menu.getChildAt(0) as ComposeView).hasComposition)
                assertEquals(b, menu.selectedSearchResult)
                val before = activity.events.size
                var completed = 0
                menu.runMenuOut { completed++ }
                menu.runMenuOut { completed += 100 } // Existing completion must win.
                menu.runMenuIn() // Pending business completion intentionally blocks reopen.
                settle(host)
                assertEquals(1, menu.childCount)
                assertEquals(View.INVISIBLE, menu.visibility)
                assertEquals(1, completed)
                assertEquals(listOf("hide", "hidden"), activity.events.drop(before))
                assertEquals(b, menu.selectedSearchResult)
                assertEquals(a, menu.previousSearchResult)
            }
            menu.clearSearchResults() // Actual exit, not temporary hide.
            assertNull(menu.selectedSearchResult)
            assertNull(menu.previousSearchResult)
            host.removeView(menu);settle(host)
            assertEquals(0,menu.childCount)
        } finally {
            AppConfig.isEInkMode = oldEInk
            owner.pause().stop().destroy()
        }
    }

    @Test fun staleCloseWithoutBusinessCompletionCannotDisposeReopenedSearchOrNotifyHidden() {
        val owner = Robolectric.buildActivity(SearchHostActivity::class.java).setup()
        val activity = owner.get()
        val oldEInk = AppConfig.isEInkMode
        AppConfig.isEInkMode = true
        val host = FrameLayout(activity)
        val menu = SearchMenu(activity).apply { visibility = View.GONE }
        assertSame("SearchMenu must resolve its actual AppCompat callback owner", activity, menu.activity)
        host.addView(menu, FrameLayout.LayoutParams(-1, -1))
        activity.setContentView(host)
        try {
            menu.runMenuIn()
            settle(host)
            val first = menu.getChildAt(0)
            menu.runMenuOut()
            menu.runMenuIn() // Invalidate posted close before processing it.
            settle(host)
            assertEquals(1, menu.childCount)
            assertSame(first, menu.getChildAt(0))
            assertEquals(View.VISIBLE, menu.visibility)
            assertEquals(listOf("show", "hide", "show"), activity.events)
            menu.runMenuOut()
            settle(host)
            assertEquals(1, menu.childCount)
            assertSame(first,menu.getChildAt(0))
            assertEquals(listOf("show", "hide", "show", "hide", "hidden"), activity.events)
            host.removeView(menu)
            settle(host)
            assertEquals(0, menu.childCount)
        } finally {
            AppConfig.isEInkMode = oldEInk
            owner.pause().stop().destroy()
        }
    }

    private fun settle(host: FrameLayout) {
        repeat(12) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            host.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, 360, 640)
        }
    }

    class SearchHostActivity : AppCompatActivity(), SearchMenu.CallBack {
        override fun onCreate(savedInstanceState: Bundle?) {
            // The real reader inherits AppCompatActivity; the production callback
            // lookup intentionally resolves only an AppCompatActivity owner.
            setTheme(androidx.appcompat.R.style.Theme_AppCompat_DayNight_NoActionBar)
            super.onCreate(savedInstanceState)
        }

        val events = mutableListOf<String>()
        override var isShowingSearchResult = true
        override fun onMenuShow() { events += "show" }
        override fun onMenuHide() { events += "hide" }
        override fun onMenuHidden() { events += "hidden" }
        override fun openSearchActivity(searchWord: String?) = Unit
        override fun showSearchSetting() = Unit
        override fun upSystemUiVisibility() = Unit
        override fun exitSearchMenu() = Unit
        override fun showMenuBar() = Unit
        override fun navigateToSearch(searchResult: SearchResult, index: Int) = Unit
        override fun cancelSelect() = Unit
    }
}
