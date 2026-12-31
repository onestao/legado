package io.legado.app.ui.widget.compose.menuicon

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import coil3.memory.MemoryCache
import kotlinx.coroutines.CancellationException
import coil3.BitmapImage
import coil3.decode.DataSource
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.Scale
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
import java.io.InputStream

/** Actual local Coil + asset-store integration, with only synthetic fixtures. */
@RunWith(RobolectricTestRunner::class)
// Robolectric 4.14.1 NativeImageDecoder JNI shadows cover the File decode path
// through API 34. Actual API 35+ validation remains an AndroidTest/device gate.
@Config(sdk = [34], application = Application::class, manifest = Config.NONE)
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

    /** Preserve the validator outcome, but print a real Coil decoder error if a valid
     * synthetic PNG is rejected. This diagnostic runs only on failure, never makes
     * the failed assertion pass, and uses the same uncached 96px request policy. */
    private suspend fun assertValidPng(context: Context, file: File, mime: String, revision: String): Boolean {
        if (validateMenuIconFile(context, file, mime, revision)) return true
        val diagnostic = MenuIconDependencies.get(context).execute(
            ImageRequest.Builder(context.applicationContext)
                .data(file).size(96, 96).scale(Scale.FIT).precision(Precision.EXACT)
                .memoryCachePolicy(CachePolicy.DISABLED).diskCachePolicy(CachePolicy.DISABLED)
                .networkCachePolicy(CachePolicy.DISABLED).allowHardware(false).crossfade(false)
                .build()
        )
        val cause = (diagnostic as? ErrorResult)?.throwable
        throw AssertionError("Valid PNG failed actual menu icon validation; diagnostic=${diagnostic.javaClass.simpleName}", cause)
    }

    @Test fun contentAddressedSaveAndActualLocalMemoryCacheKeepOriginalPixels() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val directory = temp.newFolder("icons")
        val store = MenuIconAssetStore(directory, context.contentResolver, { file, mime, revision ->
            assertValidPng(context, file, mime, revision)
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
    @Test fun actualColdStaleReceiptCannotCacheChangedBytesButWarmIdentityRemainsCorrect() = runBlocking {
        val context=RuntimeEnvironment.getApplication()
        val directory=temp.newFolder("receipt-race")
        val store=MenuIconAssetStore(directory,context.contentResolver,{ _,_,_ -> true })
        // Same valid PNG encoded length; only original pixels differ.
        val red=Base64.decode("iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAGUlEQVR4AQEOAPH/AP8AAP8AAAD/AAD/AAAf7gP9ii433QAAAABJRU5ErkJggg==",Base64.DEFAULT)
        val blue=Base64.decode("iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAGUlEQVR4AQEOAPH/AAAA/wAA/wAAAP8AAP8X9gP9z4n3RAAAAABJRU5ErkJggg==",Base64.DEFAULT)
        assertEquals(red.size,blue.size)
        val file=File(directory,"legacy.png")
        val stamp=1700000000000L
        fun replace(bytes:ByteArray) {
            file.writeBytes(bytes)
            assertTrue(file.setLastModified(stamp))
        }
        val loader=MenuIconDependencies.get(context)
        val cache=checkNotNull(loader.memoryCache)
        fun activeTemps()=context.cacheDir.listFiles().orEmpty().filter {
            it.name.startsWith(VerifiedMenuIconFetcher.TEMP_PREFIX)
        }.map { it.name }.toSet()
        val before=activeTemps()
        replace(red)
        val original=checkNotNull(store.snapshot(file.path))
        val oldAsset=MenuIconLocalAsset(original.path,original.revision)
        val oldRequest=menuIconRequest(context,oldAsset,2,2)
        val oldKey=MemoryCache.Key(checkNotNull(oldRequest.memoryCacheKey))
        assertNull(cache[oldKey])

        // Real cold request after source was overwritten, even with same stamp/size.
        replace(blue)
        val stale=loader.execute(oldRequest) as ErrorResult
        assertTrue(stale.throwable.message.orEmpty().contains("receipt content changed"))
        assertNull(cache[oldKey])
        assertEquals(before,activeTemps())

        val replacement=checkNotNull(store.snapshot(file.path))
        val newAsset=MenuIconLocalAsset(replacement.path,replacement.revision)
        assertNotEquals(oldAsset.revision,newAsset.revision)
        val newRequest=menuIconRequest(context,newAsset,2,2)
        val newKey=MemoryCache.Key(checkNotNull(newRequest.memoryCacheKey))
        val decoded=loader.execute(newRequest) as SuccessResult
        assertEquals(Color.BLUE,(decoded.image as BitmapImage).bitmap.getPixel(1,1))
        assertEquals(before,activeTemps())
        // Warm cache must retain its own actual bytes under its own receipt.
        replace(red)
        val warm=loader.execute(newRequest) as SuccessResult
        assertEquals(DataSource.MEMORY_CACHE,warm.dataSource)
        assertEquals(Color.BLUE,(warm.image as BitmapImage).bitmap.getPixel(1,1))
        assertEquals(before,activeTemps())
        cache.remove(newKey)
        assertTrue(loader.execute(newRequest) is ErrorResult)
        assertNull(cache[newKey])
        assertEquals(before,activeTemps())
        val latest=loader.execute(menuIconRequest(context,oldAsset,2,2)) as SuccessResult
        assertEquals(Color.RED,(latest.image as BitmapImage).bitmap.getPixel(1,1))
        assertEquals(before,activeTemps())
    }

    @Test fun boundedReceiptCopyRejectsLengthAndPropagatesCancellation() = runBlocking {
        val digest="0f7765869d223939f02d7dd514fb591face3ce6f938e944d95762ed6c2184979"
        val revision="sha256:$digest:1700000000000:82"
        val bytes=Base64.decode("iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAGUlEQVR4AQEOAPH/AP8AAP8AAAD/AAD/AAAf7gP9ii433QAAAABJRU5ErkJggg==",Base64.DEFAULT)
        val copied=ByteArrayOutputStream()
        copyVerifiedMenuIconReceipt(bytes.inputStream(),copied,revision)
        assertArrayEquals(bytes,copied.toByteArray())
        val tooLong=ByteArrayOutputStream()
        val failure=runCatching { copyVerifiedMenuIconReceipt((bytes+byteArrayOf(0)).inputStream(),tooLong,revision) }.exceptionOrNull()
        assertTrue(failure is java.io.IOException)
        assertTrue(tooLong.size()<=bytes.size)
        val cancelling=object:InputStream(){
            override fun read():Int=throw CancellationException("synthetic copy cancellation")
            override fun read(b:ByteArray,off:Int,len:Int):Int=throw CancellationException("synthetic copy cancellation")
        }
        val cancelled=runCatching { copyVerifiedMenuIconReceipt(cancelling,ByteArrayOutputStream(),revision) }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
        val oversized="sha256:$digest:0:${MenuIconAssetStore.MAX_BYTES+1}"
        assertTrue(runCatching { copyVerifiedMenuIconReceipt(bytes.inputStream(),ByteArrayOutputStream(),oversized) }
            .exceptionOrNull() is java.io.IOException)
    }
}
