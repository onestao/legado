package io.legado.app.help.storage

import android.os.Build
import androidx.annotation.DoNotInline
import androidx.annotation.RequiresApi
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.legado.app.help.reader.ReaderAssetFormat
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Locale

/** Export only references in the exact writer-captured local appearance snapshot.
 * Caller owns the canonical app external-files directory, exclusive INNER staging directory,
 * and serializes ownership against app asset mutations/cleanup. Never call from basic export,
 * network sync, or an untrusted archive. No restore installation or source mutations here. */
internal object ProtectedAppearanceAssets {
    const val DIRECTORY = "appearanceAssetsV1"
    private const val MAX_ENTRIES = 2048
    private const val MAX_TOTAL = 512L * 1024 * 1024
    private const val MAX_SNAPSHOT = 8 * 1024 * 1024
    private const val DISK_RESERVE = 256L * 1024 * 1024
    private val layoutOwners = linkedMapOf(
        "readConfig.json" to true, "shareReadConfig.json" to false,
        "epubReadConfig.json" to true, "epubShareReadConfig.json" to false
    )
    private val backgrounds = listOf("backgroundImage", "bookInfoBackgroundImage", "panelBackgroundImage")
    private val fontKeys = listOf("ui_font_path", "ui_font_path_night", "title_font_path", "title_font_path_night")
    private val bgKeys = backgrounds.flatMap { listOf(it, it + "Night") }

    data class Reference(@SerializedName("owner") val owner: String,
                         @SerializedName("index") val index: Int,
                         @SerializedName("field") val field: String,
                         @SerializedName("snapshotSha256") val snapshotSha256: String,
                         @SerializedName("valueSha256") val valueSha256: String,
                         @SerializedName("root") val root: String)
    data class Bound(@SerializedName("reference") val reference: Reference,
                     @SerializedName("sha256") val sha256: String,
                     @SerializedName("bytes") val bytes: Long,
                     @SerializedName("mime") val mime: String,
                     @SerializedName("extension") val extension: String,
                     @SerializedName("width") val width: Int,
                     @SerializedName("height") val height: Int)
    enum class Reason {
        @SerializedName("UNSUPPORTED_PLATFORM") UNSUPPORTED_PLATFORM,
        @SerializedName("UNPROVEN_REFERENCE") UNPROVEN_REFERENCE,
        @SerializedName("MISSING") MISSING,
        @SerializedName("UNSUPPORTED_FORMAT") UNSUPPORTED_FORMAT,
        @SerializedName("CHANGED_SOURCE") CHANGED_SOURCE
    }
    data class Pending(@SerializedName("reference") val reference: Reference,
                       @SerializedName("reason") val reason: Reason)
    data class Manifest(@SerializedName("version") val version: Int = 1,
                        @SerializedName("references") val references: List<Bound>,
                        @SerializedName("pending") val pending: List<Pending>,
                        @SerializedName("uniqueBytes") val uniqueBytes: Long)
    sealed interface Result {
        val manifest: Manifest
        data class Complete(override val manifest: Manifest) : Result
        data class Partial(override val manifest: Manifest) : Result
    }
    private data class Input(val ref: Reference, val raw: String, val bareReaderImage: Boolean)

    fun export(managedRoot: File, innerStage: File, capturedLayouts: Map<String, String>,
               capturedThemes: String, capturedPreferences: Map<String, *>,
               checkCancelled: () -> Unit = {}): Result =
        exportForSdk(Build.VERSION.SDK_INT, managedRoot, innerStage, capturedLayouts, capturedThemes,
            capturedPreferences, checkCancelled)

    internal fun exportForSdk(sdk: Int, managedRoot: File, innerStage: File,
                              capturedLayouts: Map<String, String>, capturedThemes: String,
                              capturedPreferences: Map<String, *>, checkCancelled: () -> Unit = {},
                              maxTotal: Long = MAX_TOTAL, reserve: Long = DISK_RESERVE): Result {
        require(maxTotal in 1..MAX_TOTAL && reserve >= 0)
        require(capturedLayouts.keys == layoutOwners.keys)
        require(managedRoot.isDirectory && managedRoot.absoluteFile == managedRoot.canonicalFile)
        require(innerStage.isDirectory && innerStage.absoluteFile == innerStage.canonicalFile)
        require(!innerStage.path.startsWith(managedRoot.path + File.separator) && innerStage != managedRoot)
        val inputs = collect(capturedLayouts, capturedThemes, capturedPreferences, checkCancelled)
        checkCancelled()
        val directory = File(innerStage, DIRECTORY)
        check(directory.mkdir()) { "Appearance asset staging already exists or cannot be created" }
        try {
            val blobs = File(directory, "blobs")
            check(blobs.mkdir())
            val bounds = arrayListOf<Bound>()
            val pending = arrayListOf<Pending>()
            val written = hashSetOf<String>()
            var total = 0L
            for (input in inputs) {
                checkCancelled()
                val result = if (sdk < 26) Read.Pending(Reason.UNSUPPORTED_PLATFORM)
                    else Api26.read(managedRoot, input, checkCancelled)
                when (result) {
                    is Read.Pending -> pending += Pending(input.ref, result.reason)
                    is Read.Proven -> {
                        val bytes = result.bytes
                        val digest = sha(bytes)
                        if (digest !in written) {
                            require(bytes.size.toLong() <= maxTotal - total) { "Appearance asset budget exceeded" }
                            require(directory.usableSpace >= reserve &&
                                bytes.size.toLong() <= directory.usableSpace - reserve) { "Appearance staging disk reserve" }
                            val blob = File(blobs, digest)
                            check(blob.createNewFile())
                            FileOutputStream(blob).use { stream ->
                                var offset = 0
                                while (offset < bytes.size) {
                                    checkCancelled()
                                    val length = minOf(64 * 1024, bytes.size - offset)
                                    stream.write(bytes, offset, length)
                                    offset += length
                                }
                                stream.fd.sync()
                            }
                            check(blob.length() == bytes.size.toLong() && hashFile(blob, checkCancelled) == digest)
                            total += bytes.size
                            written += digest
                        }
                        val format = result.format
                        bounds += Bound(input.ref, digest, bytes.size.toLong(),
                            format.mime, format.extension, format.width, format.height)
                    }
                }
            }
            checkCancelled()
            val manifest = Manifest(references = bounds.toList(), pending = pending.toList(), uniqueBytes = total)
            val file = File(directory, "manifest.json")
            check(file.createNewFile())
            val json = Gson().toJson(manifest).toByteArray(Charsets.UTF_8)
            require(directory.usableSpace >= reserve &&
                json.size.toLong() <= directory.usableSpace - reserve) { "Appearance manifest disk reserve" }
            FileOutputStream(file).use { it.write(json); it.fd.sync() }
            check(file.length() == json.size.toLong() && hashFile(file, checkCancelled) == sha(json))
            checkCancelled()
            return if (pending.isEmpty()) Result.Complete(manifest) else Result.Partial(manifest)
        } catch (failure: Throwable) {
            // Only this call's newly created exclusive inner child, never managed source or old ZIP.
            try {
                if (!directory.deleteRecursively()) failure.addSuppressed(IOException("Appearance staging cleanup incomplete"))
            } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    private fun collect(layouts: Map<String, String>, themes: String, prefs: Map<String, *>,
                        checkCancelled: () -> Unit): List<Input> {
        val result = arrayListOf<Input>()
        fun add(owner: String, index: Int, field: String, snapshot: String, root: String, value: String,
                bareReaderImage: Boolean = false, required: Boolean = false) {
            if (!required && value.isBlank()) return
            require(value.length <= 4096 && result.size < MAX_ENTRIES) { "Appearance reference limit" }
            result += Input(Reference(owner, index, field, snapshot, sha(value.toByteArray(Charsets.UTF_8)), root),
                value, bareReaderImage)
        }
        fun string(row: JsonObject, key: String): String {
            val value = row.get(key) ?: return ""
            if (value.isJsonNull) return ""
            require(value.isJsonPrimitive && value.asJsonPrimitive.isString)
            return value.asString
        }
        fun snapshot(raw: String): String {
            require(raw.length <= MAX_SNAPSHOT)
            return sha(raw.toByteArray(Charsets.UTF_8))
        }
        fun layout(owner: String, index: Int, digest: String, row: JsonObject) {
            checkCancelled()
            for ((type, field) in listOf("bgType" to "bgStr", "bgTypeNight" to "bgStrNight",
                "bgTypeEInk" to "bgStrEInk")) {
                val v = row.get(type) ?: continue
                require(v.isJsonPrimitive && v.asJsonPrimitive.isNumber && v.asString in setOf("0", "1", "2"))
                if (v.asInt == 2) add(owner, index, field, digest, "bg", string(row, field), true, true)
            }
            add(owner, index, "textFont", digest, "font", string(row, "textFont"))
        }
        for ((owner, array) in layoutOwners) {
            val raw = layouts.getValue(owner)
            val digest = snapshot(raw)
            val parsed = JsonParser.parseString(raw)
            if (array) {
                require(parsed.isJsonArray && parsed.asJsonArray.size() <= MAX_ENTRIES)
                parsed.asJsonArray.forEachIndexed { i, row -> layout(owner, i, digest, row.asJsonObject) }
            } else layout(owner, 0, digest, parsed.asJsonObject)
        }
        val themeDigest = snapshot(themes)
        val themeArray = JsonParser.parseString(themes).asJsonArray
        require(themeArray.size() <= MAX_ENTRIES)
        themeArray.forEachIndexed { index, element ->
            checkCancelled()
            val row = element.asJsonObject
            val night = row.get("isNightTheme")
            require(night != null && night.isJsonPrimitive && night.asJsonPrimitive.isBoolean)
            val suffix = if (night.asBoolean) "Night" else ""
            for ((i, field) in listOf("backgroundImgPath", "bookInfoBackgroundImgPath", "panelBackgroundImgPath").withIndex()) {
                add("themeConfig.json", index, field, themeDigest, backgrounds[i] + suffix, string(row, field))
            }
            for (field in listOf("uiFontPath", "titleFontPath")) {
                add("themeConfig.json", index, field, themeDigest, "font", string(row, field))
            }
        }
        // Hash only captured known appearance preferences; unrelated secrets never serialized or parsed here.
        val known = (bgKeys + fontKeys).associateWith { key ->
            val value = prefs[key]
            require(value == null || value is String)
            value.orEmpty()
        }.toSortedMap()
        val preferencesDigest = snapshot(Gson().toJson(known))
        for ((key, value) in known) {
            add("config.xml", 0, key, preferencesDigest, if (key in fontKeys) "font" else key, value)
        }
        return result
    }

    private fun sha(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    private fun hashFile(file: File, checkCancelled: () -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                checkCancelled()
                val count = input.read(buffer)
                if (count < 0) break
                check(count > 0)
                digest.update(buffer, 0, count)
            }
        }
        return hex(digest.digest())
    }
    private fun safeName(name: String): Boolean = name.isNotBlank() && name.length <= 255 &&
        name != "." && name != ".." && !name.endsWith(' ') && !name.endsWith('.') &&
        name.none { it == '/' || it == '\\' || it == ':' || it.isISOControl() }

    private sealed interface Read {
        data class Pending(val reason: Reason) : Read
        data class Proven(val bytes: ByteArray, val format: ReaderAssetFormat.Format) : Read
    }

    @RequiresApi(26)
    private object Api26 {
        @DoNotInline
        fun read(managedRoot: File, input: Input, checkCancelled: () -> Unit): Read {
            // No basename fallback for UI/font paths or semantic @font aliases. Only reader-bg
            // raw basenames have the original reader's exact direct-root interpretation.
            val root = File(managedRoot, input.ref.root)
            val raw = input.raw
            val name = when {
                input.bareReaderImage && safeName(raw) -> raw
                raw.startsWith(root.path + File.separator) -> raw.removePrefix(root.path + File.separator)
                else -> return Read.Pending(Reason.UNPROVEN_REFERENCE)
            }
            if (!safeName(name)) return Read.Pending(Reason.UNPROVEN_REFERENCE)
            val source = File(root, name)
            val rp = root.toPath()
            val sp = source.toPath()
            // Reject a linked parent before touching even the metadata of its child.
            if (!Files.exists(rp, LinkOption.NOFOLLOW_LINKS)) return Read.Pending(Reason.MISSING)
            if (Files.isSymbolicLink(rp) || root.canonicalFile != root ||
                !Files.isDirectory(rp, LinkOption.NOFOLLOW_LINKS))
                return Read.Pending(Reason.UNPROVEN_REFERENCE)
            if (!Files.exists(sp, LinkOption.NOFOLLOW_LINKS)) return Read.Pending(Reason.MISSING)
            if (Files.isSymbolicLink(sp) || source.canonicalFile != source)
                return Read.Pending(Reason.UNPROVEN_REFERENCE)
            val first = Files.readAttributes(sp, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            if (!first.isRegularFile || first.size() !in 12..ReaderAssetFormat.MAX_FILE_BYTES)
                return Read.Pending(Reason.UNSUPPORTED_FORMAT)
            val bytes = ByteArray(first.size().toInt())
            val complete = Files.newInputStream(sp, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { stream ->
                var offset = 0
                while (offset < bytes.size) {
                    checkCancelled()
                    val count = stream.read(bytes, offset, minOf(64 * 1024, bytes.size - offset))
                    if (count <= 0) break
                    offset += count
                }
                offset == bytes.size && stream.read() < 0
            }
            if (!complete) return Read.Pending(Reason.CHANGED_SOURCE)
            checkCancelled()
            val format = try { ReaderAssetFormat.inspect(bytes) } catch (_: IllegalArgumentException) {
                return Read.Pending(Reason.UNSUPPORTED_FORMAT)
            } catch (_: IllegalStateException) { return Read.Pending(Reason.UNSUPPORTED_FORMAT) }
              catch (_: IndexOutOfBoundsException) { return Read.Pending(Reason.UNSUPPORTED_FORMAT) }
            val wantFont = input.ref.root == "font"
            if ((wantFont && (format.kind != "font" || format.extension !in setOf("ttf", "otf"))) ||
                (!wantFont && format.kind != "image")) return Read.Pending(Reason.UNSUPPORTED_FORMAT)
            val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            if (extension != format.extension && !(extension == "jpeg" && format.extension == "jpg"))
                return Read.Pending(Reason.UNSUPPORTED_FORMAT)
            val second = Files.readAttributes(sp, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            if (!second.isRegularFile || second.size() != first.size() || second.fileKey() != first.fileKey() ||
                second.lastModifiedTime() != first.lastModifiedTime() || root.canonicalFile != root ||
                source.canonicalFile != source) return Read.Pending(Reason.CHANGED_SOURCE)
            // Re-read through NOFOLLOW to detect same-length changes, even if mtime was restored.
            val compare = MessageDigest.getInstance("SHA-256")
            var count = 0L
            Files.newInputStream(sp, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { stream ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkCancelled()
                    val n = stream.read(buffer)
                    if (n < 0) break
                    if (n == 0) return Read.Pending(Reason.CHANGED_SOURCE)
                    count += n
                    if (count > first.size()) return Read.Pending(Reason.CHANGED_SOURCE)
                    compare.update(buffer, 0, n)
                }
            }
            val last = Files.readAttributes(sp, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            if (count != first.size() || hex(compare.digest()) != sha(bytes) ||
                !last.isRegularFile || last.fileKey() != first.fileKey() || last.size() != first.size() ||
                last.lastModifiedTime() != first.lastModifiedTime() || root.canonicalFile != root ||
                source.canonicalFile != source) return Read.Pending(Reason.CHANGED_SOURCE)
            return Read.Proven(bytes, format)
        }
    }
}
