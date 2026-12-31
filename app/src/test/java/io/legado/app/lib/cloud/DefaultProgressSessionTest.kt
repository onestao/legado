package io.legado.app.lib.cloud

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DefaultProgressSessionTest {
    private val path = "bookProgress/Book_Writer.json"
    private val good = """{"name":"Book","author":"Writer","durChapterIndex":1,"durChapterPos":2,"durChapterTime":3}""".toByteArray()
    private class Wire(var read: DefaultProgressRead) : DefaultProgressTransport {
        var reads = 0
        var writes = 0
        var condition: DefaultProgressVersion? = null
        var afterRead: () -> Unit = {}
        var afterWrite: () -> Unit = {}
        var writeResult: DefaultProgressWrite = DefaultProgressWrite.Ack
        override suspend fun fetch(path: String): DefaultProgressRead {
            reads++; afterRead(); return read
        }
        override suspend fun conditionalWrite(path: String, bytes: ByteArray, expected: DefaultProgressVersion): DefaultProgressWrite {
            writes++; condition = expected; afterWrite(); return writeResult
        }
    }
    private fun session(w: Wire, guard: () -> Unit = {}, supported: Boolean = true, key: String = path) =
        DefaultProgressSession(key, "Book", "Writer", w, guard, supported)

    @Test fun exactAbsenceAllowsOneConditionalCreate() = runBlocking {
        val w = Wire(DefaultProgressRead.Absent); val s = session(w)
        val o = s.read()
        assertTrue(o is DefaultProgressSession.Observation.Absent)
        assertEquals(DefaultProgressWrite.Ack, s.write(o, good))
        assertEquals(DefaultProgressVersion.Absent, w.condition)
        assertTrue(s.write(o, good) is DefaultProgressWrite.Failure)
        assertEquals(1, w.writes)
    }
    @Test fun foundValidIdentityUsesStrongVersion() = runBlocking {
        val w = Wire(DefaultProgressRead.Found(good, "\"v1\"")); val s = session(w)
        val o = s.read() as DefaultProgressSession.Observation.Found
        assertEquals(2, o.progress.durChapterPos)
        assertEquals(DefaultProgressWrite.Ack, s.write(o, good))
        assertEquals(DefaultProgressVersion.Match("\"v1\""), w.condition)
    }
    @Test fun noWriteFromAnyFailure() = runBlocking {
        for (reason in DefaultProgressFailure.entries) {
            val w = Wire(DefaultProgressRead.Failure(reason)); val s = session(w)
            val o = s.read(); assertEquals(DefaultProgressSession.Observation.Failure(reason), o)
            assertTrue(s.write(o, good) is DefaultProgressWrite.Failure)
            assertEquals(0, w.writes)
        }
    }
    @Test fun wrongOrMalformedPayloadNeverCreatesGrant() = runBlocking {
        val invalid = listOf(
            good.toString(Charsets.UTF_8).replace("Book", "Other").toByteArray(),
            good.toString(Charsets.UTF_8).replace("\"durChapterPos\":2,", "").toByteArray(),
            good.toString(Charsets.UTF_8).replace("\"durChapterPos\":2", "\"durChapterPos\":\"2\"").toByteArray(),
            good.toString(Charsets.UTF_8).replace("\"durChapterPos\":2", "\"durChapterPos\":-1").toByteArray(),
            good.toString(Charsets.UTF_8).replace("\"durChapterPos\":2", "\"durChapterPos\":1.1").toByteArray(),
            good.toString(Charsets.UTF_8).replace("\"durChapterPos\":2", "\"durChapterPos\":2147483648").toByteArray(),
            good.toString(Charsets.UTF_8).replace("\"durChapterPos\":2", "\"durChapterPos\":2,\"durChapterPos\":3").toByteArray(),
            good + byteArrayOf(0xff.toByte()), good + " {}".toByteArray(), byteArrayOf())
        for (bytes in invalid) {
            val w = Wire(DefaultProgressRead.Found(bytes, "\"e\"")); val s = session(w)
            val o = s.read(); assertEquals(DefaultProgressSession.Observation.Failure(DefaultProgressFailure.INVALID), o)
            assertTrue(s.write(o, good) is DefaultProgressWrite.Failure); assertEquals(0, w.writes)
        }
    }
    @Test fun weakMissingOrCombinedEtagsRejected() = runBlocking {
        for (tag in listOf("", "*", "W/\"a\"", "\"a\", \"b\"", "\"a\nb\"")) {
            val w = Wire(DefaultProgressRead.Found(good, tag)); val s = session(w)
            assertEquals(DefaultProgressSession.Observation.Failure(DefaultProgressFailure.UNSUPPORTED), s.read())
            assertEquals(0, w.writes)
        }
    }
    @Test fun invalidPathsAndMismatchedCanonicalIdentityNeverDispatch() = runBlocking {
        for (key in listOf("books/Book_Writer.json", "bookProgress/../Book_Writer.json", "bookProgress/%2f.json", "bookProgress/%+A.json", "bookProgress/%00.json", "bookProgress/other.json")) {
            val w = Wire(DefaultProgressRead.Absent); val s = session(w, key = key)
            assertEquals(DefaultProgressSession.Observation.Failure(DefaultProgressFailure.INVALID), s.read())
            assertEquals(0, w.reads)
        }
    }
    @Test fun staleAndForeignObservationNotAccepted() = runBlocking {
        val w = Wire(DefaultProgressRead.Absent); val s = session(w); val other = session(w)
        val o = s.read(); val foreign = other.read(); val current = s.read()
        assertTrue(s.write(o, good) is DefaultProgressWrite.Failure)
        assertTrue(s.write(foreign, good) is DefaultProgressWrite.Failure)
        assertEquals(0, w.writes)
        assertEquals(DefaultProgressWrite.Ack, s.write(current, good))
    }
    @Test fun revocationBeforeOrAfterReadPreventsGrant() = runBlocking {
        var valid = false
        val w = Wire(DefaultProgressRead.Absent); val s = session(w, guard = { if (!valid) throw DefaultProgressRevokedException() })
        assertEquals(DefaultProgressSession.Observation.Failure(DefaultProgressFailure.REVOKED), s.read())
        assertEquals(0, w.reads)
        valid = true; w.afterRead = { valid = false }
        assertEquals(DefaultProgressSession.Observation.Failure(DefaultProgressFailure.REVOKED), s.read())
        assertEquals(1, w.reads); assertEquals(0, w.writes)
    }
    @Test fun revokeBetweenReadAndWriteOrBeforeAckNeverReportsSuccess() = runBlocking {
        var generation = 1
        val w = Wire(DefaultProgressRead.Absent); val s = session(w, guard = { if (generation != 1) throw DefaultProgressRevokedException() })
        val o = s.read(); generation = 3
        assertEquals(DefaultProgressWrite.Failure(DefaultProgressFailure.REVOKED), s.write(o, good))
        assertEquals(0, w.writes)
        generation = 1 // separate new session simulates fresh authorized operation
        val new = session(w, guard = { if (generation != 1) throw DefaultProgressRevokedException() })
        val o2 = new.read(); w.afterWrite = { generation = 2 }
        assertEquals(DefaultProgressWrite.Failure(DefaultProgressFailure.REVOKED), new.write(o2, good))
        assertEquals(1, w.writes) // cannot claim the dispatched request was undone
        assertTrue(new.write(o2, good) is DefaultProgressWrite.Failure)
    }
    @Test fun unsupportedCapabilityAndConflictsNeverRetry() = runBlocking {
        val w = Wire(DefaultProgressRead.Absent)
        val unsupported = session(w, supported = false)
        assertEquals(DefaultProgressWrite.Failure(DefaultProgressFailure.UNSUPPORTED), unsupported.write(unsupported.read(), good))
        assertEquals(0, w.writes)
        val s = session(w); val o = s.read(); w.writeResult = DefaultProgressWrite.Conflict
        assertEquals(DefaultProgressWrite.Conflict, s.write(o, good))
        assertTrue(s.write(o, good) is DefaultProgressWrite.Failure)
        assertEquals(1, w.writes)
    }
    @Test fun invalidOutgoingAndOversizedNeverDispatch() = runBlocking {
        val w = Wire(DefaultProgressRead.Absent); val s = session(w)
        assertEquals(DefaultProgressWrite.Failure(DefaultProgressFailure.INVALID), s.write(s.read(), "{}".toByteArray()))
        assertEquals(DefaultProgressWrite.Failure(DefaultProgressFailure.TOO_LARGE), s.write(s.read(), ByteArray(DEFAULT_PROGRESS_MAX_BYTES.toInt() + 1)))
        w.read = DefaultProgressRead.Found(ByteArray(DEFAULT_PROGRESS_MAX_BYTES.toInt() + 1), "\"t\"")
        assertEquals(DefaultProgressSession.Observation.Failure(DefaultProgressFailure.TOO_LARGE), s.read())
        assertEquals(0, w.writes)
    }
    @Test fun cancellationPropagatesAndConsumesOldGrant() = runBlocking {
        val w = Wire(DefaultProgressRead.Absent); val s = session(w)
        val o = s.read()
        w.afterWrite = { throw CancellationException("test") }
        try { s.write(o, good); fail("Cancellation swallowed") } catch (_: CancellationException) {}
        assertTrue(s.write(o, good) is DefaultProgressWrite.Failure)
        assertEquals(1, w.writes)
    }
}
