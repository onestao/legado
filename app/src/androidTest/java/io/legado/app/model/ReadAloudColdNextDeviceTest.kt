package io.legado.app.model

import android.app.KeyguardManager
import android.content.Intent
import android.media.AudioManager
import android.media.AudioAttributes
import android.annotation.SuppressLint
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.constant.AppLog
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.AiReadAloudRoleCache
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.ai.AiReadAloudRoleService
import io.legado.app.help.ai.AiTaskKeepAlive
import io.legado.app.data.entities.AiReadAloudUsageRecord
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.characterBookKey
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.TextReadEnginePolicy
import io.legado.app.help.readaloud.ReadAloudPlaybackState
import io.legado.app.help.readaloud.role.ReadAloudRolePreprocessor
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.model.localBook.LocalBook
import io.legado.app.service.AudioPlayService
import io.legado.app.service.BaseReadAloudService
import io.legado.app.service.HttpReadAloudService
import io.legado.app.service.ReadAloudLockAccess
import io.legado.app.service.ReadAloudWakeLockController
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.book.read.page.entities.TextChapter
import io.legado.app.ui.book.read.page.entities.buildReadAloudCues
import io.legado.app.ui.main.ai.AiModelConfig
import io.legado.app.ui.main.ai.AI_API_MODE_CHAT_COMPLETIONS
import io.legado.app.ui.main.ai.AiProviderConfig
import io.legado.app.utils.FileDoc
import io.legado.app.utils.GSON
import io.legado.app.utils.defaultSharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.math.PI
import kotlin.math.sin

/** Dedicated diagnostic only: real local TXT reader, HttpReadAloudService,
 * file synthesis, Media3 output and ordinary screen-off. No native TTS claim,
 * forced idle/Doze, user book, or paid provider. Synthetic AI role responses only. */
@RunWith(AndroidJUnit4::class)
@SuppressLint("UnsafeOptInUsageError")
class ReadAloudColdNextDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val power get() = checkNotNull(ctx.getSystemService(PowerManager::class.java))
    private val audio get() = checkNotNull(ctx.getSystemService(AudioManager::class.java))
    private val keyguard get() = checkNotNull(ctx.getSystemService(KeyguardManager::class.java))
    private val out get() = File(ctx.filesDir,"visual-device-instrumentation/readaloud-cold-next")

    private fun <T> bounded(label:String,block:()->T):T {
        val task=FutureTask(Callable{block()})
        Thread(task,"tts-fixture-"+label).apply{isDaemon=true;start()}
        try{return task.get(12,TimeUnit.SECONDS)}
        catch(f:ExecutionException){throw(f.cause?:f)}
        catch(_:TimeoutException){task.cancel(true);throw AssertionError("Fixture deadline: "+label)}
    }
    private fun <T> main(label:String,block:()->T):T {
        val task=FutureTask(Callable{block()});check(mainHandler.post(task))
        try{return task.get(6,TimeUnit.SECONDS)}
        catch(f:ExecutionException){throw(f.cause?:f)}
        catch(_:TimeoutException){task.cancel(true);throw AssertionError("Main deadline: "+label)}
    }
    private fun command(label:String,script:String):Boolean {
        val pipes=inst.uiAutomation.executeShellCommandRw("/system/bin/sh")
        try{return bounded(label){
            val body="set -eu\n"+script+"\nprintf 'FIXTURE_OK\\n'\n"
            ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use{it.write(body.toByteArray(Charsets.UTF_8))}
            ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use{
                val b=ByteArray(64);var n=0
                while(n<b.size){val count=it.read(b,n,b.size-n);if(count<0)break;if(count>0)n+=count}
                n<b.size&&String(b,0,n,Charsets.UTF_8)=="FIXTURE_OK\n"
            }
        }}finally{pipes.forEach{runCatching{it.close()}}}
    }
    private fun offline()=command("offline",
        "airplane=\$(settings get global airplane_mode_on)\nroute4=\$(ip -4 route show default)\n"+
        "route6=\$(ip -6 route show default)\ntest \"\$airplane\" = 1\ntest -z \"\$route4\"\ntest -z \"\$route6\"")
    private fun await(label:String,limit:Long=20_000,condition:()->Boolean){
        val deadline=SystemClock.elapsedRealtime()+limit
        while(SystemClock.elapsedRealtime()<deadline){if(condition())return;SystemClock.sleep(100)}
        error("Actual fixture did not reach "+label)
    }
    private fun ownershipVerified():Boolean {
        val token=InstrumentationRegistry.getArguments().getString("readaloud_cold_next_owner")?:return false
        return token.matches(Regex("[a-f0-9]{48}")) && runCatching {
            File(ctx.dataDir,"readaloud-cold-next-fixture-owner").readText()==token
        }.getOrDefault(false)
    }
    private fun setScreen(interactive:Boolean){
        check(ownershipVerified()&&!keyguard.isDeviceSecure)
        if(interactive)check(command("wake","input keyevent 224"))
        else check(command("sleep","input keyevent 223"))
        await("screen interactive="+interactive,8_000){power.isInteractive==interactive}
        if(interactive){
            check(ownershipVerified()&&!keyguard.isDeviceSecure)
            if(keyguard.isKeyguardLocked)check(command("dismiss nonsecure keyguard","wm dismiss-keyguard >/dev/null"))
            await("no nonsecure keyguard overlay",5_000){!keyguard.isKeyguardLocked}
        }
    }

    /** Isolated, numeric request receipts only. Non-zero PCM sine waves are
     * generated here, not recordings, music, engine responses or real speech.
     * Reject every unknown route including any AI request. */
    private class Loopback:AutoCloseable {
        private val socket=ServerSocket(0,16,InetAddress.getByName("127.0.0.1")).apply{soTimeout=500}
        val port get()=socket.localPort
        private val receipts=mutableListOf<JSONObject>()
        @Volatile private var closed=false
        private val names=setOf("cold-early","cold-crossing")
        private val waves=mapOf(
            3 to wave(3,440.0),6 to wave(6,440.0),20 to wave(20,440.0),
            103 to wave(3,660.0),106 to wave(6,660.0),120 to wave(20,660.0)
        )
        private val waveHashes=waves.mapValues{(_,bytes)->MessageDigest.getInstance("SHA-256")
            .digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}}
        private fun wave(seconds:Int,frequency:Double):ByteArray{
            val rate=24_000;val frames=rate*seconds;val b=ByteBuffer.allocate(44+frames*2).order(ByteOrder.LITTLE_ENDIAN)
            fun four(s:String){b.put(s.toByteArray(Charsets.US_ASCII))}
            four("RIFF");b.putInt(36+frames*2);four("WAVE");four("fmt ");b.putInt(16)
            b.putShort(1.toShort());b.putShort(1.toShort());b.putInt(rate);b.putInt(rate*2)
            b.putShort(2.toShort());b.putShort(16.toShort());four("data");b.putInt(frames*2)
            repeat(frames){b.putShort((sin(2*PI*frequency*it/rate)*6000).toInt().toShort())}
            return b.array()
        }
        private fun line(input:InputStream,max:Int=8192):String?{
            val data=ByteArrayOutputStream()
            while(data.size()<max){
                val b=input.read()
                if(b<0)return if(data.size()==0)null else error("truncated header")
                if(b==10)return data.toString("US-ASCII").trimEnd('\r')
                data.write(b)
            }
            error("fixture header limit")
        }
        private val worker=Thread({
            while(!closed){
                val accepted=try{socket.accept()}catch(_:SocketTimeoutException){continue}catch(_:Exception){
                    if(!closed)synchronized(receipts){receipts+=JSONObject().put("kind","server_error").put("endedMs",SystemClock.elapsedRealtime())}
                    break
                }
                try{
                    accepted.use { client->
                        client.soTimeout=2500
                        val started=SystemClock.elapsedRealtime()
                        val input=client.getInputStream().buffered()
                        val request=checkNotNull(line(input))
                        var headerBytes=0
                        while(true){val h=line(input)?:error("header EOF");if(h.isEmpty())break
                            headerBytes+=h.length;check(headerBytes<=16384)}
                        val fields=request.split(' ',limit=3)
                        val target=fields.getOrNull(1).orEmpty()
                        val path=target.substringBefore('?').split('/').filter{it.isNotBlank()}
                        val ai=path.firstOrNull()=="ai-denied"
                        val case=path.getOrNull(1).orEmpty()
                        val voice=path.getOrNull(2).orEmpty()
                        val query=target.substringAfter('?',"")
                        // Exactly one bounded encoded q parameter. Reject malformed
                        // percent escapes and invalid UTF-8 rather than hashing
                        // an ambiguous request. Never retain the clear-text prompt.
                        val encoded=query.removePrefix("q=")
                        val unambiguous=query.startsWith("q=")&&encoded.isNotEmpty()&&encoded.length<=4096&&
                            '&' !in encoded&&'#' !in encoded&&!Regex("%(?![0-9A-Fa-f]{2})").containsMatchIn(encoded)
                        // Production JsExtensions.encodeURI uses URL-encoded form syntax
                        // (spaces become '+'); decode exactly that syntax, once.
                        val decoded=if(unambiguous)java.net.URLDecoder.decode(encoded,"UTF-8")else ""
                        val textValid=unambiguous&&decoded.isNotEmpty()&&decoded.length<=2048&&
                            '\uFFFD' !in decoded&&decoded.none{it.code<32}&&
                            (decoded.contains("FIXNEXT",true) xor decoded.contains("FIXCURRENT",true))
                        val textDigest=if(textValid)MessageDigest.getInstance("SHA-256")
                            .digest(decoded.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt() and 255)}
                            else ""
                        val cue=when{
                            decoded.contains("FIXNEXT",true)->"next"
                            decoded.contains("FIXCURRENT",true)->"current"
                            else->"other"
                        }
                        val valid=fields.firstOrNull()=="GET"&&fields.getOrNull(2)=="HTTP/1.1"&&path.size==3&&path[0]=="audio"&&case in names&&voice in setOf("primary","role")&&textValid
                        val duration=if(cue=="next")6 else 3
                        val waveId=duration+if(voice=="role")100 else 0
                        val body=if(valid)waves.getValue(waveId)else ByteArray(0)
                        val code=if(valid)200 else 403
                        if(valid)SystemClock.sleep(if(cue=="next")900 else 350)
                        val output=client.getOutputStream()
                        val headers="HTTP/1.1 "+(if(valid)"200 OK" else "403 Forbidden")+"\r\n"+
                            "Content-Type: "+(if(valid)"audio/wav" else "text/plain")+"\r\n"+
                            "Content-Length: "+body.size+"\r\nConnection: close\r\n\r\n"
                        // Cancellation of a known local audio request is an
                        // observation, not a second route or a fabricated complete response.
                        val complete=try{
                            output.write(headers.toByteArray(Charsets.US_ASCII));output.write(body);output.flush();true
                        }catch(e:java.io.IOException){if(valid)false else throw e}
                        synchronized(receipts){receipts+=JSONObject().put("startedMs",started)
                            .put("endedMs",SystemClock.elapsedRealtime()).put("kind",if(ai)"ai" else if(valid)"audio" else "unexpected")
                            .put("case",if(case in names)case else "unknown").put("voice",if(voice in setOf("primary","role"))voice else "unknown")
                            .put("cue",cue).put("code",code).put("bytes",body.size).put("responseComplete",complete)
                             .put("textDigest",textDigest)
                            .put("durationMs",if(valid)duration*1000 else 0)
                            .put("waveSha256",if(valid)waveHashes.getValue(waveId)else JSONObject.NULL)}
                    }
                }catch(_:Exception){if(!closed)synchronized(receipts){
                    receipts+=JSONObject().put("kind","server_error").put("endedMs",SystemClock.elapsedRealtime())
                }}
            }
        },"tts-acoustic-loopback").apply{isDaemon=true;start()}
        fun rows():List<JSONObject> = synchronized(receipts){receipts.toList()}
        override fun close(){closed=true;socket.close();worker.join(4000);check(!worker.isAlive)}
    }


    // Independent socket: holding one synthetic AI response must never block
    // the real HTTP TTS source worker or fabricate a natural chapter crossing.
    private class ColdRoleLoopback:AutoCloseable {
        private val socket=ServerSocket(0,4,InetAddress.getByName("127.0.0.1")).apply{soTimeout=500}
        val port get()=socket.localPort
        private enum class RoleValidationPhase {
            REQUEST_LINE, HEADERS, BODY_JSON, OWNER, REQUEST_COUNT, MODEL_STREAM,
            TOOL_DEFINITION, USER_MESSAGE, PROMPT_COHORT, TARGET_LABEL, TARGET_SET,
            RELEASE, RESPONSE
        }
        private class Plan(val name:String,val bookName:String,val actorId:Long,val units:Set<String>){
            val release=CountDownLatch(1)
            @Volatile var requestedMs=0L
            @Volatile var releasedMs=0L
            @Volatile var completedMs=0L
            @Volatile var complete=false
            @Volatile var requests=0
            @Volatile var firstFailurePhase:RoleValidationPhase?=null
        }
        @Volatile private var active:Plan?=null
        @Volatile private var closed=false
        @Volatile private var invalid=0
        private val all=mutableListOf<Plan>()
        fun arm(name:String,bookName:String,actorId:Long,units:Set<String>){
            check(active==null&&units.isNotEmpty()&&units.size<=16&&actorId>0)
            check(name in setOf("cold-early","cold-crossing")&&bookName.isNotBlank())
            val p=Plan(name,bookName,actorId,units)
            all+=p;active=p
        }
        fun requested()=(active?.requestedMs?:0L)>0
        fun completed()=active?.complete==true
        fun release(name:String){
            val p=checkNotNull(active)
            check(p.name==name&&p.requests==1&&p.requestedMs>0&&p.releasedMs==0L)
            p.releasedMs=SystemClock.elapsedRealtime();p.release.countDown()
        }
        fun finish(name:String){
            val p=checkNotNull(active)
            check(p.name==name&&p.complete&&p.requests==1&&invalid==0)
            active=null
        }
        fun rows()=all.map{p->JSONObject().put("case",p.name).put("requestCount",p.requests)
            .put("unitCount",p.units.size).put("requestedMs",p.requestedMs).put("releasedMs",p.releasedMs)
            .put("completedMs",p.completedMs).put("responseComplete",p.complete)
            .apply{p.firstFailurePhase?.let{put("firstFailurePhase",it.name)}}}
        fun invalidCount()=invalid
        private fun line(input:InputStream,max:Int=8192):String{
            val b=ByteArrayOutputStream()
            while(b.size()<max){val v=input.read();check(v>=0);if(v==10)return b.toString("US-ASCII").trimEnd('\r');b.write(v)}
            error("bounded role header")
        }
        private fun readExact(input:InputStream,n:Int):ByteArray{
            require(n in 1..262144)
            val b=ByteArray(n);var i=0
            while(i<n){val count=input.read(b,i,n-i);check(count>0);i+=count}
            return b
        }
        private val worker=Thread({
            while(!closed){
                val accepted=try{socket.accept()}catch(_:SocketTimeoutException){continue}catch(_:Exception){if(!closed)invalid++;break}
                var phase=RoleValidationPhase.REQUEST_LINE
                try{accepted.use{client->
                    client.soTimeout=5000
                    val input=client.getInputStream().buffered()
                    check(line(input)=="POST /cold/v1/chat/completions HTTP/1.1")
                    phase=RoleValidationPhase.HEADERS
                    val headers=mutableMapOf<String,String>();var count=0
                    while(true){val h=line(input);if(h.isEmpty())break;count+=h.length;check(count<=16384)
                        val pair=h.split(':',limit=2);check(pair.size==2)
                        val key=pair[0].lowercase();check(headers.put(key,pair[1].trim())==null)}
                    check(headers["host"]=="127.0.0.1:$port"&&"authorization" !in headers&&"transfer-encoding" !in headers)
                    phase=RoleValidationPhase.BODY_JSON
                    val request=JSONObject(String(readExact(input,checkNotNull(headers["content-length"]).toInt()),Charsets.UTF_8))
                    phase=RoleValidationPhase.OWNER
                    val p=checkNotNull(active)
                    phase=RoleValidationPhase.REQUEST_COUNT
                    p.requests++;check(p.requests==1&&p.requestedMs==0L)
                    phase=RoleValidationPhase.MODEL_STREAM
                    check(request.getString("model")=="fixture-cold-role"&&request.getBoolean("stream"))
                    phase=RoleValidationPhase.TOOL_DEFINITION
                    val tools=request.getJSONArray("tools")
                    check(tools.length()==1&&tools.getJSONObject(0).getJSONObject("function").getString("name")=="confirm_read_aloud_role_units")
                    phase=RoleValidationPhase.USER_MESSAGE
                    val messages=request.getJSONArray("messages")
                    val prompt=(0 until messages.length()).map{messages.getJSONObject(it)}
                        .single{it.getString("role")=="user"}.getString("content")
                    phase=RoleValidationPhase.PROMPT_COHORT
                    check(prompt.contains("FIXNEXT ${p.name}")&&prompt.contains(p.bookName)&&!prompt.contains("FIXCURRENT"))
                    phase=RoleValidationPhase.TARGET_LABEL
                    // buildBatchUnitPrompt interpolates multiline context at
                    // column zero, so trimIndent may leave its literal labels
                    // indented. Accept only one exact label with ASCII space/tab
                    // indentation; never match a substring or silently pick one
                    // of duplicated labels, and never join adjacent lines.
                    val prefix="targetUnitIds="
                    val labels=prompt.lineSequence().filter{it.contains(prefix)}.toList()
                    val label=labels.single().trimStart(' ','\t')
                    check(label.startsWith(prefix)&&label.indexOf(prefix,prefix.length)==-1)
                    val ids=label.removePrefix(prefix).split(',').map{it.trim(' ','\t')}
                    phase=RoleValidationPhase.TARGET_SET
                    check(ids.all{it.isNotEmpty()}&&ids.size==p.units.size&&ids.toSet()==p.units)
                    p.requestedMs=SystemClock.elapsedRealtime()
                    phase=RoleValidationPhase.RELEASE
                    check(p.release.await(75,TimeUnit.SECONDS)&&!closed&&p.releasedMs>=p.requestedMs)
                    phase=RoleValidationPhase.RESPONSE
                    val resolved=JSONArray()
                    ids.forEach{resolved.put(JSONObject().put("unitId",it).put("roleType","character")
                        .put("characterName","Fixture actor").put("characterId",p.actorId)
                        .put("status","assigned").put("confidence",1.0))}
                    val args=JSONObject().put("units",resolved).put("newCharacters",JSONArray()).toString()
                    val function=JSONObject().put("name","confirm_read_aloud_role_units").put("arguments",args)
                    val tool=JSONObject().put("index",0).put("id","fixture-call").put("type","function").put("function",function)
                    val choice=JSONObject().put("index",0).put("delta",JSONObject().put("tool_calls",JSONArray().put(tool)))
                    val payload=JSONObject().put("choices",JSONArray().put(choice))
                    val usage=JSONObject().put("choices",JSONArray()).put("usage",JSONObject().put("prompt_tokens",10)
                        .put("completion_tokens",10).put("total_tokens",20))
                    val body=("data: "+payload.toString()+"\n\n"+"data: "+usage.toString()+"\n\ndata: [DONE]\n\n").toByteArray(Charsets.UTF_8)
                    val output=client.getOutputStream()
                    output.write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: "+body.size+
                        "\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                    output.write(body);output.flush();p.completedMs=SystemClock.elapsedRealtime();p.complete=true
                }}catch(_:Exception){if(!closed){
                    invalid++
                    // Never retain request/exception text. Preserve the first
                    // bounded phase, not the later retries' count failure.
                    active?.let{p->if(p.firstFailurePhase==null)p.firstFailurePhase=phase}
                }}
            }
        },"cold-role-fixture-loopback").apply{isDaemon=true;start()}
        override fun close(){closed=true;active?.release?.countDown();socket.close();worker.join(4000);check(!worker.isAlive)}
    }

    private fun field(owner:Class<*>,name:String,target:Any?):Any?=
        owner.getDeclaredField(name).apply{isAccessible=true}.get(target)
    private fun activeService():BaseReadAloudService? =
        field(BaseReadAloudService::class.java,"activeInstance",null) as? BaseReadAloudService
    private fun lockHeld(service:BaseReadAloudService,name:String):Boolean{
        val controller=field(BaseReadAloudService::class.java,"readAloudWakeLocks",service) as ReadAloudWakeLockController
        val lazy=field(ReadAloudWakeLockController::class.java,name,controller) as Lazy<*>
        // Never initialize a platform lock just to observe it.
        return lazy.isInitialized()&&(lazy.value as? ReadAloudLockAccess)?.isHeld==true
    }
    private fun sha(file:File):String = file.inputStream().use{input->
        val digest=MessageDigest.getInstance("SHA-256");val buffer=ByteArray(8192)
        while(true){val count=input.read(buffer);if(count<0)break;digest.update(buffer,0,count)}
        digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    private fun keyDigest(key:String)=MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        .joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun exactCacheFile(key:String):File{
        check(key.isNotBlank()&&key.length<=240&&key!="."&&key!=".."&&key.none{it=='/'||it=='\\'||it.code<32})
        val dir=File(ctx.cacheDir,"httpTTS").canonicalFile
        return File(dir,"$key.mp3").also{check(it.canonicalFile==it.absoluteFile&&it.parentFile==dir)}
    }
    private fun activeCacheKey(exo:ExoPlayer?):String?{
        val uri=exo?.currentMediaItem?.localConfiguration?.uri?:return null
        if(uri.scheme!="file")return null
        val file=File(uri.path?:return null)
        if(!file.name.endsWith(".mp3"))return null
        val key=file.name.removeSuffix(".mp3")
        return key.takeIf{file.canonicalFile==exactCacheFile(it)}
    }
    private data class WorkProof(val token:Int,val phase:String,val dispatched:Boolean,val candidate:Boolean)
    private fun nextWork():WorkProof?=main("exact next work snapshot"){
        val svc=activeService()?:return@main null
        val work=field(BaseReadAloudService::class.java,"nextRoleWork",svc)?:return@main null
        val lease=checkNotNull(field(work.javaClass,"lease",work))
        val phase=field(lease.javaClass,"phase",lease) as Enum<*>
        WorkProof(System.identityHashCode(work),phase.name,field(lease.javaClass,"dispatched",lease) as Boolean,
            field(work.javaClass,"candidate",work)!=null)
    }
    private data class FirstPrefetch(val key:String,val routeId:Long,val textDigest:String)
    // Query the real read-only request builder; never enqueue/synthesize from the fixture.
    private fun firstProvisionalRequest():FirstPrefetch?{
        val svc=activeService() as? HttpReadAloudService?:return null
        val method=HttpReadAloudService::class.java.getDeclaredMethod("buildNextChapterAudioRequests",HttpTTS::class.java).apply{isAccessible=true}
        val request=(method.invoke(svc,ReadAloud.httpTTS) as List<*>).firstOrNull()?:return null
        if(field(request.javaClass,"nextCandidate",request)==null)return null
        check(field(request.javaClass,"index",request)==0)
        val route=field(request.javaClass,"route",request) as? SpeechRoute?:return null
        val key=field(request.javaClass,"fileName",request) as String
        val text=field(request.javaClass,"speakText",request) as String
        check(text.isNotBlank())
        return FirstPrefetch(key,checkNotNull(route.engineValue.toLongOrNull()).also{check(route.engineType==SpeechRoute.ENGINE_HTTP)},keyDigest(text))
    }
    private data class Sample(val receipt:JSONObject,val chapter:Int,val cue:Int,val session:Long,
        val position:Long,val duration:Long,val playing:Boolean,val screen:Boolean,val music:Boolean,
        val routeId:Long?,val serviceToken:Int?,val timer:Int,val fallback:Boolean,val cacheKey:String?){
        fun audible(ids:Set<Long>)=playing&&music&&routeId!=null&&routeId in ids&&!fallback&&timer==0&&
            receipt.optInt("audioSessionId")>0&&receipt.optInt("musicVolume")>0
    }
    private fun sample(book:Book):Sample=main("audio snapshot"){
        val now=SystemClock.elapsedRealtime()
        val svc=activeService()
        val progress=BaseReadAloudService.activeReadAloudProgress()?.takeIf{it.bookUrl==book.bookUrl}
        val http=svc as? HttpReadAloudService
        val exo=http?.let{
            val delegate=field(HttpReadAloudService::class.java,"exoPlayer\$delegate",it) as Lazy<*>
            if(delegate.isInitialized())delegate.value as ExoPlayer else null
        }
        val tag=exo?.currentMediaItem?.localConfiguration?.tag
        val route=runCatching{tag?.javaClass?.getDeclaredMethod("getActualRoute")?.apply{isAccessible=true}
            ?.invoke(tag) as? SpeechRoute}.getOrNull()
        val fallback=runCatching{tag?.javaClass?.getDeclaredMethod("isFallback")?.apply{isAccessible=true}
            ?.invoke(tag) as? Boolean}.getOrNull() ?: true // unknown actual tag is never a verified primary route
        val chapter=progress?.chapterIndex ?: -1
        val cue=progress?.cueIndex ?: -1
        val session=progress?.sessionId ?: 0L
        val position=exo?.currentPosition ?: -1L
        val duration=exo?.duration ?: -1L
        val playing=exo?.isPlaying==true
        val screen=power.isInteractive
        val music=audio.isMusicActive
        val playbackConfigs=runCatching{audio.activePlaybackConfigurations}.getOrNull()
        val mediaConfigs=playbackConfigs?.count{it.audioAttributes.usage==AudioAttributes.USAGE_MEDIA}?:-1
        val routeId=route?.takeIf{it.engineType==SpeechRoute.ENGINE_HTTP}?.engineValue?.toLongOrNull()
        val token=svc?.let{System.identityHashCode(it)}
        val timer=BaseReadAloudService.timeMinute
        val state=svc?.let{field(BaseReadAloudService::class.java,"floatingPlaybackState",it) as? ReadAloudPlaybackState}
        val files=File(ctx.cacheDir,"httpTTS").listFiles()?.filter{it.isFile}.orEmpty()
        val rawCacheKey=activeCacheKey(exo)
        val json=JSONObject().put("timeMs",now).put("screenInteractive",screen)
            .put("musicActive",music).put("musicVolume",audio.getStreamVolume(AudioManager.STREAM_MUSIC))
            .put("activePlaybackConfigs",playbackConfigs?.size?:-1).put("mediaPlaybackConfigs",mediaConfigs)
            .put("serviceRun",BaseReadAloudService.isRun).put("paused",BaseReadAloudService.pause)
            .put("serviceHttp",http!=null).put("serviceToken",token?:JSONObject.NULL)
            .put("chapter",chapter).put("readerChapter",ReadBook.durChapterIndex).put("cue",cue).put("session",session)
            .put("chapterPosition",progress?.chapterPosition?:-1)
            .put("positionMs",position).put("durationMs",duration).put("playing",playing)
            .put("bufferedMs",exo?.bufferedPosition?:-1).put("queueCount",exo?.mediaItemCount?:0)
            .put("queueIndex",exo?.currentMediaItemIndex?:-1).put("playerState",exo?.playbackState?:Player.STATE_IDLE)
            .put("playWhenReady",exo?.playWhenReady==true).put("audioSessionId",exo?.audioSessionId?:0)
            .put("playerError",exo?.playerError?.errorCode?:JSONObject.NULL)
            .put("routeId",routeId?:JSONObject.NULL).put("fallback",fallback).put("timer",timer)
            .put("cpuWakeHeld",svc?.let{lockHeld(it,"cpu")}?:false).put("wifiWakeHeld",svc?.let{lockHeld(it,"wifi")}?:false)
            .put("focusResumePending",svc?.let{field(BaseReadAloudService::class.java,"needResumeOnAudioFocusGain",it) as Boolean}?:false)
            .put("roleBlocked",svc?.let{field(BaseReadAloudService::class.java,"rolePlaybackBlocked",it) as Boolean}?:false)
            .put("phase",state?.phase?:JSONObject.NULL)
            .put("waitingCue",http?.let{field(HttpReadAloudService::class.java,"waitingForCue",it)}?:JSONObject.NULL)
            .put("cachedFiles",files.size).put("cachedBytes",files.sumOf{it.length()})
            .put("roleItems",svc?.speechItems?.count{it.roleType=="character"}?:0)
            .put("cacheKey",rawCacheKey?.let(::keyDigest)?:JSONObject.NULL)
        Sample(json,chapter,cue,session,position,duration,playing,screen,music,routeId,token,timer,fallback,rawCacheKey)
    }
    private fun events(wallStart:Long):JSONArray {
        val rows=synchronized(AppLog){AppLog.logs}.filter{it.first>=wallStart}
        return JSONArray(rows.mapNotNull{(time,msg,_)->
            val kind=when{
                msg.contains("音频焦点暂时丢失")->"FOCUS_TRANSIENT"
                msg.contains("音频焦点丢失")->"FOCUS_LOSS"
                msg.contains("音频焦点获得")->"FOCUS_GAIN"
                msg.contains("音频焦点短暂丢失")->"FOCUS_DUCK"
                msg.contains("朗读结束跳转下一章并朗读")->"NATURAL_BOUNDARY"
                msg.startsWith("TTS next first:")->"NEXT_FIRST"
                msg.startsWith("TTS next warm:")->"NEXT_WARM"
                msg.startsWith("TTS first queue:")->"FIRST_QUEUE"
                msg.contains("朗读下载出错")||msg.contains("启动朗读出错")->"SERVICE_ERROR"
                else->null
            }?:return@mapNotNull null
            val row=JSONObject().put("wallOffsetMs",time-wallStart).put("kind",kind)
            // Only allowlisted numeric/boolean fields; never retain log text.
            for(key in listOf("elapsedMs","requested","completed","exactReady","exactFirstReady","fileMode","mode")){
                val value=Regex("(?:^| )"+key+"=([0-9]+|true|false|readyObserved|normalBatch)").find(msg)?.groupValues?.get(1)
                if(value!=null)row.put(key,value)
            };row
        })
    }

    private fun seedRoleCache(book:Book,chapter:TextChapter,character:BookCharacter,keys:MutableList<String>){
        val cues=chapter.buildReadAloudCues(false)
        val paragraphs=cues.map{it.text.trimEnd()}.filter{it.isNotBlank()}
        check(paragraphs.isNotEmpty()&&paragraphs.size==cues.size)
        // Production key builder, not a reconstructed guessed key or injected analysis result.
        val key=AiReadAloudRoleService::class.java.getDeclaredMethod("buildRoleCacheKey",
            Book::class.java,TextChapter::class.java,List::class.java).apply{isAccessible=true}
            .invoke(AiReadAloudRoleService,book,chapter,paragraphs) as AiReadAloudRoleService.RoleCacheKey
        check(key.cacheKey==AiReadAloudRoleService.cacheKeyFor(book,chapter,paragraphs))
        check(key.bookKey==book.characterBookKey()&&appDb.aiReadAloudRoleCacheDao.get(key.cacheKey)==null)
        // Each short source paragraph has its own complete marker and one
        // speech segment; no manually split markerless source fragments.
        check(paragraphs.size>=2&&paragraphs.all{it.contains("FIXCURRENT")&&!it.contains("FIXNEXT")})
        val segments=paragraphs.mapIndexed{i,text->
            AiReadAloudRoleService.Segment(i,0,text.length,
                if(i%2==0)"narrator" else "character",if(i%2==0)"旁白" else character.name,
                if(i%2==0)0L else character.id,confidence=1.0)
        }
        check(segments.any{it.roleType=="character"}&&segments.any{it.roleType=="narrator"})
        val cacheJson=JSONObject().put("schemaVersion",4).put("preprocessVersion",ReadAloudRolePreprocessor.VERSION)
            .put("contentHash",key.contentHash).put("segments",JSONArray(GSON.toJson(segments)))
            .put("usage",JSONObject().put("elapsedMillis",0).put("requestCount",0).put("inputTokens",0)
                .put("cachedInputTokens",0).put("outputTokens",0).put("totalTokens",0))
        appDb.aiReadAloudRoleCacheDao.upsert(AiReadAloudRoleCache(cacheKey=key.cacheKey,bookUrl=key.bookKey,
            chapterKey=chapter.chapter.url,chapterIndex=chapter.chapter.index,chapterTitle=chapter.chapter.title,
            contentHash=key.contentHash,mode=key.mode,paragraphCount=paragraphs.size,
            status=AiReadAloudRoleCache.STATUS_SUCCESS,segmentsJson=cacheJson.toString()))
        keys+=key.cacheKey
        check(AiReadAloudRoleService.cacheForPlayback(book,chapter,paragraphs)?.cacheKey==key.cacheKey)
    }
    private fun route(server:Loopback,case:String,voice:String)=HttpTTS(
        id=HttpTTS.nextId{appDb.httpTTSDao.get(it)!=null},name="Fixture "+case+" "+voice,
        url="http://127.0.0.1:${server.port}/audio/$case/$voice?q={{java.encodeURI(speakText)}}",
        contentType="audio/wav",synthesisThreadCount=1,
        speakersJson=JSONArray().put(JSONObject().put("speakerName","Fixture $voice").put("toneID",voice)).toString()
    )

    private fun runCase(server:Loopback,ai:ColdRoleLoopback,name:String,role:Boolean,screenOff:Boolean,warm:Boolean,
        result:JSONObject,persist:()->Unit):Boolean{
        val crossing=name=="cold-crossing"
        check(role&&!warm&&screenOff==crossing)
        val pref=ctx.defaultSharedPreferences
        check(power.isInteractive&&!BaseReadAloudService.isRun&&ReadBook.callBack==null&&offline())
        val primary=route(server,name,"primary")
        val secondary=if(role)route(server,name,"role") else null
        val routeIds=setOfNotNull(primary.id,secondary?.id)
        check(server.rows().none{it.optString("case")==name})
        val file=File.createTempFile("tts-fixture-$name-",".txt",ctx.cacheDir)
        file.writeText("第一章 FIXCURRENT $name\nFIXCURRENT Synthetic first statement.\nFIXCURRENT Synthetic second statement.\n"+
            "第二章 FIXNEXT $name\nFIXNEXT Synthetic next narration.\n“FIXNEXT This is the fictional dialogue.”\n")
        val uri=Uri.fromFile(file);val bookUrl=FileDoc.fromUri(uri,false).toString()
        check(appDb.bookDao.getBook(bookUrl)==null&&appDb.aiReadAloudUsageRecordDao.list(bookUrl=bookUrl).isEmpty())
        var book:Book?=null
        var actorId:Long?=null
        val roleKeys=mutableListOf<String>()
        var nextRoleKey:String?=null
        val rows=JSONArray()
        val start=SystemClock.elapsedRealtime()
        val wallStart=System.currentTimeMillis()
        result.put("name",name).put("roleCacheSeeded",role).put("screenOff",screenOff)
            .put("warmCurrent",warm).put("startedMs",start).put("samples",rows).put("nextRoleCacheSeeded",false)
            .put("primaryId",primary.id).put("roleId",secondary?.id?:JSONObject.NULL)
        persist()
        var healthy=false
        var caseFailure:Throwable?=null
        var fixtureReader:ReadBookActivity?=null
        try{
            appDb.httpTTSDao.insert(primary)
            secondary?.let{appDb.httpTTSDao.insert(it)}
            main("local case settings"){
                pref.edit().putString(PreferKey.ttsEngine,primary.id.toString())
                    .putBoolean(PreferKey.aiReadAloudRoleEnabled,role).commit()
            }
            check(AppConfig.aiReadAloudRoleEnabled==role)
            val imported=LocalBook.importFile(uri).also { book=it }
            check(imported.bookUrl==bookUrl)
            imported.charset="UTF-8";imported.tocUrl="^第[一二]章[^\\n]*$"
            imported.setTtsEngine(primary.id.toString())
            val chapters=LocalBook.getChapterList(imported)
            check(chapters.size==2&&chapters[0].title.contains("FIXCURRENT")&&chapters[1].title.contains("FIXNEXT"))
            appDb.bookDao.update(imported);appDb.bookChapterDao.insert(*chapters.toTypedArray())
            val entry=Intent(ctx,ReadBookActivity::class.java).putExtra("bookUrl",bookUrl)
                .putExtra("inBookshelf",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            // ActivityScenario's lifecycle tracker lost its current state when
            // the real screen slept/woke (STARTED, no finish request). Launch
            // the exact same-process Activity using Instrumentation instead,
            // and dispose the actual owned Activity via its normal finish.
            run playbackCase@{
                check(ownershipVerified()&&offline()&&power.isInteractive&&!keyguard.isDeviceSecure&&!keyguard.isKeyguardLocked)
                val reader=bounded("direct native reader launch"){
                    inst.startActivitySync(entry) as ReadBookActivity
                }
                fixtureReader=reader
                check(reader.packageName==ctx.packageName&&reader.intent.getStringExtra("bookUrl")==bookUrl)
                result.put("readerDirectLaunch",true);persist()
                var activityFailure:Throwable?=null
                try{
                    await("native chapter ready"){main("reader ready"){
                        reader.hasWindowFocus()&&!reader.isDestroyed&&!reader.isFinishing&&
                            ReadBook.callBack===reader&&ReadBook.book?.bookUrl==bookUrl&&ReadBook.inBookshelf&&
                            ReadBook.durChapterIndex==0&&ReadBook.curTextChapter?.isCompleted==true&&ReadBook.chapterSize==2}}
                    result.put("readerLaunchOwned",true);persist()
                    if(role){
                        await("cached role adjacent layout"){main("adjacent ready"){
                            ReadBook.nextTextChapter?.let{it.isCompleted&&it.chapter.index==1&&it.chapter.bookUrl==bookUrl}==true}}
                        val who=BookCharacter(bookUrl=imported.characterBookKey(),name="Fixture actor",gender=BookCharacter.GENDER_MALE,
                            speechRouteJson=SpeechRoute(engineType=SpeechRoute.ENGINE_HTTP,engineValue=checkNotNull(secondary).id.toString(),
                                speakerName="Fixture role",toneID="role",source=SpeechRoute.SOURCE_MANUAL).toJson(),
                            entityUuid=BookCharacter.newEntityUuid())
                        check(appDb.bookCharacterDao.getCharacter(who.bookUrl,who.name)==null)
                        who.id=appDb.bookCharacterDao.insertCharacter(who);actorId=who.id
                        val pair=main("cached chapter slots"){checkNotNull(ReadBook.curTextChapter) to checkNotNull(ReadBook.nextTextChapter)}
                        seedRoleCache(imported,pair.first,who,roleKeys)
                        val paragraphs=pair.second.buildReadAloudCues(false).map{it.text.trimEnd()}.filter{it.isNotBlank()}
                        check(paragraphs.size>=2&&paragraphs.all{it.contains("FIXNEXT")&&!it.contains("FIXCURRENT")})
                        val key=checkNotNull(AiReadAloudRoleService.cacheKeyFor(imported,pair.second,paragraphs))
                        check(appDb.aiReadAloudRoleCacheDao.listByChapter(imported.characterBookKey(),1).isEmpty())
                        nextRoleKey=key;roleKeys+=key
                        val units=ReadAloudRolePreprocessor.process(paragraphs).units.filter{it.needsAi}.map{it.id}.toSet()
                        check(units.isNotEmpty()) // otherwise no real model call would be required
                        ai.arm(name,imported.name,who.id,units)
                        result.put("exactCurrentRoleRows",1).put("expectedNextUnitCount",units.size)
                    }
                    await("idle audio before local route",5_000){!audio.isMusicActive}
                    main("real start service"){
                        check(ReadAloud.refreshReadAloudClass()==HttpReadAloudService::class.java)
                        ReadAloud.play(reader,play=true,pageIndex=0,startPos=0)
                    }
                    val actualVoices=mutableSetOf<Long>()
                    fun take():Sample=sample(imported).also{s->
                        rows.put(s.receipt)
                        if(s.audible(routeIds))s.routeId?.let(actualVoices::add)
                    }
                    var initial:Sample?=null
                    val firstDeadline=SystemClock.elapsedRealtime()+30_000L
                    while(SystemClock.elapsedRealtime()<firstDeadline&&initial==null){
                        val s=take()
                        if(s.chapter==0&&s.screen&&s.audible(routeIds)&&s.position>=150&&s.position<2500&&
                            s.receipt.optInt("audioSessionId")>0) initial=s
                        else SystemClock.sleep(150)
                    }
                    if(initial==null){result.put("outcome","NO_INITIAL_AUDIO");return@playbackCase}
                    val first=checkNotNull(initial)
                    check(first.receipt.optInt("cachedFiles")>0&&first.receipt.optLong("cachedBytes")>0)
                    result.put("firstPlayingMs",first.receipt.getLong("timeMs"))
                    result.put("screenBefore",first.screen)
                    if(screenOff)setScreen(false)
                    val screenAt=SystemClock.elapsedRealtime()
                    result.put("observationStartedMs",screenAt)
                    var correctScreen=true
                    // Both cases enter real playback with a cold adjacent role row.
                    val key=checkNotNull(nextRoleKey)
                    await("one local cold role request",12_000){ai.requested()}
                    val sourceWork=checkNotNull(nextWork())
                    check(sourceWork.phase=="SOURCE"&&sourceWork.dispatched&&!sourceWork.candidate)
                    check(main("source exact current"){ReadBook.durChapterIndex==0})
                    check(appDb.aiReadAloudRoleCacheDao.listByChapter(imported.characterBookKey(),1).isEmpty())
                    result.put("sourceWorkToken",sourceWork.token).put("sourceRoleRowAbsent",true)
                    val originalActor=checkNotNull(appDb.bookCharacterDao.getCharacter(checkNotNull(actorId)))
                    val originalRelations=appDb.bookCharacterDao.relations(imported.characterBookKey())
                    var expectedFirst:FirstPrefetch?=null
                    var prefetchSha:String?=null
                    var lastCurrent=first
                    if(!crossing){
                        ai.release(name)
                        val readyDeadline=SystemClock.elapsedRealtime()+25_000
                        while(SystemClock.elapsedRealtime()<readyDeadline){
                            val s=take();correctScreen=correctScreen&&s.screen
                            check(s.receipt.getInt("readerChapter")==0){"early synthetic result did not prefetch before natural boundary"}
                            if(s.chapter==0&&s.audible(routeIds))lastCurrent=s
                            val work=nextWork()
                            if(work?.candidate==true&&work.token==sourceWork.token){
                                val request=firstProvisionalRequest()
                                if(request!=null){
                                    val f=exactCacheFile(request.key)
                                    val currentEvents=events(wallStart)
                                    val logged=(0 until currentEvents.length()).any{idx->
                                        val event=currentEvents.getJSONObject(idx)
                                        event.optString("kind")=="NEXT_FIRST"&&event.optString("exactReady")=="true"
                                    }
                                    if(f.isFile&&f.length()>44&&logged){
                                        expectedFirst=request;prefetchSha=sha(f);break
                                    }
                                }
                            }
                            SystemClock.sleep(100)
                        }
                        val expected=checkNotNull(expectedFirst)
                        val digest=checkNotNull(prefetchSha)
                        val expectedVoice=if(expected.routeId==primary.id)"primary" else "role"
                        val exactResponses=server.rows().filter{it.optString("case")==name&&it.optString("voice")==expectedVoice&&
                            it.optString("textDigest")==expected.textDigest}
                        check(expected.routeId in routeIds&&exactResponses.size==1&&exactResponses.single().let{
                            it.optString("cue")=="next"&&it.optBoolean("responseComplete")&&it.optString("waveSha256")==digest})
                        check(main("first prefetch current owner"){ReadBook.durChapterIndex==0})
                        check(appDb.aiReadAloudRoleCacheDao.listByChapter(imported.characterBookKey(),1).isEmpty())
                        check(appDb.bookCharacterDao.getCharacter(originalActor.id)==originalActor&&
                            appDb.bookCharacterDao.relations(imported.characterBookKey())==originalRelations)
                        result.put("prefetch",JSONObject().put("key",keyDigest(expected.key)).put("sha256",digest)
                            .put("routeId",expected.routeId).put("textDigest",expected.textDigest).put("readyMs",SystemClock.elapsedRealtime())
                            .put("roleRowStillAbsent",true).put("candidateWorkToken",sourceWork.token))
                    }else{
                        val crossingDeadline=SystemClock.elapsedRealtime()+55_000
                        var boundaryObserved=false
                        while(SystemClock.elapsedRealtime()<crossingDeadline){
                            val s=take();correctScreen=correctScreen&&!s.screen
                            if(s.chapter==0&&s.audible(routeIds))lastCurrent=s
                            if(s.receipt.getInt("readerChapter")==1){
                                val transferred=checkNotNull(nextWork())
                                check(transferred.token==sourceWork.token&&transferred.phase in setOf("HANDOFF","ENTRY")
                                    &&transferred.dispatched&&!transferred.candidate)
                                check(s.serviceToken==first.serviceToken&&s.receipt.getBoolean("serviceRun"))
                                check(appDb.aiReadAloudRoleCacheDao.listByChapter(imported.characterBookKey(),1).isEmpty())
                                check(server.rows().none{it.optString("case")==name&&it.optString("cue")=="next"})
                                check(appDb.bookCharacterDao.getCharacter(originalActor.id)==originalActor&&
                                    appDb.bookCharacterDao.relations(imported.characterBookKey())==originalRelations)
                                result.put("crossing",JSONObject().put("observedMs",s.receipt.getLong("timeMs"))
                                    .put("readerChapter",1).put("workToken",transferred.token)
                                    .put("phase",transferred.phase).put("roleRowStillAbsent",true).put("nextAudioRequestsBeforeRelease",0))
                                ai.release(name);boundaryObserved=true;break
                            }
                            check(BaseReadAloudService.isRun)
                            SystemClock.sleep(150)
                        }
                        check(boundaryObserved){"natural chapter entry did not reach the gated role request"}
                    }
                    var next:Sample?=null
                    var nextProgress:Sample?=null
                    val nextVoices=mutableSetOf<Long>()
                    val nextDeadline=SystemClock.elapsedRealtime()+55_000L
                    while(SystemClock.elapsedRealtime()<nextDeadline&&(nextProgress==null||!nextVoices.containsAll(routeIds))){
                        val s=take();correctScreen=correctScreen&&s.screen!=screenOff
                        if(s.chapter==0&&s.audible(routeIds))lastCurrent=s
                        if(s.chapter==1&&s.audible(routeIds)&&s.screen!=screenOff&&
                            s.serviceToken==first.serviceToken&&s.session!=first.session){
                            s.routeId?.let(nextVoices::add)
                            if(next==null&&s.cue==0)next=s
                            else if(next!=null&&s.cue==next!!.cue&&s.position-next!!.position>=600L)nextProgress=s
                        }
                        if(!BaseReadAloudService.isRun)break
                        SystemClock.sleep(150)
                    }
                    healthy=correctScreen&&next!=null&&nextProgress!=null&&nextVoices.containsAll(routeIds)
                    val actual=checkNotNull(next)
                    val actualKey=checkNotNull(actual.cacheKey)
                    val actualFile=exactCacheFile(actualKey)
                    check(actualFile.isFile&&actualFile.length()>44)
                    val playedSha=sha(actualFile)
                    if(!crossing){
                        val expected=checkNotNull(expectedFirst)
                        check(actualKey==expected.key&&playedSha==prefetchSha&&actual.routeId==expected.routeId)
                        val expectedVoice=if(expected.routeId==primary.id)"primary" else "role"
                        check(server.rows().count{it.optString("case")==name&&it.optString("voice")==expectedVoice&&
                            it.optString("textDigest")==expected.textDigest}==1)
                    }
                    result.put("firstPlayed",JSONObject().put("key",keyDigest(actualKey)).put("sha256",playedSha)
                        .put("routeId",checkNotNull(actual.routeId)).put("preBoundaryHit",!crossing))
                    check(ai.completed())
                    val promoted=checkNotNull(appDb.aiReadAloudRoleCacheDao.get(key))
                    check(promoted.status==AiReadAloudRoleCache.STATUS_SUCCESS&&promoted.chapterIndex==1&&
                        promoted.bookUrl==imported.characterBookKey())
                    val segments=JSONObject(promoted.segmentsJson).getJSONArray("segments")
                    check((0 until segments.length()).any{idx->segments.getJSONObject(idx).let{
                        it.optString("roleType")=="character"&&it.optLong("characterId")==originalActor.id}})
                    val usage=appDb.aiReadAloudUsageRecordDao.list(bookUrl=bookUrl)
                    val roleCalls=usage.filter{it.type==AiReadAloudUsageRecord.TYPE_ROLE&&it.chapterIndex==1&&it.requestCount>0}
                    check(roleCalls.size==1&&roleCalls.single().requestCount==1&&
                        roleCalls.single().status==AiReadAloudUsageRecord.STATUS_SUCCESS&&roleCalls.single().modelId=="fixture-cold-role")
                    check(usage.sumOf{it.requestCount}==1)
                    check(appDb.bookCharacterDao.getCharacter(originalActor.id)==originalActor&&
                        appDb.bookCharacterDao.relations(imported.characterBookKey())==originalRelations)
                    result.put("promotedRoleCache",true).put("roleUsageRequests",1).put("originalRolesUnchanged",true)
                        .put("nextAudibleRouteIds",JSONArray(nextVoices.toList()))
                    result.put("priorPlayingMs",lastCurrent.receipt.getLong("timeMs"))
                        .put("nextPlayingMs",actual.receipt.getLong("timeMs"))
                        .put("observedBoundaryIntervalMs",actual.receipt.getLong("timeMs")-lastCurrent.receipt.getLong("timeMs"))
                        .put("nextProgressMs",nextProgress?.let{it.position-actual.position}?:JSONObject.NULL)
                        .put("outcome",if(healthy)"COLD_NEXT_PROGRESSED" else "COLD_NEXT_NOT_PROVED")
                    result.put("screenStayedExpected",correctScreen).put("actualAudibleRouteIds",JSONArray(actualVoices.toList()))
                }catch(failure:Throwable){activityFailure=failure;throw failure}
                finally{try{
                    if(!power.isInteractive)setScreen(true)
                    main("stop exact audio owner"){if(BaseReadAloudService.isRunningForBook(bookUrl))ReadAloud.stop(reader)}
                    await("fixture service stopped",12_000){!BaseReadAloudService.isRun&&activeService()==null}
                    result.put("serviceStopped",true);persist()
                    main("normal exact fixture reader finish"){
                        check(ownershipVerified()&&power.isInteractive&&!keyguard.isDeviceSecure&&!keyguard.isKeyguardLocked)
                        check(ReadBook.callBack===reader&&ReadBook.book?.bookUrl==bookUrl&&ReadBook.inBookshelf)
                        check(!reader.isDestroyed&&!reader.isFinishing)
                        reader.finish()
                        check(reader.isFinishing){"Normal reader finish did not start"}
                    }
                    result.put("readerFinishRequested",true);persist()
                }catch(cleanup:Throwable){
                    if(activityFailure!=null)activityFailure!!.addSuppressed(cleanup) else throw cleanup
                }}
            }
        }catch(failure:Throwable){caseFailure=failure;throw failure}
        finally{try{
            result.put("events",events(wallStart)).put("endedMs",SystemClock.elapsedRealtime())
            result.put("healthy",healthy)
            persist()
            if(!power.isInteractive)setScreen(true)
            await("no active playback on cleanup",10_000){!BaseReadAloudService.isRun&&activeService()==null}
            // Require actual Activity destruction AND exact callback detachment.
            // ReadBookActivity.onDestroy() unregisters this reader after super.
            // Neither the model nor the fixture is allowed to fake either.
            val detachStart=SystemClock.elapsedRealtime()
            result.put("readerCallbackDetached",false);persist()
            var lastBlocked:JSONObject?=null
            try{
                await("actual reader callback detached",10_000){
                    main("reader callback ownership"){
                        val current=ReadBook.callBack
                        check(ReadBook.book==null||ReadBook.book?.bookUrl==bookUrl){"Unexpected reader book during fixture disposal"}
                        if(current!=null){
                            lastBlocked=JSONObject().put("sameOriginalReader",current===fixtureReader)
                                .put("isReaderActivity",current is ReadBookActivity)
                                .put("isDestroyed",(current as? ReadBookActivity)?.isDestroyed?:JSONObject.NULL)
                                .put("isFinishing",(current as? ReadBookActivity)?.isFinishing?:JSONObject.NULL)
                            check(current===fixtureReader){"Unexpected callback owner during fixture disposal"}
                        }
                        current==null && fixtureReader?.isDestroyed==true
                    }
                }
            }catch(detach:Throwable){
                try{lastBlocked?.let{result.put("readerDetachBlocked",it)};persist()}
                catch(_:Throwable){detach.addSuppressed(IllegalStateException("Partial detach receipt not persisted"))}
                throw detach
            }
            result.put("readerCallbackDetached",true).put("readerDestroyed",true)
                .put("readerDetachObservedMs",SystemClock.elapsedRealtime()-detachStart);persist()
            main("clear detached exact fixture reader"){
                check(ReadBook.callBack==null&&fixtureReader?.isDestroyed==true)
                check(ReadBook.book==null||ReadBook.book?.bookUrl==bookUrl)
                if(ReadBook.book?.bookUrl==bookUrl){ReadBook.clearTextChapter();ReadBook.book=null}
            }
            await("no owned AI keepalive",10_000){!AiTaskKeepAlive.hasActiveTasksForRestore()}
            val usage=appDb.aiReadAloudUsageRecordDao.list(bookUrl=bookUrl)
            check(usage.all{it.bookUrl==bookUrl&&it.modelId=="fixture-cold-role"})
            usage.forEach{appDb.aiReadAloudUsageRecordDao.delete(it.id)}
            check(appDb.aiReadAloudUsageRecordDao.list(bookUrl=bookUrl).isEmpty())
            book?.let{owned->
                val key=owned.characterBookKey()
                val roleRows=appDb.aiReadAloudRoleCacheDao.listByBook(key)
                check(roleRows.all{it.bookUrl==key})
                roleRows.forEach{appDb.aiReadAloudRoleCacheDao.deleteByKey(it.cacheKey)}
                check(appDb.aiReadAloudRoleCacheDao.listByBook(key).isEmpty())
            }
            roleKeys.forEach{key->appDb.aiReadAloudRoleCacheDao.deleteByKey(key)
                check(appDb.aiReadAloudRoleCacheDao.get(key)==null)}
            actorId?.let{id->
                appDb.bookCharacterDao.getCharacter(id)?.let{actor->
                    check(actor.bookUrl==book?.characterBookKey());appDb.bookCharacterDao.deleteCharacterWithRelations(actor)}
                check(appDb.bookCharacterDao.getCharacter(id)==null)
            }
            (book?:appDb.bookDao.getBook(bookUrl))?.let{owned->
                check(owned.bookUrl==bookUrl)
                appDb.bookChapterDao.getChapterList(owned.bookUrl).forEach{BookHelp.delContent(owned,it)}
                appDb.bookDao.getBook(owned.bookUrl)?.let{check(it.bookUrl==bookUrl);appDb.bookDao.delete(it)}
                check(appDb.bookDao.getBook(bookUrl)==null)
            }
            appDb.httpTTSDao.get(primary.id)?.let{check(it.url==primary.url);appDb.httpTTSDao.delete(it)}
            check(appDb.httpTTSDao.get(primary.id)==null)
            secondary?.let{src->
                appDb.httpTTSDao.get(src.id)?.let{check(it.url==src.url);appDb.httpTTSDao.delete(it)}
                check(appDb.httpTTSDao.get(src.id)==null)
            }
            check(!file.exists()||file.delete())
            check(offline())
            result.put("fixtureRowsRemoved",true);persist()
        }catch(cleanup:Throwable){
            if(caseFailure!=null)caseFailure!!.addSuppressed(cleanup) else throw cleanup
        }}
        return healthy
    }

    @Test fun actualColdNextRolePrefetchAndNaturalHandoff(){
        require(ctx.packageName=="io.legado.app.tts.test"&&ctx.applicationInfo.uid==android.os.Process.myUid())
        require(InstrumentationRegistry.getArguments().getString("readaloud_cold_next_fixture")=="disposable-emulator-only")
        require(Build.VERSION.SDK_INT==36&&(Build.FINGERPRINT.lowercase().contains("generic")||Build.MODEL.lowercase().contains("sdk")))
        check(ownershipVerified()&&offline()&&power.isInteractive&&!keyguard.isDeviceSecure&&!keyguard.isKeyguardLocked)
        check(!AiTaskKeepAlive.hasActiveTasksForRestore())
        check(ReadBook.book==null&&ReadBook.callBack==null&&!BaseReadAloudService.isRun&&!AudioPlayService.isRun)
        check(!out.exists()&&out.mkdirs())
        val pref=ctx.defaultSharedPreferences
        val keys=setOf(PreferKey.syncBookProgress,PreferKey.syncBookProgressPlus,PreferKey.ttsEngine,
            PreferKey.ttsTimer,PreferKey.ttsFollowSys,PreferKey.streamReadAloudAudio,PreferKey.ignoreAudioFocus,
            PreferKey.readAloudWakeLock,PreferKey.readAloudByPage,PreferKey.recordLog,
            PreferKey.readAloudSpeakerLoudnessEnabled,PreferKey.readAloudSpeakerLoudnessStats,
            PreferKey.ttsHttpProbeStates,PreferKey.ttsHttpArchivedSources,PreferKey.ttsVoiceSpeedCorrections,
            PreferKey.aiProviderList,PreferKey.aiModelConfigList,PreferKey.aiCurrentProviderId,PreferKey.aiCurrentModelId,
            PreferKey.aiAskModelId,PreferKey.aiSummaryModelId,PreferKey.aiReadAloudRoleModelId,PreferKey.aiReadAloudRoleBackupModelId,
            PreferKey.aiReadAloudAudioModelId,PreferKey.aiReadAloudAudioBackupModelId,PreferKey.aiAssistantEnabled,
            PreferKey.aiReadAloudRoleEnabled,PreferKey.aiReadAloudNextPreanalysis,PreferKey.aiReadAloudBgmEnabled,
             PreferKey.aiReadAloudRoleMode,PreferKey.aiReadAloudRoleFirstResponseTimeoutSeconds,
            PreferKey.aiReadAloudAutoCreateCharacters,PreferKey.aiReadAloudAutoCreateAvatar,PreferKey.readAloudAutoExpandPlayer)
        val saved=pref.all.filterKeys{it in keys}
        val oldEngine=AppConfig.textReadEngine
        val oldHttp=ReadAloud.httpTTS
        val helpKeys=listOf("readHelpVersion","readMenuHelpVersion")
        val helpSaved=LocalConfig.all.filterKeys{it in helpKeys}
        val cacheDirs=listOf(File(ctx.cacheDir,"httpTTS"),File(ctx.cacheDir,"httpTTS_cache"))
        check(cacheDirs.none{it.exists()&&it.listFiles()?.isNotEmpty()==true})
        val originallyExisting=cacheDirs.associateWith{it.exists()}
        val cases=JSONArray()
        val server=Loopback()
        val ai=ColdRoleLoopback()
        fun persist(){
            File(out,"continuity.json").writeText(JSONObject().put("scope","SYNTHETIC_COLD_NEXT_ROLE_DIAGNOSTIC_ONLY")
                .put("cases",cases).put("requests",JSONArray(server.rows()))
                .put("aiRequests",JSONArray(ai.rows())).put("invalidAiRequests",ai.invalidCount()).toString(2))
        }
        persist()
        var fixtureFailure:Throwable?=null
        try{
            check(AppConfig.aiProviderList.isEmpty()&&AppConfig.aiModelConfigList.isEmpty())
            val provider=AiProviderConfig(name="Fixture local role only",baseUrl="http://127.0.0.1:${ai.port}/cold/v1",apiMode=AI_API_MODE_CHAT_COMPLETIONS)
            check(provider.apiKey.isNullOrBlank()&&provider.headers.isNullOrBlank())
            val model=AiModelConfig(providerId=provider.id,modelId="fixture-cold-role")
            main("isolated playback preferences"){
                pref.edit().putBoolean(PreferKey.syncBookProgress,false).putBoolean(PreferKey.syncBookProgressPlus,false)
                    .putInt(PreferKey.ttsTimer,0).putBoolean(PreferKey.ttsFollowSys,true)
                    .putBoolean(PreferKey.streamReadAloudAudio,false).putBoolean(PreferKey.ignoreAudioFocus,false)
                    .putBoolean(PreferKey.readAloudByPage,false).putBoolean(PreferKey.recordLog,true)
                    .putBoolean(PreferKey.readAloudSpeakerLoudnessEnabled,false)
                    .putBoolean(PreferKey.aiAssistantEnabled,false).putBoolean(PreferKey.aiReadAloudRoleEnabled,false)
                    .putBoolean(PreferKey.aiReadAloudNextPreanalysis,true).putBoolean(PreferKey.aiReadAloudBgmEnabled,false)
                    .putBoolean(PreferKey.aiReadAloudAutoCreateCharacters,false).putBoolean(PreferKey.aiReadAloudAutoCreateAvatar,false)
                    .putBoolean(PreferKey.readAloudAutoExpandPlayer,false).commit()
                // Do not change the existing optional wake-lock preference.
                AppConfig.textReadEngine=TextReadEnginePolicy.NATIVE
                LocalConfig.edit().putInt("readHelpVersion",1).putInt("readMenuHelpVersion",1).commit()
                AppConfig.aiProviderList=listOf(provider)
                AppConfig.aiModelConfigList=listOf(model)
                AppConfig.aiReadAloudRoleMode=AppConfig.AI_READ_ALOUD_ROLE_MODE_FULL
                AppConfig.aiReadAloudRoleFirstResponseTimeoutSeconds=90
                AppConfig.aiReadAloudRoleModelId=model.id
                AppConfig.aiReadAloudRoleBackupModelId=null
            }
            check(AppConfig.aiProviderList==listOf(provider)&&AppConfig.aiModelConfigList==listOf(model))
            check(AppConfig.aiReadAloudRoleBackupModelConfig==null)
            fun exercise(name:String,role:Boolean,off:Boolean,warm:Boolean):Boolean{
                val result=JSONObject().put("wakeLockPreference",pref.getBoolean(PreferKey.readAloudWakeLock,false))
                cases.put(result);persist()
                val pass=runCase(server,ai,name,role,off,warm,result,::persist)
                ai.finish(name)
                return pass
            }
            check(exercise("cold-early",true,false,false))
            check(exercise("cold-crossing",true,true,false))
            persist()
            check(server.rows().none{it.optString("kind")=="ai"||it.optString("kind")=="unexpected"||it.optString("kind")=="server_error"})
            check(ai.invalidCount()==0&&ai.rows().size==2&&ai.rows().all{it.getInt("requestCount")==1&&it.getBoolean("responseComplete")})
        }catch(failure:Throwable){fixtureFailure=failure;throw failure}
        finally{try{
            if(!power.isInteractive)setScreen(true)
            try{ai.close()}finally{server.close()}
            main("restore exact preferences"){
                check(!BaseReadAloudService.isRun&&activeService()==null)
                AppConfig.textReadEngine=oldEngine
                pref.edit().also{e->keys.forEach{e.remove(it)};saved.forEach{(k,v)->when(v){
                    is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v)
                    is Long->e.putLong(k,v);is Float->e.putFloat(k,v);else->error("unexpected scoped pref type")
                }}}.commit()
                LocalConfig.edit().also{e->helpKeys.forEach{e.remove(it)};helpSaved.forEach{(k,v)->if(v is Int)e.putInt(k,v)}}.commit()
                ReadAloud.refreshReadAloudClass();ReadAloud.httpTTS=oldHttp
                check(saved==pref.all.filterKeys{it in keys}){"Scoped preference restoration mismatch"}
                check(helpSaved==LocalConfig.all.filterKeys{it in helpKeys}){"Scoped reader help restoration mismatch"}
            }
            // These two exact cache directories were empty/absent before the
            // disposable fixture and only this stopped local HTTP service used them.
            for(dir in cacheDirs){
                dir.listFiles()?.forEach{check(it.deleteRecursively())}
                if(originallyExisting[dir]==false&&dir.exists())check(dir.delete())
            }
            check(ownershipVerified()&&offline()&&power.isInteractive&&!keyguard.isDeviceSecure&&!keyguard.isKeyguardLocked)
            persist()
        }catch(cleanup:Throwable){
            if(fixtureFailure!=null)fixtureFailure!!.addSuppressed(cleanup) else throw cleanup
        }}
        File(out,"cleanup.txt").writeText("READALOUD_COLD_NEXT_OFFLINE_SCOPED_CLEANUP=PASS\n")
    }
}
