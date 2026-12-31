package io.legado.app.ui.book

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

/** Compiled actual route layouts, not generated mocks. Runtime action, focus
 * and IME behavior still require the real isolated route/device fixtures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class LegacyBookHeaderNativeTest {
    private val androidNs = "http://schemas.android.com/apk/res/android"

    @Before fun requireCompiledResources() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
    }

    @Test fun legacyDetailHasOneHeaderAndKeepsRealRefreshBody() {
        assertRoute(R.layout.activity_book_info, R.id.refresh_layout, constrained = true)
    }

    @Test @Config(qualifiers = "land")
    fun legacyLandscapeDetailHasOneHeaderAndKeepsRealRefreshBody() {
        assertRoute(R.layout.activity_book_info, R.id.refresh_layout, constrained = false)
    }

    @Test fun bookshelfManagementHasOneHeaderAndKeepsSummaryBody() {
        assertRoute(R.layout.activity_arrange_book, R.id.summary_compose, constrained = true)
    }

    @Test fun cacheManagementHasOneHeaderAndKeepsModeTabs() {
        assertRoute(R.layout.activity_cache_manage, R.id.native_tabs, constrained = false)
    }

    private fun assertRoute(layoutId: Int, bodyId: Int, constrained: Boolean) {
        val resources = RuntimeEnvironment.getApplication().resources
        var headers = 0
        var body = 0
        resources.getLayout(layoutId).use { parser ->
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType != XmlPullParser.START_TAG) continue
                assertNotEquals("io.legado.app.ui.widget.TitleBar", parser.name)
                assertNotEquals("androidx.appcompat.widget.Toolbar", parser.name)
                val id = parser.getAttributeResourceValue(androidNs, "id", 0)
                assertNotEquals(R.id.title_bar, id)
                when (id) {
                    R.id.compose_header -> {
                        headers++
                        assertEquals("androidx.compose.ui.platform.ComposeView", parser.name)
                    }
                    bodyId -> {
                        body++
                        if (constrained) {
                            val index = (0 until parser.attributeCount).firstOrNull {
                                parser.getAttributeName(it) == "layout_constraintTop_toBottomOf"
                            }
                            assertNotNull(index)
                            assertEquals(R.id.compose_header,
                                parser.getAttributeResourceValue(checkNotNull(index), 0))
                        }
                    }
                }
            }
        }
        assertEquals(1, headers)
        assertEquals(1, body)
    }
}
