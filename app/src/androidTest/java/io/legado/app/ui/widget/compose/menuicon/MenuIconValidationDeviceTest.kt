package io.legado.app.ui.widget.compose.menuicon

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import coil3.DrawableImage
import coil3.request.SuccessResult
import kotlinx.coroutines.delay
import android.os.Build
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import java.io.File

/** Synthetic local decoder witness; never contacts any network or external provider. */
@RunWith(AndroidJUnit4::class)
class MenuIconValidationDeviceTest {
    @Test fun validPngStagingDecodesAndInvalidBytesDoNotPublishOrCache() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val valid = File.createTempFile("menu-icon-valid-", ".part", context.cacheDir)
        val invalid = File.createTempFile("menu-icon-invalid-", ".part", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.RED)
                valid.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
            invalid.writeText("not an image")
            assertTrue(validateMenuIconFile(context, valid, "image/png", "synthetic-valid"))
            assertFalse(validateMenuIconFile(context, invalid, "image/png", "synthetic-invalid"))
            assertFalse(validateMenuIconFile(context, valid, "application/octet-stream", "synthetic-unsupported"))
            val keys = requireNotNull(MenuIconDependencies.get(context).memoryCache).keys
            assertTrue(keys.none { it.key.contains(valid.name) || it.key.contains(invalid.name) })
        } finally {
            valid.delete()
            invalid.delete()
        }
    }

    @Test fun pre28NormalGifDecodesAndOversizedCanvasFailsWithoutFallback() = runBlocking {
        assumeTrue("Movie decoder witness requires API 24–27", Build.VERSION.SDK_INT in 24..27)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val valid = File.createTempFile("menu-icon-gif-valid-", ".part", context.cacheDir)
        val oversized = File.createTempFile("menu-icon-gif-large-", ".part", context.cacheDir)
        try {
            val tiny = Base64.decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7", Base64.DEFAULT)
            valid.writeBytes(tiny)
            oversized.writeBytes(tiny.copyOf().apply {
                // 1024 x 1024 logical canvas; encoded bytes remain small and a valid GIF signature.
                this[6] = 0; this[7] = 4; this[8] = 0; this[9] = 4
            })
            assertTrue(validateMenuIconFile(context, valid, "image/gif", "tiny-gif"))
            assertFalse(validateMenuIconFile(context, oversized, "image/gif", "large-canvas"))
        } finally {
            valid.delete()
            oversized.delete()
        }
    }

    @Test fun verifiedAnimatedGifContinuesAfterTransientSourceUnlink() = runBlocking {
        assumeTrue("AnimatedImageDecoder witness requires API 28+",Build.VERSION.SDK_INT>=28)
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val context=instrumentation.targetContext
        val directory=File(context.cacheDir,"menu-icon-gif-fixture-${java.util.UUID.randomUUID()}").apply {
            assertTrue(mkdir())
        }
        val file=File(directory,"two-frame.gif")
        try {
            // Synthetic 4x4 red and blue frames, 120 ms each, infinite loop.
            file.writeBytes(Base64.decode("R0lGODlhBAAEAIEAAP8AAAAAAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQADAAAACwAAAAABAAEAAAICQABCBxIsCCAgAAh+QQBDAABACwAAAAABAAEAIEAAP8AAAAAAAAAAAAICQABCBxIsCCAgAA7",Base64.DEFAULT))
            val store=MenuIconAssetStore(directory,context.contentResolver,{ _,_,_ -> true })
            val receipt=checkNotNull(store.snapshot(file.path))
            fun pending()=context.cacheDir.listFiles().orEmpty()
                .filter { it.name.startsWith(VerifiedMenuIconFetcher.TEMP_PREFIX) }.map { it.name }.toSet()
            val before=pending()
            val result=MenuIconDependencies.get(context).execute(menuIconRequest(context,
                MenuIconLocalAsset(receipt.path,receipt.revision),4,4)) as SuccessResult
            assertEquals("Coil relinquished verified transient source pathname",before,pending())
            // AnimatedImageDecoder's DrawableImage is non-shareable, so
            // no process memory-cache entry extends the animated FD lifetime.
            assertFalse(result.image.shareable)
            assertNull(result.memoryCacheKey)
            val drawable=(result.image as DrawableImage).drawable
            val animated=drawable as Animatable
            val handler=Handler(Looper.getMainLooper())
            val scheduled=mutableSetOf<Runnable>()
            val callback=object:Drawable.Callback {
                override fun invalidateDrawable(who:Drawable)=Unit
                override fun scheduleDrawable(who:Drawable,what:Runnable,whenMillis:Long) {
                    scheduled+=what
                    handler.postAtTime(what,whenMillis)
                }
                override fun unscheduleDrawable(who:Drawable,what:Runnable) {
                    scheduled-=what
                    handler.removeCallbacks(what)
                }
            }
            val bitmap=Bitmap.createBitmap(4,4,Bitmap.Config.ARGB_8888)
            try {
                instrumentation.runOnMainSync {
                    drawable.callback=callback
                    drawable.setBounds(0,0,4,4)
                    animated.start()
                }
                val colors=mutableSetOf<String>()
                for(frame in 0 until 45) {
                    instrumentation.runOnMainSync {
                        bitmap.eraseColor(Color.TRANSPARENT)
                        drawable.draw(Canvas(bitmap))
                        val pixel=bitmap.getPixel(2,2)
                        if(Color.red(pixel)>200 && Color.blue(pixel)<50)colors+="red"
                        if(Color.blue(pixel)>200 && Color.red(pixel)<50)colors+="blue"
                    }
                    if(colors.size==2)break
                    delay(40)
                }
                assertEquals("Actual two-color GIF keeps advancing after transient source unlink",setOf("red","blue"),colors)
            } finally {
                instrumentation.runOnMainSync {
                    animated.stop()
                    drawable.callback=null
                    scheduled.forEach(handler::removeCallbacks)
                    scheduled.clear()
                    bitmap.recycle()
                }
            }
        } finally {
            file.delete()
            directory.delete()
        }
    }

}
