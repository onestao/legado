package io.legado.app.lib.cloud

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.BufferedSink
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CancellationException

class S3SignerStreamingTest {
    private val url="https://fixture.invalid/bucket/key".toHttpUrl()
    private fun request(body:RequestBody)=Request.Builder().url(url).put(body).build()
    private fun sha(data:ByteArray)=MessageDigest.getInstance("SHA-256").digest(data).joinToString(""){"%02x".format(it)}

    @Test fun replayableSynthetic128MiBStreamingHashAndBodyFailureAreReal(){
        val chunk=ByteArray(8192){(it*13).toByte()}
        val repeats=16384
        val expected=MessageDigest.getInstance("SHA-256").apply{repeat(repeats){update(chunk)}}
            .digest().joinToString(""){"%02x".format(it)}
        val body=object:RequestBody(){
            override fun contentType():okhttp3.MediaType?=null
            override fun contentLength()=chunk.size.toLong()*repeats
            override fun writeTo(sink:BufferedSink){repeat(repeats){sink.write(chunk)}}
        }
        assertEquals(expected,S3Signer.payloadHash(request(body)))
        assertThrows(CancellationException::class.java){
            var checks=0
            S3Signer.payloadHash(request(body)){if(++checks>3)throw CancellationException("fixture")}
        }
        val broken=object:RequestBody(){
            override fun contentType():okhttp3.MediaType?=null
            override fun contentLength()=3L
            override fun writeTo(sink:BufferedSink){sink.writeByte(1);throw IOException("fixture")}
        }
        assertThrows(IOException::class.java){S3Signer.payloadHash(request(broken))}
    }

    @Test fun emptyLengthMismatchOneShotAndDuplexNeverBecomeUnsigned(){
        assertEquals(sha(byteArrayOf()),S3Signer.payloadHash(request(byteArrayOf().toRequestBody())))
        fun body(size:Long,oneShot:Boolean=false,duplex:Boolean=false)=object:RequestBody(){
            override fun contentType():okhttp3.MediaType?=null
            override fun contentLength()=size
            override fun isOneShot()=oneShot
            override fun isDuplex()=duplex
            override fun writeTo(sink:BufferedSink){sink.writeByte(1)}
        }
        assertThrows(IOException::class.java){S3Signer.payloadHash(request(body(2)))}
        assertThrows(IOException::class.java){S3Signer.payloadHash(request(body(0)))}
        assertThrows(IllegalArgumentException::class.java){S3Signer.payloadHash(request(body(-1)))}
        assertThrows(IllegalArgumentException::class.java){S3Signer.payloadHash(request(body(1,oneShot=true)))}
        assertThrows(IllegalArgumentException::class.java){S3Signer.payloadHash(request(body(1,duplex=true)))}
    }

    @Test fun typedSignerAlwaysUsesTheSameSealedBytesAsItsDigest(){
        val directory=Files.createTempDirectory("s3-sign-fixture-").toFile()
        try{
            val data="original".toByteArray()
            S3PreparedPayload.fromBytes(data,directory,0,Long.MAX_VALUE,{}).use{payload->
                data.fill(7)
                val cfg=S3Config("https://fixture.invalid","us-east-1","bucket","","fixture-access","fixture-secret",null,true)
                val builder=Request.Builder().url(url)
                S3Signer.signPrepared(builder,cfg,url,payload,null,{})
                val request=builder.build()
                val sink=Buffer()
                request.body!!.writeTo(sink)
                val sent=sink.readByteArray()
                assertArrayEquals("original".toByteArray(),sent)
                assertEquals(sha(sent),request.header("x-amz-content-sha256"))
                assertEquals(sent.size.toLong(),request.body!!.contentLength())
            }
        }finally{directory.deleteRecursively()}
    }
}
