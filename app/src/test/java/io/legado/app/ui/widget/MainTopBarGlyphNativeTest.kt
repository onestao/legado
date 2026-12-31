package io.legado.app.ui.widget

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.MotionEvent
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.time.Duration

/** Actual native anchor + shared Compose renderer, no glass/business page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE,
    qualifiers = "w320dp-h480dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class MainTopBarGlyphNativeTest {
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

    @Test fun originalAnchorOwnsOneClickAndTintedComposeArtworkTracksNativePadding() {
        configureKeyboardWindow()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val root = FrameLayout(activity)
        val action = MainTopBarGlyphHost(activity, R.drawable.ic_more_vert, true)
        val label = "More"
        val tint = Color.rgb(19, 77, 135)
        var clicks = 0
        action.contentDescription = label
        action.setArtworkTint(tint)
        action.setOnClickListener { clicks++ }
        action.setPadding(8,8,8,8)
        root.addView(action, FrameLayout.LayoutParams(34, 34))
        action.syncArtworkExtent()
        activity.setContentView(root)
        try {
            fun render() {
                repeat(12) {
                    Snapshot.sendApplyNotifications()
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                    root.measure(View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
                    root.layout(0,0,100,100)
                }
            }
            fun tap() {
                val down = MotionEvent.obtain(1000,1000,MotionEvent.ACTION_DOWN,17f,17f,0)
                val up = MotionEvent.obtain(1000,1050,MotionEvent.ACTION_UP,17f,17f,0)
                try {
                    action.dispatchTouchEvent(down)
                    action.dispatchTouchEvent(up)
                    shadowOf(Looper.getMainLooper()).idle()
                } finally { down.recycle(); up.recycle() }
            }
            render()
            assertEquals(34, action.width)
            assertEquals(34, action.height)
            assertEquals(label, action.contentDescription)
            assertEquals("android.widget.ImageButton", action.accessibilityClassName)
            val artwork = action.getChildAt(0)
            assertTrue(artwork is ComposeView)
            assertFalse(artwork is ImageView)
            assertEquals(1, action.childCount)
            assertEquals(18, artwork.width)
            assertEquals(18, artwork.height)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
                artwork.importantForAccessibility)
            assertFalse(artwork.isClickable)
            assertFalse(artwork.isFocusable)
            assertEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS, action.descendantFocusability)
            val bitmap = Bitmap.createBitmap(34,34,Bitmap.Config.ARGB_8888)
            try {
                action.draw(Canvas(bitmap))
                assertEquals(tint, bitmap.getPixel(17,17))
            } finally { bitmap.recycle() }
            tap()
            assertEquals(1, clicks)
            assertTrue(action.isFocusable)
            assertFalse(action.isFocusableInTouchMode)
            assertFalse("Fixture window must be in keyboard focus mode", action.isInTouchMode)
            assertTrue(action.requestFocus())
            assertTrue(action.hasFocus())
            fun confirmKey() {
                action.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_CENTER))
                action.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_DPAD_CENTER))
                shadowOf(Looper.getMainLooper()).idle()
            }
            confirmKey()
            assertEquals(2, clicks)
            action.isEnabled = false
            tap()
            confirmKey()
            assertEquals(2, clicks)
            action.layoutParams = FrameLayout.LayoutParams(36,36)
            action.syncArtworkExtent()
            render()
            assertEquals(20, artwork.width)
            assertEquals(20, artwork.height)
            val passive = MainTopBarGlyphHost(activity, R.drawable.ic_arrow_drop_down, false)
            assertFalse(passive.isClickable)
            assertFalse(passive.isFocusable)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
                passive.importantForAccessibility)
            // A passive title/search glyph cannot consume its clickable parent's touch.
            val titleAnchor = FrameLayout(activity)
            var titleClicks = 0
            titleAnchor.setOnClickListener { titleClicks++ }
            titleAnchor.addView(passive, FrameLayout.LayoutParams(18,18))
            passive.syncArtworkExtent()
            root.addView(titleAnchor, FrameLayout.LayoutParams(40,40).apply { topMargin = 42 })
            render()
            val down = MotionEvent.obtain(2000,2000,MotionEvent.ACTION_DOWN,9f,9f,0)
            val up = MotionEvent.obtain(2000,2050,MotionEvent.ACTION_UP,9f,9f,0)
            try {
                titleAnchor.dispatchTouchEvent(down)
                titleAnchor.dispatchTouchEvent(up)
                shadowOf(Looper.getMainLooper()).idle()
            } finally { down.recycle(); up.recycle() }
            assertEquals(1, titleClicks)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun hiddenModeAndAncestorGlyphsMountAndReleaseExactlyOneArtwork() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val root = FrameLayout(activity)
        val ancestor = FrameLayout(activity)
        val shown = MainTopBarGlyphHost(activity, R.drawable.ic_more_vert, true)
        val hidden = MainTopBarGlyphHost(activity, R.drawable.ic_star, true)
        hidden.visibility = View.GONE
        ancestor.addView(shown, FrameLayout.LayoutParams(34,34))
        ancestor.addView(hidden, FrameLayout.LayoutParams(34,34).apply { leftMargin = 40 })
        shown.syncArtworkExtent()
        hidden.syncArtworkExtent()
        root.addView(ancestor, FrameLayout.LayoutParams(100,100))
        assertEquals(0, shown.childCount)
        assertEquals(0, hidden.childCount)
        activity.setContentView(root)
        try {
            fun render() {
                repeat(8) {
                    Snapshot.sendApplyNotifications()
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                    root.measure(View.MeasureSpec.makeMeasureSpec(100,View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(100,View.MeasureSpec.EXACTLY))
                    root.layout(0,0,100,100)
                }
            }
            render()
            assertEquals(1,shown.childCount)
            assertEquals(0,hidden.childCount)
            val first = shown.getChildAt(0) as ComposeView
            assertTrue(first.hasComposition)
            shown.visibility = View.GONE
            hidden.visibility = View.VISIBLE
            render()
            assertEquals(0,shown.childCount)
            assertFalse(first.hasComposition)
            assertEquals(1,hidden.childCount)
            val second = hidden.getChildAt(0) as ComposeView
            assertTrue(second.hasComposition)
            ancestor.visibility = View.INVISIBLE
            render()
            assertEquals(0,hidden.childCount)
            assertFalse(second.hasComposition)
            ancestor.visibility = View.VISIBLE
            render()
            assertEquals(0,shown.childCount)
            assertEquals(1,hidden.childCount)
            val third = hidden.getChildAt(0) as ComposeView
            assertNotSame(second,third)
            assertTrue(third.hasComposition)
            root.removeView(ancestor)
            assertEquals(0,hidden.childCount)
            assertFalse(third.hasComposition)
        } finally { controller.pause().stop().destroy() }
    }

}
