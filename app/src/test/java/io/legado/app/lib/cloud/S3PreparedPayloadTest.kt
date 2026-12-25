package io.legado.app.lib.cloud

import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CancellationException

class S3PreparedPayloadTest {
    private fun dir() = Files.createTempDirectory("s3-payload-fixture-").toFile()
    private fun digest(data:ByteArray)=MessageDigest.getInstance("SHA-256").digest(data).hex()
    private fun ByteArray.hex()=joinToString(""){"%02x".format(it)}
    private fun assertClean(dir:File)=assertEquals(emptyList<String>(),dir.list().orEmpty().toList())

    @Test fun lowHeap128MiBActualSnapshotAndTwoReplaysMatchIndependentDigest() {
        val size=128L*1024*1024
        val chunk=ByteArray(8192){((it*17+3)%251).toByte()}
        val expected=MessageDigest.getInstance("SHA-256").apply {
            repeat((size/chunk.size).toInt()) { update(chunk) }
        }.digest().hex()
        val directory=dir()
        try {
            var opens=0;var largest=0
            S3PreparedPayload.fromStream(size,directory,0,Long.MAX_VALUE,{}) {
                opens++
                object:InputStream(){
                    var read=0L
                    override fun read():Int=error("Bulk read expected")
                    override fun read(b:ByteArray,off:Int,len:Int):Int {
                        if(read==size)return -1
                        val n=minOf(len.toLong(),size-read).toInt()
                        largest=maxOf(largest,n)
                        for(i in 0 until n)b[off+i]=chunk[((read+i)%chunk.size).toInt()]
                        read+=n
                        return n
                    }
                }
            }.use { payload ->
                assertEquals(size,payload.size);assertEquals(expected,payload.digest)
                repeat(2) {
                    val hash=MessageDigest.getInstance("SHA-256")
                    var count=0L
                    payload.writeTo(object:OutputStream() {
                        override fun write(b:Int)=error("Bulk write expected")
                        override fun write(b:ByteArray,off:Int,len:Int){hash.update(b,off,len);count+=len}
                    }) {}
                    assertEquals(size,count);assertEquals(expected,hash.digest().hex())
                }
                assertEquals(1,opens);assertTrue(largest<=64*1024)
                assertEquals(1,directory.list().orEmpty().size)
            }
            assertClean(directory)
        } finally {directory.deleteRecursively()}
    }

    @Test fun cloneOrStageOwnsExactBytesAfterSourceMutationAndSecondOpenNeverNeeded(){
        val directory=dir()
        try{
            for(size in listOf(0,64*1024,64*1024+1)){
                val data=ByteArray(size){it.toByte()}
                val original=data.copyOf()
                S3PreparedPayload.fromBytes(data,directory,0,Long.MAX_VALUE,{}).use{payload->
                    data.fill(12)
                    assertEquals(digest(original),payload.digest)
                    val output=ByteArrayOutputStream()
                    payload.writeTo(output){}
                    assertArrayEquals(original,output.toByteArray())
                }
                assertClean(directory)
            }
            val source=File(directory,"original").apply{writeText("first")}
            S3PreparedPayload.fromStream(5,directory,0,100,{}){source.inputStream()}.use{payload->
                source.writeText("other")
                val out=ByteArrayOutputStream()
                payload.writeTo(out){}
                assertEquals("first",out.toString("UTF-8"))
            }
            assertEquals("other",source.readText())
            assertEquals(listOf("original"),directory.list().orEmpty().toList())
        }finally{directory.deleteRecursively()}
    }

    @Test fun realBasicDecoderReadsSealedSnapshotNotReopenedSource() {
        val sourceDir=dir()
        val uploadDir=dir()
        try {
            val values=mapOf("themeMode" to "2")
            CompatibleProtectedBackupZip.sealBasic(sourceDir,values).use { stage ->
                val source=stage.file
                val original=source.readBytes()
                S3PreparedPayload.fromStream(source.length(),uploadDir,0,1024*1024,{}){source.inputStream()}.use{payload->
                    source.writeBytes(ByteArray(original.size){7})
                    assertThrows(IOException::class.java){CompatibleProtectedBackupZip.openBasic(source)}
                    payload.validateStagedFile { snapshot ->
                        assertNotEquals(source,snapshot)
                        assertEquals(values,CompatibleProtectedBackupZip.openBasic(snapshot))
                    }
                    assertEquals(digest(original),payload.digest)
                    val output=ByteArrayOutputStream()
                    payload.writeTo(output){}
                    assertArrayEquals(original,output.toByteArray())
                }
                assertClean(uploadDir)
                S3PreparedPayload.fromStream(source.length(),uploadDir,0,1024*1024,{}){source.inputStream()}.use{payload->
                    assertThrows(IOException::class.java){payload.validateStagedFile{CompatibleProtectedBackupZip.openBasic(it)}}
                }
                assertClean(uploadDir)
            }
        }finally{sourceDir.deleteRecursively();uploadDir.deleteRecursively()}
    }

    @Test fun truncationOverflowReadFailureAndCancellationDeleteOnlyOwnedStage(){
        val directory=dir()
        try{
            assertThrows(IOException::class.java){
                S3PreparedPayload.fromStream(3,directory,0,100,{}){ByteArrayInputStream(byteArrayOf(1,2))}
            };assertClean(directory)
            assertThrows(IOException::class.java){
                S3PreparedPayload.fromStream(1,directory,0,100,{}){ByteArrayInputStream(byteArrayOf(1,2))}
            };assertClean(directory)
            assertThrows(IOException::class.java){
                S3PreparedPayload.fromStream(3,directory,0,100,{}){object:InputStream(){
                    override fun read():Int=throw IOException("fixture read failed")
                }}
            };assertClean(directory)
            var checks=0
            assertThrows(CancellationException::class.java){
                S3PreparedPayload.fromStream(256*1024L,directory,0,Long.MAX_VALUE,
                    {if(++checks>=4)throw CancellationException("fixture cancel")}){ByteArrayInputStream(ByteArray(256*1024))}
            };assertClean(directory)
        }finally{directory.deleteRecursively()}
    }

    @Test fun knownSizeAndDiskReserveRejectBeforeOpeningSource(){
        val directory=dir()
        try{
            var opened=false
            assertThrows(IllegalArgumentException::class.java){
                S3PreparedPayload.fromStream(11,directory,0,10,{}){opened=true;ByteArrayInputStream(byteArrayOf())}
            }
            assertThrows(IOException::class.java){
                S3PreparedPayload.fromStream(1,directory,Long.MAX_VALUE,100,{}){opened=true;ByteArrayInputStream(byteArrayOf())}
            }
            assertFalse(opened);assertClean(directory)
        }finally{directory.deleteRecursively()}
    }
}
