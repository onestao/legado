package io.legado.app.ui.book.searchContent

import android.app.Application
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.appcompat.widget.SearchView
import io.legado.app.R
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import splitties.init.injectAsAppCtx

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE,
    qualifiers = "w320dp-h480dp-mdpi")
class OverflowRouteSearchInputNativeTest {
    @Test fun actualNativeSearchViewRetainsQueryAndCallbackAcrossHeaderHostReplacement() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        activity.setTheme(R.style.AppTheme_Light)
        val root = FrameLayout(activity)
        activity.setContentView(root)
        val owner = OverflowRouteSearchInput(activity)
        val input = owner.input
        assertEquals(R.id.search_view, input.id)
        assertTrue(input is io.legado.app.ui.widget.SearchView)
        var submitted = 0
        var changes = 0
        input.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String): Boolean {
                assertEquals("synthetic", query)
                submitted++
                owner.cancelPendingFocus()
                return true
            }
            override fun onQueryTextChange(newText: String): Boolean {
                changes++
                return false
            }
        })
        try {
            val first = owner.mount(activity)
            root.addView(first)
            input.setQuery("synthetic", false)
            val changed = changes
            assertSame(first, input.parent)
            val second = owner.mount(activity)
            root.addView(second)
            owner.release(first) // previous branch late disposal
            assertEquals(0, first.childCount)
            assertSame(second, input.parent)
            assertSame(input, second.findViewById<SearchView>(R.id.search_view))
            assertEquals("synthetic", input.query.toString())
            assertEquals(changed, changes)
            assertEquals(0, submitted)
            input.setQuery("synthetic", true)
            assertEquals(1, submitted)
            owner.release(second)
            assertNull(input.parent)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
