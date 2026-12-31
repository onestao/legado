package io.legado.app.ui.rss.article

import android.app.Application
import io.legado.app.R
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

/** Actual compiled route layout; native SearchView expansion/IME and strict
 * popup interactions remain real route/device gates. No source/feed access. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class RssSortHeaderNativeTest {
    @Before fun requireCompiledResources() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
    }

    @Test fun actualRssRouteHasSingleHeaderAndKeepsNativePagerAndTabs() {
        val ns = "http://schemas.android.com/apk/res/android"
        var header = 0
        var pager = 0
        var tabs = 0
        RuntimeEnvironment.getApplication().resources.getLayout(R.layout.activity_rss_artivles).use { parser ->
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType != XmlPullParser.START_TAG) continue
                assertNotEquals("io.legado.app.ui.widget.TitleBar", parser.name)
                when (parser.getAttributeResourceValue(ns, "id", 0)) {
                    R.id.route_header -> {
                        header++
                        assertEquals("androidx.compose.ui.platform.ComposeView", parser.name)
                    }
                    R.id.view_pager -> {
                        pager++
                        assertEquals("androidx.viewpager.widget.ViewPager", parser.name)
                    }
                    R.id.tabs_container -> {
                        tabs++
                        assertEquals("androidx.compose.ui.platform.ComposeView", parser.name)
                    }
                    R.id.title_bar -> fail("Legacy native menu owner still mounted")
                }
            }
        }
        assertEquals(1, header)
        assertEquals(1, pager)
        assertEquals(1, tabs)
    }
}
