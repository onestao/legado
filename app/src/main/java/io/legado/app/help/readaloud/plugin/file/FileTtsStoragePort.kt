package io.legado.app.help.readaloud.plugin.file

import io.legado.tts.plugin.api.TtsPluginException
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Raised when the single commit point (`commit-ledger.json`) has already succeeded on disk but
 * syncing the primary `index.json` copy failed afterwards. Callers must keep the committed epoch
 * active in memory and repair `index.json` on the next commit or restart.
 */
internal class PrimarySyncDelayedException(
    message: String,
    cause: Throwable? = null
) : TtsPluginException(message, cause = cause, retryable = true)

/**
 * Abstract filesystem operations used by [FileTtsPluginStore] so JVM tests can inject deterministic
 * write, sync, atomic-move, and commit-point failures without altering production logic.
 */
interface FileTtsStoragePort {
    fun ensureDir(dir: File)
    fun readBytes(file: File, maxBytes: Int): ByteArray
    fun writeAtomic(target: File, bytes: ByteArray, expectedSha256: String)
    fun commitIndexAtomic(
        indexFile: File,
        mirrorFile: File,
        ledgerFile: File,
        indexBytes: ByteArray,
        indexSha256: String,
        ledgerBytes: ByteArray,
        ledgerSha256: String
    )
    fun deleteIfExists(file: File)
    fun deleteDirRecursively(dir: File)
    fun listFiles(dir: File): List<File>
}

/**
 * Default strict atomic storage port using temp-write + `fsync` + readback SHA-256 verification +
 * `ATOMIC_MOVE`. Refuses non-atomic fallback when the filesystem does not support `ATOMIC_MOVE`.
 *
 * Three-step linearization order for [commitIndexAtomic]:
 * 1. Atomically write `mirrorFile` (redundant index replica for epoch E).
 * 2. Atomically write `ledgerFile` (**SINGLE COMMIT POINT** for epoch E).
 * 3. Atomically write `indexFile` (primary index replica for epoch E; failure throws
 *    [PrimarySyncDelayedException] because epoch E is already committed).
 */
class DefaultFileTtsStoragePort : FileTtsStoragePort {

    override fun ensureDir(dir: File) {
        if (dir.isDirectory) return
        if (dir.exists() && !dir.isDirectory) {
            throw FileTtsPluginException("目标路径已存在且不是目录：${dir.name}")
        }
        if (!dir.mkdirs() && !dir.isDirectory) {
            throw FileTtsPluginException("无法创建插件存储目录：${dir.name}")
        }
    }

    override fun readBytes(file: File, maxBytes: Int): ByteArray {
        if (maxBytes <= 0) {
            throw FileTtsPluginException("读取上限必须为正数")
        }
        if (!file.exists()) {
            throw BlobMissingException("文件不存在：${file.name}")
        }
        if (!file.isFile) {
            throw ConfirmedCorruptionException("目标路径不是普通文件：${file.name}")
        }
        val reportedLen = file.length()
        if (reportedLen > maxBytes.toLong()) {
            throw ConfirmedCorruptionException("文件 '${file.name}' 大小 ($reportedLen bytes) 超过上限 ($maxBytes bytes)")
        }
        return try {
            FileInputStream(file).use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read.toLong()
                    if (total > maxBytes.toLong()) {
                        throw ConfirmedCorruptionException("文件 '${file.name}' 实际大小超过上限 ($maxBytes bytes)")
                    }
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
        } catch (e: FileTtsPluginException) {
            throw e
        } catch (e: IOException) {
            if (!file.exists()) {
                throw BlobMissingException("文件不存在：${file.name}")
            }
            throw TransientReadException("读取文件 '${file.name}' 时发生暂时 I/O 错误", e)
        }
    }

    override fun writeAtomic(target: File, bytes: ByteArray, expectedSha256: String) {
        val parent = target.parentFile
            ?: throw FileTtsPluginException("目标文件缺少父目录：${target.name}")
        ensureDir(parent)
        val temp = File(parent, "${target.name}.${UUID.randomUUID()}.tmp")
        var moved = false
        try {
            writeSyncAndVerify(temp, bytes, expectedSha256)
            moveAtomicReplacing(temp, target)
            moved = true
        } catch (e: FileTtsPluginException) {
            throw e
        } catch (e: IOException) {
            throw FileTtsPluginException("原子写入文件 '${target.name}' 失败", e)
        } finally {
            if (!moved) {
                runCatching { deleteIfExists(temp) }
            }
        }
    }

    override fun commitIndexAtomic(
        indexFile: File,
        mirrorFile: File,
        ledgerFile: File,
        indexBytes: ByteArray,
        indexSha256: String,
        ledgerBytes: ByteArray,
        ledgerSha256: String
    ) {
        // Step 1: Prepare redundant replica at epoch E (not yet committed).
        writeAtomic(mirrorFile, indexBytes, indexSha256)
        // Step 2: Single commit point — ledger binds epoch E + index payload hash + high-water marks.
        writeAtomic(ledgerFile, ledgerBytes, ledgerSha256)
        // Step 3: Sync primary replica. Any failure here occurs AFTER linearization.
        try {
            writeAtomic(indexFile, indexBytes, indexSha256)
        } catch (t: Throwable) {
            throw PrimarySyncDelayedException("提交账本已落盘，主索引同步延迟：'${indexFile.name}'", t)
        }
    }

    override fun deleteIfExists(file: File) {
        if (!file.exists()) return
        try {
            Files.deleteIfExists(file.toPath())
        } catch (e: IOException) {
            throw FileTtsPluginException("删除文件 '${file.name}' 失败", e)
        }
    }

    override fun deleteDirRecursively(dir: File) {
        if (!dir.exists()) return
        deleteRecursivelyInternal(dir)
    }

    override fun listFiles(dir: File): List<File> {
        if (!dir.exists()) return emptyList()
        if (!dir.isDirectory) {
            throw ConfirmedCorruptionException("目标路径不是目录：'${dir.name}'")
        }
        val entries = dir.listFiles()
            ?: throw TransientReadException("列举目录 '${dir.name}' 失败，目录暂时不可读")
        return entries.toList()
    }

    private fun deleteRecursivelyInternal(node: File) {
        val path = node.toPath()
        if (node.isDirectory && !Files.isSymbolicLink(path)) {
            val children = node.listFiles()
                ?: throw TransientReadException("删除目录时列举 '${node.name}' 失败")
            for (child in children) {
                deleteRecursivelyInternal(child)
            }
        }
        try {
            Files.deleteIfExists(path)
        } catch (e: IOException) {
            throw FileTtsPluginException("删除路径 '${node.name}' 失败", e)
        }
    }

    private fun writeSyncAndVerify(temp: File, bytes: ByteArray, expectedSha256: String) {
        FileOutputStream(temp).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }
        val verifyBytes = readBytes(temp, bytes.size.coerceAtLeast(1))
        if (verifyBytes.size != bytes.size) {
            throw FileTtsPluginException("写入校验失败：文件 '${temp.name}' 字节长度不一致")
        }
        val actualSha = FileTtsIdentity.sha256Hex(verifyBytes)
        if (actualSha != expectedSha256) {
            throw FileTtsPluginException("写入校验失败：文件 '${temp.name}' SHA-256 不一致")
        }
    }

    private fun moveAtomicReplacing(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: AtomicMoveNotSupportedException) {
            throw FileTtsPluginException("文件系统不支持原子替换（ATOMIC_MOVE），拒绝非原子写入：'${target.name}'")
        }
    }
}
