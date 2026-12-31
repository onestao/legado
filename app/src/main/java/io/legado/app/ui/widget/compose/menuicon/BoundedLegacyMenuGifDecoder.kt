package io.legado.app.ui.widget.compose.menuicon

import coil3.ImageLoader
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.gif.GifDecoder
import coil3.request.Options
import okio.Buffer
import okio.BufferedSource

// Movie.decodeStream ignores Coil target size on API 24–27. Bound its input before
// delegation, including previously saved files, rather than attempting a custom decoder.
internal const val MAX_LEGACY_MENU_GIF_BYTES = 2L * 1024L * 1024L
internal const val MAX_LEGACY_MENU_GIF_SIDE = 1024
internal const val MAX_LEGACY_MENU_GIF_PIXELS = 512L * 512L

private val gif87a = byteArrayOf(71, 73, 70, 56, 55, 97)
private val gif89a = byteArrayOf(71, 73, 70, 56, 57, 97)

internal fun isLegacyMenuGifHeader(bytes: ByteArray): Boolean =
    bytes.size >= 6 && (bytes.copyOfRange(0, 6).contentEquals(gif87a) ||
        bytes.copyOfRange(0, 6).contentEquals(gif89a))

/** Header inspection only. Never consume the source before the selected decoder runs. */
internal fun isLegacyMenuGifSource(source: BufferedSource): Boolean = source.peek().use { peek ->
    peek.request(6) && isLegacyMenuGifHeader(peek.readByteArray(6))
}

/** The caller sends a snapshot to the existing native decoder. The logical canvas guard is
 * not a full GIF frame parser or a claim about arbitrary native decoder peak memory. */
internal fun requireLegacyMenuGifBounds(bytes: ByteArray) {
    require(bytes.size.toLong() in 13L..MAX_LEGACY_MENU_GIF_BYTES && isLegacyMenuGifHeader(bytes)) {
        "Legacy menu GIF has an invalid or oversized encoded header"
    }
    fun u16(offset: Int): Int = (bytes[offset].toInt() and 255) or
        ((bytes[offset + 1].toInt() and 255) shl 8)
    val width = u16(6)
    val height = u16(8)
    require(width in 1..MAX_LEGACY_MENU_GIF_SIDE && height in 1..MAX_LEGACY_MENU_GIF_SIDE &&
        width.toLong() * height <= MAX_LEGACY_MENU_GIF_PIXELS) {
        "Legacy menu GIF logical canvas exceeds the local icon limit"
    }
}

/** Read at most the encoded limit+one into a non-consuming peek. On success copy only its
 * bounded bytes. Movie consumes this immutable snapshot, never a later changed file. */
internal fun readBoundedLegacyMenuGifSnapshot(source: BufferedSource): ByteArray = source.peek().use { peek ->
    require(!peek.request(MAX_LEGACY_MENU_GIF_BYTES + 1)) { "Legacy menu GIF exceeds the encoded size limit" }
    val size = peek.buffer.size
    require(size in 13L..MAX_LEGACY_MENU_GIF_BYTES) { "Legacy menu GIF has an invalid encoded size" }
    peek.readByteArray(size).also(::requireLegacyMenuGifBounds)
}

/** Only installed on pre-28. Non-GIFs use existing format decoders; recognized but rejected
 * GIFs throw instead of returning null, so another decoder cannot bypass the local limit. */
internal class BoundedLegacyMenuGifDecoderFactory : Decoder.Factory {
    override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder? {
        if (!isLegacyMenuGifSource(result.source.source())) return null
        return Decoder {
            require(result.source.fileOrNull()?.isAbsolute == true) { "Legacy menu GIF must be a local file" }
            val bytes = readBoundedLegacyMenuGifSnapshot(result.source.source())
            val snapshot = ImageSource(Buffer().write(bytes), result.source.fileSystem)
            snapshot.use { GifDecoder(it, options).decode() }
        }
    }
}
