package io.legado.app.lib.cloud

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class WebDavDefaultProgressTransportTest {
    private val path = "bookProgress/book%20name_author.json"
    private val root = "https://fixture.invalid/dav/root/".toHttpUrl()
    private val tag = "\"known-version\""
    private val payload = "{}".encodeToByteArray()
    private fun fake(
        verify: () -> Unit = {},
        reply: suspend (Request, () -> Unit) -> WebDavProgressReply,
    ): DefaultProgressTransport = WebDavDefaultProgressTransport(
        root, "Basic synthetic", verify, { url ->
            assertEquals(root.host, url.host)
            assertEquals(root.pathSegments.dropLast(1), url.pathSegments.dropLast(2))
        }, WebDavProgressExecutor(reply),
    )

    @Test fun exactEncodedPathAndStrongReadValidator() = runBlocking {
        val transport = fake { request, guard ->
            guard()
            assertEquals("GET", request.method)
            assertEquals("/dav/root/bookProgress/book%20name_author.json", request.url.encodedPath)
            assertEquals("Basic synthetic", request.header("Authorization"))
            assertEquals("identity", request.header("Accept-Encoding"))
            assertNull(request.header("If-Match"))
            WebDavProgressReply(200, listOf(tag), payload)
        }
        val found = transport.fetch(path) as DefaultProgressRead.Found
        assertEquals(tag, found.eTag)
        assertArrayEquals(payload, found.bytes)
    }

    @Test fun onlyExact404IsAbsentAndOtherHttpFailuresAreNotMissing() = runBlocking {
        for (status in listOf(301, 302, 307, 401, 403, 408, 409, 429, 500, 503)) {
            val transport = fake { _, _ -> WebDavProgressReply(status, body = "ObjectNotFound".encodeToByteArray()) }
            val result = transport.fetch(path)
            assertTrue(result is DefaultProgressRead.Failure)
            if (status == 401 || status == 403)
                assertEquals(DefaultProgressFailure.AUTHORIZATION, (result as DefaultProgressRead.Failure).reason)
        }
        val absent = fake { _, _ -> WebDavProgressReply(404) }.fetch(path)
        assertEquals(DefaultProgressRead.Absent, absent)
    }

    @Test fun weakMissingDuplicateValidatorAndOversizeAreRejected() = runBlocking {
        for (tags in listOf(emptyList(), listOf("W/\"abc\""), listOf("abc"), listOf(tag, tag))) {
            val result = fake { _, _ -> WebDavProgressReply(200, tags, payload) }.fetch(path)
            assertEquals(DefaultProgressRead.Failure(DefaultProgressFailure.UNSUPPORTED), result)
        }
        val large = ByteArray(DEFAULT_PROGRESS_MAX_BYTES.toInt() + 1)
        assertEquals(DefaultProgressRead.Failure(DefaultProgressFailure.TOO_LARGE),
            fake { _, _ -> WebDavProgressReply(200, listOf(tag), large) }.fetch(path))
    }

    @Test fun writeHeadersAreConditionalAndConflictNeverRetries() = runBlocking {
        var calls = 0
        val transport = fake { request, guard ->
            calls++
            guard()
            assertEquals("PUT", request.method)
            assertTrue(request.body!!.isOneShot())
            if (calls == 1) {
                assertEquals("*", request.header("If-None-Match"))
                assertNull(request.header("If-Match"))
                WebDavProgressReply(201)
            } else {
                assertEquals(tag, request.header("If-Match"))
                assertNull(request.header("If-None-Match"))
                WebDavProgressReply(412)
            }
        }
        assertEquals(DefaultProgressWrite.Ack,
            transport.conditionalWrite(path, payload, DefaultProgressVersion.Absent))
        assertEquals(DefaultProgressWrite.Conflict,
            transport.conditionalWrite(path, payload, DefaultProgressVersion.Match(tag)))
        assertEquals(2, calls)
    }

    @Test fun revocationBeforeAndAfterExchangePreventsReadOrAck() = runBlocking {
        var valid = false
        var calls = 0
        val transport = fake(verify = { if (!valid) throw DefaultProgressRevokedException() }) { _, _ ->
            calls++
            valid = false
            WebDavProgressReply(200, listOf(tag), payload)
        }
        assertEquals(DefaultProgressRead.Failure(DefaultProgressFailure.REVOKED), transport.fetch(path))
        assertEquals(0, calls)
        valid = true
        assertEquals(DefaultProgressRead.Failure(DefaultProgressFailure.REVOKED), transport.fetch(path))
        assertEquals(1, calls)
        valid = true
        assertEquals(DefaultProgressWrite.Failure(DefaultProgressFailure.REVOKED),
            transport.conditionalWrite(path, payload, DefaultProgressVersion.Match(tag)))
        assertEquals(2, calls)
    }

    @Test fun invalidPathAndWeakWriteVersionNeverDispatch() = runBlocking {
        val transport = fake { _, _ -> fail("Invalid input dispatched"); WebDavProgressReply(200) }
        for (bad in listOf("themes/book.json", "bookProgress/../x.json",
            "bookProgress/a%2Fb.json", "bookProgress/a/b.json")) {
            assertEquals(DefaultProgressRead.Failure(DefaultProgressFailure.INVALID), transport.fetch(bad))
        }
        assertEquals(DefaultProgressWrite.Failure(DefaultProgressFailure.UNSUPPORTED),
            transport.conditionalWrite(path, payload, DefaultProgressVersion.Match("W/\"weak\"")))
    }

    @Test fun actualCancellationPropagatesNotMissingOrWriteFailure() = runBlocking {
        val transport = fake { _, _ -> throw CancellationException("synthetic cancellation") }
        assertTrue(runCatching { transport.fetch(path) }.exceptionOrNull() is CancellationException)
        assertTrue(runCatching {
            transport.conditionalWrite(path, payload, DefaultProgressVersion.Absent)
        }.exceptionOrNull() is CancellationException)
    }

    @Test fun networkExceptionNotAbsentAndCollectionNotPrepared() = runBlocking {
        val network = fake { _, _ -> throw java.io.IOException("synthetic") }
        assertEquals(DefaultProgressRead.Failure(DefaultProgressFailure.NETWORK), network.fetch(path))
        var calls = 0
        val transport = fake { request, _ ->
            calls++
            assertEquals("PUT", request.method)
            WebDavProgressReply(409)
        }
        assertEquals(DefaultProgressWrite.Conflict,
            transport.conditionalWrite(path, payload, DefaultProgressVersion.Absent))
        assertEquals(1, calls)
    }
}
