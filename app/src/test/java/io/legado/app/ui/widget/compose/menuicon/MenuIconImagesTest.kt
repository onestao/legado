package io.legado.app.ui.widget.compose.menuicon

import android.app.Application
import android.os.Build

import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.allowHardware
import coil3.request.crossfadeMillis
import coil3.size.Precision
import coil3.size.Scale
import coil3.size.Size
import coil3.svg.SvgDecoder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, manifest = Config.NONE, sdk = [28])
class MenuIconImagesTest {
    private fun fixtureApplication(expectedSdk: Int): Application {
        // No production App.onCreate/RestoreJournal or global appCtx is needed by this private loader.
        val application = RuntimeEnvironment.getApplication()
        assertEquals(Application::class.java, application.javaClass)
        assertEquals(expectedSdk, Build.VERSION.SDK_INT)
        return application
    }

    @Test fun requestUsesActualFileSizeRevisionAndLocalOnlyCachePolicy() = runBlocking {
        val context = fixtureApplication(28)
        val asset = MenuIconLocalAsset("/not-created/icon.svg", "revision-1")
        val request = menuIconRequest(context, asset, 36, 48)
        assertEquals(asset, request.data)
        assertEquals(Size(36,48), request.sizeResolver.size())
        assertEquals(Scale.FIT, request.scale)
        assertEquals(Precision.EXACT, request.precision)
        assertEquals(menuIconMemoryKey(asset,36,48), request.memoryCacheKey)
        assertTrue(request.memoryCacheKeyExtras.isEmpty())
        assertEquals(MemoryCache.Key(menuIconMemoryKey(asset,36,48)),
            MemoryCache.Key(requireNotNull(request.memoryCacheKey), request.memoryCacheKeyExtras))
        assertEquals(CachePolicy.ENABLED, request.memoryCachePolicy)
        assertEquals(CachePolicy.DISABLED, request.diskCachePolicy)
        assertEquals(CachePolicy.DISABLED, request.networkCachePolicy)
        assertEquals(0, request.crossfadeMillis)
        assertFalse(request.allowHardware)
        assertNotEquals(request.memoryCacheKey, menuIconRequest(context, asset.copy(revision="revision-2"),36,48).memoryCacheKey)
        val crop = menuIconRequest(context, asset, 222, 306, Scale.FILL)
        val fit = menuIconRequest(context, asset, 222, 306, Scale.FIT)
        assertEquals(Size(222,306), crop.sizeResolver.size())
        assertEquals(Scale.FILL, crop.scale)
        assertEquals(Scale.FIT, fit.scale)
        assertEquals(menuIconMemoryKey(asset,222,306,Scale.FILL), crop.memoryCacheKey)
        assertNotEquals(fit.memoryCacheKey, crop.memoryCacheKey)
        assertEquals(0, crop.crossfadeMillis)
        assertFalse(crop.allowHardware)
        val inside = menuIconRequest(context, asset, 222, 306, Scale.FIT, Precision.INEXACT)
        assertEquals(Size(222,306), inside.sizeResolver.size())
        assertEquals(Scale.FIT, inside.scale)
        assertEquals(Precision.INEXACT, inside.precision)
        assertNotEquals(fit.memoryCacheKey, inside.memoryCacheKey)
        assertEquals(menuIconMemoryKey(asset,222,306,Scale.FIT,Precision.INEXACT),inside.memoryCacheKey)
        assertEquals(0, inside.crossfadeMillis)
    }

    @Test fun loaderIsPrivateBoundedAndNoNetworkComponentsAreAdmitted() {
        val context = fixtureApplication(28)
        val loader = MenuIconDependencies.get(context)
        assertSame(loader, MenuIconDependencies.get(context.applicationContext))
        assertEquals(MenuIconDependencies.MAX_MEMORY_BYTES, requireNotNull(loader.memoryCache).maxSize)
        assertNull(loader.diskCache)
        assertEquals(CachePolicy.DISABLED, loader.defaults.diskCachePolicy)
        assertEquals(CachePolicy.DISABLED, loader.defaults.networkCachePolicy)
        val decoders = loader.components.decoderFactories
        assertTrue(decoders.any { it is SvgDecoder.Factory })
        assertTrue(decoders.any { it is AnimatedImageDecoder.Factory })
        assertFalse(decoders.any { it is GifDecoder.Factory })
        assertFalse(decoders.any { it is BoundedLegacyMenuGifDecoderFactory })
        // Inspect registry without creating or sending any network request.
        assertTrue(loader.components.fetcherFactories.any { (factory, _) -> factory is VerifiedMenuIconFetcher.Factory })
        assertFalse(loader.components.fetcherFactories.any { (factory, _) ->
            factory.javaClass.name.startsWith("coil3.network.")
        })
    }

    @Test
    @Config(application = Application::class, manifest = Config.NONE, sdk = [24])
    fun pre28UsesGifDecoderWithoutAnimatedImageDecoder() {
        val loader = MenuIconDependencies.get(fixtureApplication(24))
        val decoders = loader.components.decoderFactories
        assertTrue(decoders.any { it is SvgDecoder.Factory })
        assertTrue(decoders.any { it is BoundedLegacyMenuGifDecoderFactory })
        assertFalse(decoders.any { it is GifDecoder.Factory })
        assertFalse(decoders.any { it is AnimatedImageDecoder.Factory })
    }

}
