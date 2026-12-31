package io.legado.app.ui.widget.compose.menuicon

import android.app.Application
import android.content.res.XmlResourceParser
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.Gravity
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.legado.app.ui.widget.NativeMenuArtworkHost
import android.view.View
import io.legado.app.R
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowWindowManagerGlobal
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.time.Duration
import org.xmlpull.v1.XmlPullParser

/** Checks the actual compiled XML ownership/geometry, not a copied mock layout.
 * Attached host lifecycle and native click/focus are tested separately below;
 * full page and physical-device rendering still require device validation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE, qualifiers = "w320dp-h480dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeMenuIconHostTest {
    private val androidNs = "http://schemas.android.com/apk/res/android"

    private var previousTouchMode: Boolean? = null

    private fun configureKeyboardWindow() {
        // Robolectric's NATIVE GraphicsMode starts newly attached windows in
        // touch mode. A raw local View.dispatchTouchEvent does not model the
        // input dispatcher keyboard-mode transition. Configure the actual window
        // before activity setup, not the production View's focusable flags.
        previousTouchMode = ShadowWindowManagerGlobal.getInTouchMode()
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
    }

    @After fun restoreWindowInputMode() {
        previousTouchMode?.let { InstrumentationRegistry.getInstrumentation().setInTouchMode(it) }
        previousTouchMode = null
    }

    @Before fun requireCompiledResources() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
    }

    @Test fun selectionMoreUsesOneNativeOwnerAndPassiveComposeArtwork() {
        checkHost(R.layout.view_select_action_bar, R.id.iv_menu_more, R.id.iv_menu_more_artwork,
            R.string.more_menu, 36, 24, true)
    }

    @Test fun webBackAndMoreKeepOriginalOwnerAndPassiveComposeArtwork() {
        checkHost(R.layout.dialog_selection_web_search, R.id.btn_back, R.id.btn_back_artwork,
            R.string.back, 40, 22, false)
        checkHost(R.layout.dialog_selection_web_search, R.id.btn_more, R.id.btn_more_artwork,
            R.string.more_menu, 40, 22, false)
    }

    @Test fun hiddenNativeAnchorHasNoCompositionAndOwnsTouchAndKeyboard() {
        configureKeyboardWindow()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val root = FrameLayout(activity)
        val owner = NativeMenuArtworkHost(activity)
        val artwork = ComposeView(activity)
        val frame = FrameLayout(activity)
        owner.visibility = View.GONE
        owner.contentDescription = "More"
        owner.addView(artwork, FrameLayout.LayoutParams(24, 24, Gravity.CENTER))
        owner.bindArtwork(artwork) {
            MenuIconView(icon = MenuIcon.Painted(painterResource(R.drawable.ic_more_vert)),
                size = 24.dp, colors = MenuIconColors(Color.Black, Color.Black),
                scale = MenuIconScale.Fit)
        }
        var clicks = 0
        owner.setOnClickListener { clicks++ }
        frame.addView(owner, FrameLayout.LayoutParams(36, 36))
        root.addView(frame, FrameLayout.LayoutParams(100, 100))
        assertNull(artwork.parent)
        assertFalse(artwork.hasComposition)
        activity.setContentView(root)
        try {
            fun render() {
                repeat(12) {
                    Snapshot.sendApplyNotifications()
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                    root.measure(View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
                    root.layout(0, 0, 100, 100)
                }
            }
            fun tap() {
                val down = MotionEvent.obtain(1000, 1000, MotionEvent.ACTION_DOWN, 18f, 18f, 0)
                val up = MotionEvent.obtain(1000, 1050, MotionEvent.ACTION_UP, 18f, 18f, 0)
                try {
                    owner.dispatchTouchEvent(down)
                    owner.dispatchTouchEvent(up)
                    shadowOf(Looper.getMainLooper()).idle()
                } finally { down.recycle(); up.recycle() }
            }
            fun confirmKey() {
                owner.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
                owner.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
                shadowOf(Looper.getMainLooper()).idle()
            }
            render()
            assertEquals(0, owner.childCount)
            assertFalse(artwork.hasComposition)
            owner.visibility = View.VISIBLE
            render()
            assertSame(owner, artwork.parent)
            assertEquals(1, owner.childCount)
            assertTrue(artwork.hasComposition)
            assertEquals(36, owner.width)
            assertEquals(24, artwork.width)
            assertEquals(6, artwork.left)
            assertEquals(6, artwork.top)
            assertEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS, owner.descendantFocusability)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, artwork.importantForAccessibility)
            assertFalse(artwork.isFocusable)
            assertFalse(artwork.isClickable)
            tap()
            assertEquals(1, clicks)
            assertTrue(owner.isFocusable)
            assertFalse(owner.isFocusableInTouchMode)
            assertFalse("Fixture window must be in keyboard focus mode", owner.isInTouchMode)
            assertTrue(owner.requestFocus())
            assertTrue(owner.hasFocus())
            confirmKey()
            assertEquals(2, clicks)
            owner.isEnabled = false
            tap()
            confirmKey()
            assertEquals(2, clicks)
            frame.visibility = View.INVISIBLE
            render()
            assertNull(artwork.parent)
            assertFalse(artwork.hasComposition)
            frame.visibility = View.VISIBLE
            render()
            assertSame(owner, artwork.parent)
            assertTrue(artwork.hasComposition)
            owner.visibility = View.GONE
            render()
            assertEquals(0, owner.childCount)
            assertFalse(artwork.hasComposition)
            owner.visibility = View.VISIBLE
            render()
            assertEquals(1, owner.childCount)
            assertTrue(artwork.hasComposition)
            root.removeView(frame)
            assertNull(artwork.parent)
            assertFalse(artwork.hasComposition)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun sharedReadRecordLayoutProvidesStandaloneHeaderAndPassiveComponentArtwork() {
        val resources = RuntimeEnvironment.getApplication().resources
        var routeHeaderCount = 0
        var ownerCount = 0
        var artworkCount = 0
        var ownerDepth = -1
        resources.getLayout(R.layout.activity_read_record).use { parser ->
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType != XmlPullParser.START_TAG) continue
                when (parser.getAttributeResourceValue(androidNs, "id", 0)) {
                    R.id.title_bar -> fail("The shared read-record layout must not reintroduce the old title bar")
                    R.id.route_header -> {
                        routeHeaderCount++
                        assertEquals("androidx.compose.ui.platform.ComposeView", parser.name)
                    }
                    R.id.iv_component_menu -> {
                        ownerCount++
                        ownerDepth = parser.depth
                        assertEquals("io.legado.app.ui.widget.NativeMenuArtworkHost", parser.name)
                        assertDp(parser, 40)
                        assertEquals(R.string.read_record_customize_components,
                            parser.getAttributeResourceValue(androidNs, "contentDescription", 0))
                        assertTrue(parser.getAttributeBooleanValue(androidNs, "clickable", false))
                    }
                    R.id.iv_component_menu_artwork -> {
                        artworkCount++
                        assertEquals(ownerDepth + 1, parser.depth)
                        assertEquals("androidx.compose.ui.platform.ComposeView", parser.name)
                        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
                            parser.getAttributeIntValue(androidNs, "importantForAccessibility", -1))
                        assertFalse(parser.getAttributeBooleanValue(androidNs, "clickable", false))
                    }
                }
            }
        }
        assertEquals(1, routeHeaderCount)
        assertEquals(1, ownerCount)
        assertEquals(1, artworkCount)
    }

    private fun checkHost(
        layout: Int, ownerId: Int, artId: Int, label: Int, ownerDp: Int, artDp: Int,
        initiallyGone: Boolean
    ) {
        val resources = RuntimeEnvironment.getApplication().resources
        var ownerDepth = -1
        var ownerCount = 0
        var artCount = 0
        resources.getLayout(layout).use { parser ->
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType != XmlPullParser.START_TAG) continue
                when (parser.getAttributeResourceValue(androidNs, "id", 0)) {
                    ownerId -> {
                        ownerCount++
                        ownerDepth = parser.depth
                        assertEquals("io.legado.app.ui.widget.NativeMenuArtworkHost", parser.name)
                        assertDp(parser, ownerDp)
                        assertEquals(label, parser.getAttributeResourceValue(androidNs, "contentDescription", 0))
                        assertEquals(R.drawable.bg_more_icon_button_clear,
                            parser.getAttributeResourceValue(androidNs, "background", 0))
                        // android:visibility XML enum: visible=0, invisible=1, gone=2.
                        if (initiallyGone) assertEquals(2,
                            parser.getAttributeIntValue(androidNs, "visibility", -1))
                    }
                    artId -> {
                        artCount++
                        assertEquals(ownerDepth + 1, parser.depth)
                        assertEquals("androidx.compose.ui.platform.ComposeView", parser.name)
                        assertDp(parser, artDp)
                        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
                            parser.getAttributeIntValue(androidNs, "importantForAccessibility", -1))
                        assertEquals(0, parser.getAttributeResourceValue(androidNs, "contentDescription", 0))
                        assertFalse(parser.getAttributeBooleanValue(androidNs, "clickable", false))
                    }
                }
            }
        }
        assertEquals(1, ownerCount)
        assertEquals(1, artCount)
    }

    private fun assertDp(parser: XmlResourceParser, expectedDp: Int) {
        val resources = RuntimeEnvironment.getApplication().resources
        val expectedPx = (expectedDp * resources.displayMetrics.density + 0.5f).toInt()
        val attributes = resources.obtainAttributes(parser,
            intArrayOf(android.R.attr.layout_width, android.R.attr.layout_height))
        try {
            assertEquals(expectedPx, attributes.getDimensionPixelSize(0, -1))
            assertEquals(expectedPx, attributes.getDimensionPixelSize(1, -1))
        } finally { attributes.recycle() }
    }
}
