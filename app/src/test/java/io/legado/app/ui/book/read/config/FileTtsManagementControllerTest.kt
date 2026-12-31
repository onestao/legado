package io.legado.app.ui.book.read.config

import io.legado.app.help.readaloud.plugin.file.*
import io.legado.app.help.readaloud.plugin.file.android.FileTtsManualImportSession
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class FileTtsManagementControllerTest {
    private val id = FilePluginId(FilePluginSource.IMPORTED,"fixture")
    private val engine = FileEngineId(id,"voice")
    private val origin = FileTtsOrigin("https","example.invalid",443)
    private val grant = FileTtsSecurityGrant.fromPersisted(setOf(origin),origin,setOf("key"),mapOf("key" to setOf("Authorization")))
    private fun receipt(reauth:Boolean=false, canApply:Boolean=true, token:String="fixture-token", expiry:Long=1000L) =
        FileTtsManualImportSession(token,"fixture.json",FileTtsPreflightReport(
            token,if(reauth) FileTtsPreflightKind.REAUTH_REQUIRED else FileTtsPreflightKind.FIRST_INSTALL,
            FilePluginSource.IMPORTED,id,engine,PackageContainerKind.SINGLE_JSON,"fixture.json","1",
            "a".repeat(64),"b".repeat(64),0,null,null,grant,emptySet(),emptySet(),emptySet(),emptySet(),emptySet(),emptySet(),false,reauth,canApply
        ),0,expiry)
    private fun record(revision:Long=0L, version:String="1", previous:String?=null) = FileTtsPluginRecordState(
        id,engine,FileTtsPluginRecordStatus.ACTIVE,null,PackageContainerKind.SINGLE_JSON,version,"b".repeat(64),"a".repeat(64),
        1,revision,previous!=null,previous,previous?.let { "c".repeat(64) },grant,setOf("retired"),emptySet(),emptyList(),"fixture-auth",false,false
    )
    private inner class Fake : FileTtsManagementPort {
        var rows = listOf(FileTtsManagementRow(record(),setOf("speed","name")))
        var next = receipt()
        var gate: CompletableDeferred<Unit>? = null
        var mutationGate: CompletableDeferred<Unit>? = null
        var failBegin = false
        var activate: FileTtsManagementRow? = null
        var rollbackTo: FileTtsManagementRow? = null
        var lastExpectation: FileTtsSecretWriteExpectation? = null
        var listCalls = 0
        var expected: FilePluginId? = null
        var begins = 0
        val cancels = mutableListOf<String>()
        val confirmations = mutableListOf<Boolean>()
        var mutationCalls = 0
        var ownerSeen: FileTtsManagementOwner? = null
        var submittedKeys = emptySet<String>()
        override suspend fun list(owner:FileTtsManagementOwner):List<FileTtsManagementRow> { assertTrue(owner.active);listCalls++;return rows }
        override suspend fun begin(owner:FileTtsManagementOwner,uri:String,expectedPluginId:FilePluginId?):FileTtsManualImportSession {
            begins++;expected=expectedPluginId;ownerSeen=owner;gate?.await();if(failBegin) error("synthetic rejected package");return next
        }
        override suspend fun confirm(owner:FileTtsManagementOwner,token:String,reauthorized:Boolean):FileTtsPluginRecordState {
            assertTrue(owner.active);confirmations+=reauthorized;activate?.let { rows=listOf(it) };return rows.first().record
        }
        override suspend fun cancel(owner:FileTtsManagementOwner,token:String) { cancels+=token }
        override suspend fun mutate(owner:FileTtsManagementOwner,expected:FileTtsPluginRecordState,operation:FileTtsManagementOperation,values:Map<String,String>) {
            assertTrue(owner.active);assertSame(rows.first().record,expected);mutationCalls++;submittedKeys=values.keys.toSet()
            if(operation==FileTtsManagementOperation.REPLACE_SECRETS) lastExpectation=expected.toSecretWriteExpectation()
            mutationGate?.await()
            if(operation==FileTtsManagementOperation.ROLLBACK) rollbackTo?.let { rows=listOf(it) }
        }
    }
    private fun controller(port:Fake,scope:CoroutineScope,clock:()->Long={10L}) =
        FileTtsManagementController(port,scope,Dispatchers.Unconfined,Dispatchers.Unconfined,clock)
    private fun select(c:FileTtsManagementController,expected:FilePluginId?=null) {
        c.choose(expected);val attempt=c.pickerAttempt!!;c.launchPicker(attempt) {};c.selected(attempt,"content://fixture/synthetic")
    }
    @Test fun updateIdAndExactConfirmationRequireExplicitReauthorization()=runBlocking {
        val f=Fake();f.next=receipt(true);val c=controller(f,this)
        select(c,id);assertEquals(id,f.expected);assertSame(f.next,c.pending)
        c.confirm(f.next,false);assertTrue(f.confirmations.isEmpty());assertSame(f.next,c.pending)
        c.confirm(f.next,true);assertEquals(listOf(true),f.confirmations);assertNull(c.pending)
        c.confirm(f.next,true);assertEquals(1,f.confirmations.size)
    }
    @Test fun closeDuringBeginCancelsOnlyLateReceiptAndDeniesReplay()=runBlocking {
        val f=Fake();f.gate=CompletableDeferred();val c=controller(f,this)
        select(c);assertEquals(1,f.begins);c.close();assertFalse(f.ownerSeen!!.active)
        f.gate!!.complete(Unit);yield()
        assertEquals(listOf(f.next.token),f.cancels);assertNull(c.pending)
        c.selected("old-attempt","content://fixture/replay");assertEquals(1,f.begins);assertTrue(f.confirmations.isEmpty())
    }
    @Test fun wrongIdAndExpiryNeverConfirm()=runBlocking {
        val f=Fake();val c=controller(f,this)
        select(c,FilePluginId(FilePluginSource.IMPORTED,"other"));assertNull(c.pending);assertEquals(listOf(f.next.token),f.cancels)
        f.next=receipt(expiry=1);select(c);c.confirm(f.next,false)
        assertNull(c.pending);assertEquals(2,f.cancels.size);assertTrue(f.confirmations.isEmpty())
    }
    @Test fun touchedConfigAndWholeSecretAndStaleRecordAreDistinct()=runBlocking {
        val f=Fake();val c=controller(f,this);c.refresh()
        val initial=c.records.first().record
        c.mutate(initial,FileTtsManagementOperation.REPLACE_CONFIG,mapOf("speed" to ""))
        assertEquals(setOf("speed"),f.submittedKeys);assertEquals(1,f.mutationCalls)
        c.mutate(initial,FileTtsManagementOperation.REPLACE_SECRETS,emptyMap())
        assertEquals(1,f.mutationCalls)
        c.mutate(initial,FileTtsManagementOperation.REPLACE_SECRETS,mapOf("key" to "synthetic"))
        assertEquals(2,f.mutationCalls)
        assertEquals(initial.toSecretWriteExpectation(),f.lastExpectation)
        f.rows=listOf(FileTtsManagementRow(record(1L),setOf("speed")))
        c.refresh();c.mutate(initial,FileTtsManagementOperation.DELETE)
        assertEquals(2,f.mutationCalls)
    }
    @Test fun explicitCancelConsumesOnlyItsTokenAndNoConfirm()=runBlocking {
        val f=Fake();val c=controller(f,this);select(c)
        c.cancel(f.next);assertNull(c.pending);assertEquals(listOf(f.next.token),f.cancels)
        c.confirm(f.next,true);assertTrue(f.confirmations.isEmpty())
    }
    @Test fun fakeInstallUpdateBadPackageRollbackKeepsPublishedList()=runBlocking {
        val f=Fake();f.rows=emptyList()
        val c=controller(f,this);c.refresh();assertTrue(c.records.isEmpty())
        f.activate=FileTtsManagementRow(record(version="A"),setOf("speed"))
        select(c);c.confirm(f.next,false);assertEquals("A",c.records.single().record.version)
        f.next=receipt(true,token="B-token");f.activate=FileTtsManagementRow(record(1,"B","A"),setOf("speed"))
        select(c,id);c.confirm(f.next,true);assertEquals("B",c.records.single().record.version)
        f.failBegin=true;select(c,id);assertEquals("B",c.records.single().record.version)
        assertNull(c.pending);assertEquals(2,f.confirmations.size)
        f.rollbackTo=FileTtsManagementRow(record(2,"A"),setOf("speed"))
        c.mutate(c.records.single().record,FileTtsManagementOperation.ROLLBACK)
        assertEquals("A",c.records.single().record.version)
    }
    @Test fun closeBeforeQueuedCommitCancelsWithoutWriting()=runBlocking {
        val queue=java.util.ArrayDeque<Runnable>()
        val dispatcher=object:CoroutineDispatcher(){
            override fun dispatch(context:kotlin.coroutines.CoroutineContext,block:Runnable){queue.add(block)}
        }
        val f=Fake();val c=FileTtsManagementController(f,this,dispatcher,Dispatchers.Unconfined,{10L})
        select(c);while(queue.isNotEmpty())queue.removeFirst().run();yield()
        assertSame(f.next,c.pending);c.confirm(f.next,false);c.close()
        while(queue.isNotEmpty())queue.removeFirst().run();yield()
        assertTrue(f.confirmations.isEmpty());assertEquals(listOf(f.next.token),f.cancels)
    }
    @Test fun closedLateMutationCannotReloadOrReviveUiAndMetadataIsFrozen()=runBlocking {
        val f=Fake();val original=mutableSetOf("speed","key","retired")
        f.rows=listOf(FileTtsManagementRow(record(),original))
        val c=controller(f,this);c.refresh();original.add("added")
        assertEquals(setOf("speed"),c.records.single().configKeys)
        val old=c.records.single().record;f.mutationGate=CompletableDeferred()
        c.mutate(old,FileTtsManagementOperation.DELETE)
        assertEquals(1,f.mutationCalls);val reads=f.listCalls
        c.close();f.rows=emptyList();f.mutationGate!!.complete(Unit);yield()
        assertEquals(reads,f.listCalls);assertSame(old,c.records.single().record)
        assertNotEquals("操作完成",c.status)
    }
    @Test fun stalePickerAttemptCannotResolveNewSelection()=runBlocking {
        val f=Fake();val c=controller(f,this)
        c.choose(null);val a=c.pickerAttempt!!;c.launchPicker(a) {};c.selected(a,null)
        c.choose(id);val b=c.pickerAttempt!!;assertNotEquals(a,b)
        var launches=0;c.launchPicker(b){launches++};c.launchPicker(b){launches++}
        c.selected(a,"content://fixture/replay")
        assertEquals(1,launches);assertEquals(0,f.begins);assertEquals(b,c.pickerAttempt)
        c.selected(b,"content://fixture/fresh");assertEquals(1,f.begins);assertEquals(id,f.expected)
        c.cancel(f.next)
    }
}
