package io.legado.app.help.progress

import io.legado.app.data.dao.*
import io.legado.app.data.entities.BookProgress
import io.legado.app.lib.cloud.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/** Actual session proof + actual local owner/lease; synthetic authority and DAO.
 * No Room, no Android thread/keystore, no actual remote service. */
class DefaultProgressLocalPublicationFenceTest {
    private class Rig {
        val owner = BookProgressLocalOwner()
        val expected = BookProgressDurableSnapshot(
            1, "fixture:A", "source", "", "Book", "Writer", "toc", null, 0, 100,
            "old", 2, 5, 50, 0, 0, 99, "a".repeat(32), 3)
        val scope = owner.open(expected.bookUrl)
        val lease = checkNotNull(owner.capture(scope, expected))
        val epoch = AtomicInteger(1)
        val lock = ReentrantLock()
        val calls = AtomicInteger(0)
        val wireWrites = AtomicInteger(0)
        var affected = 1
        var worker = true
        var available = true
        var proofPresent = true
        var kind = BookProgressPositionKind.MANGA_PAGE_INDEX
        var clock: Long? = 100L
        var atCommit: () -> Unit = {}
        var beforeFinalGuard: () -> Unit = {}
        var afterFence: () -> Unit = {}
        var remote = BookProgress("Book", "Writer", 3, 7, 60, "target")
        val local = BookProgress("Book", "Writer", 2, 5, 50, "old")
        fun encode(p: BookProgress) = """{"name":"${p.name}","author":"${p.author}","durChapterIndex":${p.durChapterIndex},"durChapterPos":${p.durChapterPos},"durChapterTime":${p.durChapterTime},"durChapterTitle":"${p.durChapterTitle}"}""".toByteArray()
        fun session() = DefaultProgressSession("bookProgress/Book_Writer.json","Book","Writer",
            object : DefaultProgressTransport {
                override suspend fun fetch(path: String) = DefaultProgressRead.Found(encode(remote), "\"a\"")
                override suspend fun conditionalWrite(path: String, bytes: ByteArray, expected: DefaultProgressVersion): DefaultProgressWrite {
                    wireWrites.incrementAndGet()
                    return DefaultProgressWrite.Ack
                }
            }, { if (epoch.get() != 1 || !owner.isCurrent(lease)) throw DefaultProgressRevokedException() }, true, lease)
        private val dao = Proxy.newProxyInstance(BookDao::class.java.classLoader,arrayOf(BookDao::class.java)) { _, method, _ ->
            check(method.name == "applyBookProgressIfCurrent" || method.name == "ackBookProgressIfCurrent")
            // The operation must be inside authority and original owner fences.
            check(lock.isHeldByCurrentThread)
            calls.incrementAndGet()
            atCommit()
            affected
        } as BookDao
        fun directHook(guard: () -> Unit) = lock.withLock {
            owner.commitLocalProgressForPublication(lease,BookProgressLocalMutation.Ack(100),dao,guard)
        }
        fun adapter(
            session: DefaultProgressSession,
            gate: DefaultProgressExclusivePublication? = if (available) DefaultProgressExclusivePublication { action ->
                if (lock.tryLock()) try { action() } finally { lock.unlock() }
                afterFence()
            } else null
        ) = DefaultProgressLocalPublicationFence(session, lease, BookProgressPositionKind.MANGA_PAGE_INDEX,
            BookProgressPullIntent.AUTOMATIC_ADVANCE, gate, { worker }, { pos ->
                if (!proofPresent) null else BookProgressTargetChapterProof(
                    BookProgressTargetChapter(expected.bookUrl, pos.chapterIndex, "raw-url", "raw-title", "",
                        false,false,false,null,null,null,null,null,null,null,expected.origin,
                        expected.tocUrl, expected.databaseNonce, expected.revision),
                    pos.title ?: "",kind,100)
            }, { clock }, { l,m,guard ->
                owner.commitLocalProgressForPublication(l,m,dao) {
                    beforeFinalGuard()
                    guard()
                }
            })
    }

    @Test fun genuineReadOriginalLeaseProofAndReplay()=runBlocking {
        val r=Rig();val s=r.session();val observation=s.read()
        val proof=checkNotNull(s.readPublicationProof(observation))
        val adapter=r.adapter(s)
        assertEquals(DefaultProgressSession.PublicationAdmission.APPLIED,adapter.publish(proof))
        assertEquals(1,r.calls.get())
        assertEquals(DefaultProgressSession.PublicationAdmission.STALE_OR_REPLAYED,adapter.publish(proof))
        assertEquals(1,r.calls.get())
    }
    @Test fun actualAckExactPayloadOnly()=runBlocking {
        val r=Rig();val s=r.session();val observed=s.read()
        val result=s.writeForPublication(observed,r.encode(r.local))
        assertEquals(DefaultProgressWrite.Ack,result.result)
        assertEquals(1,r.wireWrites.get())
        assertEquals(DefaultProgressSession.PublicationAdmission.APPLIED,
            r.adapter(s).publish(checkNotNull(result.proof)))
        val mismatch=Rig();val m=mismatch.session();val ack=m.writeForPublication(m.read(),mismatch.encode(mismatch.remote))
        assertEquals(DefaultProgressWrite.Failure(DefaultProgressFailure.INVALID),ack.result)
        assertNull(ack.proof)
        assertEquals(0,mismatch.wireWrites.get())
        assertEquals(0,mismatch.calls.get())
    }
    @Test fun foreignOrSupersededObservationCannotPublish()=runBlocking {
        val r=Rig();val s=r.session();val foreign=r.session()
        val o=s.read(); val p=checkNotNull(s.readPublicationProof(o))
        assertNull(foreign.readPublicationProof(o))
        assertEquals(DefaultProgressSession.PublicationAdmission.STALE_OR_REPLAYED,r.adapter(foreign).publish(p))
        s.read()
        assertEquals(DefaultProgressSession.PublicationAdmission.STALE_OR_REPLAYED,r.adapter(s).publish(p))
        assertEquals(0,r.calls.get())
        val a=Rig();val b=Rig();val aSession=a.session();val aProof=checkNotNull(aSession.readPublicationProof(aSession.read()))
        assertEquals(DefaultProgressSession.PublicationAdmission.STALE_OR_REPLAYED,b.adapter(aSession).publish(aProof))
        assertEquals(0,a.calls.get());assertEquals(0,b.calls.get())
    }
    @Test fun missingOrInvalidProofFenceWorkerClockAndCASFailClosed()=runBlocking {
        val cases = listOf<(Rig)->Unit>(
            { it.proofPresent=false },{ it.kind=BookProgressPositionKind.TEXT_OFFSET },
            { it.available=false },{ it.worker=false },{ it.clock=98L },
            { it.remote=it.remote.copy(durChapterPos=101) }
        )
        for (set in cases) {
            val r=Rig();set(r);val s=r.session();val p=checkNotNull(s.readPublicationProof(s.read()))
            assertNotEquals(DefaultProgressSession.PublicationAdmission.APPLIED,r.adapter(s).publish(p))
            assertEquals(0,r.calls.get())
        }
        val conflict=Rig();conflict.affected=0;val s=conflict.session()
        val p=checkNotNull(s.readPublicationProof(s.read()))
        assertNotEquals(DefaultProgressSession.PublicationAdmission.APPLIED,conflict.adapter(s).publish(p))
        assertEquals(1,conflict.calls.get())
    }
    @Test fun exactOwnerABAAndAuthorityRevisionBeforeEntry()=runBlocking {
        val r=Rig();val s=r.session();val p=checkNotNull(s.readPublicationProof(s.read()))
        r.owner.open("fixture:B");val fresh=r.owner.open("fixture:A")
        checkNotNull(r.owner.capture(fresh,r.expected))
        assertNotEquals(DefaultProgressSession.PublicationAdmission.APPLIED,r.adapter(s).publish(p))
        assertEquals(0,r.calls.get())
        val t=Rig();val s2=t.session();val p2=checkNotNull(s2.readPublicationProof(s2.read()))
        t.lock.withLock { t.epoch.incrementAndGet() } // ABA value restore never restores generation
        assertNotEquals(DefaultProgressSession.PublicationAdmission.APPLIED,t.adapter(s2).publish(p2))
        assertEquals(0,t.calls.get())
    }
    @Test fun authorityEditCannotInterleaveBetweenGuardAndCAS() {
        val r=Rig();val session=r.session();val proof=runBlocking { checkNotNull(session.readPublicationProof(session.read())) }
        val entered=CountDownLatch(1);val finish=CountDownLatch(1)
        val result=AtomicReference<DefaultProgressSession.PublicationAdmission>()
        val failure=AtomicReference<Throwable?>()
        r.atCommit={entered.countDown();check(finish.await(2,TimeUnit.SECONDS))}
        val writer=thread {
            try { result.set(runBlocking {r.adapter(session).publish(proof)}) }
            catch (t:Throwable) {failure.set(t)}
        }
        try {
            assertTrue(entered.await(2,TimeUnit.SECONDS))
            // Nonblocking synthetic edit admission cannot obtain the identical lock.
            assertFalse(r.lock.tryLock())
            assertEquals(1,r.epoch.get())
        } finally { finish.countDown();writer.join(3000) }
        assertFalse(writer.isAlive);assertNull(failure.get())
        r.lock.withLock {r.epoch.incrementAndGet()}
        assertEquals(DefaultProgressSession.PublicationAdmission.APPLIED,result.get())
        assertEquals(1,r.calls.get())
    }
    @Test fun contendedFenceReturnsWithoutCASAndDoesNotRetry() {
        val r=Rig();val s=r.session();val p=runBlocking {checkNotNull(s.readPublicationProof(s.read()))}
        val held=CountDownLatch(1);val release=CountDownLatch(1)
        val holder=thread {r.lock.withLock {held.countDown();check(release.await(2,TimeUnit.SECONDS))}}
        try {
            assertTrue(held.await(2,TimeUnit.SECONDS))
            assertNotEquals(DefaultProgressSession.PublicationAdmission.APPLIED,runBlocking{r.adapter(s).publish(p)})
            assertEquals(0,r.calls.get())
        } finally {release.countDown();holder.join(3000)}
        assertEquals(DefaultProgressSession.PublicationAdmission.STALE_OR_REPLAYED,runBlocking{r.adapter(s).publish(p)})
    }
    @Test fun revocationAtFinalOwnerAdmissionPreventsDAOEffect()=runBlocking {
        val r=Rig();val s=r.session();val p=checkNotNull(s.readPublicationProof(s.read()))
        // Synthetic adverse revision in the final owner-held pre-CAS step.
        r.beforeFinalGuard={r.epoch.incrementAndGet()}
        assertEquals(DefaultProgressSession.PublicationAdmission.REVOKED,r.adapter(s).publish(p))
        assertEquals(0,r.calls.get())
    }
    @Test fun reentrantOwnerReplacementInFinalGuardNeverConsumesNewLease()=runBlocking {
        val r=Rig();val s=r.session();val p=checkNotNull(s.readPublicationProof(s.read()))
        var newLease:BookProgressLocalOwner.Lease?=null
        r.beforeFinalGuard={
            newLease=checkNotNull(r.owner.capture(r.owner.open("fixture:A"),r.expected))
        }
        assertEquals(DefaultProgressSession.PublicationAdmission.REVOKED,r.adapter(s).publish(p))
        assertTrue(r.owner.isCurrent(checkNotNull(newLease)))
        assertEquals(0,r.calls.get())
    }
    @Test fun ownerHookRetiresOnlyExactLeaseOnCancellationAndReentrantSuccess() {
        val cancelled=Rig()
        try {
            cancelled.directHook { throw java.util.concurrent.CancellationException("synthetic") }
            fail("cancellation swallowed")
        } catch (_:java.util.concurrent.CancellationException) {}
        assertFalse(cancelled.owner.isCurrent(cancelled.lease))
        assertEquals(0,cancelled.calls.get())
        val replaced=Rig();var newLease:BookProgressLocalOwner.Lease?=null
        val result=replaced.directHook{
            newLease=checkNotNull(replaced.owner.capture(replaced.owner.open("fixture:A"),replaced.expected))
        }
        assertEquals(BookProgressPublicationAdmission.STALE_OR_REPLAYED,result)
        assertTrue(replaced.owner.isCurrent(checkNotNull(newLease)))
        assertEquals(0,replaced.calls.get())
    }
    @Test fun revokeAfterProvenCommitDoesNotRewriteSuccess()=runBlocking {
        val r=Rig();val s=r.session();val p=checkNotNull(s.readPublicationProof(s.read()))
        r.afterFence={r.epoch.incrementAndGet();r.owner.revoke(r.scope)}
        assertEquals(DefaultProgressSession.PublicationAdmission.APPLIED,r.adapter(s).publish(p))
        assertEquals(1,r.calls.get())
    }
    @Test fun asynchronousOrMultipleFenceCallbacksCannotWriteTwice()=runBlocking {
        val r=Rig();val s=r.session();val p=checkNotNull(s.readPublicationProof(s.read()))
        var deferred:(()->Unit)?=null
        val queued=DefaultProgressExclusivePublication { deferred=it }
        assertNotEquals(DefaultProgressSession.PublicationAdmission.APPLIED,r.adapter(s,queued).publish(p))
        deferred?.invoke()
        assertEquals(0,r.calls.get())
        val r2=Rig();val s2=r2.session();val p2=checkNotNull(s2.readPublicationProof(s2.read()))
        val repeated=DefaultProgressExclusivePublication { action -> r2.lock.withLock { action();action() } }
        assertEquals(DefaultProgressSession.PublicationAdmission.APPLIED,r2.adapter(s2,repeated).publish(p2))
        assertEquals(1,r2.calls.get())
    }
}
