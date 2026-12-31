package io.legado.app.lib.cloud

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import java.security.MessageDigest

class S3DefaultProgressTransportTest {
    private val path="bookProgress/book_author.json"
    private val bytes="progress".toByteArray()
    private val tag="\"v1\""
    private fun response(code:Int, body:String="", etag:String?=null)=MockResponse().setResponseCode(code).setBody(body).apply{etag?.let{setHeader("ETag",it)}}
    private fun fixture(allowed:Boolean=true,guard:()->Unit={},test:suspend(MockWebServer,DefaultProgressTransport)->Unit)=runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"),0)
            val endpoint=server.url("/").newBuilder().host("127.0.0.1").build().toString()
            val config=S3Config(endpoint=endpoint,region="us-east-1",bucket="fixture",prefix="legado",accessKey="fixture-access",secretKey="fixture-secret",sessionToken=null,pathStyle=true)
            val transport=createS3DefaultProgressTransport(OkHttpClient.Builder().callTimeout(5,TimeUnit.SECONDS).build(),config,guard,{allowed})
            test(server,transport)
        }
    }
    private fun MockWebServer.take():RecordedRequest = checkNotNull(takeRequest(2,TimeUnit.SECONDS))
    private fun hash(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
    private fun mac(key:ByteArray,value:String)=Mac.getInstance("HmacSHA256").apply{init(SecretKeySpec(key,"HmacSHA256"))}.doFinal(value.toByteArray())
    private fun verifyConditionalSignature(r:RecordedRequest, header:String, value:String) {
        assertEquals(value,r.getHeader(header))
        assertEquals(hash(bytes),r.getHeader("x-amz-content-sha256"))
        val auth=checkNotNull(r.getHeader("Authorization")); val date=checkNotNull(r.getHeader("x-amz-date")); val short=date.take(8)
        val names="host;${header.lowercase()};x-amz-content-sha256;x-amz-date"
        assertTrue(auth.contains("SignedHeaders=$names,"))
        val head=names.split(';').joinToString(""){"$it:${checkNotNull(r.getHeader(it)).trim()}\n"}
        val canonical=listOf("PUT","/fixture/legado/$path","",head,names,hash(bytes)).joinToString("\n")
        val scope="$short/us-east-1/s3/aws4_request"
        val toSign=listOf("AWS4-HMAC-SHA256",date,scope,hash(canonical.toByteArray())).joinToString("\n")
        var key=mac("AWS4fixture-secret".toByteArray(),short)
        key=mac(key,"us-east-1");key=mac(key,"s3");key=mac(key,"aws4_request")
        val sig=mac(key,toSign).joinToString(""){"%02x".format(it)}
        assertTrue(auth.endsWith("Signature=$sig"))
        assertArrayEquals(bytes,r.body.readByteArray())
    }
    @Test fun existingObjectUsesActualSignedIfMatch()=fixture { server,t ->
        server.enqueue(response(200,"old",tag));server.enqueue(response(200,"","\"v2\""))
        val found=t.fetch(path) as DefaultProgressRead.Found
        assertEquals(tag,found.eTag);assertArrayEquals("old".toByteArray(),found.bytes)
        assertEquals(DefaultProgressWrite.Ack,t.conditionalWrite(path,bytes,DefaultProgressVersion.Match(tag)))
        assertEquals("GET",server.take().method)
        val put=server.take();assertEquals("PUT",put.method);assertEquals("/fixture/legado/$path",put.path)
        verifyConditionalSignature(put,"If-Match",tag)
        assertEquals(2,server.requestCount)
    }
    @Test fun onlyConfirmedMissingKeyCreatesAndConflictDoesNotRetry()=fixture { server,t ->
        server.enqueue(response(404,"<Error><Code>NoSuchKey</Code></Error>"));server.enqueue(response(412))
        assertEquals(DefaultProgressRead.Absent,t.fetch(path))
        assertEquals(DefaultProgressWrite.Conflict,t.conditionalWrite(path,bytes,DefaultProgressVersion.Absent))
        server.take();verifyConditionalSignature(server.take(),"If-None-Match","*")
        assertEquals(DefaultProgressWrite.Failure(DefaultProgressFailure.INVALID),t.conditionalWrite(path,bytes,DefaultProgressVersion.Absent))
        assertEquals(2,server.requestCount)
    }
    @Test fun noBucketMalformedOrNon404NeverAuthorizesCreate()=fixture { server,t ->
        val cases=listOf(response(404,"<Error><Code>NoSuchBucket</Code></Error>"),response(404,"<Error><Code>NoSuchKey</Code>"),response(404,""),response(403),response(401),response(429),response(500),response(200,"old","W/\"weak\""),response(200,"x".repeat(DEFAULT_PROGRESS_MAX_BYTES.toInt()+1),tag))
        for(r in cases){
            server.enqueue(r)
            assertTrue(t.fetch(path) is DefaultProgressRead.Failure)
            assertEquals(DefaultProgressWrite.Failure(DefaultProgressFailure.INVALID),t.conditionalWrite(path,bytes,DefaultProgressVersion.Absent))
        }
        assertEquals(cases.size,server.requestCount)
    }
    @Test fun redirectedOrRepeatedNetworkDispatchBlocked()=fixture { server,t ->
        server.enqueue(response(307).setHeader("Location",server.url("/redirected").toString()))
        assertTrue(t.fetch(path)is DefaultProgressRead.Failure)
        assertEquals(1,server.requestCount)
        server.enqueue(response(503).setHeader("Retry-After","0"))
        assertTrue(t.fetch(path)is DefaultProgressRead.Failure)
        assertEquals(2,server.requestCount)
    }
    @Test fun revokedWhileReturningOldResponseDoesNotPublish() {
        val current=java.util.concurrent.atomic.AtomicBoolean(true)
        fixture(guard={if(!current.get())throw DefaultProgressRevokedException()}){server,t->
            server.dispatcher=object:Dispatcher(){override fun dispatch(request:RecordedRequest):MockResponse{current.set(false);return response(200,"old",tag)}}
            assertEquals(DefaultProgressRead.Failure(DefaultProgressFailure.REVOKED),t.fetch(path))
            assertTrue(t.conditionalWrite(path,bytes,DefaultProgressVersion.Match(tag)) is DefaultProgressWrite.Failure)
            assertEquals(1,server.requestCount)
        }
    }
    @Test fun limitedQuotaAndDifferentPathCannotWrite()=fixture(allowed=false){server,t->
        server.enqueue(response(200,"old",tag));assertTrue(t.fetch(path)is DefaultProgressRead.Found)
        assertEquals(DefaultProgressWrite.Failure(DefaultProgressFailure.UNSUPPORTED),t.conditionalWrite(path,bytes,DefaultProgressVersion.Match(tag)))
        server.enqueue(response(200,"old",tag));assertTrue(t.fetch(path)is DefaultProgressRead.Found)
        assertEquals(DefaultProgressWrite.Failure(DefaultProgressFailure.INVALID),t.conditionalWrite("bookProgress/another.json",bytes,DefaultProgressVersion.Match(tag)))
        assertEquals(2,server.requestCount)
    }
    @Test fun wrongValidatorAndRevocationBeforeWriteNeverSent() {
        var valid=true
        fixture(guard={if(!valid)throw DefaultProgressRevokedException()}) { server,t ->
            server.enqueue(response(200,"old",tag));assertTrue(t.fetch(path)is DefaultProgressRead.Found)
            assertEquals(DefaultProgressWrite.Failure(DefaultProgressFailure.INVALID),t.conditionalWrite(path,bytes,DefaultProgressVersion.Match("\"wrong\"")))
            server.enqueue(response(200,"old",tag));assertTrue(t.fetch(path)is DefaultProgressRead.Found)
            valid=false
            assertEquals(DefaultProgressWrite.Failure(DefaultProgressFailure.REVOKED),t.conditionalWrite(path,bytes,DefaultProgressVersion.Match(tag)))
            assertEquals(2,server.requestCount)
        }
    }
}
