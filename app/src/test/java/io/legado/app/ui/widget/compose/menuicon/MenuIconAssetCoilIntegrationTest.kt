package io.legado.app.ui.widget.compose.menuicon

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import coil3.BitmapImage
import coil3.decode.DataSource
import coil3.request.SuccessResult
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/** Actual local Coil + asset-store integration, with only synthetic fixtures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MenuIconAssetCoilIntegrationTest {
    @get:Rule val temp = TemporaryFolder()

    private fun png(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally { bitmap.recycle() }
    }

    @Test fun contentAddressedSaveAndActualLocalMemoryCacheKeepOriginalPixels() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val directory = temp.newFolder("icons")
        val store = MenuIconAssetStore(directory, context.contentResolver, { file, mime, revision ->
            validateMenuIconFile(context, file, mime, revision)
        })
        val redBytes = png(Color.RED)
        val first = store.saveStream { ByteArrayInputStream(redBytes) }
        val same = store.saveStream { ByteArrayInputStream(redBytes) }
        assertEquals(first, same)
        val second = store.saveStream { ByteArrayInputStream(png(Color.BLUE)) }
        assertNotEquals(first.path, second.path)
        assertNotEquals(first.revision, second.revision)
        val loader = MenuIconDependencies.get(context)
        val firstAsset = MenuIconLocalAsset(first.path, first.revision)
        val secondAsset = MenuIconLocalAsset(second.path, second.revision)
        val firstRequest = menuIconRequest(context, firstAsset, 8, 8)
        val result = loader.execute(firstRequest) as SuccessResult
        assertEquals(Color.RED, (result.image as BitmapImage).bitmap.getPixel(4, 4))
        val warm = loader.execute(firstRequest) as SuccessResult
        assertEquals(DataSource.MEMORY_CACHE, warm.dataSource)
        val other = loader.execute(menuIconRequest(context, secondAsset, 8, 8)) as SuccessResult
        assertEquals(Color.BLUE, (other.image as BitmapImage).bitmap.getPixel(4, 4))
        assertTrue(store.cleanupAfterCommit(first.path, true, setOf(second.path)))
        assertFalse(File(first.path).exists())
        assertTrue(File(second.path).exists())
    }

    @Test fun actualSvgDecodesAndInvalidPayloadCannotBePublished() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val directory = temp.newFolder("svg")
        val store = MenuIconAssetStore(directory, context.contentResolver, { file, mime, revision ->
            validateMenuIconFile(context, file, mime, revision)
        })
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="8" height="4" viewBox="0 0 8 4"><rect width="8" height="4" fill="#aa2200"/></svg>""".toByteArray()
        val result = store.saveStream { ByteArrayInputStream(svg) }
        assertTrue(result.path.endsWith(".svg"))
        val fileCount = directory.listFiles()!!.size
        val broken = png(Color.RED).copyOf(12)
        assertTrue(runCatching { store.saveStream { ByteArrayInputStream(broken) } }.isFailure)
        assertEquals(fileCount, directory.listFiles()!!.size)
        assertTrue(directory.listFiles()!!.none { it.name.endsWith(".part") })
    }
}

