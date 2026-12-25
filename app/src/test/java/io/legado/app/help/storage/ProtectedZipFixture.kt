package io.legado.app.help.storage

import android.content.Context
import android.net.Uri
import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import io.legado.app.help.crypto.BasicBackupProjection
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Test-only synthetic archive password. Not used by the actual app or exposed in a fixture file. */
internal object ProtectedZipFixture {
    private fun password()="fixture explicit archive password 竹".toCharArray()
    suspend fun write(context:Context,path:String):Backup.LocalOutcome {
        val key=password()
        try{return Backup.backupLocked(context,path,BackupProtection.Full.authorized(key),uploadCloud=false)}
        finally{key.fill('\u0000')}
    }
    suspend fun prepare(context:Context,file:File):Restore.PreparedRestore {
        val value=Restore.fetchLocal(context,Uri.fromFile(file))
        return try{Restore.prepareFetched(value,password())}catch(e:Throwable){Restore.discardFetched(value);throw e}
    }
    suspend fun preparePending(context:Context,file:File):Restore.PreparedRestore {
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use{input->val buf=ByteArray(65536);while(true){val n=input.read(buf);if(n<0)break;digest.update(buf,0,n)}}
        val id=digest.digest().joinToString(""){"%02x".format(it)}
        val value=Restore.fetchPending(context,id)
        return try{Restore.prepareFetched(value,password())}catch(e:Throwable){Restore.discardFetched(value);throw e}
    }
    suspend fun restore(context:Context,file:File):Boolean {
        val value=prepare(context,file)
        return try{Restore.commitPrepared(value,emptySet())}finally{Restore.discardPrepared(value)}
    }
    fun decrypt(value:String):String {
        val key=password()
        try{return ArchiveTransferCipher.fromPassword(key).use{it.decrypt(value)}}finally{key.fill('\u0000')}
    }
    fun <T> inner(file:File,block:(ZipFile)->T):T {
        val key=password()
        try{return CompatibleProtectedBackupZip.openVerified(file,checkNotNull(file.parentFile),key).use{
            ZipFile(it.file).use(block)
        }}finally{key.fill('\u0000')}
    }
    /** Actual historical *test-only* ZIP from authenticated synthetic inner. The
     * supplied overrides reproduce old unverified appearance paths that new full
     * writer correctly refuses. Never write raw inner/projection proof to production. */
    fun historical(file:File,target:File,overrides:Map<String,ByteArray>) {
        inner(file){zip->
            ZipOutputStream(target.outputStream()).use{out->
                val replaced=hashSetOf<String>()
                zip.entries().toList().forEach{entry->
                    if(entry.name==BasicBackupProjection.proofName ||
                        entry.name.startsWith(ProtectedAppearanceAssets.DIRECTORY+"/"))return@forEach
                    out.putNextEntry(ZipEntry(entry.name))
                    val replacement=overrides[entry.name]
                    if(replacement!=null){out.write(replacement);replaced.add(entry.name)}
                    else if(!entry.isDirectory)zip.getInputStream(entry).use{it.copyTo(out)}
                    out.closeEntry()
                }
                overrides.filterKeys{it !in replaced}.forEach{(name,bytes)->out.putNextEntry(ZipEntry(name));out.write(bytes);out.closeEntry()}
            }
        }
    }
}
