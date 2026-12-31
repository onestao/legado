package io.legado.app.ui.widget.compose.menuicon

import android.content.ContentResolver
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

/** A local file identity for the image request. No mutable file or drawable is retained. */
data class MenuIconStoredAsset(val path: String, val revision: String)

/**
 * Persistence only; Coil remains the image decoder. All file access, including URI
 * opening, format validation and legacy identity snapshots, runs on [ioDispatcher].
 *
 * Save and cleanup are intentionally separate: configuration must first commit the
 * returned path; callers must serialize save/config commit/cleanup with every editor
 * sharing the directory, and supply a complete post-commit reference set. Do not call
 * cleanup for a failed/abandoned edit. A cancellation after publication can leave an
 * unreferenced content-addressed asset, which must not be removed automatically
 * because another editor/configuration may already refer to it.
 */
class MenuIconAssetStore internal constructor(
    private val directory: File,
    private val openUri: (Uri) -> InputStream?,
    private val rasterBounds: (File) -> RasterBounds?,
    private val validateContent: suspend (file: File, mimeType: String, revision: String) -> Boolean,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxBytes: Long = MAX_BYTES,
) {
    constructor(
        directory: File,
        resolver: ContentResolver,
        validateContent: suspend (file: File, mimeType: String, revision: String) -> Boolean,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this(directory, resolver::openInputStream, ::platformRasterBounds, validateContent, ioDispatcher)

    internal data class RasterBounds(val width: Int, val height: Int, val mimeType: String?)

    /** Only local file/content input is supported; names and declared MIME are untrusted. */
    suspend fun save(uri: Uri): MenuIconStoredAsset = withContext(ioDispatcher) {
        require(uri.scheme == ContentResolver.SCHEME_CONTENT || uri.scheme == ContentResolver.SCHEME_FILE) {
            "Menu icon must be a local file or content URI"
        }
        saveStream { openUri(uri) ?: throw IllegalArgumentException("Menu icon cannot be opened") }
    }

    // Test seam uses the exact same copy/validation/publication logic without Android URI stubs.
    internal suspend fun saveStream(open: () -> InputStream): MenuIconStoredAsset =
        withContext(ioDispatcher) {
            require(maxBytes in 1..MAX_BYTES)
            val root = directory.canonicalFile
            check(root.isDirectory || root.mkdirs()) { "Cannot create menu icon directory" }
            val staging = File.createTempFile(".menu-icon-", ".part", root)
            try {
                val hash = open().use { input ->
                    FileOutputStream(staging).use { output ->
                        val digest = digestBounded(input, output)
                        output.fd.sync()
                        digest
                    }
                }
                val format = verifiedFormat(staging)
                // Header/bounds checks are admission only, not successful image
                // decoding. The injected Coil validator must use a bounded target
                // and disable memory/disk caching for this temporary path.
                require(validateContent(staging, format.mime, "sha256:${hash.hex}")) {
                    "Menu icon image validation failed"
                }
                val verifiedHash = staging.inputStream().use { digestBounded(it, null) }
                check(verifiedHash == hash) { "Menu icon changed during validation" }
                currentCoroutineContext().ensureActive()
                publicationLock.withLock {
                    val target = File(root, "menu-icon-${hash.hex}.${format.extension}")
                    check(target.canonicalFile == target) { "Menu icon address redirects outside its path" }
                    if (target.exists()) {
                        // A content address is immutable. Never overwrite a damaged,
                        // foreign or maliciously redirected existing address.
                        check(target.canonicalFile == target && target.isFile &&
                            snapshotFile(target)?.revision?.startsWith("sha256:${hash.hex}:") == true) {
                            "Existing menu icon address has different content"
                        }
                    } else {
                        currentCoroutineContext().ensureActive()
                        // Same-directory Android/Linux rename is atomic, including API 24.
                        check(staging.renameTo(target)) { "Cannot publish menu icon" }
                    }
                    snapshotFile(target) ?: error("Cannot identify published menu icon")
                }
            } finally {
                // Only the unique staging file belonging to this invocation is removed.
                staging.delete()
            }
        }

    /**
     * Resolve legacy paths asynchronously. A full bounded digest detects edits that
     * preserve size and timestamp. Legacy formats (including ICO) are not filtered
     * here: the request adapter can retain the existing compatible decoding path.
     */
    suspend fun snapshot(path: String): MenuIconStoredAsset? = withContext(ioDispatcher) {
        if (path.isBlank()) return@withContext null
        try {
            snapshotFile(File(path).canonicalFile)
        } catch (e: java.io.IOException) {
            null
        } catch (e: SecurityException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /**
     * Explicitly reclaim a managed, content-verified old asset only after successful
     * configuration commit and only when no path (including aliases) still refers
     * to it. Caller owns the transaction serialization described above.
     * Legacy filenames and every outside/foreign path are intentionally retained.
     */
    suspend fun cleanupAfterCommit(
        oldPath: String,
        committed: Boolean,
        stillReferencedPaths: Set<String>,
    ): Boolean = withContext(ioDispatcher) {
        if (!committed || oldPath.isBlank()) return@withContext false
        publicationLock.withLock {
            try {
                val root = directory.canonicalFile
                val old = File(oldPath).absoluteFile
                val target = old.canonicalFile
                val match = MANAGED_NAME.matchEntire(target.name) ?: return@withLock false
                if (old != target || target.parentFile != root || !target.isFile) return@withLock false
                if (stillReferencedPaths.any { it.isNotBlank() && File(it).canonicalFile == target }) {
                    return@withLock false
                }
                val identity = snapshotFile(target) ?: return@withLock false
                if (!identity.revision.startsWith("sha256:${match.groupValues[1]}:")) return@withLock false
                currentCoroutineContext().ensureActive()
                target.delete()
            } catch (e: java.io.IOException) {
                false
            } catch (e: SecurityException) {
                false
            } catch (e: IllegalArgumentException) {
                false
            }
        }
    }

    private suspend fun snapshotFile(file: File): MenuIconStoredAsset? {
        if (!file.isFile) return null
        val length = file.length()
        val modified = file.lastModified()
        if (length !in 1..maxBytes) return null
        val digest = file.inputStream().use { digestBounded(it, null) }
        if (!file.isFile || file.length() != length || file.lastModified() != modified ||
            length != digest.bytes) return null
        currentCoroutineContext().ensureActive()
        return MenuIconStoredAsset(file.path, "sha256:${digest.hex}:$modified:$length")
    }

    private data class ContentDigest(val hex: String, val bytes: Long)

    private suspend fun digestBounded(input: InputStream, output: FileOutputStream?): ContentDigest {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) {
                // Defensive against non-conforming stream implementations.
                throw java.io.IOException("Menu icon stream made no progress")
            }
            total += count
            require(total <= maxBytes) { "Menu icon exceeds size limit" }
            digest.update(buffer, 0, count)
            output?.write(buffer, 0, count)
        }
        require(total > 0) { "Empty menu icon" }
        currentCoroutineContext().ensureActive()
        return ContentDigest(digest.digest().joinToString("") { "%02x".format(it) }, total)
    }

    private enum class Format(val extension: String, val mime: String) {
        PNG("png", "image/png"), JPEG("jpg", "image/jpeg"), WEBP("webp", "image/webp"),
        GIF("gif", "image/gif"), BMP("bmp", "image/bmp"), SVG("svg", "image/svg+xml")
    }

    private suspend fun verifiedFormat(file: File): Format {
        val prefix = ByteArray(12)
        val count = file.inputStream().use { input ->
            var offset = 0
            while (offset < prefix.size) {
                val n = input.read(prefix, offset, prefix.size - offset)
                if (n <= 0) break
                offset += n
            }
            offset
        }
        fun ascii(offset: Int, value: String): Boolean =
            count >= offset + value.length && value.indices.all { prefix[offset + it].toInt() == value[it].code }
        val format = when {
            count >= 8 && prefix.copyOf(8).contentEquals(byteArrayOf(
                0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a
            )) -> Format.PNG
            count >= 3 && prefix[0] == 0xff.toByte() && prefix[1] == 0xd8.toByte() &&
                prefix[2] == 0xff.toByte() -> Format.JPEG
            ascii(0, "RIFF") && ascii(8, "WEBP") -> Format.WEBP
            ascii(0, "GIF87a") || ascii(0, "GIF89a") -> Format.GIF
            ascii(0, "BM") -> Format.BMP
            else -> {
                verifySvg(file)
                return Format.SVG
            }
        }
        val bounds = rasterBounds(file) ?: throw IllegalArgumentException("Invalid menu icon image bounds")
        require(bounds.width in 1..MAX_DIMENSION && bounds.height in 1..MAX_DIMENSION &&
            bounds.width.toLong() * bounds.height <= MAX_PIXELS &&
            (bounds.mimeType == format.mime || format == Format.BMP && bounds.mimeType == "image/x-ms-bmp")) {
            "Unsupported menu icon image type or dimensions"
        }
        return format
    }

    /** Validate bounded XML structure, not SVG pixels. Coil's SVG decoder owns rendering. */
    private suspend fun verifySvg(file: File) {
        try {
            file.inputStream().use { input ->
                val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
                if (parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) {
                    parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
                }
                require(!parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) {
                    "SVG parser must not process document types"
                }
                parser.setInput(input, null)
                var rootSeen = false
                var elements = 0
                while (true) {
                    currentCoroutineContext().ensureActive()
                    when (parser.nextToken()) {
                        XmlPullParser.DOCDECL -> throw IllegalArgumentException("SVG document type is not allowed")
                        XmlPullParser.START_TAG -> {
                            require(++elements <= MAX_SVG_ELEMENTS && parser.depth <= MAX_SVG_DEPTH) {
                                "Menu icon SVG is too complex"
                            }
                            if (!rootSeen) {
                                require(parser.depth == 1 && parser.name == "svg" &&
                                    (parser.namespace.isNullOrEmpty() || parser.namespace == SVG_NAMESPACE)) {
                                    "Unsupported menu icon format"
                                }
                                rootSeen = true
                                val viewBox = parser.getAttributeValue(null, "viewBox")
                                if (viewBox != null) {
                                    val numbers = viewBox.trim().split(Regex("[,\\s]+"))
                                        .map { it.toDoubleOrNull() ?: Double.NaN }
                                    require(numbers.size == 4 && numbers.all { it.isFinite() } &&
                                        numbers[2] > 0 && numbers[3] > 0) { "Invalid SVG viewBox" }
                                }
                            }
                        }
                        XmlPullParser.END_DOCUMENT -> {
                            require(rootSeen) { "Empty SVG" }
                            return
                        }
                    }
                }
            }
        } catch (e: org.xmlpull.v1.XmlPullParserException) {
            throw IllegalArgumentException("Invalid menu icon SVG", e)
        }
    }

    companion object {
        internal const val MAX_BYTES = 16L * 1024 * 1024
        private const val MAX_DIMENSION = 8192
        private const val MAX_PIXELS = 32L * 1024 * 1024
        private const val MAX_SVG_ELEMENTS = 8192
        private const val MAX_SVG_DEPTH = 64
        private const val SVG_NAMESPACE = "http://www.w3.org/2000/svg"
        private val MANAGED_NAME = Regex("menu-icon-([0-9a-f]{64})\\.(png|jpg|webp|gif|bmp|svg)")
        private val publicationLock = Mutex()

        private fun platformRasterBounds(file: File): RasterBounds? {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, options)
            return RasterBounds(options.outWidth, options.outHeight, options.outMimeType)
                .takeIf { it.width > 0 && it.height > 0 }
        }
    }
}
