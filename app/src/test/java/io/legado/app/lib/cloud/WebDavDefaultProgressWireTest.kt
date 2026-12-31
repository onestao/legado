package io.legado.app.lib.cloud

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/** Real HTTP wire to a disposable local loopback only. No Android prefs, actual DAV or account. */
class WebDavDefaultProgressWireTest {
    private val path = "bookProgress/book%20name_author.json"
    private val eTag = "\"v1\""
    private val payload = "{\"test\":true}".encodeToByteArray()

    private fun localServer(test: suspend (MockWebServer) -> Unit) = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            test(server)
        }
    }

    private fun transport(
        server: MockWebServer, verify: () -> Unit = {},
        beforeParse: () -> Unit = {},
    ): DefaultProgressTransport {
        val root = server.url("/dav/root/").newBuilder().host("127.0.0.1").build()
        check(root.host == "127.0.0.1")
        val client = OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS)
            .followRedirects(true).retryOnConnectionFailure(true).build()
        val executor = scopedWebDavDefaultProgressExecutor(client,
            WebDavProgressResponseConsumer { call, guard, parse ->
                guard()
                call.execute().use {
                    beforeParse()
                    parse(it).also { guard() }
                }
            })
        return WebDavDefaultProgressTransport(root, "Basic synthetic", verify,
            { url -> check(url.host == root.host && url.port == root.port) }, executor)
    }

    @Test fun redirectsDoNotDispatchToSecondPath() = localServer { server ->
        server.enqueue(MockResponse().setResponseCode(307).addHeader("Location", server.url("/other").newBuilder().host("127.0.0.1").build()))
        server.enqueue(MockResponse().setResponseCode(200).addHeader("ETag", eTag).setBody("{}"))
        val result = transport(server).fetch(path)
        assertTrue(result is DefaultProgressRead.Failure)
        assertEquals(1, server.requestCount)
        assertEquals("/dav/root/bookProgress/book%20name_author.json", server.takeRequest().path)
    }

    @Test fun retryAfter503CannotSendSecondActualGetOrPut() = localServer { server ->
        val transport = transport(server)
        server.enqueue(MockResponse().setResponseCode(503).addHeader("Retry-After", "0"))
        assertTrue(transport.fetch(path) is DefaultProgressRead.Failure)
        assertEquals(1, server.requestCount)
        assertEquals("GET", server.takeRequest().method)
        server.enqueue(MockResponse().setResponseCode(503).addHeader("Retry-After", "0"))
        assertTrue(transport.conditionalWrite(path, payload, DefaultProgressVersion.Absent) is DefaultProgressWrite.Failure)
        assertEquals(2, server.requestCount)
        assertEquals("PUT", server.takeRequest().method)
    }

    @Test fun exactConditionalHeadersAndProviderConflict() = localServer { server ->
        val transport = transport(server)
        server.enqueue(MockResponse().setResponseCode(200).addHeader("ETag", eTag).setBody("{}"))
        val found = transport.fetch(path) as DefaultProgressRead.Found
        assertEquals(eTag, found.eTag)
        val get = server.takeRequest()
        assertEquals("Basic synthetic", get.getHeader("Authorization"))
        assertEquals("identity", get.getHeader("Accept-Encoding"))
        server.enqueue(MockResponse().setResponseCode(201))
        assertEquals(DefaultProgressWrite.Ack,
            transport.conditionalWrite(path, payload, DefaultProgressVersion.Absent))
        val create = server.takeRequest()
        assertEquals("*", create.getHeader("If-None-Match"))
        assertNull(create.getHeader("If-Match"))
        assertArrayEquals(payload, create.body.readByteArray())
        server.enqueue(MockResponse().setResponseCode(412))
        assertEquals(DefaultProgressWrite.Conflict,
            transport.conditionalWrite(path, payload, DefaultProgressVersion.Match(eTag)))
        val replace = server.takeRequest()
        assertEquals(eTag, replace.getHeader("If-Match"))
        assertNull(replace.getHeader("If-None-Match"))
        assertArrayEquals(payload, replace.body.readByteArray())
        assertEquals(3, server.requestCount)
    }

    @Test fun beforeSendAuthorityRevocationAndAfterSendNoAcknowledgment() = localServer { server ->
        var current = false
        val transport = transport(server, verify = { if (!current) throw DefaultProgressRevokedException() },
            beforeParse = { current = false })
        assertEquals(DefaultProgressRead.Failure(DefaultProgressFailure.REVOKED), transport.fetch(path))
        assertEquals(0, server.requestCount)
        current = true
        server.enqueue(MockResponse().setResponseCode(200).addHeader("ETag", eTag).setBody("{}"))
        assertEquals(DefaultProgressRead.Failure(DefaultProgressFailure.REVOKED), transport.fetch(path))
        assertEquals(1, server.requestCount)
        current = true
        server.enqueue(MockResponse().setResponseCode(204))
        assertEquals(DefaultProgressWrite.Failure(DefaultProgressFailure.REVOKED),
            transport.conditionalWrite(path, payload, DefaultProgressVersion.Match(eTag)))
        assertEquals(2, server.requestCount) // server may have applied write; no local ACK.
    }

    @Test fun revokedBetweenCallPreparationAndNetworkDispatchSendsZeroRequests() = localServer { server ->
        var valid = true
        val root = server.url("/dav/root/").newBuilder().host("127.0.0.1").build()
        val executor = scopedWebDavDefaultProgressExecutor(OkHttpClient.Builder()
            .callTimeout(3, TimeUnit.SECONDS).build(), WebDavProgressResponseConsumer { call, guard, parse ->
            guard()
            valid = false
            call.execute().use { parse(it) }
        })
        val transport = WebDavDefaultProgressTransport(root, "Basic synthetic",
            { if (!valid) throw DefaultProgressRevokedException() }, {}, executor)
        assertEquals(DefaultProgressRead.Failure(DefaultProgressFailure.REVOKED), transport.fetch(path))
        assertEquals(0, server.requestCount)
    }

    @Test fun actualHttp404IsOnlyMissingAndAuthErrorNeverClearsOrWrites() = localServer { server ->
        val transport = transport(server)
        server.enqueue(MockResponse().setResponseCode(404))
        assertEquals(DefaultProgressRead.Absent, transport.fetch(path))
        server.enqueue(MockResponse().setResponseCode(401).setBody("ObjectNotFound"))
        assertEquals(DefaultProgressRead.Failure(DefaultProgressFailure.AUTHORIZATION), transport.fetch(path))
        assertEquals(2, server.requestCount)
        assertEquals("GET", server.takeRequest().method)
        assertEquals("GET", server.takeRequest().method)
    }

    @Test fun oneWirePermitCannotReplayOrDrift() {
        val original = Request.Builder().url("https://test.invalid/bookProgress/a.json")
            .header("Authorization", "Basic synthetic").header("If-Match", eTag).get().build()
        val permit = WebDavProgressWirePermit(original) {}
        permit.admit(original)
        assertTrue(runCatching { permit.admit(original) }.exceptionOrNull() is IOException)
        val variants = listOf(
            original.newBuilder().url("https://test.invalid/bookProgress/b.json").build(),
            original.newBuilder().header("Authorization", "Basic another").build(),
            original.newBuilder().header("If-Match", "\"changed\"").build(),
            original.newBuilder().head().build(),
        )
        variants.forEach { candidate ->
            assertTrue(runCatching { WebDavProgressWirePermit(original) {}.admit(candidate) }
                .exceptionOrNull() is IOException)
        }
        assertTrue(runCatching { WebDavProgressWirePermit(original) { throw DefaultProgressRevokedException() }
            .admit(original) }.exceptionOrNull() is IOException)
    }
}
