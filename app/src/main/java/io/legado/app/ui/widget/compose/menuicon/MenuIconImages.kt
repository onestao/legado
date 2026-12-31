package io.legado.app.ui.widget.compose.menuicon

import android.content.Context
import android.os.Build
import coil3.ImageLoader
import coil3.gif.AnimatedImageDecoder
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.serviceLoaderEnabled
import coil3.size.Precision
import coil3.size.Scale
import coil3.svg.SvgDecoder
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Immutable local asset receipt. The caller obtains its revision on IO, not in composition.
 * Lexical validation makes this a File, never a URL. No stat, canonicalization or open here. */
internal data class MenuIconLocalAsset(val path: String, val revision: String) {
    init {
        require(path.isNotBlank() && File(path).isAbsolute && path.none(Char::isISOControl)) {
            "Menu icon asset must be an absolute local file path"
        }
        require(revision.isNotBlank() && revision.none(Char::isISOControl)) {
            "Menu icon asset requires an explicit revision"
        }
    }
}

internal const val MAX_MENU_ICON_TARGET_PX = 2048

/** Length-prefixed fields avoid collisions even if file names contain key punctuation. */
internal fun menuIconMemoryKey(
    asset: MenuIconLocalAsset,
    widthPx: Int,
    heightPx: Int,
    scale: Scale = Scale.FIT,
    precision: Precision = Precision.EXACT
): String {
    require(widthPx in 1..MAX_MENU_ICON_TARGET_PX && heightPx in 1..MAX_MENU_ICON_TARGET_PX) { "Menu icon target size must be within 1..2048 px" }
    return "legado.menuicon.v1|${asset.path.length}:${asset.path}|${asset.revision.length}:${asset.revision}|${widthPx}x$heightPx|${scale.name}|${precision.name}"
}

/** The exact target and identity are supplied by the caller. Coil cache miss
 * resolves the descriptor through the verified local fetcher, never a later
 * mutable File reopen under the earlier cache identity. */
internal fun menuIconRequest(
    context: Context,
    asset: MenuIconLocalAsset,
    widthPx: Int,
    heightPx: Int,
    scale: Scale = Scale.FIT,
    precision: Precision = Precision.EXACT
): ImageRequest {
    val key = menuIconMemoryKey(asset, widthPx, heightPx, scale, precision)
    return ImageRequest.Builder(context.applicationContext)
        .data(asset)
        .size(widthPx, heightPx)
        .scale(scale)
        .precision(precision)
        .memoryCacheKey(key)
        .memoryCachePolicy(CachePolicy.ENABLED)
        .diskCachePolicy(CachePolicy.DISABLED)
        .networkCachePolicy(CachePolicy.DISABLED)
        .allowHardware(false)
        .crossfade(false)
        .build()
}

/** Private process singleton; never assigns Coil's global SingletonImageLoader or changes Glide. */
internal object MenuIconDependencies {
    internal const val MAX_MEMORY_BYTES = 8L * 1024L * 1024L
    @Volatile private var loader: ImageLoader? = null

    fun get(context: Context): ImageLoader = loader ?: synchronized(this) {
        loader ?: ImageLoader.Builder(context.applicationContext)
            // Do not admit service-loaded components from any future transitive library.
            // Core's File mapper/fetcher still works with explicitly registered decoders.
            .serviceLoaderEnabled(false)
            .components {
                add(VerifiedMenuIconFetcher.Factory())
                add(SvgDecoder.Factory())
                if (Build.VERSION.SDK_INT >= 28) add(AnimatedImageDecoder.Factory())
                else add(BoundedLegacyMenuGifDecoderFactory())
            }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizeBytes(MAX_MEMORY_BYTES)
                    .weakReferencesEnabled(false)
                    .build()
            }
            .diskCache(null)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.DISABLED)
            .networkCachePolicy(CachePolicy.DISABLED)
            .allowHardware(false)
            .crossfade(false)
            .build()
            .also { loader = it }
    }
}

/** Decode a staged local asset before publishing it. Caller has already checked MIME/magic,
 * encoded size and dimensions on IO. Never put a temporary file in either cache. */
internal suspend fun validateMenuIconFile(
    context: Context,
    file: File,
    mimeType: String,
    revision: String
): Boolean = withContext(Dispatchers.IO) {
    if (mimeType !in setOf("image/png", "image/jpeg", "image/webp", "image/gif", "image/bmp", "image/x-ms-bmp", "image/svg+xml"))
        return@withContext false
    try {
        // Lexical validation only; the bounded decoder performs the real IO.
        MenuIconLocalAsset(file.path, revision)
        val request = ImageRequest.Builder(context.applicationContext)
            .data(file)
            .size(96, 96)
            .scale(Scale.FIT)
            .precision(Precision.EXACT)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .diskCachePolicy(CachePolicy.DISABLED)
            .networkCachePolicy(CachePolicy.DISABLED)
            .allowHardware(false)
            .crossfade(false)
            .build()
        MenuIconDependencies.get(context).execute(request) is SuccessResult
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }
}
