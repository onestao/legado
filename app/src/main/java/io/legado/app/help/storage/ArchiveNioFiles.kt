package io.legado.app.help.storage

import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes

/** Strict same-directory local archive moves and durable directory sync. No copy or fallback. */
internal object ArchiveNioFiles {
    private fun attributes(file:File)=Files.readAttributes(file.toPath(),BasicFileAttributes::class.java,NOFOLLOW_LINKS)
    private fun identity(file:File):Any=checkNotNull(attributes(file).fileKey())
    fun move(source:File,target:File,replace:Boolean=false) {
        require(source.absoluteFile==source.canonicalFile && target.absoluteFile==target.canonicalFile &&
            source.parentFile==target.parentFile && source!=target)
        val parent=checkNotNull(source.parentFile)
        require(attributes(parent).isDirectory)
        val parentIdentity=identity(parent)
        val before=attributes(source)
        require(before.isRegularFile || before.isDirectory)
        val sourceIdentity=checkNotNull(before.fileKey())
        val targetExists=Files.exists(target.toPath(),NOFOLLOW_LINKS)
        require(!targetExists || replace && before.isRegularFile && attributes(target).isRegularFile)
        require(identity(parent)==parentIdentity && identity(source)==sourceIdentity)
        if(replace)Files.move(source.toPath(),target.toPath(),ATOMIC_MOVE,REPLACE_EXISTING)
        else Files.move(source.toPath(),target.toPath(),ATOMIC_MOVE)
        // Under the real app/archive owner lock, verify the exact same inode
        // reached its new name. A concurrent foreign target is never trusted.
        check(!Files.exists(source.toPath(),NOFOLLOW_LINKS) && identity(parent)==parentIdentity &&
            identity(target)==sourceIdentity)
    }
    fun syncDirectory(directory:File) {
        require(directory.absoluteFile==directory.canonicalFile && attributes(directory).isDirectory)
        val before=identity(directory)
        // Linux permits a read-only directory channel; fsync/force on the
        // actual channel is not a fake data write or a best-effort fallback.
        FileChannel.open(directory.toPath(),READ,NOFOLLOW_LINKS).use{channel->
            require(identity(directory)==before)
            channel.force(true)
            require(identity(directory)==before)
        }
    }
}
