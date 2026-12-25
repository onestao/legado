package io.legado.app.help.storage

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipFile

/** Local archive publication only. The target is never opened for writing. */
internal class BackupPublicationUncertain:IOException("本地备份目标已发布，但复核未完成，请检查目标文件；未确认此前备份仍存在")

internal object VerifiedBackupPublication {
    private const val MAX_ARCHIVE = 8L * 1024 * 1024 * 1024
    private const val MAX_ENTRY = 512L * 1024 * 1024
    private const val MAX_ENTRIES = 100_000
    data class Proof(val bytes: Long, val sha256: String)
    data class Outcome(val fileName: String, val proof: Proof, val retainedPrevious: Boolean = false)

    fun verifyZip(file: File, checkActive: () -> Unit): Proof {
        require(file.isFile && file.length() in 1..MAX_ARCHIVE) { "备份压缩包为空或过大" }
        val proof = file.inputStream().use { digest(it, file.length(), checkActive) }
        val names = hashSetOf<String>()
        var total = 0L
        var files = 0
        var count = 0
        ZipFile(file).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                checkActive()
                val entry = entries.nextElement()
                val name = entry.name.trimEnd('/')
                require(++count <= MAX_ENTRIES && name.isNotBlank() && name.length <= 4096 &&
                    !entry.name.startsWith('/') && !entry.name.contains('\\') && !entry.name.contains('\u0000') &&
                    !name.matches(Regex("^[A-Za-z]:.*")) &&
                    name.split('/').all { it.isNotEmpty() && it != "." && it != ".." } &&
                    names.add(name.lowercase(Locale.ROOT))) { "备份压缩包路径无效或重复" }
                if (entry.isDirectory) continue
                files++
                require(entry.size in 0..MAX_ENTRY && entry.crc >= 0 && entry.compressedSize >= 0) { "备份压缩包条目无效" }
                val crc = CRC32()
                var size = 0L
                zip.getInputStream(entry).use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        checkActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        check(n > 0) { "备份压缩包读取未推进" }
                        size += n
                        total += n
                        require(size <= MAX_ENTRY && total <= MAX_ARCHIVE) { "备份压缩包展开超限" }
                        crc.update(buffer, 0, n)
                    }
                }
                require(size == entry.size && crc.value == entry.crc &&
                    size / entry.compressedSize.coerceAtLeast(1L) <= 10_000L) { "备份压缩包 CRC 或大小校验失败" }
            }
        }
        require(files > 0) { "备份压缩包没有文件" }
        checkActive()
        return proof
    }

    /** Atomic installer must be a true same-filesystem atomic replacement. No fallbacks. */
    fun publishFile(source: File, proof: Proof, directory: File, fileName: String, checkActive: () -> Unit,
                    atomicReplace: (File, File) -> Unit): Outcome {
        checkActive()
        require(safeFileName(fileName)) { "无效备份文件名" }
        check(directory.isDirectory || directory.mkdirs()) { "创建备份目录失败" }
        val root = directory.canonicalFile
        val target = File(root, fileName)
        require(target.canonicalFile == target.absoluteFile && (!target.exists() || target.isFile) &&
            source.canonicalFile != target) { "备份目标不是可替换的普通文件" }
        val stage = File.createTempFile(".legado-backup-", ".part", root)
        try {
            FileOutputStream(stage).use { output ->
                copyVerified(source, output, proof, checkActive)
                output.flush()
                output.fd.sync()
            }
            require(stage.inputStream().use { digest(it, proof.bytes, checkActive) } == proof) { "备份写入校验失败" }
            require(stage.canonicalFile == stage.absoluteFile && target.canonicalFile == target.absoluteFile &&
                (!target.exists() || target.isFile)) { "备份发布目标已变化" }
            checkActive() // after this point a successful atomic replacement is a local commit
            try{atomicReplace(stage,target)}catch(e:Exception){
                // A checked atomic owner callback may discover ambiguity after
                // the syscall. If the staged name vanished, previous contents
                // cannot be promised; never blindly overwrite a newer target.
                if(!stage.exists())throw BackupPublicationUncertain()
                throw e
            }
            // The old name has already been atomically replaced. A post-commit
            // readback failure is explicitly uncertain, not a claim that the
            // old archive survived or a reason to overwrite another writer.
            val exact=runCatching {
                target.canonicalFile==target.absoluteFile && target.isFile &&
                    target.inputStream().use { digest(it,proof.bytes,{}) }==proof
            }.getOrDefault(false)
            if(!exact)throw BackupPublicationUncertain()
            return Outcome(fileName, proof)
        } finally {
            // delete only our exclusive temporary file; if rename succeeded it no longer exists.
            stage.delete()
        }
    }

    data class Document(val id: String, val name: String)
    interface Documents {
        /** Must throw on list/auth/IO failure, never silently synthesize an empty directory. */
        fun list(): List<Document>
        fun create(fileName: String): String
        fun openWrite(id: String): OutputStream
        fun openRead(id: String): InputStream
        fun delete(id: String): Boolean
    }
    /** SAF has no mandated atomic replace operation. Never open an existing document for write. */
    fun publishDocument(source: File, proof: Proof, documents: Documents, requestedName: String,
                        datedName: String, checkActive: () -> Unit): Outcome {
        require(safeFileName(requestedName) && safeFileName(datedName))
        checkActive()
        val before = checkedList(documents)
        val retained = before.any { it.name.equals(requestedName, ignoreCase = true) }
        // A fresh name per attempt, not a new onlyLatestBackup setting or a guessed provider swap.
        val requested = if (retained) datedName.removeSuffix(".zip").take(180) + "-" + UUID.randomUUID() + ".zip" else requestedName
        require(safeFileName(requested) && before.none { it.name.equals(requested, ignoreCase = true) })
        checkActive()
        val id = documents.create(requested)
        // An old ID or alias returned by a broken provider has no write/delete authority.
        require(id.isNotBlank() && before.none { it.id == id }) { "备份提供方返回已有文件，未覆盖" }
        var provedNew = false
        var committed = false
        var failure: Throwable? = null
        try {
            val listed = checkedList(documents)
            require(listed.any { it.id == id && it.name == requested } &&
                listed.count { it.name.equals(requested, ignoreCase = true) } == 1 &&
                containsPrevious(before, listed)) { "无法确认备份新文件，未覆盖已有文件" }
            provedNew = true
            checkActive()
            documents.openWrite(id).use { copyVerified(source, it, proof, checkActive); it.flush() }
            require(documents.openRead(id).use { digest(it, proof.bytes, checkActive) } == proof) { "备份写入校验失败" }
            val after = checkedList(documents)
            require(after.any { it.id == id && it.name == requested } &&
                after.count { it.name.equals(requested, ignoreCase = true) } == 1 &&
                containsPrevious(before, after)) { "无法确认备份新文件，保留原备份" }
            checkActive()
            committed = true
            return Outcome(requested, proof, retained)
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            if (!committed) {
                // Attempt cleanup only of this verified new document, never an old listed ID.
                // If identity changed or listing failed do not delete; report possible incomplete file.
                val removed = provedNew && runCatching {
                    val current = checkedList(documents)
                    current.any { it.id == id && it.name == requested } &&
                        current.count { it.name.equals(requested, ignoreCase = true) } == 1 &&
                        containsPrevious(before, current) && documents.delete(id) &&
                        checkedList(documents).none { it.id == id }
                }.getOrDefault(false)
                if (!removed) {
                    val note = IOException("新备份未完整校验，可能残留文件 $requested，请勿还原")
                    failure?.addSuppressed(note)
                    // Preserve cancellation/error control flow. Other ordinary failures should
                    // explicitly display that a provider may have retained an incomplete file.
                    if (failure is Exception && failure !is java.util.concurrent.CancellationException) {
                        throw IOException("${failure.localizedMessage}；${note.message}", failure)
                    }
                }
            }
        }
    }

    private fun containsPrevious(before: List<Document>, after: List<Document>): Boolean {
        val byId = after.associateBy { it.id }
        return before.all { byId[it.id] == it }
    }
    private fun checkedList(documents: Documents): List<Document> = documents.list().also { list ->
        require(list.size <= MAX_ENTRIES && list.all { it.id.isNotBlank() && it.name.isNotBlank() } &&
            list.map { it.id }.toSet().size == list.size) { "备份目录列表不可靠" }
    }
    private fun safeFileName(name: String) = name.length in 5..240 && name.endsWith(".zip") &&
        name.none { it == '/' || it == '\\' || it.isISOControl() } && name != ".zip" && name != "..zip"

    private fun copyVerified(source: File, output: OutputStream, proof: Proof, checkActive: () -> Unit) {
        require(source.isFile && source.length() == proof.bytes && proof.bytes in 1..MAX_ARCHIVE)
        FileInputStream(source).use { input ->
            require(digest(input, proof.bytes, checkActive, output) == proof) { "备份源文件已变化" }
        }
    }
    private fun digest(input: InputStream, expectedBytes: Long, checkActive: () -> Unit, output: OutputStream? = null): Proof {
        require(expectedBytes in 1..MAX_ARCHIVE)
        var count = 0L
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            checkActive()
            val n = input.read(buffer)
            if (n < 0) break
            if (n <= 0) throw IOException("备份读取未推进")
            count += n
            require(count <= expectedBytes) { "备份文件长度变化" }
            digest.update(buffer, 0, n)
            output?.write(buffer, 0, n)
        }
        require(count == expectedBytes) { "备份文件不完整" }
        return Proof(count, digest.digest().joinToString("") { "%02x".format(it) })
    }
}

/** One process-level Backup mutex owns this namespace. Unmarked/foreign jobs are untouched.
 * Only app-private scratch is cleaned; prior external archives and Restore's stage are unrelated. */
internal class OwnedBackupWorkspace private constructor(val directory: File) {
    val payload = File(directory, "payload")
    val archive = File(directory, "archive.zip")
    fun close(): Boolean = deleteOwned(directory)

    companion object {
        private const val ROOT = "backup-work-v1"
        private const val MARKER = ".legado-backup-owner"
        private val jobName = Regex("job-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private fun root(filesDir: File): File = File(filesDir.canonicalFile, ROOT).also {
            check(it.canonicalFile == it.absoluteFile && (it.isDirectory || it.mkdirs())) { "无法打开备份工作目录" }
        }
        fun begin(filesDir: File): OwnedBackupWorkspace {
            val directory = File(root(filesDir), "job-" + UUID.randomUUID())
            check(directory.mkdir()) { "创建独立备份工作目录失败" }
            val marker = File(directory, MARKER)
            try {
                FileOutputStream(marker).use { it.write(directory.name.toByteArray(Charsets.UTF_8)); it.fd.sync() }
                return OwnedBackupWorkspace(directory).also { check(it.payload.mkdir()) }
            } catch (e: Throwable) {
                // Directory was just created exclusively here; only our known files.
                marker.delete()
                File(directory, "payload").delete()
                directory.delete()
                throw e
            }
        }

        /** Called under Backup's same mutex, before any other generation can begin. */
        fun cleanupAbandoned(filesDir: File): Int {
            val root = root(filesDir)
            return (root.listFiles() ?: throw IOException("无法列出备份工作目录")).count { deleteOwned(it) }
        }
        private fun deleteOwned(directory: File): Boolean {
            if (!jobName.matches(directory.name) || !directory.isDirectory || directory.canonicalFile != directory.absoluteFile) return false
            val marker = File(directory, MARKER)
            if (!marker.isFile || marker.canonicalFile != marker.absoluteFile || marker.length() != directory.name.length.toLong() ||
                marker.readText() != directory.name) return false
            val children = directory.listFiles() ?: return false
            // Keep marker until cleanup actually succeeds. Never traverse a symlink or foreign directory.
            if (!children.filter { it != marker }.all { deleteTree(it) }) return false
            return marker.delete() && directory.delete()
        }
        private fun deleteTree(file: File): Boolean {
            if (file.canonicalFile != file.absoluteFile) return false
            if (file.isDirectory) {
                val children = file.listFiles() ?: return false
                if (!children.all { deleteTree(it) }) return false
            }
            return file.delete()
        }
    }
}
