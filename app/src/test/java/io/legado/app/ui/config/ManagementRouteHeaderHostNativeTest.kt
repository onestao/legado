package io.legado.app.ui.config

import android.app.Application
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.ui.platform.ComposeView
import io.legado.app.R
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

/** Tests the actual replacement helper against a synthetic native ActionBar
 * and the real compiled exclusive/shared layouts. No user/cloud data. The
 * detached synthetic host does not compose the app theme/body. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class ManagementRouteHeaderHostNativeTest {
    class FixtureActivity : AppCompatActivity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(androidx.appcompat.R.style.Theme_AppCompat_Light_NoActionBar)
            super.onCreate(savedInstanceState)
        }
    }

    @Before fun requireCompiledResources() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
    }

    @Test fun actualHelperRemovesOldActionBarAndRetainsExactNativeSlot() {
        val controller = Robolectric.buildActivity(FixtureActivity::class.java).setup()
        val activity = controller.get()
        try {
            val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val above = View(activity)
            val oldHeader = Toolbar(activity).apply { id = R.id.title_bar }
            val body = View(activity)
            val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 56).apply {
                topMargin = 5
                marginStart = 7
            }
            root.addView(above)
            root.addView(oldHeader, params)
            root.addView(body)
            activity.setSupportActionBar(oldHeader)
            assertNotNull(activity.supportActionBar)
            val header = activity.installManagementRouteHeader(oldHeader) { }
            assertEquals(3, root.childCount)
            assertSame(above, root.getChildAt(0))
            assertSame(header, root.getChildAt(1))
            assertSame(body, root.getChildAt(2))
            assertSame(params, header.layoutParams)
            assertNull(oldHeader.parent)
            assertNull(root.findViewById<View>(R.id.title_bar))
            assertNull(activity.supportActionBar)
            assertEquals(R.id.route_header, header.id)
            assertFalse(header.consumeWindowInsets)
            assertTrue(header is ComposeView)
            assertFalse(header.hasComposition)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun exclusiveCoverLayoutHasOneComposeHeaderAndBusinessList() {
        assertCompiledLayout(R.layout.activity_cover_collection_manage,
            expectedHeader = R.id.route_header, expectedClass = "androidx.compose.ui.platform.ComposeView",
            excludedHeader = R.id.title_bar)
    }

    @Test fun sharedThemeLayoutStillHasNativeHeaderForUnmigratedOwners() {
        assertCompiledLayout(R.layout.activity_theme_manage,
            expectedHeader = R.id.title_bar, expectedClass = "io.legado.app.ui.widget.TitleBar",
            excludedHeader = R.id.route_header)
    }

    private fun assertCompiledLayout(layout: Int, expectedHeader: Int, expectedClass: String, excludedHeader: Int) {
        val ns = "http://schemas.android.com/apk/res/android"
        var headers = 0
        var lists = 0
        RuntimeEnvironment.getApplication().resources.getLayout(layout).use { parser ->
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType != XmlPullParser.START_TAG) continue
                when (parser.getAttributeResourceValue(ns, "id", 0)) {
                    expectedHeader -> { headers++; assertEquals(expectedClass, parser.name) }
                    R.id.recycler_view -> { lists++; assertEquals("androidx.recyclerview.widget.RecyclerView", parser.name) }
                    excludedHeader -> fail("Duplicate header owner in compiled layout")
                }
            }
        }
        assertEquals(1, headers)
        assertEquals(1, lists)
    }
}
