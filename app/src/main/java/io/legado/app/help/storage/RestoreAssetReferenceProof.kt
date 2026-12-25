package io.legado.app.help.storage

import android.os.Build
import androidx.annotation.DoNotInline
import androidx.annotation.RequiresApi
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/** Read-only proof of an already authorized LOCAL file, not a file import, trust or activation.
 * Caller constructs Target from the fresh verified A3c identity mapping (not archive fields),
 * passes a canonical app-owned root and a locally authorized reference; this API never resolves
 * a URL, copies a file, creates a directory, opens a provider or enables an engine. Revalidate
 * the actual staged bytes, exact owner/receipt and absence of conflicts in the later journal. */
internal object RestoreAssetReferenceProof {
    private const val MAX_ENTRY = 512L * 1024 * 1024
    private val sha = Regex("[0-9a-f]{64}")
    enum class Kind { CHARACTER_AVATAR, SPEAKER_AVATAR, MENU_ICON, MENU_NIGHT_ICON, VOICE_PACK_FILE, BGM, SFX }
    data class Reference(val kind: Kind, val sourceOwner: String, val sourceIdentityDigest: String,
                         val relativePath: String, val bytes: Long, val sha256: String)
    /** Exact externally proven identity mapping; localOwner/identity come from fresh target state. */
    data class Target(val kind: Kind, val sourceOwner: String, val localOwner: String,
                      val sourceIdentityDigest: String, val localIdentityDigest: String,
                      val relativePath: String)
    sealed interface Result {
        data class Proven internal constructor(val target: Target, val bytes: Long, val sha256: String) : Result
        data object Pending : Result
    }

    /** There is deliberately no arbitrary caller-supplied absolute asset path argument. */
    fun verifyLocalReference(root: File, reference: Reference, target: Target, maxBytes: Long = MAX_ENTRY): Result =
        verifyLocalReferenceForSdk(Build.VERSION.SDK_INT, root, reference, target, maxBytes)

    /** Internal test seam for the same runtime gate. Production obtains SDK_INT above. */
    internal fun verifyLocalReferenceForSdk(sdkInt: Int, root: File, reference: Reference,
                                            target: Target, maxBytes: Long = MAX_ENTRY): Result {
        // java.nio.file arrived in API26. Do not resolve the implementation on API24/25.
        if (sdkInt < 26) return Result.Pending
        if (reference.kind != target.kind || reference.sourceOwner.isBlank() || target.localOwner.isBlank() ||
            reference.sourceOwner != target.sourceOwner || reference.sourceIdentityDigest != target.sourceIdentityDigest ||
            target.sourceIdentityDigest != target.localIdentityDigest || !sha.matches(target.sourceIdentityDigest) ||
            !sha.matches(reference.sha256) || maxBytes !in 1..MAX_ENTRY || reference.bytes !in 1..maxBytes ||
            !safeRelativeName(reference.relativePath) || !safeRelativeName(target.relativePath)) return Result.Pending
        // This verifies the chosen local reference. Source and local names need not be identical;
        // target name must be obtained from its trusted local mapping, not a filename heuristic.
        return Api26Impl.verify(root, reference, target, maxBytes)
    }

    /** No java.nio.file symbols in the containing API24-safe class or method signatures.
     * Keep the API26 method out of the lower-API caller during optimization. */
    @RequiresApi(26)
    private object Api26Impl {
        @DoNotInline
        fun verify(root: File, reference: Reference, target: Target, maxBytes: Long): Result {
            return try {
                val base = root.toPath().toAbsolutePath().normalize()
                if (root.canonicalFile.toPath() != base || !Files.isDirectory(base, LinkOption.NOFOLLOW_LINKS) ||
                    Files.isSymbolicLink(base)) return Result.Pending
                var path = base
                for (name in target.relativePath.split('/')) {
                    path = path.resolve(name)
                    if (Files.isSymbolicLink(path)) return Result.Pending
                }
                if (!path.startsWith(base) || path.toFile().canonicalFile.toPath() != path ||
                    !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) != reference.bytes) return Result.Pending
                val digest = MessageDigest.getInstance("SHA-256")
                var total = 0L
                // NOFOLLOW guards final link substitution. Parent directory races still require
                // app-owned staging/lock and later byte+owner re-verification before any write.
                Files.newInputStream(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (n == 0) return Result.Pending
                        total += n
                        if (total > reference.bytes || total > maxBytes) return Result.Pending
                        digest.update(buffer, 0, n)
                    }
                }
                val hash = digest.digest().joinToString("") { "%02x".format(it) }
                if (total != reference.bytes || hash != reference.sha256 || Files.isSymbolicLink(path) ||
                    path.toFile().canonicalFile.toPath() != path || Files.size(path) != total) Result.Pending
                else Result.Proven(target, total, hash)
            } catch (_: java.io.IOException) { Result.Pending }
              catch (_: SecurityException) { Result.Pending }
              catch (_: UnsupportedOperationException) { Result.Pending }
              catch (_: IllegalArgumentException) { Result.Pending }
        }
    }

    private fun safeRelativeName(name: String): Boolean {
        if (name.isEmpty() || name.length > 1024 || name.count { it == '/' } >= 32 || Normalizer.normalize(name, Normalizer.Form.NFC) != name ||
            name.any { it == '\\' || it == ':' || it.isISOControl() }) return false
        var i = 0
        while (i < name.length) {
            if (Character.isHighSurrogate(name[i])) {
                if (i + 1 == name.length || !Character.isLowSurrogate(name[i + 1])) return false
                i++
            } else if (Character.isLowSurrogate(name[i])) return false
            i++
        }
        return name.split('/').all { part ->
            part.isNotEmpty() && part.length <= 255 && part != "." && part != ".." &&
                !part.endsWith('.') && !part.endsWith(' ') && part.none { it in "<>\"|?*" }
        }
    }
    /** Check an entire manifest before reading files. Reject duplicate/case aliases and
     * file/directory prefix collisions, bounded by the existing importer entry count. */
    fun validManifestPaths(paths: List<String>, maxEntries: Int = 20_000): Boolean {
        if (maxEntries !in 1..20_000 || paths.size !in 1..maxEntries || paths.sumOf { it.length.toLong() } > 2L * 1024 * 1024 || paths.any { !safeRelativeName(it) }) return false
        val spellingByPrefix = hashMapOf<String, String>()
        for (path in paths) {
            var slash = path.indexOf('/')
            while (slash >= 0) {
                val prefix = path.substring(0, slash)
                val previous = spellingByPrefix.putIfAbsent(prefix.lowercase(Locale.ROOT), prefix)
                if (previous != null && previous != prefix) return false
                slash = path.indexOf('/', slash + 1)
            }
        }
        val folded = paths.map { it.lowercase(Locale.ROOT) }
        val set = folded.toHashSet()
        return set.size == folded.size && folded.none { path ->
            var slash = path.indexOf('/')
            var found = false
            while (slash >= 0 && !found) {
                found = path.substring(0, slash) in set
                slash = path.indexOf('/', slash + 1)
            }
            found
        }
    }
}
