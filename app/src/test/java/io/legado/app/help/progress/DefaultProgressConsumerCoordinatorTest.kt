package io.legado.app.help.progress

import io.legado.app.data.entities.BookProgress
import io.legado.app.lib.cloud.DefaultProgressFailure
import io.legado.app.lib.cloud.DefaultProgressRead
import io.legado.app.lib.cloud.DefaultProgressRevokedException
import io.legado.app.lib.cloud.DefaultProgressSession
import io.legado.app.lib.cloud.DefaultProgressTransport
import io.legado.app.lib.cloud.DefaultProgressVersion
import io.legado.app.lib.cloud.DefaultProgressWrite
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test

internal val testIdentity = DefaultProgressBookIdentity("local-book-A", "source-A", "toc-A", "Book", "Writer")
internal fun testProgress(index:Int=2, pos:Int=5, name:String="Book", author:String="Writer") =
    BookProgress(name, author, index, pos, 100L, "Chapter $index")
internal fun wireBytes(progress: BookProgress) = Gson().toJson(progress).toByteArray(Charsets.UTF_8)

internal class ConsumerFakeWorld {
    @Volatile var ownerEpoch = 1
    var durableRevision = 1
    var edition = testIdentity
    var position = testProgress()
    @Volatile var authorityGeneration = 1
    @Volatile var online = true
    var comparisonProven = true
    var localRangeProven = true
    var publicationFenceAvailable = true
    var forcedAdmission: DefaultProgressLocalAdmission? = null
    var onGate: suspend () -> Unit = {}
    var afterRead: suspend () -> Unit = {}
    var afterWrite: suspend () -> Unit = {}
    var beforePublish: () -> Unit = {}
    var published = mutableListOf<DefaultProgressLocalPublication>()
    var readCalls = 0
    var writeCalls = 0
    var publishCalls = 0
    fun snapshot() = DefaultProgressConsumerSnapshot(edition, position, 20)

    /** Fake atomic CAS seam for test only. It captures owner, durable row,
     * edition, exact local tuple and authority, never reads a new current book
     * as the target. Not the real pending Room publication interface. */
    fun makePort(session: DefaultProgressSession): DefaultProgressConsumerPort {
        val exact = snapshot()
        val owner = ownerEpoch
        val revision = durableRevision
        val authority = authorityGeneration
        return object : DefaultProgressConsumerPort {
            override val snapshot = exact
            override suspend fun checkCurrent(): DefaultProgressConsumerGate {
                onGate()
                return when {
                !online -> DefaultProgressConsumerGate.OFFLINE
                owner != ownerEpoch || authority != authorityGeneration -> DefaultProgressConsumerGate.REVOKED
                revision != durableRevision || exact.book != edition || exact.position != position -> DefaultProgressConsumerGate.STALE
                else -> DefaultProgressConsumerGate.CURRENT
                }
            }
            override suspend fun checkComparison(remote: BookProgress) =
                if (comparisonProven) DefaultProgressConsumerGate.CURRENT else DefaultProgressConsumerGate.PROOF_MISSING
            override suspend fun checkUploadPosition() =
                if (localRangeProven) DefaultProgressConsumerGate.CURRENT else DefaultProgressConsumerGate.PROOF_MISSING
            override suspend fun read(): DefaultProgressSession.Observation {
                readCalls++
                val result = session.read()
                afterRead()
                return result
            }
            override suspend fun write(observation: DefaultProgressSession.Observation, progress: BookProgress): DefaultProgressWrite {
                writeCalls++
                val result = session.write(observation, wireBytes(progress))
                afterWrite()
                return result
            }
            override suspend fun publish(publication: DefaultProgressLocalPublication): DefaultProgressLocalAdmission {
                publishCalls++
                beforePublish()
                if (!publicationFenceAvailable) return DefaultProgressLocalAdmission.UNSUPPORTED
                if (authority != authorityGeneration || owner != ownerEpoch || !online) return DefaultProgressLocalAdmission.REVOKED
                if (revision != durableRevision || exact.book != edition || exact.position != position) return DefaultProgressLocalAdmission.STALE
                forcedAdmission?.let { return it }
                if (publication is DefaultProgressLocalPublication.Apply) {
                    if (!localRangeProven || publication.observation.progress.durChapterPos > 1000)
                        return DefaultProgressLocalAdmission.INVALID
                    position = publication.observation.progress
                }
                durableRevision++
                published += publication
                return DefaultProgressLocalAdmission.APPLIED
            }
        }
    }
    fun bind(transport:DefaultProgressTransport, mode:DefaultProgressConsumerMode, verified:Boolean=true):DefaultProgressConsumerCoordinator {
        val epoch=ownerEpoch
        val auth=authorityGeneration
        val proof=durableRevision
        val originalEdition=edition
        val originalPosition=position
        val session=DefaultProgressSession("bookProgress/Book_Writer.json","Book","Writer",transport,{
            if (!online || ownerEpoch!=epoch || authorityGeneration!=auth || durableRevision!=proof ||
                edition!=originalEdition || position!=originalPosition) throw DefaultProgressRevokedException()
        },verified)
        return DefaultProgressConsumerCoordinator(makePort(session),mode)
    }
}
internal class ConsumerWire(var reading:DefaultProgressRead) :DefaultProgressTransport {
    var readingCount=0
    var writingCount=0
    var expected:DefaultProgressVersion?=null
    var written:ByteArray?=null
    var writeResult:DefaultProgressWrite=DefaultProgressWrite.Ack
    var waiting:suspend ()->Unit={}
    override suspend fun fetch(path:String):DefaultProgressRead {readingCount++;waiting();return reading}
    override suspend fun conditionalWrite(path:String,bytes:ByteArray,expected:DefaultProgressVersion):DefaultProgressWrite {
        writingCount++;this.expected=expected;written=bytes.copyOf();return writeResult
    }
}
internal fun found(progress:BookProgress)=DefaultProgressRead.Found(wireBytes(progress),"\"v1\"")

class DefaultProgressConsumerCoordinatorTest {
    private fun fixture(mode:DefaultProgressConsumerMode, remote:DefaultProgressRead, verified:Boolean=true):
        Triple<ConsumerFakeWorld,ConsumerWire,DefaultProgressConsumerCoordinator> {
        val w=ConsumerFakeWorld();val t=ConsumerWire(remote);return Triple(w,t,w.bind(t,mode,verified))
    }

    @Test fun plusOlderUpdatesAndRecordsOnlyActualAck()=runBlocking {
        val(w,t,c)=fixture(DefaultProgressConsumerMode.PLUS_FOREGROUND,found(testProgress(1,99)))
        assertEquals(DefaultProgressConsumerResult.UploadAcknowledgedAndRecorded,c.start(true))
        assertEquals(DefaultProgressVersion.Match("\"v1\""),t.expected)
        assertArrayEquals(wireBytes(testProgress()),t.written)
        assertEquals(1,t.writingCount)
        assertTrue(w.published.single() is DefaultProgressLocalPublication.Ack)
        assertEquals(DefaultProgressConsumerResult.StaleOrConsumed,c.start(true))
    }
    @Test fun typedAbsenceCreatesOnceButManualPullDoesNotUpload()=runBlocking {
        val(w,t,c)=fixture(DefaultProgressConsumerMode.PLUS_BACKGROUND,DefaultProgressRead.Absent)
        assertEquals(DefaultProgressConsumerResult.UploadAcknowledgedAndRecorded,c.start())
        assertEquals(DefaultProgressVersion.Absent,t.expected);assertEquals(1,w.published.size)
        val(w2,t2,c2)=fixture(DefaultProgressConsumerMode.MANUAL_PULL,DefaultProgressRead.Absent)
        assertEquals(DefaultProgressConsumerResult.NoRemoteProgress,c2.start(true))
        assertEquals(0,t2.writingCount);assertEquals(0,w2.publishCalls)
    }
    @Test fun allRemoteFailuresNeverWriteOrPublishInAnyMode()=runBlocking {
        for(mode in DefaultProgressConsumerMode.entries) for(reason in DefaultProgressFailure.entries) {
            val(w,t,c)=fixture(mode,DefaultProgressRead.Failure(reason))
            assertEquals(DefaultProgressConsumerResult.RemoteFailure(reason),c.start(true))
            assertEquals(0,t.writingCount);assertEquals(0,w.publishCalls)
        }
    }
    @Test fun equalIsSuccessWithoutWriteAndLexicographicChapterPrecedesPosition()=runBlocking {
        val(w,t,c)=fixture(DefaultProgressConsumerMode.PLUS_FOREGROUND,found(testProgress()))
        assertEquals(DefaultProgressConsumerResult.Equal,c.start(true));assertEquals(0,t.writingCount);assertEquals(0,w.publishCalls)
        assertTrue(comparePosition(testProgress(1,10000),testProgress(2,0))<0)
        assertTrue(comparePosition(testProgress(Int.MAX_VALUE,0),testProgress(0,Int.MAX_VALUE))>0)
    }
    @Test fun newerForegroundRequiresOneShotConfirmationAndBackgroundDoesNotApply()=runBlocking {
        val(w,t,c)=fixture(DefaultProgressConsumerMode.PLUS_FOREGROUND,found(testProgress(3,1)))
        val p=(c.start(true) as DefaultProgressConsumerResult.ConfirmationRequired).grant
        assertEquals(DefaultProgressConsumerCoordinator.Confirmation.Direction.CLOUD_AHEAD,p.direction)
        assertEquals(0,w.publishCalls);assertEquals(0,t.writingCount)
        assertEquals(DefaultProgressConsumerResult.DownloadApplied,c.confirm(p))
        val apply=w.published.single() as DefaultProgressLocalPublication.Apply
        assertEquals(DefaultProgressConsumerIntent.USER_CONFIRMED_REPLACE,apply.intent)
        assertEquals(testProgress(3,1),w.position)
        assertEquals(DefaultProgressConsumerResult.StaleOrConsumed,c.confirm(p))
        for(mode in listOf(DefaultProgressConsumerMode.PLUS_BACKGROUND,DefaultProgressConsumerMode.PERIODIC,DefaultProgressConsumerMode.EXIT_UPLOAD,DefaultProgressConsumerMode.READ_ALOUD_UPLOAD)) {
            val(w2,t2,c2)=fixture(mode,found(testProgress(3,1)))
            assertEquals(DefaultProgressConsumerResult.RemoteAhead(testProgress(3,1)),c2.start(true))
            assertEquals(0,w2.publishCalls);assertEquals(0,t2.writingCount)
        }
    }
    @Test fun manualPullAheadAutoAndOlderExplicitConfirmation()=runBlocking {
        val(w,t,c)=fixture(DefaultProgressConsumerMode.MANUAL_PULL,found(testProgress(3,2)))
        assertEquals(DefaultProgressConsumerResult.DownloadApplied,c.start(true))
        assertEquals(DefaultProgressConsumerIntent.AUTOMATIC_ADVANCE,(w.published.single() as DefaultProgressLocalPublication.Apply).intent)
        assertEquals(0,t.writingCount)
        val(w2,t2,c2)=fixture(DefaultProgressConsumerMode.MANUAL_PULL,found(testProgress(1,70)))
        val p=(c2.start(true) as DefaultProgressConsumerResult.ConfirmationRequired).grant
        assertEquals(DefaultProgressConsumerCoordinator.Confirmation.Direction.CLOUD_BEHIND,p.direction)
        assertEquals(0,w2.publishCalls)
        assertEquals(DefaultProgressConsumerResult.DownloadApplied,c2.confirm(p))
        assertEquals(testProgress(1,70),w2.position);assertEquals(0,t2.writingCount)
    }
    @Test fun explicitCoverCanConditionallyReplaceNewerButNeverWithoutCapability()=runBlocking {
        val(w,t,c)=fixture(DefaultProgressConsumerMode.MANUAL_COVER,found(testProgress(19,30)))
        assertEquals(DefaultProgressConsumerResult.UploadAcknowledgedAndRecorded,c.start())
        assertEquals(DefaultProgressVersion.Match("\"v1\""),t.expected);assertEquals(1,w.published.size)
        val(w2,t2,c2)=fixture(DefaultProgressConsumerMode.MANUAL_COVER,found(testProgress(19,30)),false)
        assertEquals(DefaultProgressConsumerResult.RemoteFailure(DefaultProgressFailure.UNSUPPORTED),c2.start())
        assertEquals(0,t2.writingCount);assertEquals(0,w2.publishCalls)
    }
    @Test fun remoteConflictAndAmbiguousTransportFailureNeverAck()=runBlocking {
        for(r in listOf(DefaultProgressWrite.Conflict,DefaultProgressWrite.Failure(DefaultProgressFailure.NETWORK))) {
            val(w,t,c)=fixture(DefaultProgressConsumerMode.PLUS_BACKGROUND,DefaultProgressRead.Absent)
            t.writeResult=r
            val result=c.start()
            if(r==DefaultProgressWrite.Conflict)assertEquals(DefaultProgressConsumerResult.RemoteConflict,result)
            else assertEquals(DefaultProgressConsumerResult.RemoteFailure(DefaultProgressFailure.NETWORK),result)
            assertEquals(1,t.writingCount);assertEquals(0,w.publishCalls)
            assertEquals(DefaultProgressConsumerResult.StaleOrConsumed,c.start())
        }
    }
    @Test fun cloudWriteAckButLocalRejectedIsNotWholeSuccess()=runBlocking {
        for(admission in DefaultProgressLocalAdmission.entries.filter{it!=DefaultProgressLocalAdmission.APPLIED}) {
            val(w,t,c)=fixture(DefaultProgressConsumerMode.PLUS_BACKGROUND,DefaultProgressRead.Absent)
            w.forcedAdmission=admission
            assertEquals(DefaultProgressConsumerResult.RemoteAcknowledgedLocalHeld(admission),c.start())
            assertEquals(1,t.writingCount);assertEquals(0,w.published.size)
        }
    }
    @Test fun remoteAckThenOwnerRevokedNoLocalPublication()=runBlocking {
        val(w,t,c)=fixture(DefaultProgressConsumerMode.PLUS_BACKGROUND,DefaultProgressRead.Absent)
        w.afterWrite={w.ownerEpoch++}
        assertEquals(DefaultProgressConsumerResult.RemoteAcknowledgedLocalHeld(DefaultProgressLocalAdmission.REVOKED),c.start())
        assertEquals(1,t.writingCount);assertEquals(0,w.publishCalls)
    }
    @Test fun sameUrlReopenAndPageAbaInvalidateOldGrant()=runBlocking {
        for(reopen in listOf(true,false)) {
            val(w,t,c)=fixture(DefaultProgressConsumerMode.PLUS_FOREGROUND,found(testProgress(3,1)))
            val g=(c.start(true) as DefaultProgressConsumerResult.ConfirmationRequired).grant
            if(reopen){w.ownerEpoch+=2}else{w.position=testProgress(2,6);w.durableRevision++;w.position=testProgress();w.durableRevision++}
            assertTrue(c.confirm(g) is DefaultProgressConsumerResult.GateRejected)
            assertEquals(0,w.publishCalls);assertEquals(0,t.writingCount)
            assertEquals(DefaultProgressConsumerResult.StaleOrConsumed,c.confirm(g))
        }
    }
    @Test fun sourceChangeAndAuthorityAbaBeforeConfirmationNoLocalApply()=runBlocking {
        for(source in listOf(true,false)) {
            val(w,t,c)=fixture(DefaultProgressConsumerMode.MANUAL_PULL,found(testProgress(1,1)))
            val g=(c.start(true) as DefaultProgressConsumerResult.ConfirmationRequired).grant
            if(source)w.edition=testIdentity.copy(origin="other-source") else w.authorityGeneration+=2
            assertTrue(c.confirm(g) is DefaultProgressConsumerResult.GateRejected)
            assertEquals(0,w.publishCalls);assertEquals(0,t.writingCount)
        }
    }
    @Test fun lateHeldResponseAfterOwnerSwitchCannotWriteOrApply()=runBlocking {
        val(w,t,c)=fixture(DefaultProgressConsumerMode.PLUS_FOREGROUND,DefaultProgressRead.Absent)
        val entered=CompletableDeferred<Unit>();val resume=CompletableDeferred<Unit>()
        t.waiting={entered.complete(Unit);resume.await()}
        val operation=async { c.start(true) }
        entered.await();w.ownerEpoch+=2;resume.complete(Unit)
        assertEquals(DefaultProgressConsumerResult.GateRejected(DefaultProgressConsumerGate.REVOKED),operation.await())
        assertEquals(0,t.writingCount);assertEquals(0,w.publishCalls)
    }
    @Test fun offlineAtEntryAndReadAloudOfflineAfterReadNoWrite()=runBlocking {
        val(w,t,c)=fixture(DefaultProgressConsumerMode.READ_ALOUD_UPLOAD,DefaultProgressRead.Absent)
        w.online=false
        assertEquals(DefaultProgressConsumerResult.GateRejected(DefaultProgressConsumerGate.OFFLINE),c.start())
        assertEquals(0,t.readingCount)
        val(w2,t2,c2)=fixture(DefaultProgressConsumerMode.READ_ALOUD_UPLOAD,DefaultProgressRead.Absent)
        w2.afterRead={w2.online=false}
        assertEquals(DefaultProgressConsumerResult.GateRejected(DefaultProgressConsumerGate.OFFLINE),c2.start())
        assertEquals(0,t2.writingCount);assertEquals(0,w2.publishCalls)
    }
    @Test fun foreignAndDismissedGrantNeverPublishes()=runBlocking {
        val(w,_,c)=fixture(DefaultProgressConsumerMode.PLUS_FOREGROUND,found(testProgress(3,1)))
        val(_,_,foreign)=fixture(DefaultProgressConsumerMode.PLUS_FOREGROUND,found(testProgress(3,1)))
        val g=(c.start(true) as DefaultProgressConsumerResult.ConfirmationRequired).grant
        val f=(foreign.start(true) as DefaultProgressConsumerResult.ConfirmationRequired).grant
        assertEquals(DefaultProgressConsumerResult.StaleOrConsumed,c.confirm(f))
        c.dismiss(g);assertEquals(DefaultProgressConsumerResult.StaleOrConsumed,c.confirm(g))
        assertEquals(0,w.publishCalls)
    }
    @Test fun actualSessionRejectsWrongIdentityAndUnprovenCoordinates()=runBlocking {
        val(w,t,c)=fixture(DefaultProgressConsumerMode.PLUS_BACKGROUND,found(testProgress(name="Wrong")))
        assertEquals(DefaultProgressConsumerResult.RemoteFailure(DefaultProgressFailure.INVALID),c.start())
        assertEquals(0,t.writingCount);assertEquals(0,w.publishCalls)
        val(w2,t2,c2)=fixture(DefaultProgressConsumerMode.PLUS_BACKGROUND,found(testProgress(1,0)))
        w2.comparisonProven=false
        assertEquals(DefaultProgressConsumerResult.GateRejected(DefaultProgressConsumerGate.PROOF_MISSING),c2.start())
        assertEquals(0,t2.writingCount);assertEquals(0,w2.publishCalls)
    }
    @Test fun actualRangeMustBeProvenBeforeUploadAndFinalApply()=runBlocking {
        val(w,t,c)=fixture(DefaultProgressConsumerMode.PLUS_BACKGROUND,DefaultProgressRead.Absent)
        w.localRangeProven=false
        assertEquals(DefaultProgressConsumerResult.GateRejected(DefaultProgressConsumerGate.PROOF_MISSING),c.start())
        assertEquals(0,t.writingCount)
        val(w2,t2,c2)=fixture(DefaultProgressConsumerMode.MANUAL_PULL,found(testProgress(3,1001)))
        assertEquals(DefaultProgressConsumerResult.LocalRejected(DefaultProgressLocalAdmission.INVALID),c2.start(true))
        assertEquals(0,t2.writingCount);assertEquals(0,w2.published.size)
        val(w3,_,c3)=fixture(DefaultProgressConsumerMode.MANUAL_PULL,found(testProgress(50,0)))
        assertEquals(DefaultProgressConsumerResult.GateRejected(DefaultProgressConsumerGate.PROOF_MISSING),c3.start(true))
        assertEquals(0,w3.publishCalls)
    }
    @Test fun absentAuthorityFenceAndRaceAtFinalPublicationNeverApply()=runBlocking {
        val(w,_,c)=fixture(DefaultProgressConsumerMode.MANUAL_PULL,found(testProgress(3,1)))
        w.publicationFenceAvailable=false
        assertEquals(DefaultProgressConsumerResult.LocalRejected(DefaultProgressLocalAdmission.UNSUPPORTED),c.start(true))
        assertEquals(0,w.published.size)
        val(w2,_,c2)=fixture(DefaultProgressConsumerMode.MANUAL_PULL,found(testProgress(3,1)))
        w2.beforePublish={w2.authorityGeneration++}
        assertEquals(DefaultProgressConsumerResult.LocalRejected(DefaultProgressLocalAdmission.REVOKED),c2.start(true))
        assertEquals(0,w2.published.size)
    }
    @Test fun initialPullPreservesReadOnlyOlderAbsentAndNewerBehaviour()=runBlocking {
        val(w,t,c)=fixture(DefaultProgressConsumerMode.INITIAL_PULL,found(testProgress(1,1)))
        assertEquals(DefaultProgressConsumerResult.LocalAhead,c.start())
        assertEquals(0,t.writingCount);assertEquals(0,w.publishCalls)
        val(w2,t2,c2)=fixture(DefaultProgressConsumerMode.INITIAL_PULL,DefaultProgressRead.Absent)
        assertEquals(DefaultProgressConsumerResult.NoRemoteProgress,c2.start())
        assertEquals(0,t2.writingCount);assertEquals(0,w2.publishCalls)
        val(w3,t3,c3)=fixture(DefaultProgressConsumerMode.INITIAL_PULL,found(testProgress(3,1)))
        assertEquals(DefaultProgressConsumerResult.DownloadApplied,c3.start())
        assertEquals(0,t3.writingCount);assertEquals(1,w3.published.size)
    }
    @Test fun explicitBidirectionalSyncPreservesOneShotPrompt()=runBlocking {
        val(w,t,c)=fixture(DefaultProgressConsumerMode.FOREGROUND_SYNC,found(testProgress(3,1)))
        val grant=(c.start(true) as DefaultProgressConsumerResult.ConfirmationRequired).grant
        assertEquals(DefaultProgressConsumerResult.DownloadApplied,c.confirm(grant))
        assertEquals(1,w.published.size);assertEquals(0,t.writingCount)
    }
    @Test fun nonCooperativeGateCancellationPreventsReadAndAckCancellationPreventsLocalPublish()=runBlocking {
        val(w,t,c)=fixture(DefaultProgressConsumerMode.PLUS_BACKGROUND,DefaultProgressRead.Absent)
        w.onGate={ currentCoroutineContext().cancel() }
        val first=async { c.start() }
        try { first.await();fail("expected cancellation") } catch(_:CancellationException){}
        assertEquals(0,t.readingCount);assertEquals(0,w.publishCalls)
        val(w2,t2,c2)=fixture(DefaultProgressConsumerMode.PLUS_BACKGROUND,DefaultProgressRead.Absent)
        w2.afterWrite={ currentCoroutineContext().cancel() }
        val second=async { c2.start() }
        try { second.await();fail("expected cancellation") } catch(_:CancellationException){}
        assertEquals(1,t2.writingCount);assertEquals(0,w2.publishCalls)
    }
    @Test fun cancellationPropagatesNoFallback()=runBlocking {
        val(w,t,c)=fixture(DefaultProgressConsumerMode.PLUS_BACKGROUND,DefaultProgressRead.Absent)
        t.waiting={throw CancellationException("fixture")}
        try{c.start();fail("swallowed cancellation")}catch(_:CancellationException){}
        assertEquals(0,t.writingCount);assertEquals(0,w.publishCalls)
    }
}
