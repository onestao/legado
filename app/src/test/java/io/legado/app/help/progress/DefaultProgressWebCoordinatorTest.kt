package io.legado.app.help.progress

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking

class DefaultProgressWebCoordinatorTest {
    private val receipt=object:DefaultProgressWebCommitReceipt{}
    private class FakePort(val receipt:DefaultProgressWebCommitReceipt):DefaultProgressWebPort {
        var localCalls=0;var cloudCalls=0
        var local:DefaultProgressWebLocalCommit=DefaultProgressWebLocalCommit.Applied(receipt)
        var cloud:DefaultProgressWebCloudResult=DefaultProgressWebCloudResult.NotRequested
        var synced:DefaultProgressWebLocalCommit.Applied?=null
        override suspend fun verifyAndCommit(command:DefaultProgressWebCommand.Exact):DefaultProgressWebLocalCommit{localCalls++;return local}
        override suspend fun syncCommitted(receipt:DefaultProgressWebLocalCommit.Applied):DefaultProgressWebCloudResult{cloudCalls++;synced=receipt;return cloud}
    }
    private fun command(progress:io.legado.app.data.entities.BookProgress=testProgress(),token:String="synthetic-proof")=
        DefaultProgressWebCommand.Exact(testIdentity,"chapter-A",progress,token)
    @Test fun legacyNameAuthorRequestNeverCommitsOrUploads()=runBlocking {
        val p=FakePort(receipt); val c=DefaultProgressWebCoordinator(p)
        assertEquals(DefaultProgressWebResult.LegacyProofRequired,c.save(DefaultProgressWebCommand.Legacy(testProgress())))
        assertEquals(0,p.localCalls);assertEquals(0,p.cloudCalls)
    }
    @Test fun invalidShapeAndIdentityDoNotPassToPort()=runBlocking {
        val p=FakePort(receipt);val c=DefaultProgressWebCoordinator(p)
        for(x in listOf(command(token=""),command(testProgress(name="Other")),command(testProgress(pos=-1)),
            command().copy(chapterUrl=""),command().copy(book=testIdentity.copy(bookUrl=""))))
            assertEquals(DefaultProgressWebResult.Invalid,c.save(x))
        assertEquals(0,p.localCalls);assertEquals(0,p.cloudCalls)
    }
    @Test fun realAdapterMustRejectUnverifiedOrStaleProofBeforeCloud()=runBlocking {
        for(r in DefaultProgressLocalAdmission.entries.filter{it!=DefaultProgressLocalAdmission.APPLIED}) {
            val p=FakePort(receipt);p.local=DefaultProgressWebLocalCommit.Rejected(r)
            assertEquals(DefaultProgressWebResult.LocalRejected(r),DefaultProgressWebCoordinator(p).save(command()))
            assertEquals(1,p.localCalls);assertEquals(0,p.cloudCalls)
        }
    }
    @Test fun localSuccessSeparateFromCloudAndReceiptNotGlobal()=runBlocking {
        val p=FakePort(receipt)
        val expected=DefaultProgressWebCloudResult.Attempted(DefaultProgressConsumerResult.RemoteConflict)
        p.cloud=expected
        assertEquals(DefaultProgressWebResult.LocalSaved(expected),DefaultProgressWebCoordinator(p).save(command()))
        assertSame(p.local,p.synced)
        assertEquals(1,p.localCalls);assertEquals(1,p.cloudCalls)
        val p2=FakePort(receipt)
        assertEquals(DefaultProgressWebResult.LocalSaved(DefaultProgressWebCloudResult.NotRequested),DefaultProgressWebCoordinator(p2).save(command()))
    }
}
