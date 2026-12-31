package io.legado.app.help.progress

import io.legado.app.lib.cloud.*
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

/** Real 065 wire/session + 066 policy in an isolated loopback; the publication
 * port is explicitly the fake CAS/owner fixture, not Android/Room. */
class DefaultProgressConsumerWireTest {
    private val path = "/fixture/legado/bookProgress/Book_Writer.json"
    private fun server(test:suspend (MockWebServer)->Unit)=runBlocking {
        MockWebServer().use{ s->s.start(InetAddress.getByName("127.0.0.1"),0);test(s) }
    }
    private fun endpoint(s:MockWebServer)=s.url("/").newBuilder().host("127.0.0.1").build()
    private fun s3(s:MockWebServer,w:ConsumerFakeWorld):DefaultProgressTransport {
        val epoch=w.ownerEpoch;val authority=w.authorityGeneration
        return createS3DefaultProgressTransport(
            OkHttpClient.Builder().callTimeout(4,TimeUnit.SECONDS).build(),
            S3Config(endpoint(s).toString(),"us-east-1","fixture","legado","fixture","fixture",null,true),
            {if(w.ownerEpoch!=epoch || w.authorityGeneration!=authority || !w.online)throw DefaultProgressRevokedException()},
            {true}) // only synthetic loopback capacity capability
    }
    private fun dav(s:MockWebServer,w:ConsumerFakeWorld):DefaultProgressTransport {
        val epoch=w.ownerEpoch;val authority=w.authorityGeneration
        val root=endpoint(s).newBuilder().addPathSegment("dav").addPathSegment("").build()
        val executor=scopedWebDavDefaultProgressExecutor(
            OkHttpClient.Builder().callTimeout(4,TimeUnit.SECONDS).build(),
            WebDavProgressResponseConsumer{call,guard,parse->guard();call.execute().use{parse(it).also{guard()}}})
        return WebDavDefaultProgressTransport(root,"Basic synthetic",
            {if(w.ownerEpoch!=epoch||w.authorityGeneration!=authority||!w.online)throw DefaultProgressRevokedException()},
            {url->check(url.host==root.host&&url.port==root.port)},executor)
    }
    private fun MockWebServer.take()=checkNotNull(takeRequest(2,TimeUnit.SECONDS))
    private fun foundBody(index:Int,pos:Int)=MockResponse().setResponseCode(200)
        .addHeader("ETag","\"v1\"").setBody(String(wireBytes(testProgress(index,pos)),Charsets.UTF_8))

    @Test fun actualS3AbsentCreateThenAckFakeLocal()=server{s->
        val w=ConsumerFakeWorld()
        s.enqueue(MockResponse().setResponseCode(404).setBody("<Error><Code>NoSuchKey</Code></Error>"))
        s.enqueue(MockResponse().setResponseCode(200).addHeader("ETag","\"v2\""))
        assertEquals(DefaultProgressConsumerResult.UploadAcknowledgedAndRecorded,
            w.bind(s3(s,w),DefaultProgressConsumerMode.PLUS_BACKGROUND,true).start())
        assertEquals(path,s.take().path)
        val put=s.take();assertEquals("PUT",put.method);assertEquals(path,put.path)
        assertEquals("*",put.getHeader("If-None-Match"))
        assertArrayEquals(wireBytes(testProgress()),put.body.readByteArray())
        assertEquals(1,w.published.size);assertEquals(2,s.requestCount)
    }
    @Test fun actualS3AuthenticationAndUnknownCapabilityNeverCreate()=server{s->
        val w=ConsumerFakeWorld()
        s.enqueue(MockResponse().setResponseCode(403))
        assertEquals(DefaultProgressConsumerResult.RemoteFailure(DefaultProgressFailure.AUTHORIZATION),
            w.bind(s3(s,w),DefaultProgressConsumerMode.PLUS_BACKGROUND,true).start())
        s.enqueue(MockResponse().setResponseCode(404).setBody("<Error><Code>NoSuchKey</Code></Error>"))
        assertEquals(DefaultProgressConsumerResult.RemoteFailure(DefaultProgressFailure.UNSUPPORTED),
            w.bind(s3(s,w),DefaultProgressConsumerMode.PLUS_BACKGROUND,false).start())
        assertEquals(2,s.requestCount);assertEquals(0,w.publishCalls)
        assertEquals("GET",s.take().method);assertEquals("GET",s.take().method)
    }
    @Test fun actualS3ConflictNoLocalAckOrBlindRetry()=server{s->
        val w=ConsumerFakeWorld()
        s.enqueue(foundBody(1,3));s.enqueue(MockResponse().setResponseCode(412))
        assertEquals(DefaultProgressConsumerResult.RemoteConflict,
            w.bind(s3(s,w),DefaultProgressConsumerMode.PERIODIC,true).start())
        s.take();val put=s.take();assertEquals("\"v1\"",put.getHeader("If-Match"))
        assertEquals(2,s.requestCount);assertEquals(0,w.publishCalls)
    }
    @Test fun actualS3LateReceiptAfterSameBookReopenFails()=server{s->
        val w=ConsumerFakeWorld()
        s.dispatcher=object:Dispatcher(){
            override fun dispatch(request:RecordedRequest):MockResponse {
                w.ownerEpoch+=2
                return foundBody(3,1)
            }
        }
        assertEquals(DefaultProgressConsumerResult.GateRejected(DefaultProgressConsumerGate.REVOKED),
            w.bind(s3(s,w),DefaultProgressConsumerMode.MANUAL_PULL,true).start(true))
        assertEquals(1,s.requestCount);assertEquals(0,w.publishCalls)
    }
    @Test fun actualDavAbsentCreatesWithExactHeadersOnlyWhenVerified()=server{s->
        val w=ConsumerFakeWorld()
        s.enqueue(MockResponse().setResponseCode(404));s.enqueue(MockResponse().setResponseCode(201))
        assertEquals(DefaultProgressConsumerResult.UploadAcknowledgedAndRecorded,
            w.bind(dav(s,w),DefaultProgressConsumerMode.EXIT_UPLOAD,true).start())
        assertEquals("/dav/bookProgress/Book_Writer.json",s.take().path)
        val put=s.take();assertEquals("*",put.getHeader("If-None-Match"))
        assertArrayEquals(wireBytes(testProgress()),put.body.readByteArray())
        assertEquals(2,s.requestCount);assertEquals(1,w.published.size)
    }
    @Test fun actualDavAuthFailureAndExpiredDelayedConfirmationStayLocalReadOnly()=server{s->
        val w=ConsumerFakeWorld()
        s.enqueue(MockResponse().setResponseCode(401))
        assertEquals(DefaultProgressConsumerResult.RemoteFailure(DefaultProgressFailure.AUTHORIZATION),
            w.bind(dav(s,w),DefaultProgressConsumerMode.MANUAL_COVER,true).start())
        s.enqueue(foundBody(1,3))
        val c=w.bind(dav(s,w),DefaultProgressConsumerMode.MANUAL_PULL,true)
        val grant=(c.start(true) as DefaultProgressConsumerResult.ConfirmationRequired).grant
        w.authorityGeneration+=2
        assertEquals(DefaultProgressConsumerResult.GateRejected(DefaultProgressConsumerGate.REVOKED),c.confirm(grant))
        assertEquals(2,s.requestCount);assertEquals(0,w.publishCalls)
        assertEquals("GET",s.take().method);assertEquals("GET",s.take().method)
    }
}
