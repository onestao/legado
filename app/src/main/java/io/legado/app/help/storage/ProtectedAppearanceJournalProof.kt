package io.legado.app.help.storage

import io.legado.app.help.config.AtomicByteFileStore
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest

/** Only app-private reader layout files. A typed restore never rolls an unknown
 * newer local file back merely because a generic journal owns an older snapshot. */
internal object ProtectedAppearanceJournalProof {
    const val MAX_BYTES=512*1024L
    const val ABSENT="absent"
    val owners=setOf("shareReadConfig.json","epubShareReadConfig.json")
    private val sha=Regex("[0-9a-f]{64}")
    data class Entry(val owner:String,val before:String,val beforeLive:String,
                     val absentBeforeLiveJson:String?=null,val after:String?=null)
    enum class Recovery { NO_WRITE, ROLLBACK_OWNED_POST, CONFLICT }
    fun digest(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
    fun digest(raw:String)=digest(raw.toByteArray(Charsets.UTF_8))
    fun valid(entries:List<Entry>,armed:Boolean):Boolean=entries.isNotEmpty()&&entries.size<=owners.size&&
        entries.map{it.owner}.distinct().size==entries.size&&entries.all{
            it.owner in owners&&(it.before==ABSENT||sha.matches(it.before))&&sha.matches(it.beforeLive)&&
                (if(it.before==ABSENT)it.absentBeforeLiveJson?.let{raw->
                    raw.toByteArray(Charsets.UTF_8).size.toLong() in 1..MAX_BYTES&&digest(raw)==it.beforeLive
                }==true else it.absentBeforeLiveJson==null)&&
                (if(armed)it.after?.let(sha::matches)==true else it.after==null)
        }
    private fun exists(f:File):Boolean {
        if(Files.exists(f.toPath(),LinkOption.NOFOLLOW_LINKS))return true
        require(Files.notExists(f.toPath(),LinkOption.NOFOLLOW_LINKS)){"Appearance path existence is uncertain"}
        return false
    }
    private fun verifyPath(file:File) {
        require(file.absoluteFile==file.canonicalFile&&!Files.isSymbolicLink(file.toPath()))
    }
    /** No recovery of unrelated AtomicTextFileStore staging/backup implicit here. */
    fun read(file:File):ByteArray? {
        verifyPath(file)
        for(suffix in listOf("staging","backup")) {
            val adjacent=File(file.parentFile,".${file.name}.$suffix")
            verifyPath(adjacent);require(!exists(adjacent)){"Appearance owner has unresolved atomic files"}
        }
        if(!exists(file))return null
        require(Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS)&&file.length() in 1..MAX_BYTES)
        val bytes=file.inputStream().use{input->
            val out=java.io.ByteArrayOutputStream()
            val buf=ByteArray(8192)
            while(true) {
                val n=input.read(buf);if(n<0)break
                require(n>0 && out.size().toLong()+n<=MAX_BYTES)
                out.write(buf,0,n)
            }
            out.toByteArray()
        }
        require(bytes.size.toLong() in 1..MAX_BYTES && file.length()==bytes.size.toLong())
        return bytes
    }
    fun proof(file:File):String=read(file)?.let(::digest)?:ABSENT
    fun snapshotProof(file:File,existed:Boolean):String=proof(file).also{require((it!=ABSENT)==existed)}
    /** Only the same bounded app-owned typed target and exact post bytes can
     * reach this actual mutation. Caller already holds real reader mutation lock
     * and verifies the snapshot/live proof; recheck raw ownership just before write. */
    fun restoreOwnedPost(file:File,entry:Entry,oldBytes:ByteArray?) {
        require(file.name==entry.owner&&valid(listOf(entry),true)&&
            (oldBytes==null||oldBytes.size.toLong() in 1..MAX_BYTES)&&
            (oldBytes?.let(::digest)?:ABSENT)==entry.before)
        check(recovery(entry,proof(file))==Recovery.ROLLBACK_OWNED_POST)
        if(oldBytes==null)Files.delete(file.toPath())
        else AtomicByteFileStore(file).writeVerified(oldBytes){digest(it.readBytes())==entry.before}
        check(proof(file)==entry.before)
    }
    fun recovery(entry:Entry,current:String?):Recovery = when {
        !valid(listOf(entry),true)||current==null -> Recovery.CONFLICT
        current==entry.before -> Recovery.NO_WRITE
        current==entry.after -> Recovery.ROLLBACK_OWNED_POST
        else -> Recovery.CONFLICT
    }
}
