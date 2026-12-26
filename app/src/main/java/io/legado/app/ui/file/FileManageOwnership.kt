package io.legado.app.ui.file

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.Closeable
import java.io.File
import java.io.FileDescriptor

/** Identity from lstat, never File.exists/isDirectory alone (which follow links).
 * API24+ Android Os, no new storage permission, no read of file contents. */
internal data class FileManageStamp(
    val device: Long, val inode: Long, val mode: Int, val size: Long,
    val modified: Long, val changed: Long
) {
    val directory get() = OsConstants.S_ISDIR(mode)
    val regular get() = OsConstants.S_ISREG(mode)
    val supported get() = inode != 0L && (directory || regular)
    fun sameDirectory(other: FileManageStamp) =
        directory && other.directory && device == other.device && inode == other.inode && inode != 0L

    companion object {
        fun from(value: StructStat) = FileManageStamp(value.st_dev, value.st_ino,
            value.st_mode, value.st_size, value.st_mtime, value.st_ctime)
        fun at(file: File) = from(Os.lstat(file.absolutePath))
    }
}

internal data class FileManageDirectory(val file: File, val stamp: FileManageStamp)

/** Every row carries the immutable listing identity. A stale callback with the
 * same path or a replacement row must not acquire authority from a fresh list. */
internal data class FileManageEntry(
    val file: File, val generation: Long, val parent: FileManageDirectory, val stamp: FileManageStamp?
) {
    val directory get() = stamp?.directory == true
}

internal data class FileManageListing(
    val root: FileManageDirectory, val parent: FileManageDirectory, val entries: List<FileManageEntry>,
    val generation: Long
)

internal object FileManageOwnership {
    private val hidden = setOf(".backup", ".backups")

    private fun eligiblePath(root: File, file: File): Boolean {
        val base = root.absolutePath
        val target = file.absolutePath
        if (target == base) return root.absoluteFile == root.canonicalFile
        if (!target.startsWith(base.trimEnd(File.separatorChar) + File.separator)) return false
        val relative = target.removePrefix(base.trimEnd(File.separatorChar) + File.separator)
        return relative.split(File.separatorChar).none { it == ".." || it == "." ||
            it.lowercase(java.util.Locale.ROOT) in hidden } && file.absoluteFile == file.canonicalFile
    }

    fun directory(file: File): FileManageDirectory {
        val stamp = FileManageStamp.at(file)
        require(stamp.directory && stamp.supported && file.absoluteFile == file.canonicalFile)
        return FileManageDirectory(file.absoluteFile, stamp)
    }

    fun list(rootFile: File, parentFile: File, pinnedRoot: FileManageDirectory?, generation: Long): FileManageListing {
        val root = directory(rootFile)
        require(pinnedRoot == null || pinnedRoot.file == root.file && pinnedRoot.stamp.sameDirectory(root.stamp))
        require(eligiblePath(root.file, parentFile))
        val parent = directory(parentFile)
        val files = checkNotNull(parent.file.listFiles())
        val entries = files.map { file ->
            val stamp = runCatching { FileManageStamp.at(file) }.getOrNull()
            FileManageEntry(file.absoluteFile, generation, parent, stamp)
        }.filterNot { it.stamp?.regular != true && it.file.name.lowercase(java.util.Locale.ROOT) in hidden }
            .sortedWith(compareBy({ !it.directory }, { it.file.name }))
        require(root.stamp.sameDirectory(FileManageStamp.at(root.file)) &&
            parent.stamp.sameDirectory(FileManageStamp.at(parent.file)))
        return FileManageListing(root, parent, entries, generation)
    }

    /** Check the same accepted parent, direct path, regular/directory identity,
     * metadata and root before any open or delete acquisition. */
    fun current(root: FileManageDirectory, entry: FileManageEntry): Boolean = runCatching {
        val stamp = entry.stamp ?: return false
        stamp.supported && entry.file.parentFile == entry.parent.file &&
            eligiblePath(root.file, entry.parent.file) &&
            entry.file.absoluteFile == entry.file.canonicalFile &&
            entry.file.name != "." && entry.file.name != ".." &&
            !(stamp.directory && entry.file.name.lowercase(java.util.Locale.ROOT) in hidden) &&
            root.stamp.sameDirectory(FileManageStamp.at(root.file)) &&
            entry.parent.stamp.sameDirectory(FileManageStamp.at(entry.parent.file)) &&
            stamp == FileManageStamp.at(entry.file)
    }.getOrDefault(false)

    /** Hold the accepted target and parent descriptors through explicit consent
     * so an unlinked inode cannot be recycled as a new path's apparent owner.
     * Only one dialog lease exists per browser; no reading bytes or recursion. */
    fun acquire(root: FileManageDirectory, entry: FileManageEntry): DeleteLease? {
        if (!current(root, entry)) return null
        var parentFd: FileDescriptor? = null
        var targetFd: FileDescriptor? = null
        return try {
            val flags = OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC
            val parent = Os.open(entry.parent.file.absolutePath, flags, 0).also { parentFd = it }
            val target = Os.open(entry.file.absolutePath, flags, 0).also { targetFd = it }
            if (!entry.parent.stamp.sameDirectory(FileManageStamp.from(Os.fstat(parent))) ||
                entry.stamp != FileManageStamp.from(Os.fstat(target)) || !current(root, entry)) return null
            DeleteLease(root, entry, parent, target).also { parentFd = null; targetFd = null }
        } catch (_: Exception) {
            null
        } finally {
            targetFd?.let { runCatching { Os.close(it) } }
            parentFd?.let { runCatching { Os.close(it) } }
        }
    }

    enum class DeleteResult { REMOVED, FAILED, STALE }

    internal class DeleteLease(
        private val root: FileManageDirectory, val entry: FileManageEntry,
        private val parentFd: FileDescriptor, private val targetFd: FileDescriptor
    ) : Closeable {
        private var closed = false

        @Synchronized fun remove(): DeleteResult {
            if (closed) return DeleteResult.STALE
            if (!runCatching {
                    entry.stamp == FileManageStamp.from(Os.fstat(targetFd)) &&
                        entry.parent.stamp.sameDirectory(FileManageStamp.from(Os.fstat(parentFd))) &&
                        current(root, entry)
                }.getOrDefault(false)) return DeleteResult.STALE

            // Android's public File.delete is path-based, not an atomic
            // compare-and-unlink syscall. Holding and checking the descriptors
            // protects stale UI/identity and inode reuse, but cannot eliminate
            // the last syscall race with an unrelated external writer.
            // Refuse any changed proof; never retry or delete another path.
            return try {
                if (!entry.file.delete()) return DeleteResult.FAILED
                // If another entry appeared after deletion, do not assert it
                // is the selected item, and certainly do not delete it again.
                Os.lstat(entry.file.absolutePath)
                DeleteResult.STALE
            } catch (error: ErrnoException) {
                if (error.errno == OsConstants.ENOENT) DeleteResult.REMOVED else DeleteResult.FAILED
            } catch (_: Exception) {
                DeleteResult.FAILED
            }
        }

        @Synchronized override fun close() {
            if (closed) return
            closed = true
            runCatching { Os.close(targetFd) }
            runCatching { Os.close(parentFd) }
        }
    }
}
