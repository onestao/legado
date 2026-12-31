package io.legado.app.ui.book.read

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import coil3.BitmapImage
import coil3.decode.DataSource
import coil3.request.ErrorResult
import coil3.request.SuccessResult
import coil3.size.Precision
import coil3.size.Scale
import io.legado.app.ui.widget.compose.menuicon.MenuIconDependencies
import io.legado.app.ui.widget.compose.menuicon.MenuIconLocalAsset
import io.legado.app.ui.widget.compose.menuicon.menuIconRequest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Real reader local raster/SVG through the shared loader, no user data/network.
 * SDK34 matches the already qualified R5 native Coil fixture; API35+ needs device. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReaderMenuComposeIconDecodeTest {
    @get:Rule val temp = TemporaryFolder()

    private fun widePng(file: File, color: Int) {
        val source = Bitmap.createBitmap(1024, 16, Bitmap.Config.ARGB_8888)
        try {
            source.eraseColor(color)
            file.outputStream().use { assertTrue(source.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            source.recycle()
        }
    }

    @Test fun wideRasterIsBoundedAndRepeatedActiveOpensReuseVersionedCache() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val store = ReadMenuButtonIconHelper.assetStore(context)
        val loader = MenuIconDependencies.get(context)
        val file = temp.newFile("wide.png")
        widePng(file, Color.RED)
        val first = checkNotNull(store.snapshot(file.path))
        val asset = MenuIconLocalAsset(first.path, first.revision)
        // 22dp reader Inside at 3x density, actual independent pixel extents.
        val request = menuIconRequest(context, asset, 66, 66, Scale.FIT, Precision.INEXACT)
        val result = loader.execute(request) as SuccessResult
        val bitmap = (result.image as BitmapImage).bitmap
        assertTrue(bitmap.width in 1..132 && bitmap.height in 1..132)
        assertTrue(bitmap.width > bitmap.height)
        assertEquals(Color.RED, bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
        val reopened = checkNotNull(store.snapshot(file.path))
        assertEquals(first, reopened)
        val warm = loader.execute(menuIconRequest(context, MenuIconLocalAsset(reopened.path, reopened.revision),
            66, 66, Scale.FIT, Precision.INEXACT)) as SuccessResult
        assertEquals(DataSource.MEMORY_CACHE, warm.dataSource)
        val timestamp = file.lastModified()
        widePng(file, Color.BLUE)
        assertTrue(file.setLastModified(timestamp))
        val changed = checkNotNull(store.snapshot(file.path))
        assertEquals(first.path, changed.path)
        assertNotEquals(first.revision, changed.revision)
        val newResult = loader.execute(menuIconRequest(context, MenuIconLocalAsset(changed.path, changed.revision),
            66, 66, Scale.FIT, Precision.INEXACT)) as SuccessResult
        val newBitmap = (newResult.image as BitmapImage).bitmap
        assertEquals(Color.BLUE, newBitmap.getPixel(newBitmap.width / 2, newBitmap.height / 2))
        assertTrue(file.delete())
        assertNull(store.snapshot(file.path))
    }

    @Test fun svgAndInvalidFileUseSharedDecodeAndFallbackContract() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val store = ReadMenuButtonIconHelper.assetStore(context)
        val loader = MenuIconDependencies.get(context)
        val svg = temp.newFile("icon.svg").apply {
            writeText("""<svg xmlns="http://www.w3.org/2000/svg" width="120" height="60" viewBox="0 0 120 60"><rect width="120" height="60" fill="#123456"/></svg>""")
        }
        val receipt = checkNotNull(store.snapshot(svg.path))
        val actual = loader.execute(menuIconRequest(context, MenuIconLocalAsset(receipt.path, receipt.revision),
            66, 66, Scale.FIT, Precision.INEXACT)) as SuccessResult
        assertTrue(actual.image.width in 1..132 && actual.image.height in 1..132)
        assertEquals(2f, actual.image.width.toFloat() / actual.image.height, 0.1f)
        val invalid = temp.newFile("bad.png").apply { writeText("not an icon") }
        val badReceipt = checkNotNull(store.snapshot(invalid.path))
        assertTrue(loader.execute(menuIconRequest(context, MenuIconLocalAsset(badReceipt.path, badReceipt.revision),
            222, 306, Scale.FILL, Precision.EXACT)) is ErrorResult)
    }

    @Test fun actualManagedAddressResolutionRejectsAlteredContentAndDoesNotRetainLegacy() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val store = ReadMenuButtonIconHelper.assetStore(context)
        val source = temp.newFile("managed-source.png").also { widePng(it, 0xff1177aa.toInt()) }
        val legacy = checkNotNull(ReadMenuButtonIconHelper.resolve(context, ReaderMenuIconRequest(source.path)))
        assertFalse(legacy.verifiedManaged)
        val asset = store.saveStream { source.inputStream() }
        // Store-created immutable address only in the synthetic app fixture.
        val target = File(asset.path)
        try {
            val request = ReaderMenuIconRequest(asset.path, generation = 9)
            val verified = checkNotNull(ReadMenuButtonIconHelper.resolve(context, request))
            assertTrue(verified.verifiedManaged)
            assertEquals(asset.revision, verified.asset.revision)
            val stamp = target.lastModified()
            widePng(target, 0xffaa7711.toInt())
            assertTrue(target.setLastModified(stamp))
            // A digest that no longer matches this managed address is rejected,
            // not published into either the route receipt or shared Coil key.
            assertNull(ReadMenuButtonIconHelper.resolve(context, request))
        } finally {
            // The deliberately corrupted synthetic fixture is not a user asset.
            assertTrue(target.delete())
        }
    }
}
