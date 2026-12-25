package io.legado.app.help.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.Os
import android.system.OsConstants
import android.util.Base64
import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import io.legado.app.help.crypto.ProtectedBackupArchive
import io.legado.app.utils.GSON
import io.legado.app.utils.GSONStrict
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Actual restore-owned private retention; caller serializes all access under Restore.mutex.
 * Never store decrypted source ZIPs or archive passwords here. */
internal object RestorePendingArchives {
    private const val DIR="restore-pending-v1"
    private const val ALIAS="legado.restore.pending.v1"
    private const val MAX_TASKS=3
    private const val MAX_BYTES=8L*1024*1024*1024
    private const val RESERVE=256L*1024*1024
    private val idPattern=Regex("[0-9a-f]{64}")
    private val stagePattern=Regex("\\.stage-[0-9a-f-]{36}")
    private const val META="receipt.json"
    private const val PAYLOAD="archive.sealed"
    internal enum class State { READY, KEY_UNAVAILABLE, INVALID }
    internal data class Info(val id:String,val format:CompatibleProtectedBackupZip.Format,
                            val bytes:Long,val createdAt:Long,val state:State)
    internal data class Retained(val id:String,val created:Boolean)
    private data class Receipt(val version:Int=1,val id:String,val format:String,val originalBytes:Long,
        val sealedBytes:Long,val sealedSha:String,val createdAt:Long,val wrappedKey:String?)

    private fun realStoreKey(create:Boolean):SecretKey? {
        val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        val existing=store.getKey(ALIAS,null)
        if(existing is SecretKey)return existing
        if(!create || existing!=null)return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run{
            init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
            generateKey()
        }
    }
    internal val productionStore=Store(::realStoreKey)
    fun list(context:Context)=productionStore.list(context)
    fun retain(context:Context,archive:File,id:String,format:CompatibleProtectedBackupZip.Format,checkpoint:()->Unit)=
        productionStore.retain(context,archive,id,format,checkpoint)
    fun reopen(context:Context,id:String,destination:File,checkpoint:()->Unit)=productionStore.reopen(context,id,destination,checkpoint)
    fun discard(context:Context,id:String)=productionStore.discard(context,id)

    /** Immutable per-instance key provider; production cannot be replaced by a test.
     * Isolated test instances can exercise identical archive bytes/receipt crypto with
     * synthetic JCE key, not claim AndroidKeyStore proof. */
    internal class Store(private val keyProvider:(Boolean)->SecretKey?) {
    private fun storeKey(create:Boolean)=keyProvider(create)
    private fun owned(file:File)=runCatching{file.canonicalFile==file.absoluteFile &&
        !OsConstants.S_ISLNK(Os.lstat(file.absolutePath).st_mode)}.getOrDefault(false)
    private fun root(context:Context,create:Boolean):File {
        val dir=File(context.noBackupFilesDir.canonicalFile,DIR)
        if(create && !dir.exists())check(dir.mkdir())
        if(dir.exists())check(dir.isDirectory&&owned(dir))
        return dir
    }
    private fun payload(dir:File)=File(dir,PAYLOAD)
    private fun receipt(dir:File):Receipt {
        require(dir.isDirectory&&owned(dir)&&idPattern.matches(dir.name))
        val metadata=File(dir,META)
        require(metadata.isFile&&owned(metadata)&&metadata.length() in 1..4096)
        val value=requireNotNull(GSONStrict.fromJson(metadata.readText(Charsets.UTF_8),Receipt::class.java))
        require(value.version==1 && value.id==dir.name && idPattern.matches(value.sealedSha) &&
            value.originalBytes in 1..MAX_BYTES && value.sealedBytes in 1..MAX_BYTES && value.createdAt>0)
        require(value.format in setOf("Protected","LegacyZip"))
        if(value.format=="Protected")require(value.wrappedKey==null && value.id==value.sealedSha && value.originalBytes==value.sealedBytes)
        else require(!value.wrappedKey.isNullOrBlank() && value.wrappedKey.length<=256 &&
            value.sealedBytes==value.originalBytes+ProtectedBackupArchive.overheadBytes)
        val file=payload(dir)
        require(file.isFile && owned(file) && file.length()==value.sealedBytes)
        require(dir.list()?.toSet()==setOf(META,PAYLOAD))
        return value
    }
    private fun hash(file:File,checkpoint:()->Unit):String {
        val digest=MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use {input->
            val buffer=ByteArray(64*1024)
            while(true){checkpoint();val n=input.read(buffer);if(n<0)break;digest.update(buffer,0,n)}
        }
        return digest.digest().joinToString(""){"%02x".format(it)}
    }
    private fun aad(id:String)="legado.restore.pending.v1:$id".toByteArray(Charsets.US_ASCII)
    private fun wrap(key:SecretKey,id:String,raw:ByteArray):String {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key);cipher.updateAAD(aad(id))
        val iv=checkNotNull(cipher.iv);require(iv.size==12)
        return Base64.encodeToString(iv+cipher.doFinal(raw),Base64.NO_WRAP)
    }
    private fun unwrap(id:String,value:String):ByteArray {
        val key=try{storeKey(false)}catch(_:Exception){null}?:throw IOException("待恢复资料的本机密钥已不可用")
        try{
            val data=Base64.decode(value,Base64.NO_WRAP)
            require(data.size==60 && Base64.encodeToString(data,Base64.NO_WRAP)==value)
            val cipher=Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,data.copyOfRange(0,12)));cipher.updateAAD(aad(id))
            return cipher.doFinal(data,12,data.size-12).also{require(it.size==32)}
        }catch(_:Exception){throw IOException("待恢复资料的本机密钥或认证已失效")}
    }
    private fun password(raw:ByteArray):CharArray {
        val hex="0123456789abcdef"
        return CharArray(raw.size*2){i->val n=raw[i/2].toInt() and 255;hex[if(i%2==0)n ushr 4 else n and 15]}
    }
    private fun syncDirectory(directory:File)=ArchiveAtomicFiles.syncDirectory(directory)
    private fun copyExact(source:File,destination:File,expectedBytes:Long,expectedSha:String,checkpoint:()->Unit) {
        require(source.isFile&&owned(source)&&source.length()==expectedBytes && destination.createNewFile())
        val digest=MessageDigest.getInstance("SHA-256")
        FileInputStream(source).use{input->FileOutputStream(destination).use{out->
            val buffer=ByteArray(64*1024);var total=0L
            while(true){checkpoint();val n=input.read(buffer);if(n<0)break;total+=n;require(total<=expectedBytes)
                digest.update(buffer,0,n);out.write(buffer,0,n)}
            require(total==expectedBytes);out.fd.sync()
        }}
        require(digest.digest().joinToString(""){"%02x".format(it)}==expectedSha &&
            hash(destination,checkpoint)==expectedSha)
    }

    fun list(context:Context):List<Info> {
        val dir=root(context,false)
        if(!dir.exists())return emptyList()
        return (checkNotNull(dir.listFiles())).filter{idPattern.matches(it.name)}.map{entry->
            try{
                val r=receipt(entry)
                val keyMissing=r.format=="LegacyZip"&&runCatching{storeKey(false)==null}.getOrDefault(true)
                Info(entry.name,CompatibleProtectedBackupZip.Format.valueOf(r.format),r.originalBytes,r.createdAt,
                    if(keyMissing)State.KEY_UNAVAILABLE else State.READY)
            }catch(_:Exception){Info(entry.name,CompatibleProtectedBackupZip.Format.InvalidOrUnsupported,0,0,State.INVALID)}
        }.sortedByDescending{it.createdAt}
    }

    /** Called only after actual authenticated/legacy-safe preview and before first restore write.
     * Existing retained same id is reusable, never overwritten or regenerated. */
    fun retain(context:Context,archive:File,id:String,format:CompatibleProtectedBackupZip.Format,
               checkpoint:()->Unit):Retained {
        require(idPattern.matches(id) && format in setOf(CompatibleProtectedBackupZip.Format.Protected,CompatibleProtectedBackupZip.Format.LegacyZip))
        val dir=root(context,true);val target=File(dir,id)
        if(target.exists()){
            val r=receipt(target)
            require(r.format==format.name&&r.originalBytes==archive.length()&&hash(payload(target),checkpoint)==r.sealedSha)
            if(r.format=="LegacyZip"){
                // Existing key must still be usable, not silently made anew.
                val key=unwrap(id,checkNotNull(r.wrappedKey));key.fill(0)
            }
            return Retained(id,false)
        }
        // Only interrupted unpublished temporary stages; never delete an existing task.
        val children=checkNotNull(dir.listFiles())
        children.filter{stagePattern.matches(it.name)&&it.isDirectory&&owned(it)}.forEach{
            check(it.deleteRecursively()){"待恢复临时空间未能清理"}
        }
        val tasks=checkNotNull(dir.listFiles())
        require(tasks.all{idPattern.matches(it.name)&&it.isDirectory&&owned(it)} && tasks.size<MAX_TASKS){"待恢复资料已满，请明确处理已有任务"}
        val used=tasks.sumOf{entry->receipt(entry).sealedBytes}
        val sourceBytes=archive.length()
        val legacy=format==CompatibleProtectedBackupZip.Format.LegacyZip
        val sealedBytes=sourceBytes+(if(legacy)ProtectedBackupArchive.overheadBytes else 0)
        require(sourceBytes>0 && sealedBytes in 1..MAX_BYTES && used<=MAX_BYTES-sealedBytes){"待恢复资料空间已满（最多3项/8GiB）"}
        require(dir.usableSpace>=sealedBytes+RESERVE+(if(legacy)sourceBytes else 0)){"待恢复资料空间不足，未开始恢复"}
        val stage=File(dir,".stage-"+UUID.randomUUID()).apply{check(mkdir())}
        try{
            require(hash(archive,checkpoint)==id)
            val destination=payload(stage)
            val wrapped=if(!legacy){
                copyExact(archive,destination,sourceBytes,id,checkpoint)
                null
            }else{
                val existing=runCatching{storeKey(false)}.getOrElse{throw IOException("本机待恢复密钥不可用")}
                val key=existing ?: run{
                    // Key loss for a retained legacy task is not authorization to replace it.
                    require(tasks.none{receipt(it).format=="LegacyZip"}){"已有待恢复资料的本机密钥缺失"}
                    checkNotNull(storeKey(true))
                }
                val secret=ByteArray(32).also{SecureRandom().nextBytes(it)}
                val pass=password(secret)
                val envelope=try{
                    val value=wrap(key,id,secret)
                    val check=unwrap(id,value)
                    try{require(MessageDigest.isEqual(secret,check))}finally{check.fill(0)}
                    ProtectedBackupArchive.seal(archive,stage,pass,checkpoint).use{sealed->
                        // Temporary decrypted verification lives only in the existing nonpersistent fetch owner.
                        ProtectedBackupArchive.openVerified(sealed.file,checkNotNull(archive.parentFile),pass,checkpoint).use{opened->
                            require(opened.file.length()==sourceBytes&&hash(opened.file,checkpoint)==id)
                        }
                        require(!destination.exists())
                        ArchiveAtomicFiles.move(sealed.file,destination)
                    }
                    value
                }finally{secret.fill(0);pass.fill('\u0000')}
                envelope
            }
            require(destination.length()==sealedBytes)
            val r=Receipt(id=id,format=format.name,originalBytes=sourceBytes,sealedBytes=sealedBytes,
                sealedSha=hash(destination,checkpoint),createdAt=System.currentTimeMillis(),wrappedKey=wrapped)
            val bytes=GSON.toJson(r).toByteArray(Charsets.UTF_8)
            require(bytes.size<=4096)
            FileOutputStream(File(stage,META)).use{it.write(bytes);it.fd.sync()}
            syncDirectory(stage);checkpoint()
            require(!target.exists())
            ArchiveAtomicFiles.move(stage,target)
            syncDirectory(dir)
            require(receipt(target)==r)
            return Retained(id,true)
        }finally{if(stage.exists())stage.deleteRecursively()}
    }

    /** The ordinary Restore fetch path creates canonical private cache owners.
     * Reject arbitrary aliases, symlinks, non-cache owners and existing target
     * before authenticating/decrypting. Never canonicalize untrusted targets. */
    private fun requirePrivateDestination(context:Context,destination:File){
        val cache=context.cacheDir.canonicalFile
        val parent=requireNotNull(destination.parentFile)
        require(cache.isDirectory&&cache.absoluteFile==cache.canonicalFile&&parent.isDirectory&&
            parent.absoluteFile==parent.canonicalFile&&parent.path.startsWith(cache.path+File.separator)&&
            destination.absoluteFile==destination&&destination.absoluteFile==destination.canonicalFile&&
            destination.name!="."&&destination.name!=".."){"待恢复资料目标不属于有效私有工作目录"}
        val absent=if(android.os.Build.VERSION.SDK_INT>=26)
            !java.nio.file.Files.exists(destination.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS)
        else try{Os.lstat(destination.absolutePath);false}catch(e:android.system.ErrnoException){
            if(e.errno!=OsConstants.ENOENT)throw e
            true
        }
        require(absent){"待恢复资料目标已存在"}
    }
    /** Copies/decrypts exact original bytes into fresh nonpersistent caller owner only. */
    fun reopen(context:Context,id:String,destination:File,checkpoint:()->Unit) {
        require(idPattern.matches(id))
        requirePrivateDestination(context,destination)
        val entry=File(root(context,false),id)
        val r=receipt(entry)
        val source=payload(entry)
        require(hash(source,checkpoint)==r.sealedSha)
        if(r.format=="Protected")copyExact(source,destination,r.originalBytes,id,checkpoint)
        else{
            val secret=unwrap(id,checkNotNull(r.wrappedKey));val pass=password(secret);secret.fill(0)
            try{
                ProtectedBackupArchive.openVerified(source,checkNotNull(destination.parentFile),pass,checkpoint).use{opened->
                    require(opened.file.length()==r.originalBytes&&hash(opened.file,checkpoint)==id)
                    require(!destination.exists())
                    ArchiveAtomicFiles.move(opened.file,destination)
                }
            }finally{pass.fill('\u0000')}
        }
        require(destination.length()==r.originalBytes&&hash(destination,checkpoint)==id)
    }

    /** Explicit task discard only. Never remove any database receipt or external archive. */
    fun discard(context:Context,id:String):Boolean {
        require(idPattern.matches(id))
        val dir=root(context,false);val entry=File(dir,id)
        if(!entry.exists())return false
        require(entry.isDirectory&&owned(entry)&&entry.canonicalFile.parentFile==dir.canonicalFile)
        // For invalid metadata, only remove the fixed owner files. Refuse unknown
        // directory entries rather than recursively deleting arbitrary contents.
        val files=checkNotNull(entry.listFiles())
        require(files.all{it.name in setOf(META,PAYLOAD) && it.isFile && owned(it)})
        files.forEach{check(it.delete())}
        check(entry.delete());syncDirectory(dir)
        return true
    }
}
}
