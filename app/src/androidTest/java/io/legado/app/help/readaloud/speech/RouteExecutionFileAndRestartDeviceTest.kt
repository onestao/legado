package io.legado.app.help.readaloud.speech

import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.BuildConfig
import io.legado.app.data.routeexecution.RouteExecutionAttempt
import io.legado.app.data.routeexecution.RouteExecutionDatabase
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Owned disposable DEBUG fixture only. Actual HTTP FILE loopback and real
 * Room persistence across separate host-launched instrumentation processes.
 * Synthetic PCM, opaque fixture IDs and units; no real user DB/provider/AI. */
@RunWith(AndroidJUnit4::class)
class RouteExecutionFileAndRestartDeviceTest {
    private val inst=InstrumentationRegistry.getInstrumentation()
    private val context:Context=inst.targetContext
    private val args get()=InstrumentationRegistry.getArguments()
    private val names=setOf("file-cache.json","file-failures.json","restart-prepare.json","restart-recover.json","restart-state.json")
    private val hex=Regex("[0-9a-f]{64}")
    private val ownerPattern=Regex("[0-9a-f]{48}")
    private val dbSuffixes=listOf("","-wal","-shm","-journal")
    private fun hash(bytes:ByteArray):String=MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun hash(value:String)=hash(value.toByteArray(Charsets.US_ASCII))

    private fun authority():RouteFixtureAuthority {
        val token=checkNotNull(args.getString("route_execution_owner"))
        val fingerprint=checkNotNull(args.getString("route_execution_fingerprint"))
        check(BuildConfig.DEBUG&&context.packageName=="io.legado.app.tts.test"&&
            fingerprint==Build.FINGERPRINT&&token.matches(ownerPattern))
        val root=context.dataDir.canonicalFile
        val marker=File(root,RouteExecutionRepository.OWNER_FILE)
        check(marker.canonicalFile==marker.absoluteFile&&marker.isFile&&marker.length()==48L&&
            marker.readText(Charsets.US_ASCII)==token)
        return RouteFixtureAuthority(token,fingerprint)
    }

    private fun ownedOffline(owner:RouteFixtureAuthority):String {
        check(authority()==owner)
        val boot=checkNotNull(args.getString("route_execution_boot"))
        check(boot.matches(Regex("[0-9a-f-]{36}")))
        val pipes=inst.uiAutomation.executeShellCommandRw("/system/bin/sh")
        val task=FutureTask(Callable {
            val script="set -eu\n"+
                "test \"\$(settings get global airplane_mode_on)\" = 1\n"+
                "test -z \"\$(ip -4 route show default)\"\n"+
                "test -z \"\$(ip -6 route show default)\"\n"+
                "test \"\$(getprop ro.kernel.qemu)\" = 1\n"+
                "test \"\$(getprop ro.build.version.sdk)\" = 36\n"+
                "test \"\$(am get-current-user)\" = 0\n"+
                "cat /proc/sys/kernel/random/boot_id\n"
            ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use{it.write(script.toByteArray(Charsets.US_ASCII))}
            ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use{
                val bytes=ByteArray(64);var n=0
                while(n<bytes.size){val c=it.read(bytes,n,bytes.size-n);if(c<0)break;if(c>0)n+=c}
                check(n<bytes.size)
                String(bytes,0,n,Charsets.US_ASCII)
            }
        })
        try{
            Thread(task,"route-fixture-identity").apply{isDaemon=true;start()}
            check(task.get(12,TimeUnit.SECONDS)==boot+"\n")
        }finally{
            task.cancel(true)
            pipes.forEach{runCatching{it.close()}}
        }
        check(authority()==owner)
        return boot
    }

    private fun exactChild(parent:File,name:String):File=
        File(parent,name).also{check(it.parentFile==parent&&it.canonicalFile==it.absoluteFile&&!Files.isSymbolicLink(it.toPath()))}
    private fun dbFiles():List<File>{
        val parent=exactChild(context.dataDir.canonicalFile,"databases")
        val name=RouteExecutionDatabase.DATABASE_NAME
        check(context.getDatabasePath(name).parentFile?.canonicalFile==parent&&name=="legado_route_execution.db")
        return dbSuffixes.map{exactChild(parent,name+it)}
    }
    private fun cacheRoot()=exactChild(context.cacheDir.canonicalFile,RouteFixtureHttpFileProducer.CACHE_DIRECTORY)
    private fun outputRoot():File{
        val root=exactChild(context.filesDir.canonicalFile,"route-execution-fixture-results")
        check(root.isDirectory||(!root.exists()&&root.mkdir()))
        val files=checkNotNull(root.listFiles())
        check(files.all{it.name in names&&it.canonicalFile==it.absoluteFile&&it.isFile})
        return root
    }
    private fun fresh(){
        check(dbFiles().none{it.exists()})
        check(!cacheRoot().exists())
        check(!exactChild(context.filesDir.canonicalFile,"route-execution-fixture-results").let{
            File(it,"restart-state.json").exists()
        })
    }
    private fun cleanup(owner:RouteFixtureAuthority){
        ownedOffline(owner)
        dbFiles().forEach{f->if(f.exists()){check(f.isFile);check(f.delete())}}
        check(dbFiles().none{it.exists()})
        val cache=cacheRoot()
        if(cache.exists()){
            check(cache.isDirectory)
            checkNotNull(cache.listFiles()).forEach{
                check(it.isFile&&it.canonicalFile==it.absoluteFile&&
                    (it.name.matches(Regex("[0-9a-f]{64}\\.wav"))||it.name.matches(Regex("\\.speak-[0-9]+\\.part"))))
                check(it.delete())
            }
            check(cache.delete())
        }
        check(!cacheRoot().exists())
        check(authority()==owner)
    }
    private fun writeReceipt(owner:RouteFixtureAuthority,name:String,value:JSONObject):File{
        val boot=ownedOffline(owner)
        check(name in names)
        val file=exactChild(outputRoot(),name)
        check(!file.exists()&&file.createNewFile())
        value.put("ownerDigest",hash(owner.ownerToken)).put("bootId",boot)
            .put("pid",Process.myPid()).put("elapsedMs",SystemClock.elapsedRealtime())
        val bytes=value.toString().toByteArray(Charsets.UTF_8)
        check(bytes.size in 1..16384)
        file.outputStream().use{it.write(bytes);it.flush();it.fd.sync()}
        check(file.canonicalFile==file.absoluteFile&&file.length()==bytes.size.toLong())
        return file
    }

    private fun id(owner:RouteFixtureAuthority,label:String)=hash("route-fixture-v3:"+owner.ownerToken+":"+label)
    private fun route(owner:RouteFixtureAuthority)=id(owner,"route")
    private fun bucket(owner:RouteFixtureAuthority)=id(owner,"bucket")
    private fun terms(owner:RouteFixtureAuthority,units:Long)=RouteFixtureTerms(1L,
        listOf(RouteFixtureRoute(route(owner),bucket(owner),1L,1L)),
        listOf(RouteFixtureBucket(bucket(owner),1L,units)))
    private fun spec(owner:RouteFixtureAuthority,name:String,rev:Long=0L,units:Long=1L,family:String=name)=
        RouteDispatchSpec(id(owner,"family-"+family),1L,id(owner,"physical-"+name),id(owner,"request-"+name),
            route(owner),1L,1L,bucket(owner),1L,rev,units,false)
    private fun receipt(owner:RouteFixtureAuthority,row:RouteExecutionAttempt,used:Long)=
        RouteFixtureReceipt(id(owner,"receipt-"+row.physicalId),row.physicalId,row.requestId,row.routeKey,row.bucketKey,
            row.configRevision,row.termsRevision,used,RouteReceiptKind.VERIFIED_USAGE)
    private fun wav():ByteArray {
        val count=96
        return ByteBuffer.allocate(44+count*2).order(ByteOrder.LITTLE_ENDIAN).apply{
            put("RIFF".toByteArray(Charsets.US_ASCII));putInt(36+count*2)
            put("WAVEfmt ".toByteArray(Charsets.US_ASCII));putInt(16);putShort(1);putShort(1)
            putInt(8000);putInt(16000);putShort(2);putShort(16)
            put("data".toByteArray(Charsets.US_ASCII));putInt(count*2)
            repeat(count){putShort(((it%11)-5).toShort())}
        }.array()
    }
    private enum class Wire { VALID, MALFORMED, TRUNCATED, REDIRECT }
    private class Loopback(private val mode:Wire,private val body:ByteArray):AutoCloseable{
        private val server=ServerSocket(0,4,InetAddress.getByName("127.0.0.1")).apply{soTimeout=200}
        val port:Int get()=server.localPort
        private val stop=AtomicBoolean(false)
        private val error=AtomicReference<Throwable?>()
        val requests=AtomicInteger(0)
        private val thread=Thread({
            try{
                while(!stop.get()){
                    val socket=try{server.accept()}catch(_:SocketTimeoutException){continue}
                    socket.use{s->
                        s.soTimeout=3000
                        val reader=s.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val line=checkNotNull(reader.readLine())
                        requests.incrementAndGet()
                        check(line=="GET /v3-fixture/audio HTTP/1.1")
                        var finished=false
                        repeat(32){
                            if(!finished){
                                val h=checkNotNull(reader.readLine());check(h.length<=2048)
                                if(h.isEmpty())finished=true
                                else{
                                    val key=h.substringBefore(':').lowercase()
                                    check(key !in setOf("authorization","proxy-authorization","cookie","transfer-encoding"))
                                    if(key=="content-length")check(h.substringAfter(':').trim()=="0")
                                }
                            }
                        }
                        check(finished)
                        val out=s.getOutputStream()
                        if(mode==Wire.REDIRECT){
                            out.write(("HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:"+port+
                                "/v3-fixture/redirect\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                        }else{
                            out.write(("HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nContent-Length: "+body.size+
                                "\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                            val bytes=if(mode==Wire.TRUNCATED)body.copyOf(body.size/2)else body
                            out.write(bytes)
                        }
                        out.flush()
                    }
                }
            }catch(t:Throwable){if(!stop.get())error.set(t)}
        },"route-owned-loopback").apply{isDaemon=true;start()}
        fun assertOne(){
            SystemClock.sleep(250)
            check(error.get()==null){"Synthetic wire contract failed"}
            assertEquals(1,requests.get())
        }
        override fun close(){
            stop.set(true);server.close();thread.join(4000)
            check(!thread.isAlive)
            check(error.get()==null){"Synthetic wire contract failed"}
        }
    }

    @Test fun actualFileCacheHitWritesOneGetAndSettlesOnce()=runBlocking(Dispatchers.IO){
        val owner=authority();ownedOffline(owner);fresh()
        val db=RouteExecutionRepository.openFixture(context,owner)
        var evidence:JSONObject?=null
        try{
            assertTrue(db.seedFixture(terms(owner,8L)))
            val bytes=wav();val sha=hash(bytes);val s=spec(owner,"cache")
            val receiptId=id(owner,"cache-receipt")
            Loopback(Wire.VALID,bytes).use{wire->
                val first=RouteFixtureHttpFileProducer.write(context,owner,db,s,receiptId,wire.port,bytes.size,sha)
                assertEquals(RouteFixtureHttpFileStatus.SETTLED,first.status)
                assertEquals(bytes.size,first.bytes);assertEquals(sha,first.sha256)
                val settled=db.snapshot()
                assertEquals(7L,settled.buckets.single().remainingUnits)
                assertEquals(2L,settled.buckets.single().balanceRevision)
                assertEquals("VERIFIED_TERMINAL",settled.attempts.single().state)
                assertEquals(1,settled.receipts.size)
                val cached=checkNotNull(cacheRoot().listFiles()).single()
                check(cached.name.matches(Regex("[0-9a-f]{64}\\.wav"))&&cached.canonicalFile==cached.absoluteFile)
                assertEquals(bytes.size.toLong(),cached.length())
                assertArrayEquals(bytes,cached.readBytes())
                val hit=RouteFixtureHttpFileProducer.write(context,owner,db,s,receiptId,wire.port,bytes.size,sha)
                assertEquals(RouteFixtureHttpFileStatus.CACHE_HIT,hit.status)
                assertEquals(bytes.size,hit.bytes);assertEquals(sha,hit.sha256)
                assertEquals(settled,db.snapshot())
                wire.assertOne()
                evidence=JSONObject().put("case","fileCache").put("getCount",wire.requests.get())
                    .put("firstStatus",first.status.name).put("hitStatus",hit.status.name)
                    .put("sha256",sha).put("bytes",bytes.size).put("exactCachedBytes",true)
                    .put("initialUnits",8).put("remainingUnits",7).put("balanceRevision",2)
                    .put("attempts",1).put("receipts",1).put("ledgerUnchangedOnHit",true)
            }
        }finally{db.close();cleanup(owner)}
        writeReceipt(owner,"file-cache.json",checkNotNull(evidence).put("cleanup",true))
        Unit
    }

    @Test fun actualMalformedTruncatedRedirectRetainHoldsAndNeverResend()=runBlocking(Dispatchers.IO){
        val owner=authority();ownedOffline(owner);fresh()
        val db=RouteExecutionRepository.openFixture(context,owner)
        val cases=JSONArray()
        try{
            assertTrue(db.seedFixture(terms(owner,8L)))
            for((index,mode) in listOf(Wire.MALFORMED,Wire.TRUNCATED,Wire.REDIRECT).withIndex()){
                val bytes=wav().also{if(mode==Wire.MALFORMED)it[0]='X'.code.toByte()}
                val sha=hash(bytes);val name=mode.name.lowercase()
                val before=db.snapshot()
                val s=spec(owner,name,before.buckets.single().balanceRevision)
                val receiptId=id(owner,name+"-receipt")
                Loopback(mode,bytes).use{wire->
                    var rejected=false
                    try{RouteFixtureHttpFileProducer.write(context,owner,db,s,receiptId,wire.port,bytes.size,sha)}
                    catch(x:CancellationException){throw x}
                    catch(_:Exception){rejected=true}
                    assertTrue("Invalid synthetic response must not settle",rejected)
                    val held=db.snapshot()
                    assertEquals((7-index).toLong(),held.buckets.single().remainingUnits)
                    assertEquals((index+1).toLong(),held.buckets.single().balanceRevision)
                    assertEquals("PENDING_RECONCILIATION",held.attempts.single{it.physicalId==s.physicalId}.state)
                    assertEquals(0,held.receipts.size)
                    assertEquals(index+1,held.attempts.size)
                    val same=RouteFixtureHttpFileProducer.write(context,owner,db,s,receiptId,wire.port,bytes.size,sha)
                    assertEquals(RouteFixtureHttpFileStatus.RESERVE_EXISTING,same.status)
                    val fresh=spec(owner,name+"-new",held.buckets.single().balanceRevision,family=name)
                    val denied=RouteFixtureHttpFileProducer.write(context,owner,db,fresh,id(owner,name+"-fresh-receipt"),wire.port,bytes.size,sha)
                    assertEquals(RouteFixtureHttpFileStatus.RESERVE_DENIED,denied.status)
                    assertTrue(db.abortBeforeSend(s.physicalId) is RouteDispatchResult.Denied)
                    assertEquals(held,db.snapshot())
                    check(!cacheRoot().exists()||checkNotNull(cacheRoot().listFiles()).isEmpty())
                    wire.assertOne()
                    cases.put(JSONObject().put("kind",mode.name).put("getCount",wire.requests.get())
                        .put("rejected",true).put("state","PENDING_RECONCILIATION")
                        .put("sameStatus",same.status.name).put("freshStatus",denied.status.name)
                        .put("unitsBefore",8-index).put("unitsAfter",7-index).put("balanceRevision",index+1)
                        .put("noReceipt",true).put("noCache",true).put("noRepeat",true))
                }
            }
        }finally{db.close();cleanup(owner)}
        writeReceipt(owner,"file-failures.json",JSONObject().put("case","fileFailures").put("cases",cases).put("cleanup",true))
        Unit
    }

    /** This is the crash-window seam: durable MAY_HAVE_SENT committed before
     * a possible wire request. No request is made here and no real billing is
     * simulated. The host must really stop the process and invoke RECOVER. */
    @Test fun actualPreparePersistedUnknownHoldAndTerminalReceipt()=runBlocking(Dispatchers.IO){
        val owner=authority();ownedOffline(owner);fresh()
        check(!File(outputRoot(),"restart-prepare.json").exists())
        val db=RouteExecutionRepository.openFixture(context,owner)
        val unknown=spec(owner,"restart-unknown",units=2)
        val terminal=spec(owner,"restart-terminal",rev=1L)
        try{
            assertTrue(db.seedFixture(terms(owner,8L)))
            val a=db.reserve(unknown) as RouteReserveResult.Granted
            assertTrue((db.markMayHaveSent(a.permit) as RouteDispatchResult.Changed).dispatchAuthorized)
            val b=db.reserve(terminal) as RouteReserveResult.Granted
            assertTrue((db.markMayHaveSent(b.permit) as RouteDispatchResult.Changed).dispatchAuthorized)
            val proof=receipt(owner,b.record,1L)
            assertTrue(db.settle(proof) is RouteDispatchResult.Changed)
            val durable=db.snapshot()
            assertEquals(5L,durable.buckets.single().remainingUnits)
            assertEquals(3L,durable.buckets.single().balanceRevision)
            assertEquals("MAY_HAVE_SENT",durable.attempts.single{it.physicalId==unknown.physicalId}.state)
            assertEquals("VERIFIED_TERMINAL",durable.attempts.single{it.physicalId==terminal.physicalId}.state)
            assertEquals(1,durable.receipts.size)
            val marker=writeReceipt(owner,"restart-state.json",JSONObject()
                .put("case","restartState").put("unknownPhysical",unknown.physicalId)
                .put("unknownRequest",unknown.requestId).put("terminalPhysical",terminal.physicalId)
                .put("terminalRequest",terminal.requestId).put("terminalReceipt",proof.receiptId)
                .put("remainingUnits",5).put("balanceRevision",3))
            writeReceipt(owner,"restart-prepare.json",JSONObject().put("case","restartPrepare")
                .put("markerSha256",hash(marker.readBytes())).put("unknownState","MAY_HAVE_SENT")
                .put("terminalState","VERIFIED_TERMINAL").put("remainingUnits",5)
                .put("balanceRevision",3).put("attempts",2).put("receipts",1)
                .put("durableHoldCommitted",true).put("wireRequests",0))
        }finally{db.close()}
        // Deliberately preserve only this owned database and opaque marker.
        check(dbFiles().first().isFile&&authority()==owner)
        Unit
    }

    @Test fun actualRecoverInNewProcessRetainsHoldAndIdempotentReceipt()=runBlocking(Dispatchers.IO){
        val owner=authority();val boot=ownedOffline(owner)
        val marker=exactChild(outputRoot(),"restart-state.json")
        check(marker.isFile&&marker.length() in 1..16384&&dbFiles().first().isFile)
        val markerBytes=marker.readBytes();val persisted=JSONObject(String(markerBytes,Charsets.UTF_8))
        val keys=setOf("case","unknownPhysical","unknownRequest","terminalPhysical","terminalRequest",
            "terminalReceipt","remainingUnits","balanceRevision","ownerDigest","bootId","pid","elapsedMs")
        check(persisted.keys().asSequence().toSet()==keys)
        check(persisted.getString("case")=="restartState"&&persisted.getString("ownerDigest")==hash(owner.ownerToken)&&
            persisted.getString("bootId")==boot&&persisted.getInt("pid")>0&&persisted.getInt("pid")!=Process.myPid()&&
            persisted.getLong("elapsedMs")<=SystemClock.elapsedRealtime())
        for(k in listOf("unknownPhysical","unknownRequest","terminalPhysical","terminalRequest","terminalReceipt"))
            check(persisted.getString(k).matches(hex))
        val unknown=spec(owner,"restart-unknown",units=2)
        val terminal=spec(owner,"restart-terminal",rev=1L)
        check(persisted.getString("unknownPhysical")==unknown.physicalId&&persisted.getString("unknownRequest")==unknown.requestId&&
            persisted.getString("terminalPhysical")==terminal.physicalId&&persisted.getString("terminalRequest")==terminal.requestId)
        val db=RouteExecutionRepository.openFixture(context,owner)
        var evidence:JSONObject?=null
        try{
            val before=db.snapshot()
            assertEquals(persisted.getLong("remainingUnits"),before.buckets.single().remainingUnits)
            assertEquals(persisted.getLong("balanceRevision"),before.buckets.single().balanceRevision)
            assertEquals(5L,before.buckets.single().remainingUnits);assertEquals(3L,before.buckets.single().balanceRevision)
            assertEquals(2,before.attempts.size);assertEquals(1,before.receipts.size)
            val a=before.attempts.single{it.physicalId==unknown.physicalId}
            val b=before.attempts.single{it.physicalId==terminal.physicalId}
            assertEquals("MAY_HAVE_SENT",a.state);assertEquals("VERIFIED_TERMINAL",b.state)
            assertEquals(persisted.getInt("pid"),a.preparedProcessId)
            assertEquals(persisted.getInt("pid"),a.sentProcessId)
            assertFalse(db.seedFixture(terms(owner,100L)))
            assertTrue(db.reserve(unknown) is RouteReserveResult.Existing)
            val new=spec(owner,"restart-new",rev=3L,units=2,family="restart-unknown")
            assertTrue(db.reserve(new) is RouteReserveResult.Denied)
            assertTrue(db.abortBeforeSend(a.physicalId) is RouteDispatchResult.Denied)
            val oldReceipt=receipt(owner,b,1L)
            assertEquals(persisted.getString("terminalReceipt"),oldReceipt.receiptId)
            assertTrue(db.settle(oldReceipt) is RouteDispatchResult.Existing)
            assertTrue(db.settle(oldReceipt.copy(actualUnits=0L)) is RouteDispatchResult.Denied)
            assertEquals(before,db.snapshot())
            assertTrue(db.markUncertain(a.physicalId) is RouteDispatchResult.Changed)
            assertEquals("PENDING_RECONCILIATION",db.snapshot().attempts.single{it.physicalId==a.physicalId}.state)
            assertEquals(5L,db.snapshot().buckets.single().remainingUnits)
            val exact=receipt(owner,a,1L)
            assertTrue(db.settle(exact) is RouteDispatchResult.Changed)
            val after=db.snapshot()
            assertEquals(6L,after.buckets.single().remainingUnits)
            assertEquals(4L,after.buckets.single().balanceRevision)
            assertEquals(2,after.receipts.size)
            assertEquals("VERIFIED_TERMINAL",after.attempts.single{it.physicalId==a.physicalId}.state)
            assertTrue(db.settle(exact) is RouteDispatchResult.Existing)
            assertTrue(db.settle(exact.copy(actualUnits=2L)) is RouteDispatchResult.Denied)
            assertEquals(after,db.snapshot())
            evidence=JSONObject().put("case","restartRecover").put("preparePid",persisted.getInt("pid"))
                .put("markerSha256",hash(markerBytes)).put("unknownRetained",true)
                .put("freshDenied",true).put("unsentAbortDenied",true)
                .put("priorReceiptIdempotent",true).put("exactReceiptIdempotent",true)
                .put("unitsBefore",5).put("unitsAfter",6).put("balanceBefore",3).put("balanceAfter",4)
                .put("attempts",2).put("receipts",2).put("wireRequests",0)
        }finally{db.close();cleanup(owner)}
        check(authority()==owner&&marker.canonicalFile==marker.absoluteFile&&marker.readBytes().contentEquals(markerBytes))
        check(marker.delete()&&!marker.exists())
        writeReceipt(owner,"restart-recover.json",checkNotNull(evidence).put("cleanup",true))
        Unit
    }
}
