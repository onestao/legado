package io.legado.app.help.storage

import android.os.Build
import android.system.Os
import android.system.OsConstants
import java.io.File

/** API24/25 native exact owner checks retained; API26+ uses real NIO filesystem primitives. */
internal object ArchiveAtomicFiles {
    fun move(source:File,target:File,replace:Boolean=false) {
        if(Build.VERSION.SDK_INT>=26) {
            ArchiveNioFiles.move(source,target,replace)
            return
        }
        require(source.absoluteFile==source.canonicalFile && target.absoluteFile==target.canonicalFile &&
            source.parentFile==target.parentFile && source!=target)
        val parent=checkNotNull(source.parentFile)
        val parentStat=Os.lstat(parent.absolutePath)
        require(OsConstants.S_ISDIR(parentStat.st_mode))
        val before=Os.lstat(source.absolutePath)
        require(OsConstants.S_ISREG(before.st_mode)||OsConstants.S_ISDIR(before.st_mode))
        // Private owner serialization is required at every call. No hidden
        // replacement at a new task/owner name.
        val targetBefore=try{Os.lstat(target.absolutePath)}catch(e:android.system.ErrnoException){
            if(e.errno!=OsConstants.ENOENT)throw e
            null
        }
        require(targetBefore==null || replace && OsConstants.S_ISREG(before.st_mode) &&
            OsConstants.S_ISREG(targetBefore.st_mode))
        Os.rename(source.absolutePath,target.absolutePath)
        val after=Os.lstat(target.absolutePath)
        val parentAfter=Os.lstat(parent.absolutePath)
        check(!source.exists()&&after.st_dev==before.st_dev&&after.st_ino==before.st_ino&&
            parentAfter.st_dev==parentStat.st_dev&&parentAfter.st_ino==parentStat.st_ino)
    }
    fun syncDirectory(directory:File) {
        if(Build.VERSION.SDK_INT>=26) {
            ArchiveNioFiles.syncDirectory(directory)
            return
        }
        require(directory.absoluteFile==directory.canonicalFile)
        val before=Os.lstat(directory.absolutePath)
        require(OsConstants.S_ISDIR(before.st_mode))
        val fd=Os.open(directory.absolutePath,OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW,0)
        try{
            val actual=Os.fstat(fd)
            require(OsConstants.S_ISDIR(actual.st_mode)&&actual.st_dev==before.st_dev&&actual.st_ino==before.st_ino)
            Os.fsync(fd)
        }finally{Os.close(fd)}
    }
}
