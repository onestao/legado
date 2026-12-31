package io.legado.app.ui.book.read

import android.app.Application
import android.graphics.Bitmap
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Real local raster/SVG decode, not a fake UI image; no user data or network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],application=Application::class,manifest=Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReaderMenuComposeIconDecodeTest {
    @get:Rule val temp=TemporaryFolder()

    @Test fun wideRasterIsBoundedAndRepeatedActiveOpensReuseVersionedCache()=runBlocking {
        val file=temp.newFile("wide.png")
        val source=Bitmap.createBitmap(1024,16,Bitmap.Config.ARGB_8888)
        try { file.outputStream().use{assertTrue(source.compress(Bitmap.CompressFormat.PNG,100,it))} }
        finally { source.recycle() }
        val actual=checkNotNull(ReadMenuButtonIconHelper.composeBitmap(file.path))
        assertTrue(actual.width in 1..192)
        assertTrue(actual.height in 1..192)
        assertTrue(actual.width>actual.height)
        assertSame(actual,ReadMenuButtonIconHelper.composeBitmap(file.path))
        assertNotSame(actual,checkNotNull(ReadMenuButtonIconHelper.composeBitmap(file.path,revision=1L)))
        assertTrue(file.delete())
        assertNull(ReadMenuButtonIconHelper.composeBitmap(file.path))
    }

    @Test fun svgAndInvalidFileUseExistingDecodeAndFallbackContract()=runBlocking {
        val svg=temp.newFile("icon.svg")
        svg.writeText("""<svg xmlns="http://www.w3.org/2000/svg" width="120" height="60" viewBox="0 0 120 60"><rect width="120" height="60" fill="#123456"/></svg>""")
        val actual=checkNotNull(ReadMenuButtonIconHelper.composeBitmap(svg.path))
        assertTrue(actual.width in 1..192&&actual.height in 1..192)
        assertEquals(2f,actual.width.toFloat()/actual.height,0.1f)
        val invalid=temp.newFile("bad.png").apply{writeText("not an icon")}
        assertNull(ReadMenuButtonIconHelper.composeBitmap(invalid.path))
    }
}
