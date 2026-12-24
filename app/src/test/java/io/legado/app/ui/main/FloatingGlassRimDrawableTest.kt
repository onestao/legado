package io.legado.app.ui.main

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Actual native Raster test for the directional rim only, not a GPU backdrop proof. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FloatingGlassRimDrawableTest {
    @Test fun reflectionFollowsPointerAndReducedMotionRestoresStaticRim() {
        val base = GradientDrawable().apply { setColor(Color.TRANSPARENT) }
        val rim = FloatingGlassRimDrawable(base, 30f, false, 2f).apply { setBounds(0, 0, 320, 60) }
        fun frame(): Bitmap = Bitmap.createBitmap(320, 60, Bitmap.Config.ARGB_8888).also { rim.draw(Canvas(it)) }
        val static = frame()
        rim.moveLight(42f, 1f, true, true)
        val left = frame()
        rim.moveLight(278f, 1f, true, true)
        val right = frame()
        fun sumAlpha(bitmap: Bitmap, start: Int, end: Int): Int = (start until end).sumOf { x ->
            (0..5).sumOf { y -> Color.alpha(bitmap.getPixel(x,y)) }
        }
        try {
            assertTrue(sumAlpha(left,32,82) > sumAlpha(left,238,288) + 100)
            assertTrue(sumAlpha(right,238,288) > sumAlpha(right,32,82) + 100)
            rim.moveLight(278f, 1f, false, false)
            frame().also { assertTrue(static.sameAs(it)); it.recycle() }
        } finally { static.recycle(); left.recycle(); right.recycle() }
    }
}
