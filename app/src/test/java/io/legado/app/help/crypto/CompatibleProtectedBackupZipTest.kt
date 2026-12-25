package io.legado.app.help.crypto

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class CompatibleProtectedBackupZipTest {
    @get:Rule val temp=TemporaryFolder()
    private val codec=CompatibleProtectedBackupZip
    private val password="synthetic 测试 🌏 strong archive passphrase".toCharArray()
    private val secrets=listOf(
        "UNIQUE_API_KEY_Q7A31", "UNIQUE_COOKIE_X82F1", "UNIQUE_HEADER_YK991",
        "https://synthetic.invalid/UNIQUE_URL_T31Z", "UNIQUE_JS_EVAL_N52V",
        "UNIQUE_ROLE_PRIVATE_X3V8", "UNIQUE_READING_NOTE_P2ZX"
    )
    private val sourcePrefs=linkedMapOf<String,Any>(
        "themeMode" to "2","bookshelfLayout" to 0,"bookshelfSort" to 4,
        "hideStatusBar" to true,"hideNavigationBar" to false,"shareLayout" to true,
        "aiApiKey" to secrets[0],"webDavPassword" to secrets[1],"customHttpHeaders" to secrets[2],
        "webDavUrl" to secrets[3],"customScript" to secrets[4],"aiCharacter" to secrets[5],
        "bookNotes" to secrets[6]
    )
    private val projection get()=BasicBackupProjection.project(sourcePrefs)
    private fun zipEntry(z:ZipOutputStream,name:String,bytes:ByteArray) {
        z.putNextEntry(ZipEntry(name).apply{time=946684800000L;method=ZipEntry.STORED;size=bytes.size.toLong()
            compressedSize=size;crc=CRC32().apply{update(bytes)}.value})
        z.write(bytes);z.closeEntry()
    }
    private fun inner(mib:Int=0, proof:ByteArray=BasicBackupProjection.proof(BasicBackupProjection.encode(projection))):File =
        temp.newFile().also { f ->
            ZipOutputStream(f.outputStream()).use { z ->
                // Actual old entity names and synthetic header/URL/login/script/body/prefs data.
                val config="<map>"+sourcePrefs.map { (key,value) ->
                    when(value){
                        is Int->"<int name=\"$key\" value=\"$value\" />"
                        is Boolean->"<boolean name=\"$key\" value=\"$value\" />"
                        else->"<string name=\"$key\">$value</string>"
                    }
                }.joinToString("")+"</map>"
                zipEntry(z,"config.xml",config.toByteArray())
                zipEntry(z,"bookSource.json","[{\"bookSourceUrl\":\"${secrets[3]}\",\"header\":\"${secrets[2]}\",\"loginUrl\":\"${secrets[4]}\",\"variable\":\"${secrets[1]}\"}]".toByteArray())
                zipEntry(z,"rssSources.json","[{\"sourceUrl\":\"${secrets[3]}\",\"header\":\"${secrets[2]}\"}]".toByteArray())
                zipEntry(z,"httpTTS.json","[{\"url\":\"${secrets[3]}\",\"header\":\"${secrets[0]}\",\"loginUi\":\"${secrets[4]}\"}]".toByteArray())
                zipEntry(z,"bookCharacters.json","[{\"name\":\"${secrets[5]}\"}]".toByteArray())
                zipEntry(z,"readRecord.json","[{\"note\":\"${secrets[6]}\"}]".toByteArray())
                // Proof can be compressed by the existing application ZIP writer.
                z.putNextEntry(ZipEntry(BasicBackupProjection.proofName))
                z.write(proof);z.closeEntry()
                if(mib>0){
                    z.setLevel(0);z.putNextEntry(ZipEntry("synthetic.bin"))
                    val b=ByteArray(65536){it.toByte()}
                    repeat(mib*16){z.write(b)}
                    z.closeEntry()
                }
            }
        }

    private fun digest(file:File):ByteArray {
        val d=MessageDigest.getInstance("SHA-256")
        file.inputStream().use{ input->val b=ByteArray(65536);while(true){val n=input.read(b);if(n<0)break;d.update(b,0,n)}}
        return d.digest()
    }
    private fun transport(public:ByteArray,parts:List<Pair<String,ByteArray>>,extra:Boolean=false):File =
        temp.newFile().also { f -> ZipOutputStream(f.outputStream()).use { z->
            zipEntry(z,"config.xml",public)
            parts.forEach { (name,data)->zipEntry(z,name,data) }
            if(extra)zipEntry(z,"bookSource.json","[]".toByteArray())
        } }

    @Test fun exactSixKeyProjectionAndLegacyCompatibleTypedXmlNoOtherPrefWrites() {
        val p=projection
        assertEquals(6,p.size)
        assertEquals(mapOf("themeMode" to "2","bookshelfSort" to 4,"hideStatusBar" to true,
            "hideNavigationBar" to false,"shareLayout" to true), BasicBackupProjection.project(sourcePrefs+("bookshelfLayout" to 1)))
        val unsafe=mapOf("themeMode" to 2,"bookshelfSort" to 6,"bookshelfLayout" to "0",
            "hideStatusBar" to "true","hideNavigationBar" to secrets[1],"shareLayout" to 0)
        assertTrue(BasicBackupProjection.project(unsafe).isEmpty())
        assertFalse(BasicBackupProjection.project(sourcePrefs){it!="themeMode"}.containsKey("themeMode"))
        assertThrows(IllegalArgumentException::class.java){BasicBackupProjection.encode(sourcePrefs)}
        val xml=BasicBackupProjection.encode(p)
        assertEquals(p,BasicBackupProjection.decode(xml))
        // Independent standard XML parser verifies conventional SharedPreferences XML structure;
        // not a substitute for the actual old Android parser/Room integration gate.
        val doc=javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.inputStream())
        assertEquals("map",doc.documentElement.tagName)
        assertEquals(1,doc.getElementsByTagName("string").length)
        assertEquals(2,doc.getElementsByTagName("int").length)
        assertEquals(3,doc.getElementsByTagName("boolean").length)
        for(secret in secrets)assertFalse(xml.toString(Charsets.UTF_8).contains(secret))
        val populated=sourcePrefs.toMutableMap().apply{put("themeMode","1");put("bookshelfSort",0)}
        val prior=populated.toMap()
        val dir=temp.newFolder()
        codec.sealBasic(dir,p).use{ archive->
            assertEquals(CompatibleProtectedBackupZip.Format.BasicOnly,codec.detect(archive.file))
            populated.putAll(codec.openBasic(archive.file))
            assertEquals(prior.filterKeys { it !in p.keys },populated.filterKeys{it !in p.keys})
            assertEquals(p,populated.filterKeys{it in p.keys})
            ZipFile(archive.file).use{z->assertEquals(listOf("config.xml",codec.basicMarker),
                z.entries().toList().map{it.name})}
            assertThrows(IOException::class.java){codec.openVerified(archive.file,dir,password)}
        }
        assertTrue(dir.list()!!.isEmpty())
        for(bad in listOf(xml.toString(Charsets.UTF_8).replace("</map>","<string name=\"aiApiKey\">secret</string></map>"),
            xml.toString(Charsets.UTF_8).replace("</map>","<string name=\"themeMode\">1</string>\n</map>"),
            xml.toString(Charsets.UTF_8).replace("<map>","<!DOCTYPE map [<!ENTITY x SYSTEM 'file:///secret'>]><map>"))){
            assertThrows(IOException::class.java){BasicBackupProjection.decode(bad.toByteArray())}
        }
    }

    @Test fun fullOuterContainsOnlySafePublicProjectionAndAuthenticatedPrivateOldRows() {
        val input=inner()
        val sourceHash=digest(input)
        val dir=temp.newFolder()
        // Ensure test secrets really exist in the unencrypted synthetic inner, then scan outer.
        val original=input.readBytes().toString(Charsets.ISO_8859_1)
        secrets.forEach{assertTrue(original.contains(it))}
        codec.seal(input,dir,password,projection).use{ archive->
            val hash=digest(archive.file)
            assertEquals(CompatibleProtectedBackupZip.Format.Protected,codec.detect(archive.file))
            ZipFile(archive.file).use{z->
                assertEquals(listOf("config.xml",codec.partName(0)),z.entries().toList().map{it.name})
                assertEquals(projection,BasicBackupProjection.decode(z.getInputStream(z.getEntry("config.xml")).readBytes()))
                assertNull(z.getEntry("bookSource.json"));assertNull(z.getEntry("rssSources.json"))
                assertNull(z.getEntry("httpTTS.json"))
            }
            val unencryptedOuter=archive.file.readBytes().toString(Charsets.ISO_8859_1)
            for(secret in secrets)assertFalse(unencryptedOuter.contains(secret))
            assertThrows(IOException::class.java){codec.openBasic(archive.file)}
            codec.openVerified(archive.file,dir,password.copyOf()).use{
                assertArrayEquals(sourceHash,digest(it.file))
                it.verifyProjectionOf(sourcePrefs)
                assertThrows(IOException::class.java){it.verifyProjectionOf(sourcePrefs+("themeMode" to "1"))}
            }
            assertArrayEquals(hash,digest(archive.file))
            assertEquals(setOf(archive.file.name),dir.list()!!.toSet())
        }
        assertArrayEquals(sourceHash,digest(input))
        assertTrue(dir.list()!!.isEmpty())
    }

    @Test fun wrongPasswordProjectionTamperAndInvalidAuthenticatedProofDoNotExposeInner() {
        val input=inner()
        val dir=temp.newFolder()
        val public=BasicBackupProjection.encode(projection)
        codec.seal(input,dir,password,projection).use{ archive->
            assertThrows(IOException::class.java){codec.openVerified(archive.file,dir,"wrong".toCharArray())}
            val raw=ZipFile(archive.file).use{it.getInputStream(it.getEntry(codec.partName(0))).readBytes()}
            val tamperedPublic=BasicBackupProjection.encode(projection+("themeMode" to "1"))
            val tampered=transport(tamperedPublic,listOf(codec.partName(0) to raw))
            assertEquals(CompatibleProtectedBackupZip.Format.Protected,codec.detect(tampered))
            assertThrows(IOException::class.java){codec.openVerified(tampered,dir,password)}
            val tag=raw.copyOf().apply{this[lastIndex]=(this[lastIndex].toInt() xor 1).toByte()}
            assertThrows(IOException::class.java){codec.openVerified(transport(public,listOf(codec.partName(0) to tag)),dir,password)}
            assertEquals(setOf(archive.file.name),dir.list()!!.toSet())
        }
        val wrongProof=inner(proof=BasicBackupProjection.proof(BasicBackupProjection.encode(projection+("themeMode" to "1"))))
        assertThrows(IOException::class.java){codec.seal(wrongProof,dir,password,projection)}
        // A correctly encrypted raw archive can still carry a mismatching authenticated proof;
        // open must fail rather than expose a valid but unrelated inner.
        ProtectedBackupArchive.seal(wrongProof,dir,password).use{ raw->
            val forged=transport(public,listOf(codec.partName(0) to raw.file.readBytes()))
            assertThrows(IOException::class.java){codec.openVerified(forged,dir,password)}
            assertEquals(setOf(raw.file.name),dir.list()!!.toSet())
        }
        assertTrue(dir.list()!!.isEmpty())
    }

    @Test fun malformedReservedNeverLegacyAndCancellationCleansStage() {
        val input=inner(32);val dir=temp.newFolder()
        val original=digest(input)
        val public=BasicBackupProjection.encode(projection)
        // Use a small raw fixture for malformed layout tests.
        ProtectedBackupArchive.seal(inner(),dir,password).use { rawFile->
            val raw=rawFile.file.readBytes()
            fun reject(f:File){
                assertEquals(CompatibleProtectedBackupZip.Format.InvalidOrUnsupported,codec.detect(f))
                assertThrows(IOException::class.java){codec.openVerified(f,dir,password)}
                assertEquals(setOf(rawFile.file.name),dir.list()!!.toSet())
            }
            reject(transport(public,listOf(codec.partName(1) to raw)))
            reject(transport(public,listOf(codec.partName(0) to raw.copyOfRange(0,100),codec.partName(1) to raw.copyOfRange(100,raw.size))))
            reject(transport(public,listOf(codec.partName(0) to raw),extra=true))
            reject(transport(public,listOf("legado-protected-v9.part-000.bin" to raw)))
            reject(transport(public,listOf(codec.partName(0) to raw.copyOf().apply{this[11]=2})))
            reject(transport(public,listOf(codec.partName(0) to raw)).apply{appendBytes(byteArrayOf(0))})
            reject(transport(public,listOf(codec.partName(0) to raw)).apply{RandomAccessFile(this,"rw").use{it.setLength(length()-1)}})
            val dup=transport(public,listOf(codec.partName(0) to raw,codec.partName(1) to raw))
            // rename second protected part to same name in both local and central records
            RandomAccessFile(dup,"rw").use{f->
                val a=30L+"config.xml".length+public.size
                val b=a+30+codec.partName(0).length+raw.size
                val c=b+30+codec.partName(1).length+raw.size
                f.seek(b+30);f.write(codec.partName(0).toByteArray())
                f.seek(c+46+"config.xml".length+46+codec.partName(0).length+46)
                f.write(codec.partName(0).toByteArray())
            }
            reject(dup)
            var calls=0
            assertThrows(CancellationException::class.java){codec.seal(input,dir,password,projection){if(++calls==20)throw CancellationException()}}
        }
        codec.seal(input,dir,password,projection).use{ good->
            var calls=0
            val hash=digest(good.file)
            assertThrows(CancellationException::class.java){codec.openVerified(good.file,dir,password){if(++calls==20)throw CancellationException()}}
            assertArrayEquals(hash,digest(good.file))
            assertEquals(setOf(good.file.name),dir.list()!!.toSet())
        }
        assertArrayEquals(original,digest(input));assertTrue(dir.list()!!.isEmpty())
    }

    @Test fun actualZipFileReadsSparseMultipartOffsetZip64WithFakeRawRejected() {
        // Independent standard sparse ZIP records: 16 full parts plus a final small part,
        // so central offset and late local-entry offset require ZIP64 even though no part size does.
        // No physical 4GiB encrypted payload is produced/read. Fake raw header cannot authenticate.
        val public=BasicBackupProjection.encode(projection)
        data class R(val name:String,val size:Long,val crc:Long,val offset:Long)
        val records=mutableListOf<R>()
        fun rec(cap:Int,add:java.nio.ByteBuffer.()->Unit)=
            java.nio.ByteBuffer.allocate(cap).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply(add).array()
        val sparse=temp.newFile()
        try{
            RandomAccessFile(sparse,"rw").use{f->
                fun local(name:String,size:Long,crc:Long,head:ByteArray){
                    val r=R(name,size,crc,f.filePointer);records+=r
                    val bytes=name.toByteArray(Charsets.US_ASCII)
                    f.write(rec(30+bytes.size){
                        putInt(0x04034b50);putShort(10);putShort(0x800);putShort(0)
                        putInt(0);putInt(crc.toInt());putInt(size.toInt());putInt(size.toInt())
                        putShort(bytes.size.toShort());putShort(0);put(bytes)
                    })
                    val after=f.filePointer+size
                    f.write(head);f.seek(after)
                }
                local("config.xml",public.size.toLong(),CRC32().apply{update(public)}.value,public)
                repeat(16){i->
                    val dummy=if(i==0)"LGDBAKAE".toByteArray()+java.nio.ByteBuffer.allocate(4).putInt(1).array()
                        else byteArrayOf(0)
                    local(codec.partName(i),codec.partBytes,0,dummy)
                }
                local(codec.partName(16),4096,0,byteArrayOf(0))
                val start=f.filePointer
                for(r in records){
                    val bytes=r.name.toByteArray(Charsets.US_ASCII)
                    val z64=r.offset>=0xffffffffL
                    val version=if(z64)45 else 10
                    val extra=if(z64)rec(12){putShort(1);putShort(8);putLong(r.offset)}else ByteArray(0)
                    f.write(rec(46+bytes.size+extra.size){
                        putInt(0x02014b50);putShort(version.toShort());putShort(version.toShort())
                        putShort(0x800);putShort(0);putInt(0);putInt(r.crc.toInt());putInt(r.size.toInt());putInt(r.size.toInt())
                        putShort(bytes.size.toShort());putShort(extra.size.toShort());putShort(0)
                        putShort(0);putShort(0);putInt(0);putInt(if(z64)-1 else r.offset.toInt());put(bytes);put(extra)
                    })
                }
                val stop=f.filePointer;val size=stop-start
                f.write(rec(76){
                    putInt(0x06064b50);putLong(44);putShort(45);putShort(45)
                    putInt(0);putInt(0);putLong(records.size.toLong());putLong(records.size.toLong())
                    putLong(size);putLong(start)
                    putInt(0x07064b50);putInt(0);putLong(stop);putInt(1)
                })
                f.write(rec(22){
                    putInt(0x06054b50);putShort(0);putShort(0);putShort(records.size.toShort());putShort(records.size.toShort())
                    putInt(size.toInt());putInt(-1);putShort(0)
                })
            }
            ZipFile(sparse).use{zip->
                assertEquals(18,zip.size())
                assertEquals(codec.partBytes,zip.getEntry(codec.partName(15)).size)
                assertEquals(4096,zip.getEntry(codec.partName(16)).size)
            }
            assertEquals(CompatibleProtectedBackupZip.Format.Protected,codec.detect(sparse))
            val dir=temp.newFolder()
            assertThrows(IOException::class.java){codec.openVerified(sparse,dir,password)}
            assertTrue(dir.list()!!.isEmpty())
        }finally{assertTrue(sparse.delete())}
    }

    @Test fun actualMultiPartAtMoreThan256MiBStreamsWithNoExtraRawOpenStage() {
        val input=inner(257);val dir=temp.newFolder();val hash=digest(input)
        codec.seal(input,dir,password,projection).use{ archive->
            assertEquals(CompatibleProtectedBackupZip.Format.Protected,codec.detect(archive.file))
            val total=input.length()+ProtectedBackupArchive.overheadBytes
            ZipFile(archive.file).use{ z->
                val entries=z.entries().toList()
                assertEquals(listOf("config.xml",codec.partName(0),codec.partName(1)),entries.map{it.name})
                assertEquals(codec.partBytes,entries[1].size)
                assertEquals(total-codec.partBytes,entries[2].size)
                assertTrue(entries.all{it.method==ZipEntry.STORED && it.size <= 512L*1024*1024})
            }
            codec.openVerified(archive.file,dir,password).use{
                assertEquals(setOf(archive.file.name,it.file.name),dir.list()!!.toSet())
                assertArrayEquals(hash,digest(it.file))
            }
            val originalHash=digest(archive.file)
            // Change actual ciphertext while preserving structural headers and original CRC.
            RandomAccessFile(archive.file,"rw").use{f->
                val offset=30L+"config.xml".length+BasicBackupProjection.encode(projection).size+
                    30+codec.partName(0).length+codec.partBytes/2
                f.seek(offset);val byte=f.readByte();f.seek(offset);f.writeByte(byte.toInt() xor 1)
                try{
                    assertThrows(IOException::class.java){codec.openVerified(archive.file,dir,password)}
                    assertEquals(setOf(archive.file.name),dir.list()!!.toSet())
                }finally{f.seek(offset);f.writeByte(byte.toInt())}
            }
            assertArrayEquals(originalHash,digest(archive.file))
        }
        assertArrayEquals(hash,digest(input));assertTrue(dir.list()!!.isEmpty())
    }
}
