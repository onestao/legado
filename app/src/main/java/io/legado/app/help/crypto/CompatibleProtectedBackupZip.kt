package io.legado.app.help.crypto

import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Public legacy-safe config + one authenticated ciphertext split into ordinary STORED entries.
 * All paths are fixed, only the complete authenticated inner ZIP can reach full restore. */
internal object CompatibleProtectedBackupZip {
    internal const val partBytes = 256L * 1024 * 1024
    private const val maxParts = 32
    private const val maxOuter = 8L * 1024 * 1024 * 1024
    private const val reserve = 256L * 1024 * 1024
    private const val U32 = 0xffffffffL
    private const val chunk = 65536
    private const val cfg = BasicBackupProjection.fileName
    internal const val basicMarker = "legado-basic-v1.marker"
    private val marker = "legado-basic-settings-v1\n".toByteArray(Charsets.US_ASCII)
    internal fun partName(index: Int) = "legado-protected-v2.part-" + index.toString().padStart(3,'0') + ".bin"

    enum class Format { LegacyZip, Protected, BasicOnly, InvalidOrUnsupported }
    private data class Record(val name: String, val size: Long, val crc: Long, val offset: Long, val time: Long)
    private data class Layout(val format: Format, val records: List<Record>, val raw: Long)
    private data class CentralEntry(val name: String, val size: Long, val compressed: Long, val crc: Long, val offset: Long)
    private fun verify(ok: Boolean) { if (!ok) throw IOException("Invalid compatible backup container") }
    private fun RandomAccessFile.u16() = readUnsignedByte() or (readUnsignedByte() shl 8)
    private fun RandomAccessFile.u32(): Long = u16().toLong() or (u16().toLong() shl 16)
    private fun RandomAccessFile.u64(): Long {
        val low=u32(); val high=u32()
        verify(high<=1)
        return low or (high shl 32)
    }
    private fun reserved(name:String):Boolean = name.lowercase(Locale.ROOT).split('/','\\').any {
        it.startsWith("legado-protected") || it.startsWith("legado-basic")
    }

    /** Bounded EOCD and central metadata scan for legacy classification and tiny inner proof.
     * Never opens unknown huge ZipFile central directories. General payload verification is
     * the existing app verifier, not this format classifier. */
    private fun scanCentral(file:File, visit:(RandomAccessFile,Long,Long,Long,Long,String,ByteArray)->Unit) {
        verify(file.length() in 22..maxOuter)
        RandomAccessFile(file,"r").use { f ->
            val end=f.length()
            val tail=ByteArray(minOf(65557L,end).toInt())
            f.seek(end-tail.size); f.readFully(tail)
            fun word(p:Int)=(tail[p].toInt() and 255) or ((tail[p+1].toInt() and 255) shl 8)
            var pos=tail.size-22
            while(pos>=0 && !(word(pos)==0x4b50 && word(pos+2)==0x0605 &&
                    pos+22+word(pos+20)==tail.size))pos--
            verify(pos>=0)
            val eocd=end-tail.size+pos
            f.seek(eocd+4); verify(f.u16()==0 && f.u16()==0)
            val diskCount=f.u16()
            var count=f.u16().toLong()
            verify(diskCount.toLong()==count)
            var size=f.u32(); var start=f.u32(); var stop=eocd
            if(count==65535L || size==U32 || start==U32) {
                verify(eocd>=20); f.seek(eocd-20)
                verify(f.u32()==0x07064b50L && f.u32()==0L)
                val z64=f.u64()
                verify(f.u32()==1L && z64 in 0..(eocd-76)); f.seek(z64)
                verify(f.u32()==0x06064b50L)
                val len=f.u64(); verify(len>=44 && len==eocd-20-z64-12)
                f.u16();f.u16();verify(f.u32()==0L && f.u32()==0L)
                val c=f.u64();verify(c==f.u64() && (count==65535L || count==c));count=c
                val s=f.u64();val o=f.u64()
                verify((size==U32 || size==s) && (start==U32 || start==o))
                size=s;start=o;stop=z64
            }
            verify(count in 0..100_000 && start<=stop && size==stop-start && count<=size/46)
            f.seek(start)
            repeat(count.toInt()) {
                verify(f.filePointer<=stop-46 && f.u32()==0x02014b50L)
                f.skipBytes(12)
                val crc=f.u32();val compressed=f.u32();val plain=f.u32()
                val n=f.u16();val e=f.u16();val c=f.u16()
                f.skipBytes(8)
                val localOffset=f.u32()
                verify(n in 1..4096 && n.toLong()+e+c<=stop-f.filePointer)
                val name=ByteArray(n).also(f::readFully).toString(Charsets.UTF_8)
                val extra=ByteArray(e).also(f::readFully)
                f.seek(f.filePointer+c)
                visit(f,plain,compressed,crc,localOffset,name,extra)
            }
            verify(f.filePointer==stop)
        }
    }

    /** Detect a reserved local header even when central metadata attempts to hide it.
     * Known-length local records can be skipped without reading payload. Descriptor-based
     * ordinary ZIPs use the independently scanned central directory for classification. */
    private fun hasLocalMarker(file:File):Boolean = RandomAccessFile(file,"r").use { f ->
        repeat(100_000) {
            if(f.length()-f.filePointer<30 || f.u32()!=0x04034b50L)return@use false
            f.u16();val flags=f.u16();f.u16()
            f.skipBytes(8);val compressed=f.u32();f.u32()
            val n=f.u16();val e=f.u16()
            if(n !in 1..4096 || n.toLong()+e>f.length()-f.filePointer)return@use false
            val name=ByteArray(n).also(f::readFully).toString(Charsets.UTF_8)
            if(reserved(name))return@use true
            f.seek(f.filePointer+e)
            if(flags and 8!=0 || compressed==U32 || compressed>f.length()-f.filePointer)return@use false
            f.seek(f.filePointer+compressed)
        }
        false
    }

    private fun strictLayout(file:File):Layout {
        verify(file.length() in 1..maxOuter)
        RandomAccessFile(file,"r").use { f ->
            val records=mutableListOf<Record>()
            while(true) {
                val offset=f.filePointer
                verify(offset<=f.length()-4)
                val sig=f.u32()
                if(sig==0x02014b50L){f.seek(offset);break}
                verify(sig==0x04034b50L && records.size<maxParts+1)
                verify(f.u16()==10 && f.u16()==0x800 && f.u16()==0)
                val time=f.u32();val crc=f.u32()
                val compressed=f.u32();val size=f.u32()
                val n=f.u16();val e=f.u16()
                verify(compressed==size && size in 1..partBytes && n in 1..128 && e==0 &&
                    size+n<=f.length()-f.filePointer)
                val name=ByteArray(n).also(f::readFully).toString(Charsets.US_ASCII)
                records+=Record(name,size,crc,offset,time)
                f.seek(f.filePointer+size)
            }
            verify(records.size>=2 && records.first().name==cfg &&
                records.first().size<=BasicBackupProjection.maxBytes)
            val parts=records.drop(1)
            val basic=parts.size==1 && parts.first().name==basicMarker
            val raw=if(basic) {
                verify(parts.first().size==marker.size.toLong());0L
            } else {
                verify(parts.size in 1..maxParts && parts.withIndex().all { (i,r) ->
                    r.name==partName(i) && r.size in 1..partBytes &&
                        (i==parts.lastIndex || r.size==partBytes)
                })
                parts.sumOf { it.size }.also { verify(it>ProtectedBackupArchive.overheadBytes) }
            }
            val central=f.filePointer
            for(r in records) {
                verify(f.u32()==0x02014b50L)
                val z64=r.offset>=U32
                val v=if(z64)45 else 10
                verify((f.u16() and 255)==v && f.u16()==v && f.u16()==0x800 && f.u16()==0 &&
                    f.u32()==r.time && f.u32()==r.crc && f.u32()==r.size && f.u32()==r.size)
                val n=f.u16();val e=f.u16()
                verify(f.u16()==0 && f.u16()==0 && f.u16()==0 && f.u32()==0L &&
                    f.u32()==minOf(r.offset,U32))
                verify(n==r.name.length && ByteArray(n).also(f::readFully).contentEquals(r.name.toByteArray(Charsets.US_ASCII)))
                if(z64)verify(e==12 && f.u16()==1 && f.u16()==8 && f.u64()==r.offset)
                else verify(e==0)
            }
            val stop=f.filePointer;val size=stop-central;val count=records.size.toLong()
            if(central>=U32) {
                verify(f.u32()==0x06064b50L && f.u64()==44L &&
                    (f.u16() and 255)==45 && f.u16()==45 &&
                    f.u32()==0L && f.u32()==0L &&
                    f.u64()==count && f.u64()==count && f.u64()==size && f.u64()==central)
                verify(f.u32()==0x07064b50L && f.u32()==0L && f.u64()==stop && f.u32()==1L)
            }
            verify(f.u32()==0x06054b50L && f.u16()==0 && f.u16()==0 &&
                f.u16().toLong()==count && f.u16().toLong()==count && f.u32()==size &&
                f.u32()==minOf(central,U32) && f.u16()==0 && f.filePointer==f.length())
            return Layout(if(basic)Format.BasicOnly else Format.Protected,records,raw)
        }
    }

    fun detect(file:File):Format {
        if(file.length() !in 1..maxOuter)return Format.InvalidOrUnsupported
        return try{
            var reservedCentral=false
            scanCentral(file){_,_,_,_,_,name,_->if(reserved(name))reservedCentral=true}
            if(!reservedCentral && !hasLocalMarker(file)) {
                if(ProtectedBackupArchive.detect(file)==ProtectedBackupArchive.Format.LegacyZip) Format.LegacyZip
                else Format.InvalidOrUnsupported
            } else {
                val layout=strictLayout(file)
                ZipFile(file).use { zip ->
                    validateZipEntries(zip,layout)
                    val public=small(zip,layout.records.first(),BasicBackupProjection.maxBytes)
                    BasicBackupProjection.decode(public)
                    if(layout.format==Format.BasicOnly) {
                        verify(small(zip,layout.records[1],marker.size).contentEquals(marker))
                    }else{
                        zip.getInputStream(zip.getEntry(partName(0))).use {
                            val head=ByteArray(12)
                            java.io.DataInputStream(it).readFully(head)
                            verify(head.copyOfRange(0,8).contentEquals("LGDBAKAE".toByteArray(Charsets.US_ASCII)) &&
                                java.nio.ByteBuffer.wrap(head,8,4).int==1)
                        }
                    }
                    layout.format
                }
            }
        } catch(_:IOException){Format.InvalidOrUnsupported}
    }

    private fun validateZipEntries(zip:ZipFile,layout:Layout) {
        verify(zip.size()==layout.records.size && zip.comment.isNullOrEmpty())
        val entries=zip.entries()
        for(r in layout.records) {
            verify(entries.hasMoreElements())
            val e=entries.nextElement()
            verify(e.name==r.name && e.method==ZipEntry.STORED && !e.isDirectory &&
                e.size==r.size && e.compressedSize==r.size && e.crc==r.crc && e.comment.isNullOrEmpty())
        }
        verify(!entries.hasMoreElements())
    }

    private class Checked(input:InputStream,private val r:Record):FilterInputStream(input) {
        private val crc=CRC32();private var count=0L
        private fun end():Int {verify(count==r.size && crc.value==r.crc);return -1}
        override fun read():Int {val v=super.read();if(v<0)return end();verify(++count<=r.size);crc.update(v);return v}
        override fun read(b:ByteArray,off:Int,len:Int):Int {
            val n=super.read(b,off,len);if(n<0)return end()
            count+=n;verify(count<=r.size);crc.update(b,off,n);return n
        }
    }
    private fun small(zip:ZipFile,r:Record,max:Int):ByteArray {
        verify(r.size in 1..max.toLong())
        return Checked(zip.getInputStream(zip.getEntry(r.name)),r).use {
            val bytes=ByteArray(r.size.toInt())
            java.io.DataInputStream(it).readFully(bytes)
            verify(it.read()==-1);bytes
        }
    }
    private class Parts(private val zip:ZipFile,private val records:List<Record>):InputStream() {
        private var index=0
        private var part:Checked?=null
        private var closed=false
        override fun read():Int {
            val b=ByteArray(1)
            return if(read(b,0,1)<0)-1 else b[0].toInt() and 255
        }
        override fun read(b:ByteArray,off:Int,len:Int):Int {
            check(!closed)
            if(len==0)return 0
            while(true) {
                if(part==null) {
                    if(index>=records.size)return -1
                    val r=records[index++]
                    part=Checked(zip.getInputStream(zip.getEntry(r.name)),r)
                }
                val n=checkNotNull(part).read(b,off,len)
                if(n>=0)return n
                part?.close();part=null
            }
        }
        override fun close(){closed=true;part?.close();part=null}
    }

    // Find the authenticated inner's small proof using bounded central metadata, then the
    // standard ZipInputStream directly at that local entry. No full inner data scan/decompression,
    // or allocation of an unknown giant central directory before the app's normal verifier.
    private fun innerProof(file:File):ByteArray {
        var found:CentralEntry?=null
        scanCentral(file){_,plain,compressed,crc,offset,name,extra->
            if(name.equals(BasicBackupProjection.proofName,ignoreCase=true)) {
                verify(found==null && name==BasicBackupProjection.proofName &&
                    plain in 1..BasicBackupProjection.proofMaxBytes.toLong() && compressed in 1..4096)
                var actual=offset
                if(offset==U32) {
                    val b=java.nio.ByteBuffer.wrap(extra).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    var seen=false
                    while(b.remaining()>=4) {
                        val id=b.short.toInt() and 65535;val n=b.short.toInt() and 65535
                        verify(n<=b.remaining())
                        if(id==1) {verify(!seen && n==8);actual=b.long;seen=true}
                        else b.get(ByteArray(n))
                    }
                    verify(seen && b.remaining()==0)
                }
                verify(actual in 0..(file.length()-30))
                found=CentralEntry(name,plain,compressed,crc,actual)
            }
        }
        val r=found?:throw IOException("Missing authenticated public projection proof")
        FileInputStream(file).use { input ->
            input.channel.position(r.offset)
            ZipInputStream(input).use { zip ->
                val entry=zip.nextEntry?:throw IOException("Missing authenticated public projection proof")
                verify(entry.name==r.name && !entry.isDirectory)
                val bytes=ByteArray(r.size.toInt())
                java.io.DataInputStream(zip).readFully(bytes)
                verify(zip.read()==-1 && CRC32().apply{update(bytes)}.value==r.crc)
                return bytes
            }
        }
    }

    /** Called only with an authenticated payload (or an internally generated inner ZIP). */
    private fun verifyInner(file:File,public:ByteArray) {
        BasicBackupProjection.verifyProof(public,innerProof(file))
    }

    fun openBasic(file:File):Map<String,Any> {
        val layout=strictLayout(file);verify(layout.format==Format.BasicOnly)
        ZipFile(file).use { zip ->
            validateZipEntries(zip,layout)
            verify(small(zip,layout.records[1],marker.size).contentEquals(marker))
            return BasicBackupProjection.decode(small(zip,layout.records.first(),BasicBackupProjection.maxBytes))
        }
    }

    /** Receipt for already authenticated inner ZIP. The app must still run its normal safe
     * extractor, parse actual private config.xml, and call verifyProjectionOf before preview.
     * Public values are never exposed as a full-restore configuration map. */
    class VerifiedFull internal constructor(
        private val owned:ProtectedBackupArchive.OwnedStage, private val publicBytes:ByteArray
    ):Closeable {
        val file:File get()=owned.file
        fun verifyProjectionOf(actualPrivateConfig:Map<String,*>) {
            val projected=BasicBackupProjection.encode(BasicBackupProjection.project(actualPrivateConfig))
            if(!java.security.MessageDigest.isEqual(publicBytes,projected))
                throw IOException("Protected backup public projection does not match private settings")
        }
        override fun close(){owned.close()}
    }

    fun openVerified(file:File,directory:File,password:CharArray,
                     checkpoint:()->Unit={}):VerifiedFull {
        checkpoint()
        val layout=strictLayout(file);verify(layout.format==Format.Protected)
        var owned:ProtectedBackupArchive.OwnedStage?=null
        try{
            return ZipFile(file).use { zip ->
                validateZipEntries(zip,layout)
                val public=small(zip,layout.records.first(),BasicBackupProjection.maxBytes)
                BasicBackupProjection.decode(public)
                ProtectedBackupArchive.openVerifiedStream(Parts(zip,layout.records.drop(1)),layout.raw,
                    directory,password,checkpoint).also {
                    owned=it
                    checkpoint();verifyInner(it.file,public);checkpoint()
                }.let { VerifiedFull(it,public) }
            }
        }catch(e:Throwable){
            try{owned?.close()}catch(cleanup:Throwable){e.addSuppressed(cleanup)}
            throw e
        }
    }

    private data class EntryPlan(val name:String,val size:Long,val crc:Long=0)
    private fun outerLength(plans:List<EntryPlan>):Long {
        var offset=0L;var central=0L
        for(p in plans) {
            central+=46+p.name.length+if(offset>=U32)12 else 0
            offset+=30+p.name.length+p.size
        }
        return offset+central+22+if(offset>=U32)76 else 0
    }
    private fun plan(public:ByteArray,raw:Long):List<EntryPlan> {
        verify(raw in 1..maxOuter)
        val result=mutableListOf(EntryPlan(cfg,public.size.toLong(),CRC32().apply{update(public)}.value))
        var left=raw;var index=0
        while(left>0) {
            verify(index<maxParts)
            val n=minOf(left,partBytes)
            result+=EntryPlan(partName(index++),n)
            left-=n
        }
        return result
    }
    private fun writeStage(directory:File,plans:List<EntryPlan>,checkpoint:()->Unit,
                           write:(ZipOutputStream)->Unit):ProtectedBackupArchive.OwnedStage {
        val length=outerLength(plans)
        verify(length<=maxOuter && directory.isDirectory && directory.usableSpace>=length+reserve)
        val file=File.createTempFile("compatible-backup-zip-",".stage",directory)
        try {
            FileOutputStream(file).use { output ->
                ZipOutputStream(output).use { zip ->
                    write(zip);zip.finish();checkpoint();output.fd.sync()
                }
            }
            checkpoint();verify(file.length()==length)
            val layout=strictLayout(file)
            ZipFile(file).use { zip ->
                validateZipEntries(zip,layout)
                val buffer=ByteArray(chunk)
                for(r in layout.records)Checked(zip.getInputStream(zip.getEntry(r.name)),r).use { stream->
                    while(true){checkpoint();if(stream.read(buffer)<0)break}
                }
            }
            checkpoint()
            return ProtectedBackupArchive.OwnedStage(file)
        }catch(e:Throwable){
            if(!file.delete())e.addSuppressed(IOException("Unable to remove owned compatible backup stage"))
            throw e
        }
    }
    private fun ZipOutputStream.begin(p:EntryPlan){
        putNextEntry(ZipEntry(p.name).apply{
            method=ZipEntry.STORED;size=p.size;compressedSize=p.size;crc=p.crc;time=946684800000L
        })
    }
    fun sealBasic(directory:File,values:Map<String,*>,checkpoint:()->Unit={}):ProtectedBackupArchive.OwnedStage {
        val public=BasicBackupProjection.encode(values)
        val plans=listOf(EntryPlan(cfg,public.size.toLong(),CRC32().apply{update(public)}.value),
            EntryPlan(basicMarker,marker.size.toLong(),CRC32().apply{update(marker)}.value))
        return writeStage(directory,plans,checkpoint){zip->
            zip.begin(plans[0]);zip.write(public);zip.closeEntry()
            zip.begin(plans[1]);zip.write(marker);zip.closeEntry()
        }
    }

    fun seal(inner:File,directory:File,password:CharArray,projection:Map<String,*>,
             checkpoint:()->Unit={}):ProtectedBackupArchive.OwnedStage {
        val public=BasicBackupProjection.encode(projection)
        val size=inner.length()
        verify(size in 1..ProtectedBackupArchive.maxPayloadBytes)
        val rawSize=size+ProtectedBackupArchive.overheadBytes
        val plans=plan(public,rawSize)
        val length=outerLength(plans)
        verify(length<=maxOuter && directory.isDirectory && directory.usableSpace>=rawSize+length+reserve)
        checkpoint();verifyInner(inner,public);checkpoint()
        var owned:ProtectedBackupArchive.OwnedStage?=null
        try{
            return ProtectedBackupArchive.seal(inner,directory,password,checkpoint).use { raw->
                val b=ByteArray(chunk)
                val ready=mutableListOf(plans.first())
                java.io.DataInputStream(raw.file.inputStream()).use { input->
                    for(p in plans.drop(1)){
                        val crc=CRC32();var left=p.size
                        while(left>0){checkpoint();val n=minOf(left,b.size.toLong()).toInt()
                            input.readFully(b,0,n);crc.update(b,0,n);left-=n}
                        ready+=p.copy(crc=crc.value)
                    }
                    verify(input.read()==-1)
                }
                writeStage(directory,ready,checkpoint){zip->
                    zip.begin(ready.first());zip.write(public);zip.closeEntry()
                    java.io.DataInputStream(raw.file.inputStream()).use { input->
                        for(p in ready.drop(1)){
                            zip.begin(p);var left=p.size
                            while(left>0){checkpoint();val n=minOf(left,b.size.toLong()).toInt()
                                input.readFully(b,0,n);zip.write(b,0,n);left-=n}
                            zip.closeEntry()
                        }
                        verify(input.read()==-1)
                    }
                }.also { owned=it }
            }
        }catch(e:Throwable){
            try{owned?.close()}catch(cleanup:Throwable){e.addSuppressed(cleanup)}
            throw e
        }
    }
}
