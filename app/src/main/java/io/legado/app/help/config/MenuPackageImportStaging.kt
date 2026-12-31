package io.legado.app.help.config

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

// Same archive/expanded ceilings as existing appearance package limits.
internal data class MenuPackageImportLimits(
    val archiveBytes: Long = 256L * 1024L * 1024L,
    val entryBytes: Long = 128L * 1024L * 1024L,
    val expandedBytes: Long = 512L * 1024L * 1024L,
    val entries: Int = 2048,
) {
    init {
        require(archiveBytes > 0 && entryBytes > 0 && expandedBytes >= entryBytes && entries > 0)
    }
}

// These two synchronous importers include timestamp-named internal work
// directories. Serialize this pair, not unrelated cloud jobs.
private val menuPackageImportMutex = Mutex()

/** Read/copy/validate/import off UI. Clean only this attempt's staging tree.
 * The old importer retains publication rules; cancellation is checked before
 * entry, not a rollback guarantee once its synchronous publication begins. */
internal suspend fun <T> importMenuPackageStaged(
    stagingDirectory: () -> File,
    openInput: () -> InputStream?,
    missingSourceMessage: String,
    importer: (File) -> T,
): T = stageMenuPackage(stagingDirectory, openInput, missingSourceMessage,
    MenuPackageImportLimits(), importer)

internal suspend fun <T> stageMenuPackage(
    stagingDirectory: () -> File,
    openInput: () -> InputStream?,
    missingSourceMessage: String,
    limits: MenuPackageImportLimits,
    importer: (File) -> T,
): T = withContext(Dispatchers.IO) {
    menuPackageImportMutex.withLock {
        currentCoroutineContext().ensureActive()
        val root = stagingDirectory()
        check(root.mkdirs() || root.isDirectory) { "Unable to create import staging directory" }
        // Atomic mkdir avoids an existing path and works on minSdk 24.
        val work = File(root, "menu-import-${UUID.randomUUID()}")
        check(work.mkdir()) { "Unable to create unique import staging directory" }
        try {
            val original = File(work, "import_${System.currentTimeMillis()}.zip")
            val size = (openInput() ?: throw IOException(missingSourceMessage)).use { input ->
                original.outputStream().use { output -> copyMenuPackage(input, output, limits.archiveBytes) }
            }
            if (size == 0L) throw IOException(missingSourceMessage)
            // Preserve exact original bytes passed to the importer. Navigation
            // may use the supported four-byte RED wrapper; validate the
            // stripped ZIP in another bounded, private staging file.
            val header = original.inputStream().use { input ->
                ByteArray(8).also {
                    var read = 0
                    while (read < it.size) {
                        val n = input.read(it, read, it.size - read)
                        if (n <= 0) break
                        read += n
                    }
                    if (read < it.size) throw IOException("Invalid menu ZIP")
                }
            }
            val red = header[0] == 0x52.toByte() && header[1] == 0x45.toByte() &&
                header[2] == 0x44.toByte() && header[4] == 0x50.toByte() && header[5] == 0x4b.toByte()
            val zip = if (red) File(work, "payload.zip").also { payload ->
                original.inputStream().use { input ->
                    repeat(4) { if (input.read() < 0) throw IOException("Invalid RED package") }
                    payload.outputStream().use { output -> copyMenuPackage(input, output, limits.archiveBytes) }
                }
            } else original
            validateMenuArchive(zip, limits)
            currentCoroutineContext().ensureActive()
            importer(original)
        } finally {
            // Unique directory atomically created by this invocation, not parent, old
            // package, or source URI.
            work.deleteRecursively()
        }
    }
}

private suspend fun copyMenuPackage(input: InputStream, output: OutputStream, limit: Long): Long {
    val buffer = ByteArray(32 * 1024)
    var total = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val n = input.read(buffer)
        if (n < 0) break
        val count = if (n == 0) {
            val one = input.read()
            if (one < 0) break
            buffer[0] = one.toByte()
            1
        } else n
        if (count.toLong() > limit - total) throw IOException("Menu package exceeds archive size limit")
        output.write(buffer, 0, count)
        total += count
    }
    currentCoroutineContext().ensureActive()
    return total
}

private data class MenuZipMember(val directory: Boolean, val size: Long, val crc: Long)

private fun safeMenuMemberName(name: String): String {
    if (name.isBlank() || name.length > 4096 || '\u0000' in name || '\\' in name ||
        name.startsWith('/') || Regex("^[A-Za-z]:.*").matches(name)) {
        throw IOException("Invalid menu ZIP entry path")
    }
    val path = name.trimEnd('/')
    if (path.split('/').any { it.isEmpty() || it == "." || it == ".." }) {
        throw IOException("Unsafe menu ZIP entry path")
    }
    return path
}

/** The real import code uses both ZipFile (RED) and ZipInputStream (normal
 * ZipUtils). Check both central and local member identity/CRC/size using
 * bounded buffers before either importer runs. */
internal suspend fun validateMenuArchive(file: File, limits: MenuPackageImportLimits) {
    val central = linkedMapOf<String, MenuZipMember>()
    val folded = hashSetOf<String>()
    var expanded = 0L
    ZipFile(file).use { zip ->
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            currentCoroutineContext().ensureActive()
            val entry = entries.nextElement()
            if (central.size >= limits.entries) throw IOException("Too many menu ZIP entries")
            val path = safeMenuMemberName(entry.name)
            if (!folded.add(path.lowercase(Locale.ROOT))) throw IOException("Duplicate menu ZIP path")
            if (entry.size < 0L || entry.size > limits.entryBytes ||
                entry.size > limits.expandedBytes - expanded || entry.crc < 0 ||
                (entry.isDirectory && entry.size != 0L)) throw IOException("Invalid or oversized menu ZIP entry")
            val actual = zip.getInputStream(entry).use {
                readMenuMember(it, minOf(limits.entryBytes, limits.expandedBytes - expanded))
            }
            if (actual.first != entry.size || actual.second != entry.crc) {
                throw IOException("Invalid menu ZIP member size or CRC")
            }
            expanded += actual.first
            central[path] = MenuZipMember(entry.isDirectory, actual.first, actual.second)
        }
    }
    if (central.values.none { !it.directory }) throw IOException("Empty menu ZIP")
    val lowerFiles = central.filterValues { !it.directory }.keys.mapTo(hashSetOf()) { it.lowercase(Locale.ROOT) }
    for (path in central.keys) {
        var parent = path.substringBeforeLast('/', "")
        while (parent.isNotEmpty()) {
            if (parent.lowercase(Locale.ROOT) in lowerFiles) throw IOException("Conflicting menu ZIP paths")
            parent = parent.substringBeforeLast('/', "")
        }
    }
    val seen = hashSetOf<String>()
    expanded = 0L
    ZipInputStream(file.inputStream().buffered()).use { zip ->
        while (true) {
            currentCoroutineContext().ensureActive()
            val entry = zip.nextEntry ?: break
            val path = safeMenuMemberName(entry.name)
            if (!seen.add(path)) throw IOException("Duplicate local menu ZIP path")
            val expected = central[path] ?: throw IOException("Unexpected local menu ZIP path")
            val actual = readMenuMember(zip, minOf(limits.entryBytes, limits.expandedBytes - expanded))
            if (expected != MenuZipMember(entry.isDirectory, actual.first, actual.second)) {
                throw IOException("Local and central menu ZIP entries disagree")
            }
            expanded += actual.first
            zip.closeEntry()
        }
    }
    if (seen != central.keys) throw IOException("Missing local menu ZIP entries")
}

private suspend fun readMenuMember(input: InputStream, limit: Long): Pair<Long, Long> {
    val buffer = ByteArray(32 * 1024)
    val crc = CRC32()
    var total = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val n = input.read(buffer)
        if (n < 0) break
        val count = if (n == 0) {
            val one = input.read()
            if (one < 0) break
            buffer[0] = one.toByte()
            1
        } else n
        if (count.toLong() > limit - total) throw IOException("Menu ZIP expands beyond allowed size")
        crc.update(buffer, 0, count)
        total += count
    }
    return total to crc.value
}
