package io.legado.app.help.config

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Raw package slot/selection, not a resource or rendering authority. */
data class MainTopSelection(val isNight: Boolean, val dirName: String) {
    val customPackageSelected: Boolean get() = dirName != "default"
}

enum class MainTopPackageSource { BUILTIN, LOCAL, DEFERRED }

sealed interface MainTopWallpaper {
    data object Absent : MainTopWallpaper
    data class VerifiedLocal(val reference: String, val path: String, val sha256: String, val byteCount: Long) : MainTopWallpaper
    data class Deferred(val reference: String) : MainTopWallpaper
}

/** Original package values resolved by the existing TopBarConfig normalizer.
 * These are immutable compatibility tokens, not a second theme or material. */
data class MainTopTokens(
    val name: String, val style: String,
    val tagBarColor: Int?, val tagBarAlpha: Int,
    val tagSelectedColor: Int?, val tagSelectedAlpha: Int,
    val wallpaperPath: String?,
    val wallpaperCropLeft: Float?, val wallpaperCropTop: Float?,
    val wallpaperCropRight: Float?, val wallpaperCropBottom: Float?,
    val wallpaperAlpha: Int, val backgroundColor: Int?, val cornerScale: Float?,
    val expandFiltersByDefault: Boolean, val hideFilterToggleWhenExpanded: Boolean,
    val showSearchInDefaultStyle: Boolean, val updatedAt: Long
)

internal data class MainTopLocalSnapshot(
    val source: MainTopPackageSource,
    val packageRevision: String?,
    val tokens: MainTopTokens?,
    val wallpaper: MainTopWallpaper
)

/** A single bounded IO read at package/theme request time; no directory
 * creation, decoding, rewrite, download or per-frame file probe. Only local
 * files canonically inside the exact selected package may become verified. */
internal object MainTopPackageFiles {
    private const val MAX_CONFIG_BYTES = 1L * 1024 * 1024
    private const val MAX_WALLPAPER_BYTES = 128L * 1024 * 1024
    private val deferred = MainTopLocalSnapshot(MainTopPackageSource.DEFERRED, null, null, MainTopWallpaper.Absent)

    fun read(
        root: File, selection: MainTopSelection,
        parse: (String) -> MainTopTokens?,
        checkCancelled: () -> Unit = {}
    ): MainTopLocalSnapshot {
        if (!selection.customPackageSelected) return deferred
        val selectedName = selection.dirName
        if (selectedName.isBlank() || selectedName == "." || selectedName == ".." ||
            '/' in selectedName || '\\' in selectedName || '\u0000' in selectedName) return deferred
        return try {
            val canonicalRoot = root.canonicalFile
            val slot = File(canonicalRoot, if (selection.isNight) "night" else "day")
            if (slot.canonicalFile != slot) return deferred
            val directory = File(slot, selectedName)
            if (directory.canonicalFile != directory || !directory.isDirectory) return deferred
            val config = File(directory, "top_bar.json")
            if (config.canonicalFile != config) return deferred
            val bytes = boundedConfig(config, checkCancelled) ?: return deferred
            val revision = digest(bytes)
            val tokens = parse(bytes.decodeToString()) ?: return deferred
            val wallpaper = tokens.wallpaperPath?.takeIf { it.isNotBlank() }?.let { reference ->
                try {
                    verifiedWallpaper(directory, reference, checkCancelled) ?: MainTopWallpaper.Deferred(reference)
                } catch (_: IOException) {
                    MainTopWallpaper.Deferred(reference)
                } catch (_: SecurityException) {
                    MainTopWallpaper.Deferred(reference)
                }
            } ?: MainTopWallpaper.Absent
            // Reject a package rewritten while its asset was being resolved.
            if (digest(boundedConfig(config, checkCancelled) ?: return deferred) != revision) return deferred
            MainTopLocalSnapshot(MainTopPackageSource.LOCAL, revision, tokens, wallpaper)
        } catch (_: IOException) {
            deferred
        } catch (_: SecurityException) {
            deferred
        }
    }

    private fun boundedConfig(file: File, checkCancelled: () -> Unit): ByteArray? {
        if (!file.isFile || !file.canRead()) return null
        val length = file.length()
        if (length !in 1..MAX_CONFIG_BYTES) return null
        val modified = file.lastModified()
        val bytes = file.inputStream().use { input ->
            val output = java.io.ByteArrayOutputStream(length.toInt())
            val buffer = ByteArray(8192)
            while (true) {
                checkCancelled()
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size().toLong() + count > MAX_CONFIG_BYTES) return null
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        return bytes.takeIf { it.size.toLong() == length && file.length() == length && file.lastModified() == modified }
    }

    private fun verifiedWallpaper(directory: File, reference: String, checkCancelled: () -> Unit): MainTopWallpaper.VerifiedLocal? {
        val raw = File(reference)
        val path = (if (raw.isAbsolute) raw else File(directory, reference)).canonicalFile
        if (!path.path.startsWith(directory.path + File.separator) || !path.isFile || !path.canRead()) return null
        val length = path.length()
        if (length !in 1..MAX_WALLPAPER_BYTES) return null
        val modified = path.lastModified()
        val hash = MessageDigest.getInstance("SHA-256")
        var total = 0L
        path.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                checkCancelled()
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > MAX_WALLPAPER_BYTES) return null
                hash.update(buffer, 0, count)
            }
        }
        if (total != length || path.length() != length || path.lastModified() != modified) return null
        return MainTopWallpaper.VerifiedLocal(reference, path.path, hex(hash.digest()), length)
    }

    private fun digest(bytes: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(java.util.Locale.ROOT, it.toInt() and 0xff) }
}

/** Per actual route owner, not a global cached package. Same-selection A→B→A
 * is a fresh generation; no stale IO result may authorize current material. */
internal class MainTopRequestGate {
    data class Ticket(val generation: Long, val selection: MainTopSelection)
    private var generation = 0L
    private var current: Ticket? = null
    fun begin(selection: MainTopSelection) = Ticket(++generation, selection).also { current = it }
    fun invalidate() { current = null }
    fun isCurrent(ticket: Ticket, actualSelection: MainTopSelection) =
        current === ticket && ticket.selection == actualSelection
}
