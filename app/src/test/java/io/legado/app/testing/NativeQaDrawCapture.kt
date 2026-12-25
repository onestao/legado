package io.legado.app.testing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import org.junit.Assert.assertTrue
import java.io.File

/**
 * A test-only screenshot of the already measured and semantically verified native View.
 * No mock rendering, screen reconstruction, or generated sample image is accepted here.
 */
internal fun captureVerifiedNativeView(view: View, name: String) {
    val output = System.getProperty("native.qa.preview.dir")?.let(::File) ?: return
    check(output.isDirectory || output.mkdirs())
    assertTrue("Actual measured native view required", view.width > 0 && view.height > 0)
    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    try {
        view.draw(Canvas(bitmap))
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        var visible = 0
        val shades = mutableSetOf<Int>()
        for (pixel in pixels) {
            if ((pixel ushr 24) == 0) continue
            visible++
            if (shades.size < 8) shades += pixel
        }
        assertTrue("Capture must contain actual nonempty native content", visible >= pixels.size / 100 && shades.size >= 3)
        File(output, "$name.png").outputStream().use {
            assertTrue("Actual native screenshot encoding succeeded", bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    } finally { bitmap.recycle() }
}
