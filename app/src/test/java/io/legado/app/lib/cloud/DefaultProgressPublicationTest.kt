package io.legado.app.lib.cloud

import io.legado.app.data.dao.BookProgressLocalOwner
import io.legado.app.data.dao.BookProgressDurableSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DefaultProgressPublicationTest {
    private val path = "bookProgress/Book_Writer.json"
    private val json = """{"name":"Book","author":"Writer","durChapterIndex":1,"durChapterPos":2,"durChapterTime":3,"durChapterTitle":"Chapter"}"""
    private val bytes = json.toByteArray()
    private val newBytes = json.replace("\"durChapterPos\":2", "\"durChapterPos\":8").toByteArray()

    private class Wire(var read: DefaultProgressRead) : DefaultProgressTransport {
        var result: DefaultProgressWrite = DefaultProgressWrite.Ack
        var writes = 0
        var afterWrite: () -> Unit = {}
        override suspend fun fetch(path: String): DefaultProgressRead = read
        override suspend fun conditionalWrite(path: String, bytes: ByteArray, expected: DefaultProgressVersion): DefaultProgressWrite {
            writes++
            afterWrite()
            return result
        }
    }

    private val leases = java.util.IdentityHashMap<DefaultProgressSession, BookProgressLocalOwner.Lease>()
    private fun makeLease(name: String = "Book", author: String = "Writer"): BookProgressLocalOwner.Lease {
        val owner = BookProgressLocalOwner()
        val scope = owner.open("local-book")
        val snapshot = BookProgressDurableSnapshot(
            rowId = 1, bookUrl = "local-book", origin = "source", originName = "source",
            name = name, author = author, tocUrl = "toc", latestChapterTitle = "Chapter",
            latestChapterTime = 1, totalChapterNum = 3, durChapterTitle = "Chapter",
            durChapterIndex = 1, durChapterPos = 2, durChapterTime = 3, durVolumeIndex = 0,
            chapterInVolumeIndex = 1, syncTime = 0, databaseNonce = "a".repeat(32), revision = 1,
        )
        return requireNotNull(owner.capture(scope, snapshot))
    }
    private fun session(wire: Wire, guard: () -> Unit = {}, supported: Boolean = true): DefaultProgressSession {
        val lease = makeLease()
        return DefaultProgressSession(path, "Book", "Writer", wire, guard, supported, lease).also {
            leases[it] = lease
        }
    }
    private suspend fun DefaultProgressSession.publish(
        proof: DefaultProgressSession.PublicationProof,
        fence: ((DefaultProgressSession.PublicationCandidate, () -> Unit) -> Boolean)?,
    ) = publish(proof, requireNotNull(leases[this]), fence)

    private val applied = DefaultProgressSession.PublicationAdmission.APPLIED
    private val stale = DefaultProgressSession.PublicationAdmission.STALE_OR_REPLAYED
    private val revoked = DefaultProgressSession.PublicationAdmission.REVOKED
    private val unavailable = DefaultProgressSession.PublicationAdmission.FENCE_UNAVAILABLE
    private val rejected = DefaultProgressSession.PublicationAdmission.FENCE_REJECTED
    private val lock = Any()

    @Test fun latestFoundProofBindsExactReadAndConsumesObservation() = runBlocking {
        val w = Wire(DefaultProgressRead.Found(bytes, "\"v1\"")); val s = session(w)
        val first = s.read()
        val old = requireNotNull(s.readPublicationProof(first))
        val next = s.read()
        val proof = requireNotNull(s.readPublicationProof(next))
        assertNull(s.readPublicationProof(first))
        assertSame(proof, s.readPublicationProof(next))
        var commits = 0
        fun fence(): (DefaultProgressSession.PublicationCandidate, () -> Unit) -> Boolean = { candidate, check ->
            synchronized(lock) {
                check()
                assertTrue(candidate is DefaultProgressSession.PublicationCandidate.Read)
                assertEquals(2, candidate.progress.durChapterPos)
                commits++
                true
            }
        }
        assertEquals(stale, s.publish(old, fence()))
        assertEquals(applied, s.publish(proof, fence()))
        assertEquals(stale, s.publish(proof, fence()))
        assertTrue(s.write(next, bytes) is DefaultProgressWrite.Failure)
        assertEquals(1, commits)
        assertEquals(0, w.writes)
    }

    @Test fun absentFailureForeignAndFabricatedProofCannotPublish() = runBlocking {
        val w = Wire(DefaultProgressRead.Absent); val s = session(w)
        assertNull(s.readPublicationProof(s.read()))
        w.read = DefaultProgressRead.Failure(DefaultProgressFailure.NETWORK)
        assertNull(s.readPublicationProof(s.read()))
        w.read = DefaultProgressRead.Found(bytes, "\"e\"")
        val other = session(w)
        val observation = other.read()
        val proof = requireNotNull(other.readPublicationProof(observation))
        assertNull(s.readPublicationProof(observation))
        assertEquals(stale, s.publish(proof) { _, _ -> fail("foreign fence"); true })
        assertEquals(stale, s.publish(DefaultProgressSession.PublicationProof()) { _, _ -> fail("fabricated proof"); true })
    }

    @Test fun actualAckProofContainsFrozenOutgoingProgressAndIsNotReadProof() = runBlocking {
        val w = Wire(DefaultProgressRead.Found(bytes, "\"v\"")); val s = session(w)
        val read = s.read()
        val readProof = requireNotNull(s.readPublicationProof(read))
        val proposed = bytes.copyOf()
        val ack = s.writeForPublication(read, proposed)
        proposed.fill(0)
        assertEquals(DefaultProgressWrite.Ack, ack.result)
        val proof = requireNotNull(ack.proof)
        assertEquals(stale, s.publish(readProof) { _, _ -> fail("earlier read proof"); true })
        assertEquals(applied, s.publish(proof) { candidate, check -> synchronized(lock) {
            check()
            assertTrue(candidate is DefaultProgressSession.PublicationCandidate.UploadAck)
            assertEquals(2, candidate.progress.durChapterPos)
            true
        } })
        assertEquals(stale, s.publish(proof) { _, _ -> fail("replay"); true })
        assertEquals(1, w.writes)
    }

    @Test fun nonAckRevokedCancelAndLegacyWriteCannotMintAckProof() = runBlocking {
        val w = Wire(DefaultProgressRead.Absent); val s = session(w)
        for (outcome in listOf(DefaultProgressWrite.Conflict, DefaultProgressWrite.Failure(DefaultProgressFailure.NETWORK))) {
            w.result = outcome
            assertNull(s.writeForPublication(s.read(), bytes).proof)
        }
        w.result = DefaultProgressWrite.Ack
        var current = true
        val r = session(w, guard = { if (!current) throw DefaultProgressRevokedException() })
        val observation = r.read()
        w.afterWrite = { current = false }
        val result = r.writeForPublication(observation, bytes)
        assertEquals(DefaultProgressWrite.Ack, result.result)
        assertEquals(DefaultProgressFailure.REVOKED, result.publicationFailure)
        assertNull(result.proof)
        current = true; w.afterWrite = { throw CancellationException("test") }
        val o2 = s.read()
        try { s.writeForPublication(o2, bytes); fail("cancel swallowed") } catch (_: CancellationException) {}
        assertNull(s.writeForPublication(o2, bytes).proof)
        w.afterWrite = {}
        val old = s.read()
        assertEquals(DefaultProgressWrite.Ack, s.write(old, bytes))
        assertNull(s.readPublicationProof(old))
    }

    @Test fun fenceUnavailableOrUnverifiedOrRejectedConsumesGrant() = runBlocking {
        val w = Wire(DefaultProgressRead.Found(bytes, "\"v\"")); val s = session(w)
        fun validFence(candidate: DefaultProgressSession.PublicationCandidate, check: () -> Unit): Boolean {
            check(); return true
        }
        var proof = requireNotNull(s.readPublicationProof(s.read()))
        assertEquals(unavailable, s.publish(proof, null))
        assertEquals(stale, s.publish(proof, ::validFence))
        proof = requireNotNull(s.readPublicationProof(s.read()))
        assertEquals(rejected, s.publish(proof) { _, _ -> true })
        assertEquals(stale, s.publish(proof, ::validFence))
        proof = requireNotNull(s.readPublicationProof(s.read()))
        assertEquals(rejected, s.publish(proof) { _, check -> check(); false })
        assertEquals(stale, s.publish(proof, ::validFence))
        proof = requireNotNull(s.readPublicationProof(s.read()))
        assertEquals(rejected, s.publish(proof) { _, check -> check(); check(); true })
    }

    @Test fun revocationInsideFenceBeforeCasAndCancellationBlockPublication() = runBlocking {
        var current = true
        val w = Wire(DefaultProgressRead.Found(bytes, "\"v\""))
        val s = session(w, guard = { if (!current) throw DefaultProgressRevokedException() })
        val proof = requireNotNull(s.readPublicationProof(s.read()))
        var commits = 0
        assertEquals(revoked, s.publish(proof) { _, check -> synchronized(lock) {
            current = false
            check()
            commits++
            true
        } })
        assertEquals(0, commits)
        assertEquals(stale, s.publish(proof) { _, _ -> fail("stale proof"); true })
        current = true
        val next = requireNotNull(s.readPublicationProof(s.read()))
        try { s.publish(next) { _, _ -> throw CancellationException("test") }; fail("cancel swallowed") }
        catch (_: CancellationException) {}
        assertEquals(stale, s.publish(next) { _, _ -> fail("cancelled proof replay"); true })
    }

    @Test fun sameProofConcurrentPublicationCanCommitOnlyOnce() = runBlocking {
        val s = session(Wire(DefaultProgressRead.Found(bytes, "\"v\"")))
        val proof = requireNotNull(s.readPublicationProof(s.read()))
        val start = CompletableDeferred<Unit>()
        var commits = 0
        val workers = List(20) {
            async(Dispatchers.Default) {
                start.await()
                s.publish(proof) { _, check -> synchronized(lock) { check(); commits++; true } }
            }
        }
        start.complete(Unit)
        val results = workers.awaitAll()
        assertEquals(1, results.count { it == applied })
        assertEquals(19, results.count { it == stale })
        assertEquals(1, commits)
    }

    @Test fun laterReadSupersedesAckAndRetainedGuardCannotRunAfterFence() = runBlocking {
        val s = session(Wire(DefaultProgressRead.Found(bytes, "\"v\"")))
        val ack = requireNotNull(s.writeForPublication(s.read(), bytes).proof)
        val current = requireNotNull(s.readPublicationProof(s.read()))
        assertEquals(stale, s.publish(ack) { _, _ -> fail("superseded ACK"); true })
        var retained: (() -> Unit)? = null
        assertEquals(applied, s.publish(current) { _, check -> retained = check; check(); true })
        try { requireNotNull(retained).invoke(); fail("escaped guard accepted") }
        catch (_: IllegalStateException) {}
    }

    @Test fun racingReadPublicationAndConditionalWriteCannotBothConsumeObservation() = runBlocking {
        val w = Wire(DefaultProgressRead.Found(bytes, "\"v\""))
        val s = session(w)
        val observation = s.read()
        val proof = requireNotNull(s.readPublicationProof(observation))
        val start = CompletableDeferred<Unit>()
        var commits = 0
        val local = async(Dispatchers.Default) {
            start.await()
            s.publish(proof) { _, check -> synchronized(lock) { check(); commits++; true } }
        }
        val write = async(Dispatchers.Default) {
            start.await()
            s.writeForPublication(observation, bytes)
        }
        start.complete(Unit)
        val admission = local.await()
        val result = write.await()
        if (admission == applied) {
            assertTrue(result.result is DefaultProgressWrite.Failure)
            assertNull(result.proof)
            assertEquals(0, w.writes)
            assertEquals(1, commits)
        } else {
            assertEquals(stale, admission)
            assertEquals(DefaultProgressWrite.Ack, result.result)
            assertNotNull(result.proof)
            assertEquals(1, w.writes)
            assertEquals(0, commits)
        }
    }

    @Test fun actualCoroutineJobCancellationBeforeFenceAdmissionBlocksCommit() = runBlocking {
        val s = session(Wire(DefaultProgressRead.Found(bytes, "\"v\"")))
        val proof = requireNotNull(s.readPublicationProof(s.read()))
        var commits = 0
        val worker = async(Dispatchers.Default) {
            val job = requireNotNull(currentCoroutineContext()[Job])
            s.publish(proof) { _, check ->
                job.cancel(CancellationException("test cancellation before local admission"))
                check()
                commits++
                true
            }
        }
        try { worker.await(); fail("cancel not propagated") } catch (_: CancellationException) {}
        assertEquals(0, commits)
        assertEquals(stale, s.publish(proof) { _, _ -> fail("cancelled proof replay"); true })
    }


    @Test fun missingTypedLeaseDisablesProofAndPublicationWriteBeforeTransport() = runBlocking {
        val w = Wire(DefaultProgressRead.Found(bytes, "\"v\""))
        val s = DefaultProgressSession(path, "Book", "Writer", w, {}, true)
        val observation = s.read()
        assertNull(s.readPublicationProof(observation))
        val result = s.writeForPublication(observation, bytes)
        assertEquals(DefaultProgressWrite.Failure(DefaultProgressFailure.UNSUPPORTED), result.result)
        assertNull(result.proof)
        assertEquals(0, w.writes)
    }

    @Test fun exactOriginalLeaseRequiredEvenForEqualSnapshotAndOtherCurrentOwner() = runBlocking {
        val s = session(Wire(DefaultProgressRead.Found(bytes, "\"v\"")))
        val proof = requireNotNull(s.readPublicationProof(s.read()))
        val original = requireNotNull(leases[s])
        val another = makeLease()
        assertEquals(original.expected, another.expected)
        assertNotSame(original, another)
        assertEquals(stale, s.publish(proof, another) { _, _ -> fail("foreign owner fence"); true })
        assertEquals(applied, s.publish(proof, original) { _, check -> check(); true })
    }

    @Test fun localOwnerRevokedBeforeWireAndInsideFenceCannotPublish() = runBlocking {
        val w = Wire(DefaultProgressRead.Found(bytes, "\"v\"")); val s = session(w)
        val obs = s.read()
        val original = requireNotNull(leases[s])
        original.owner.open(original.expected.bookUrl)
        assertNull(s.readPublicationProof(obs))
        assertEquals(DefaultProgressWrite.Failure(DefaultProgressFailure.REVOKED), s.writeForPublication(obs, bytes).result)
        assertEquals(0, w.writes)
        val next = session(w)
        val proof = requireNotNull(next.readPublicationProof(next.read()))
        val fresh = requireNotNull(leases[next])
        var commits = 0
        assertEquals(revoked, next.publish(proof, fresh) { _, check ->
            fresh.owner.open(fresh.expected.bookUrl)
            check()
            commits++
            true
        })
        assertEquals(0, commits)
    }


    @Test fun unrelatedBookLeaseCannotIssueProofOrPublicationWrite() = runBlocking {
        val w = Wire(DefaultProgressRead.Found(bytes, "\"v\""))
        val s = DefaultProgressSession(path, "Book", "Writer", w, {}, true, makeLease(name = "Other"))
        val observation = s.read()
        assertNull(s.readPublicationProof(observation))
        val result = s.writeForPublication(observation, bytes)
        assertEquals(DefaultProgressWrite.Failure(DefaultProgressFailure.REVOKED), result.result)
        assertNull(result.proof)
        assertEquals(0, w.writes)
    }


    @Test fun typedUploadRejectsEveryChangedPositionOrIdentityFieldBeforeWire() = runBlocking {
        val w = Wire(DefaultProgressRead.Found(bytes, "\"v\"")); val s = session(w)
        val mismatches = listOf(
            newBytes,
            json.replace("\"durChapterIndex\":1", "\"durChapterIndex\":2").toByteArray(),
            json.replace("\"durChapterTime\":3", "\"durChapterTime\":4").toByteArray(),
            json.replace("\"durChapterTitle\":\"Chapter\"", "\"durChapterTitle\":\"Other\"").toByteArray(),
            json.replace(",\"durChapterTitle\":\"Chapter\"", "").toByteArray(),
            json.replace("\"name\":\"Book\"", "\"name\":\"Other\"").toByteArray(),
            json.replace("\"author\":\"Writer\"", "\"author\":\"Other\"").toByteArray(),
        )
        for (changed in mismatches) {
            val observation = s.read()
            val rejected = s.writeForPublication(observation, changed)
            assertEquals(DefaultProgressWrite.Failure(DefaultProgressFailure.INVALID), rejected.result)
            assertNull(rejected.proof)
            assertNull(rejected.publicationFailure)
            assertNull(s.writeForPublication(observation, bytes).proof)
        }
        assertEquals(0, w.writes)
    }

    @Test fun knownWireAckAfterLocalOwnerRevokeRemainsAckWithoutPublicationProof() = runBlocking {
        val w = Wire(DefaultProgressRead.Absent); val s = session(w)
        val observation = s.read()
        val lease = requireNotNull(leases[s])
        w.afterWrite = { lease.owner.open(lease.expected.bookUrl) }
        val result = s.writeForPublication(observation, bytes)
        assertEquals(DefaultProgressWrite.Ack, result.result)
        assertNull(result.proof)
        assertEquals(DefaultProgressFailure.REVOKED, result.publicationFailure)
        assertEquals(1, w.writes)
        assertNull(s.writeForPublication(observation, bytes).proof)
    }

    @Test fun ambiguousWireResultAfterRevocationIsNeverUpgradedToAck() = runBlocking {
        var valid = true
        val w = Wire(DefaultProgressRead.Absent)
        val s = session(w, guard = { if (!valid) throw DefaultProgressRevokedException() })
        val observation = s.read()
        w.result = DefaultProgressWrite.Failure(DefaultProgressFailure.NETWORK)
        w.afterWrite = { valid = false }
        val result = s.writeForPublication(observation, bytes)
        assertTrue(result.result is DefaultProgressWrite.Failure)
        assertNull(result.proof)
        assertNull(result.publicationFailure)
        assertEquals(1, w.writes)
    }

}
