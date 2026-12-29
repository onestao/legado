package io.legado.app.ui.book.read

import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.ui.platform.ViewRootForTest
import androidx.core.app.NotificationManagerCompat
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.constant.BookType
import io.legado.app.data.appDb
import io.legado.app.data.entities.AiReadAloudRoleCache
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.DefaultData
import io.legado.app.help.ai.AiReadAloudRoleService
import io.legado.app.help.ai.AiTaskKeepAlive
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.characterBookKey
import io.legado.app.help.book.isLocal
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.TextReadEnginePolicy
import io.legado.app.help.readaloud.ReadAloudPlaybackState
import io.legado.app.help.readaloud.ReadAloudRoleCueReceipt
import io.legado.app.help.readaloud.ReadAloudRoleIdentity
import io.legado.app.help.readaloud.ReadAloudSpeechPlanner
import io.legado.app.help.readaloud.role.ReadAloudRolePreprocessor
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.speech.SpeechVoiceCatalogRepository
import io.legado.app.help.readaloud.speech.SpeechVoiceGroupRepository
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.lib.permission.PermissionActivity
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.model.localBook.LocalBook
import io.legado.app.service.AudioPlayService
import io.legado.app.service.BaseReadAloudService
import io.legado.app.service.HttpReadAloudService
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

/** One exact synthetic local TXT/current SUCCESS cache and real HttpReadAloudService
 * on a dedicated offline API36 emulator. Positively checks actual Media3 PCM file
 * playback + live receipt + actual reader panel role marker. No AI request,
 * real provider, live user data, paid calls, TTS/plugin/physical phone/acoustic claim. */
@RunWith(AndroidJUnit4::class)
@android.annotation.SuppressLint("UnsafeOptInUsageError")
class PlayerRoleSpeakingDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val power get() = checkNotNull(ctx.getSystemService(PowerManager::class.java))
    private val audio get() = checkNotNull(ctx.getSystemService(AudioManager::class.java))
    private val keyguard get() = checkNotNull(ctx.getSystemService(KeyguardManager::class.java))
    private val out get() = File(ctx.filesDir, "visual-device-instrumentation/player-role-speaking")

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
        val token=InstrumentationRegistry.getArguments().getString("legadoRoleSpeakingOwner")?:return false
        return token.matches(Regex("[a-f0-9]{48}")) && runCatching {
            val marker=File(ctx.dataDir,"player-role-speaking-fixture-owner")
            marker.isFile && !java.nio.file.Files.isSymbolicLink(marker.toPath()) &&
                marker.length()==48L && marker.canonicalFile.parentFile==ctx.dataDir.canonicalFile &&
                marker.readText(Charsets.US_ASCII)==token
        }.getOrDefault(false)
    }

    private fun fixtureOwner(): Boolean = ownershipVerified() && power.isInteractive &&
        !keyguard.isDeviceSecure && !keyguard.isKeyguardLocked && offline()

    private fun field(owner: Class<*>, name: String, target: Any?): Any? =
        owner.getDeclaredField(name).apply { isAccessible = true }.get(target)
    private fun activeService(): BaseReadAloudService? =
        field(BaseReadAloudService::class.java, "activeInstance", null) as? BaseReadAloudService
    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    /** Fixed loopback only. No proxy, credentials, redirect, or provider
     * emulation. Unknown/AI URL is a hard negative, counted and rejected. */
    private class MarkerLoopback : AutoCloseable {
        private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 500 }
        val port get() = socket.localPort
        private val held = CountDownLatch(1)
        private val release = CountDownLatch(1)
        @Volatile private var closed = false
        private val receipts = mutableListOf<JSONObject>()
        private val bodies = mapOf("narrator" to wave(8, 440.0), "role" to wave(20, 660.0))
        val bodyHashes = bodies.mapValues { (_, bytes) -> digest(bytes) }

        private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        private fun wave(seconds: Int, frequency: Double): ByteArray {
            val rate = 24_000; val frames = rate * seconds
            val b = ByteBuffer.allocate(44 + frames * 2).order(ByteOrder.LITTLE_ENDIAN)
            fun four(s: String) { b.put(s.toByteArray(Charsets.US_ASCII)) }
            four("RIFF"); b.putInt(36 + frames * 2); four("WAVE"); four("fmt "); b.putInt(16)
            b.putShort(1.toShort()); b.putShort(1.toShort()); b.putInt(rate); b.putInt(rate * 2)
            b.putShort(2.toShort()); b.putShort(16.toShort()); four("data"); b.putInt(frames * 2)
            repeat(frames) { b.putShort((sin(2 * PI * frequency * it / rate) * 6000).toInt().toShort()) }
            return b.array()
        }
        private fun line(input: InputStream): String {
            val data = ByteArrayOutputStream()
            while (data.size() < 8192) {
                val b = input.read(); check(b >= 0)
                if (b == 10) return data.toString("US-ASCII").trimEnd('\r')
                data.write(b)
            }
            error("loopback header limit")
        }
        private val worker = Thread({
            var requestCount = 0
            while (!closed) {
                val accepted = try { socket.accept() } catch (_: SocketTimeoutException) { continue }
                    catch (_: Exception) { if (!closed) synchronized(receipts) { receipts += JSONObject().put("kind","SERVER_ERROR") }; break }
                try {
                    accepted.use { client ->
                        client.soTimeout = 2500
                        val start = SystemClock.elapsedRealtime()
                        val input = client.getInputStream().buffered()
                        val req = line(input).split(' ', limit = 3)
                        var headerBytes = 0
                        var forbiddenAuthHeader = false
                        while (true) {
                            val h = line(input); if (h.isEmpty()) break
                            headerBytes += h.length; check(headerBytes <= 16384)
                            // Reject any credential-bearing header name, even empty.
                            // Never retain or print its value.
                            if (h.substringBefore(':').trim().lowercase(java.util.Locale.ROOT) in
                                setOf("authorization","proxy-authorization","cookie")) forbiddenAuthHeader = true
                        }
                        val target = req.getOrNull(1).orEmpty()
                        val path = target.substringBefore('?')
                        val q = target.substringAfter('?', "").removePrefix("q=")
                        val unambiguous = target.substringAfter('?', "").startsWith("q=") && q.length in 1..4096 &&
                            '&' !in q && '#' !in q && !Regex("%(?![0-9A-Fa-f]{2})").containsMatchIn(q)
                        val text = if (unambiguous) java.net.URLDecoder.decode(q, "UTF-8") else ""
                        val voice = path.removePrefix("/audio/")
                        val valid = !forbiddenAuthHeader && req.firstOrNull() == "GET" && req.getOrNull(2) == "HTTP/1.1" &&
                            path == "/audio/$voice" && voice in bodies &&
                            text.contains("FIXCURRENT", true) && text.length <= 2048 &&
                            '\uFFFD' !in text && text.none { it.code < 32 } && requestCount < 8
                        requestCount++
                        if (valid && requestCount == 1) { held.countDown(); check(release.await(15, TimeUnit.SECONDS)) }
                        val body = if (valid) bodies.getValue(voice) else ByteArray(0)
                        val code = if (valid) 200 else 403
                        val headers = "HTTP/1.1 "+(if (valid) "200 OK" else "403 Forbidden")+"\r\n"+
                            "Content-Type: "+(if (valid) "audio/wav" else "text/plain")+"\r\n"+
                            "Content-Length: "+body.size+"\r\nConnection: close\r\n\r\n"
                        val complete = try {
                            client.getOutputStream().apply { write(headers.toByteArray(Charsets.US_ASCII)); write(body); flush() }
                            true
                        } catch (_: java.io.IOException) { false }
                        synchronized(receipts) { receipts += JSONObject().put("kind", if(valid) "audio" else "REJECTED")
                            .put("voice", if(valid) voice else "none").put("code", code)
                            .put("startedMs", start).put("endedMs", SystemClock.elapsedRealtime())
                            .put("complete", complete).put("bytes", body.size)
                            .put("waveSha256", if(valid) bodyHashes.getValue(voice) else "")
                            .put("querySha256", if(valid) digest(text.toByteArray(Charsets.UTF_8)) else "") }
                    }
                } catch (_: Exception) { if (!closed) synchronized(receipts) { receipts += JSONObject().put("kind","SERVER_ERROR") } }
            }
        }, "role-marker-loopback").apply { isDaemon=true; start() }
        fun firstHeld() = held.count == 0L && release.count > 0L
        fun releaseFirst() { release.countDown() }
        fun rows() = synchronized(receipts) { receipts.toList() }
        override fun close() {
            closed = true; release.countDown(); socket.close(); worker.join(4_000)
            check(!worker.isAlive)
        }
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

    private fun route(server: MarkerLoopback, voice: String) = HttpTTS(
        id = HttpTTS.nextId { appDb.httpTTSDao.get(it) != null }, name = "Role Marker Fixture $voice",
        url = "http://127.0.0.1:${server.port}/audio/$voice?q={{java.encodeURI(speakText)}}",
        contentType = "audio/wav", synthesisThreadCount = 1,
        speakersJson = JSONArray().put(JSONObject().put("speakerName","Fixture $voice").put("toneID",voice)).toString())

    private data class Actual(val service: HttpReadAloudService, val state: ReadAloudPlaybackState,
                              val receipt: ReadAloudRoleCueReceipt?, val tagReceipt: ReadAloudRoleCueReceipt?, val position: Long, val playing: Boolean,
                              val routeId: Long?, val cacheSha: String?, val audioId: Int, val musicActive: Boolean)
    private fun actual(bookUrl: String): Actual? = main("actual service/Media3 role snapshot") {
        val service = activeService() as? HttpReadAloudService ?: return@main null
        val state = field(BaseReadAloudService::class.java, "floatingPlaybackState", service) as? ReadAloudPlaybackState ?: return@main null
        if (state.bookUrl != bookUrl || !BaseReadAloudService.isRunningForBook(bookUrl)) return@main null
        val delegate = field(HttpReadAloudService::class.java, "exoPlayer\$delegate", service) as Lazy<*>
        val exo = if(delegate.isInitialized()) delegate.value as ExoPlayer else null
        val tag = exo?.currentMediaItem?.localConfiguration?.tag
        val tagReceipt = runCatching { tag?.javaClass?.getDeclaredMethod("getRoleCueReceiptForDisplay")?.apply { isAccessible=true }?.invoke(tag) as? ReadAloudRoleCueReceipt }.getOrNull()
        val route = runCatching { tag?.javaClass?.getDeclaredMethod("getActualRoute")?.apply { isAccessible=true }?.invoke(tag) as? SpeechRoute }.getOrNull()
        val fallback = runCatching { tag?.javaClass?.getDeclaredMethod("isFallback")?.apply { isAccessible=true }?.invoke(tag) as? Boolean }.getOrNull()
        val routeId = route?.takeIf { it.engineType == SpeechRoute.ENGINE_HTTP && fallback == false }?.engineValue?.toLongOrNull()
        val uri = exo?.currentMediaItem?.localConfiguration?.uri
        val cached = uri?.takeIf { it.scheme == "file" }?.path?.let { File(it) }
        val exactCache = cached?.takeIf { it.isFile && it.length() in 45L..1_500_000L &&
            it.canonicalFile.parentFile == File(ctx.cacheDir,"httpTTS").canonicalFile }
        Actual(service,state,BaseReadAloudService.activeRoleCueReceiptForDisplay(),tagReceipt,exo?.currentPosition ?: -1L,
            exo?.isPlaying==true, routeId, exactCache?.let { sha(it.readBytes()) }, exo?.audioSessionId ?: 0, audio.isMusicActive)
    }
    private fun roots(view: View): List<ViewRootForTest> = buildList {
        if (view is ViewRootForTest) add(view)
        else if (view is ViewGroup) for (i in 0 until view.childCount) addAll(roots(view.getChildAt(i)))
    }
    private data class Target(val top: View, val token: android.os.IBinder, val id: Int, val bounds: Rect)
    private fun visibleTarget(reader: ReadBookActivity, tag: String, click: Boolean = false): Target? = main("actual owned panel semantics") {
        if (ReadBook.callBack !== reader || reader.isFinishing || reader.isDestroyed) return@main null
        val top = WindowInspector.getGlobalWindowViews().filter { it.hasWindowFocus() && it.isShown && it.isAttachedToWindow }
            .singleOrNull() ?: return@main null
        val panel = reader.findViewById<ReadAloudPlayerPanel>(R.id.read_aloud_player_panel) ?: return@main null
        if (panel.rootView !== top || !panel.isAttachedToWindow || !panel.isShown) return@main null
        val found = roots(panel).flatMap { owner ->
            val view = owner.view; val clip = Rect(); val window = IntArray(2); val screen = IntArray(2)
            if (!view.isAttachedToWindow || !view.isShown || !view.getLocalVisibleRect(clip) || clip.isEmpty) emptyList()
            else {
                view.getLocationInWindow(window); view.getLocationOnScreen(screen)
                owner.semanticsOwner.getAllSemanticsNodes(false).filter {
                    it.config.getOrNull(SemanticsProperties.TestTag)==tag &&
                        (!click || it.config.getOrNull(SemanticsActions.OnClick)?.action!=null)
                }.mapNotNull { node ->
                    val b=node.boundsInWindow
                    if (b.width<=0 || b.height<=0 || !b.left.isFinite() || !b.top.isFinite()) null
                    else {
                        val rect=Rect(b.left.toInt(),b.top.toInt(),b.right.toInt(),b.bottom.toInt())
                        if (!rect.intersect(Rect(clip).apply { offset(window[0],window[1]) }) || rect.isEmpty) null
                        else Target(top,top.windowToken ?: return@mapNotNull null,node.id,
                            rect.apply { offset(screen[0]-window[0],screen[1]-window[1]) })
                    }
                }
            }
        }
        found.singleOrNull()
    }
    private fun tap(reader: ReadBookActivity, tag: String, timeLimitMs: Long) {
        var prior: Target?=null; var result: Target?=null
        await("stable exact visible role feature",timeLimitMs) {
            val current=visibleTarget(reader,tag,true)
            val ok=current!=null&&current==prior
            if(ok) result=current
            prior=current;ok
        }
        val target=checkNotNull(result)
        check(target==visibleTarget(reader,tag,true)&&target.bounds.width()>20&&target.bounds.height()>20)
        bounded("actual role feature touchscreen") {
            val down=SystemClock.uptimeMillis()
            fun send(action:Int):Boolean {
                val e=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,target.bounds.exactCenterX(),target.bounds.exactCenterY(),0)
                e.source=InputDevice.SOURCE_TOUCHSCREEN
                return try { inst.uiAutomation.injectInputEvent(e,true) } finally { e.recycle() }
            }
            check(send(MotionEvent.ACTION_DOWN));var done=false
            try { SystemClock.sleep(50);check(send(MotionEvent.ACTION_UP));done=true }
            finally { if(!done)runCatching{send(MotionEvent.ACTION_CANCEL)} }
        }
    }
    // Failure-only synthetic UI diagnostics: counts and state, never text or
    // raw reader/role/provider values. No substitute for positive physical tap.
    private fun rolePanelFailure(reader:ReadBookActivity,panel:ReadAloudPlayerPanel):JSONObject {
        val state=panelState(panel)
        val visible=visibleTarget(reader,"player-feature-characters",true)!=null
        return main("bounded owned role panel diagnostics") {
            val focused=WindowInspector.getGlobalWindowViews().filter{it.hasWindowFocus()&&it.isShown&&it.isAttachedToWindow}
            // Classify only known, exact app-owned window types. No raw view,
            // activity name, bounds, displayed text or external app identity.
            fun focusedKind():String {
                val window=focused.singleOrNull()?:return "NONE_OR_MULTIPLE"
                if(window===panel.rootView)return "OWNED_READER"
                var current:Context?=window.context
                repeat(8){
                    val candidate=current?:return "OTHER_OR_UNRESOLVED"
                    if(candidate is PermissionActivity)return "APP_PERMISSION_ACTIVITY"
                    if(candidate===reader)return "OTHER_READER_WINDOW"
                    current=(candidate as? ContextWrapper)?.baseContext?.takeUnless{it===candidate}
                }
                return "OTHER_OR_UNRESOLVED"
            }
            val panelRoots=roots(panel)
            val nodes=panelRoots.flatMap{it.semanticsOwner.getAllSemanticsNodes(false)}
            val feature=nodes.filter{it.config.getOrNull(SemanticsProperties.TestTag)=="player-feature-characters"}
            JSONObject().put("ownedReader",ReadBook.callBack===reader).put("readerFocused",reader.hasWindowFocus())
                .put("focusedWindows",focused.size).put("panelOwnsFocusedWindow",focused.singleOrNull()===panel.rootView)
                .put("focusedWindowKind",focusedKind()).put("readerLifecycle",reader.lifecycle.currentState.name)
                .put("drawOverlaysAllowed",Settings.canDrawOverlays(ctx))
                .put("notificationsEnabled",NotificationManagerCompat.from(ctx).areNotificationsEnabled())
                .put("batteryOptimizationExempt",power.isIgnoringBatteryOptimizations(ctx.packageName))
                .put("floatingBallEnabled",AppConfig.showReadAloudFloatingBall)
                .put("floatingBallRawEnabled",ctx.defaultSharedPreferences.getBoolean(PreferKey.showReadAloudFloatingBall,true))
                .put("panelAttached",panel.isAttachedToWindow).put("panelShown",panel.isShown)
                .put("panelExpanded",state.expanded).put("panelForeground",state.foregroundActive)
                .put("panelPhase",state.panelPhase.name).put("panelRoleEnabled",state.multiRoleEnabled)
                .put("roleDetailVisible",state.roleDetailVisible).put("roleBlocksContent",state.roleBlockingCurrentContent)
                .put("readMenuVisible",state.readMenuVisible).put("panelRootCount",panelRoots.size)
                .put("featureTagCount",feature.size)
                .put("featureClickCount",feature.count{it.config.getOrNull(SemanticsActions.OnClick)?.action!=null})
                .put("exactClippedFeatureVisible",visible)
        }
    }
    private fun settledCapture(name:String, condition:()->Boolean) {
        var stable=0
        await("stable actual $name before capture") {
            val latch=CountDownLatch(1)
            main("actual next frame"){android.view.Choreographer.getInstance().postFrameCallback{latch.countDown()}}
            check(latch.await(3,TimeUnit.SECONDS))
            stable=if(condition())stable+1 else 0
            stable>=3
        }
        capture(name)
        check(condition())
    }
    private fun capture(name:String) {
        val bitmap = bounded("capture $name") { inst.uiAutomation.takeScreenshot() } ?: error("no screenshot")
        try { File(out,"$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) } }
        finally { bitmap.recycle() }
    }
    private fun panelState(panel: ReadAloudPlayerPanel): ReadAloudPlayerPanel.PlayerUiState =
        main("actual unchanged panel state") {
            ReadAloudPlayerPanel::class.java.getDeclaredMethod("getUiState").apply { isAccessible=true }.invoke(panel)
                as ReadAloudPlayerPanel.PlayerUiState
        }

    @Test fun actualLocalPcmRoleSpeakingReceiptAndPlayerMarker() {
        require(ctx.packageName=="io.legado.app.tts.test"&&ctx.applicationInfo.uid==android.os.Process.myUid())
        require(InstrumentationRegistry.getArguments().getString("legadoRoleSpeakingFixture")=="disposable-emulator-only")
        require(Build.VERSION.SDK_INT==36&&(Build.FINGERPRINT.lowercase().contains("generic")||Build.MODEL.lowercase().contains("sdk")))
        check(fixtureOwner()&&!AiTaskKeepAlive.hasActiveTasksForRestore()&&ReadBook.book==null&&ReadBook.callBack==null&&
            !BaseReadAloudService.isRun&&!AudioPlayService.isRun&&!audio.isMusicActive)
        // BaseService checks these on creation. Host must admit only this
        // disposable test package, not interact with a permission Activity.
        fun servicePermissionsReady() {
            check(NotificationManagerCompat.from(ctx).areNotificationsEnabled()) {
                "Exact fixture notifications not admitted"
            }
            check(power.isIgnoringBatteryOptimizations(ctx.packageName)) {
                "Exact fixture battery exemption not admitted"
            }
        }
        servicePermissionsReady()
        check(AppConfig.aiProviderList.isEmpty()&&AppConfig.aiModelConfigList.isEmpty()&&
            TtsPluginManager.allProviders(includeDisabled=true).isEmpty()) { "non-fresh provider admission" }
        check(!out.exists()&&out.mkdirs())
        // DefaultData.upVersion() imports the packaged rows asynchronously on
        // first start. A momentarily empty table is not a fresh baseline.
        // Only the exact same-process asset objects are admissible, no user rows.
        val shipped=DefaultData.httpTTS.map { it.copy() }.sortedBy { it.id }
        check(shipped.map { it.id }.toSet()==setOf(-100L,-29L,1768175007437L)&&shipped.size==3) {
            "unexpected shipped HTTP fixture baseline"
        }
        // The asset omits lastUpdateTime: parsing assigns runtime time.
        // Authenticate every other field against the packaged source, then
        // preserve the exact persisted baseline INCLUDING its timestamp.
        fun matchesShipped(row:HttpTTS)=row.lastUpdateTime>0L&&shipped.any{
            it.id==row.id&&row.copy(lastUpdateTime=it.lastUpdateTime)==it
        }
        var stableBundled=0
        var priorBundled:List<HttpTTS>?=null
        var verifiedBundled:List<HttpTTS>?=null
        await("exact shipped HTTP rows initialized",15_000) {
            val rows=appDb.httpTTSDao.all.sortedBy { it.id }.map{it.copy()}
            check(rows.all(::matchesShipped)) { "non-bundled HTTP row at fixture admission" }
            val complete=rows.size==shipped.size&&rows.map{it.id}==shipped.map{it.id}
            stableBundled=if(complete&&rows==priorBundled)stableBundled+1 else if(complete)1 else 0
            priorBundled=rows
            if(stableBundled>=3)verifiedBundled=rows
            stableBundled>=3
        }
        val bundled=checkNotNull(verifiedBundled)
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
            PreferKey.aiReadAloudAutoCreateCharacters,PreferKey.aiReadAloudAutoCreateAvatar,PreferKey.readAloudAutoExpandPlayer,
            PreferKey.showReadAloudFloatingBall)
        val saved=pref.all.filterKeys{it in keys}
        val archiveBefore=bundled.associate{it.id to TtsEngineMetadataStore.isHttpArchived(it.id)}
        val oldEngine=AppConfig.textReadEngine;val oldHttp=ReadAloud.httpTTS
        check(oldHttp==null||bundled.any{it==oldHttp}) { "unexpected current HTTP route at admission" }
        val helpKeys=listOf("readHelpVersion","readMenuHelpVersion")
        val helpSaved=LocalConfig.all.filterKeys{it in helpKeys}
        val cacheDirs=listOf(File(ctx.cacheDir,"httpTTS"),File(ctx.cacheDir,"httpTTS_cache"))
        check(cacheDirs.none{java.nio.file.Files.isSymbolicLink(it.toPath()) ||
            (it.exists() && (!it.isDirectory || it.listFiles()?.isNotEmpty()!=false))})
        val originallyExisting=cacheDirs.associateWith{it.exists()}
        val roleKeys=mutableListOf<String>()
        val file=File.createTempFile("tts-role-speaking-fixture-",".txt",ctx.cacheDir)
        val uri:Uri; val bookUrl:String
        try {
            file.writeText("第一章 FIXCURRENT marker\nFIXCURRENT Synthetic narrator statement.\nFIXCURRENT Synthetic role statement.\nFIXCURRENT Final narration.\n")
            uri=Uri.fromFile(file);bookUrl=FileDoc.fromUri(uri,false).toString()
            check(appDb.bookDao.getBook(bookUrl)==null&&appDb.aiReadAloudUsageRecordDao.list(bookUrl=bookUrl).isEmpty())
        } catch(t:Throwable) { check(file.delete()); throw t }
        val server=try{MarkerLoopback()}catch(t:Throwable){check(file.delete());throw t}
        var book:Book?=null;var actor:BookCharacter?=null;var reader:ReadBookActivity?=null
        var narratorSource:HttpTTS?=null;var roleSource:HttpTTS?=null
        var primaryFailure:Throwable?=null
        var phase="setup"
        var cleanupPhase="stop"
        var firstFailurePhase:String?=null
        var firstCleanupFailurePhase:String?=null
        var failurePanel:JSONObject?=null
        var readerReadyFailure:JSONObject?=null
        val stages=JSONArray()
        fun persist(){File(out,"receipt.json").writeText(JSONObject().put("scope","ACTUAL_LOCAL_PCM_ROLE_SPEAKING_ONLY")
            .put("stages",stages).put("requests",JSONArray(server.rows()))
            .put("bodyHashes",JSONObject(server.bodyHashes)).apply{
                firstFailurePhase?.let{put("diagnosticPrimaryFailurePhase",it)}
                firstCleanupFailurePhase?.let{put("diagnosticCleanupFailurePhase",it)}
                failurePanel?.let{put("diagnosticPanel",it)}
                readerReadyFailure?.let{put("diagnosticReaderReady",it)}
            }.toString(2))}
        fun record(name:String,s:Actual,marker:Boolean?){
            val r=s.receipt
            stages.put(JSONObject().put("stage",name).put("phase",s.state.phase).put("serviceSession",s.state.sessionId)
                .put("cueIndex",s.state.cueIndex).put("playing",s.playing).put("positionMs",s.position)
                .put("audioSessionId",s.audioId).put("musicActive",s.musicActive).put("actualRouteId",s.routeId?:JSONObject.NULL)
                .put("cachedPcmSha256",s.cacheSha?:JSONObject.NULL).put("receiptPresent",r!=null).put("tagReceiptMatches",r!=null&&s.tagReceipt==r).put("markerVisible",marker?:JSONObject.NULL)
                .put("roleProofDigest",r?.let{sha((it.role.characterBookKey+"|"+it.role.characterId+"|"+it.role.entityUuid).toByteArray(Charsets.UTF_8))}?:JSONObject.NULL)
                .put("planDigest",s.state.planKey.takeIf{it.isNotBlank()}?.let{sha(it.toByteArray(Charsets.UTF_8))}?:JSONObject.NULL)
                .put("cueDigest",s.state.cueKey.takeIf{it.isNotBlank()}?.let{sha(it.toByteArray(Charsets.UTF_8))}?:JSONObject.NULL)
                .put("receiptExact",r?.isExactFor(s.state.bookUrl,s.state.chapterIndex,s.state.chapterUrl,
                    s.state.sessionId,s.state.planKey,s.state.cueIndex,s.state.cueKey)?:false))
            persist()
        }
        try {
            persist()
            val dummy=AiProviderConfig(name="Fixture role cache key only",baseUrl="http://127.0.0.1:${server.port}/forbidden-ai",apiMode=AI_API_MODE_CHAT_COMPLETIONS)
            check(dummy.apiKey.isNullOrBlank()&&dummy.headers.isNullOrBlank())
            val model=AiModelConfig(providerId=dummy.id,modelId="fixture-speaking-cache-key-only")
            phase="archive_exact_bundled"
            check(appDb.httpTTSDao.all.sortedBy{it.id}==bundled)
            check(TtsEngineMetadataStore.archiveHttpSources(bundled,"disposable local fixture isolation"){ id ->
                appDb.httpTTSDao.get(id)?.takeIf{row->bundled.any{it==row}}
            }.getOrThrow()==bundled.size)
            check(bundled.all{TtsEngineMetadataStore.isHttpArchived(it.id)})
            check(appDb.httpTTSDao.all.sortedBy{it.id}==bundled)
            phase="insert_exact_local_routes"
            val primary=route(server,"narrator")
            check(appDb.httpTTSDao.get(primary.id)==null);appDb.httpTTSDao.insert(primary);narratorSource=primary
            val secondary=route(server,"role")
            check(appDb.httpTTSDao.get(secondary.id)==null);appDb.httpTTSDao.insert(secondary);roleSource=secondary
            val localIds=setOf(primary.id,secondary.id)
            val expectedRows=(bundled+listOf(primary,secondary)).sortedBy{it.id}
            fun exactLocalRoutes() {
                val rows=appDb.httpTTSDao.all.sortedBy{it.id}
                check(primary.id!=secondary.id&&rows==expectedRows) { "exact HTTP fixture row mismatch" }
                val active=rows.filterNot{TtsEngineMetadataStore.isHttpArchived(it.id)}
                check(active.map{it.id}.toSet()==localIds&&
                    active.all{it.url.startsWith("http://127.0.0.1:${server.port}/audio/")&&
                        it.header.isNullOrBlank()&&it.loginUrl.isNullOrBlank()&&it.loginCheckJs.isNullOrBlank()}&&
                    bundled.all{TtsEngineMetadataStore.isHttpArchived(it.id)}&&
                    TtsPluginManager.allProviders(includeDisabled=true).isEmpty()) { "non-local route admission" }
                val available=SpeechVoiceCatalogRepository.assignableRoutes(active)+SpeechVoiceGroupRepository.assignableRoutes(active)
                check(available.none{it.engineType==SpeechRoute.ENGINE_PLUGIN||
                    (it.engineType==SpeechRoute.ENGINE_HTTP&&it.engineValue.toLongOrNull()?.let{ id -> id in localIds }!=true)})
                check(available.filter{it.engineType==SpeechRoute.ENGINE_HTTP}.mapNotNull{it.engineValue.toLongOrNull()}.toSet()==localIds)
            }
            exactLocalRoutes()
            phase="local_settings"
            check(AppConfig.aiProviderList.isEmpty()&&AppConfig.aiModelConfigList.isEmpty())
            main("local only settings"){
                pref.edit().putBoolean(PreferKey.syncBookProgress,false).putBoolean(PreferKey.syncBookProgressPlus,false)
                    .putInt(PreferKey.ttsTimer,0).putBoolean(PreferKey.ttsFollowSys,true)
                    .putBoolean(PreferKey.streamReadAloudAudio,false).putBoolean(PreferKey.ignoreAudioFocus,false)
                    .putBoolean(PreferKey.readAloudByPage,false).putBoolean(PreferKey.recordLog,true)
                    .putBoolean(PreferKey.readAloudSpeakerLoudnessEnabled,false)
                    .putBoolean(PreferKey.aiAssistantEnabled,false)
                    .putBoolean(PreferKey.aiReadAloudNextPreanalysis,false).putBoolean(PreferKey.aiReadAloudBgmEnabled,false)
                    .putBoolean(PreferKey.aiReadAloudAutoCreateCharacters,false).putBoolean(PreferKey.aiReadAloudAutoCreateAvatar,false)
                    .putBoolean(PreferKey.readAloudAutoExpandPlayer,false)
                    // This lane tests the in-reader panel, not the optional
                    // system floating ball or its permission Activity.
                    .putBoolean(PreferKey.showReadAloudFloatingBall,false)
                    .putString(PreferKey.ttsEngine,primary.id.toString()).commit()
                AppConfig.textReadEngine=TextReadEnginePolicy.NATIVE
                LocalConfig.edit().putInt("readHelpVersion",1).putInt("readMenuHelpVersion",1).commit()
                // Reader admission precedes role service configuration.
                AppConfig.aiReadAloudRoleEnabled=false
            }
            check(AppConfig.aiProviderList.isEmpty()&&AppConfig.aiModelConfigList.isEmpty()&&
                !AppConfig.aiReadAloudRoleEnabled&&!pref.getBoolean(PreferKey.aiReadAloudRoleEnabled,false)&&
                AppConfig.ttsEngine==primary.id.toString())
            phase="import_local_txt"
            val imported=LocalBook.importFile(uri).also{book=it}
            check(imported.bookUrl==bookUrl)
            imported.charset="UTF-8";imported.tocUrl="^第一章[^\n]*$"
            imported.setTtsEngine(primary.id.toString())
            val chapters=LocalBook.getChapterList(imported)
            check(chapters.size==1&&chapters.single().title.contains("FIXCURRENT"))
            appDb.bookDao.update(imported);appDb.bookChapterDao.insert(*chapters.toTypedArray())
            val entry=Intent(ctx,ReadBookActivity::class.java).putExtra("bookUrl",bookUrl)
                .putExtra("inBookshelf",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            check(fixtureOwner())
            phase="open_exact_reader"
            // Observe only the exact synthetic file/DAO row, never book text,
            // titles, URI contents, paths, activity names or foreign rows.
            fun ownedMetadata():JSONObject = bounded("redacted exact fixture metadata"){
                val stored=appDb.bookDao.getBook(bookUrl)
                val storedChapters=appDb.bookChapterDao.getChapterList(bookUrl)
                JSONObject().put("fileExists",file.exists()).put("fileRegular",file.isFile)
                    .put("fileSymlink",java.nio.file.Files.isSymbolicLink(file.toPath()))
                    .put("fileBytes",file.length())
                    .put("fileParentExact",file.canonicalFile.parentFile==ctx.cacheDir.canonicalFile)
                    .put("daoBookPresent",stored!=null).put("daoBookUrlExact",stored?.bookUrl==bookUrl)
                    .put("daoBookLocal",stored?.isLocal?:JSONObject.NULL)
                    .put("daoBookType",stored?.type?:JSONObject.NULL)
                    .put("daoNotShelfFlag",stored?.type?.let{(it and BookType.notShelf)!=0}?:JSONObject.NULL)
                    .put("daoDurChapterIndex",stored?.durChapterIndex?:JSONObject.NULL)
                    .put("daoTotalChapterNum",stored?.totalChapterNum?:JSONObject.NULL)
                    .put("daoChapterCount",storedChapters.size)
                    .put("daoCharsetExact",stored?.charset=="UTF-8")
                    .put("daoTocMatcherExact",stored?.tocUrl==imported.tocUrl)
            }
            // At most a first and last UI snapshot, irrespective of poll count.
            val readyStart=SystemClock.elapsedRealtime()
            val readyDiagnostic=JSONObject()
            runCatching{ownedMetadata()}.onSuccess{readyDiagnostic.put("beforeOpen",it)}
                .onFailure{readyDiagnostic.put("beforeOpenUnavailable",true)}
            var readySamples=0
            var readyFirst:JSONObject?=null
            var readyLast:JSONObject?=null
            val ownedReader:ReadBookActivity
            try {
                ownedReader=bounded("exact local reader"){inst.startActivitySync(entry) as ReadBookActivity}
                reader=ownedReader
                await("exact native local chapter ready"){main("reader ready"){
                    val focused=ownedReader.hasWindowFocus()
                    val destroyed=ownedReader.isDestroyed
                    val finishing=ownedReader.isFinishing
                    val callback=ReadBook.callBack
                    val currentBook=ReadBook.book
                    val callbackExact=callback===ownedReader
                    val bookExact=currentBook?.bookUrl==bookUrl
                    val shelved=ReadBook.inBookshelf
                    val index=ReadBook.durChapterIndex
                    val textChapter=ReadBook.curTextChapter
                    val complete=textChapter?.isCompleted==true
                    val chapterSize=ReadBook.chapterSize
                    val ready=focused&&!destroyed&&!finishing&&callbackExact&&bookExact&&shelved&&
                        index==0&&complete&&chapterSize==1
                    val sample=JSONObject().put("elapsedMs",SystemClock.elapsedRealtime()-readyStart)
                        .put("windowFocused",focused).put("destroyed",destroyed).put("finishing",finishing)
                        .put("lifecycle",ownedReader.lifecycle.currentState.name)
                        .put("callbackPresent",callback!=null).put("callbackExact",callbackExact)
                        .put("bookPresent",currentBook!=null).put("bookUrlExact",bookExact)
                        .put("inBookshelf",shelved).put("chapterIndex",index)
                        .put("textChapterPresent",textChapter!=null).put("textChapterCompleted",complete)
                        .put("chapterSize",chapterSize).put("allConditionsReady",ready)
                    readySamples++
                    if(readyFirst==null)readyFirst=sample
                    readyLast=sample
                    ready
                }}
            } catch(t:Throwable) {
                // Keep the observed primary exception; diagnostics are optional.
                readerReadyFailure=readyDiagnostic.put("sampleCount",readySamples)
                    .put("elapsedMs",SystemClock.elapsedRealtime()-readyStart)
                    .put("first",readyFirst?:JSONObject.NULL).put("last",readyLast?:JSONObject.NULL)
                runCatching{ownedMetadata()}.onSuccess{readerReadyFailure?.put("afterFailure",it)}
                    .onFailure{readerReadyFailure?.put("afterFailureUnavailable",true)}
                throw t
            }
            phase="local_role_settings_after_reader_ready"
            main("exact role cache owner settings"){
                AppConfig.aiProviderList=listOf(dummy);AppConfig.aiModelConfigList=listOf(model)
                AppConfig.aiReadAloudRoleMode=AppConfig.AI_READ_ALOUD_ROLE_MODE_FULL
                AppConfig.aiReadAloudRoleFirstResponseTimeoutSeconds=90
                AppConfig.aiReadAloudRoleModelId=model.id;AppConfig.aiReadAloudRoleBackupModelId=null
                // Provider-only sync with zero models clears the role flag.
                // Set it only after the complete exact model owner exists.
                AppConfig.aiReadAloudRoleEnabled=true
            }
            check(AppConfig.aiProviderList==listOf(dummy)&&AppConfig.aiModelConfigList==listOf(model)&&
                AppConfig.aiReadAloudRoleModelConfig==model&&AppConfig.aiReadAloudRoleBackupModelConfig==null&&
                AppConfig.aiReadAloudRoleEnabled&&pref.getBoolean(PreferKey.aiReadAloudRoleEnabled,false)&&
                AppConfig.ttsEngine==primary.id.toString())
            val key=imported.characterBookKey()
            check(appDb.bookCharacterDao.characters(key).isEmpty()&&appDb.bookCharacterDao.relations(key).isEmpty())
            val who=BookCharacter(bookUrl=key,name="Role marker actor",gender=BookCharacter.GENDER_MALE,
                speechRouteJson=SpeechRoute(engineType=SpeechRoute.ENGINE_HTTP,engineValue=secondary.id.toString(),
                    speakerName="Fixture role",toneID="role",source=SpeechRoute.SOURCE_MANUAL).toJson(),
                entityUuid=BookCharacter.newEntityUuid())
            who.id=appDb.bookCharacterDao.insertCharacter(who)
            actor=who
            actor=checkNotNull(appDb.bookCharacterDao.getCharacter(who.id))
            val chapter=main("exact current native chapter"){checkNotNull(ReadBook.curTextChapter)}
            phase="seed_current_success_cache"
            seedRoleCache(imported,chapter,who,roleKeys)
            val cacheBefore=checkNotNull(appDb.aiReadAloudRoleCacheDao.get(roleKeys.single()))
            phase="prove_exact_seeded_role_plan"
            check(AppConfig.aiReadAloudRoleEnabled&&pref.getBoolean(PreferKey.aiReadAloudRoleEnabled,false)&&
                AppConfig.aiReadAloudRoleModelConfig==model)
            val expectedRole=ReadAloudRoleIdentity(key,who.id,who.entityUuid)
            val planned=ReadAloudSpeechPlanner.build(key,chapter,chapter.buildReadAloudCues(false),
                multiRoleEnabled=true,roleCacheKey=cacheBefore.cacheKey)
            check(planned.items.firstOrNull()?.narrator==true&&planned.items.any{!it.narrator&&
                it.roleIdentityForDisplay==expectedRole&&it.route?.engineType==SpeechRoute.ENGINE_HTTP&&
                it.route?.engineValue==secondary.id.toString()}) { "seeded cache did not project exact role route" }
            check(planned.items.all{it.narrator||it.roleIdentityForDisplay==expectedRole})
            check(server.rows().isEmpty()&&!audio.isMusicActive&&fixtureOwner())
            phase="start_exact_local_service"
            exactLocalRoutes()
            check(!AppConfig.showReadAloudFloatingBall&&!pref.getBoolean(PreferKey.showReadAloudFloatingBall,true))
            main("start real explicit local service"){
                servicePermissionsReady()
                check(!AppConfig.showReadAloudFloatingBall&&!pref.getBoolean(PreferKey.showReadAloudFloatingBall,true))
                check(ReadAloud.refreshReadAloudClass()==HttpReadAloudService::class.java&&ReadAloud.httpTTS?.id==primary.id&&ReadAloud.httpTTS?.url==primary.url)
                ReadAloud.play(ownedReader,play=true,pageIndex=0,startPos=0)
            }
            phase="held_first_response"
            await("held first local response and preparing/buffering",12_000){
                val s=actual(bookUrl)
                server.firstHeld()&&s!=null&&!s.playing&&s.receipt==null&&
                    s.state.phase in setOf(ReadAloudPlaybackState.PHASE_PREPARING,ReadAloudPlaybackState.PHASE_BUFFERING)
            }
            record("held-before-audio",checkNotNull(actual(bookUrl)),null)
            phase="open_actual_role_sheet"
            val panel=main("real player panel"){checkNotNull(ownedReader.findViewById<ReadAloudPlayerPanel>(R.id.read_aloud_player_panel)).also{it.openFromBottom(force=true)}}
            val marker="chapter-role-speaking:character:${who.id}"
            val roleRow="chapter-role:character:${who.id}"
            try {
                // Keep audio preparation genuinely held while opening the
                // owned panel; never race a short WAV with UI discovery.
                await("expanded exact owned player while first response held",4_000){
                    val ui=panelState(panel)
                    val owner=ui.roleSheetOwner
                    server.firstHeld()&&server.rows().isEmpty()&&ui.foregroundActive&&ui.expanded&&
                        ui.panelPhase==ReadAloudPlayerPanel.PanelPhase.Expanded&&ui.multiRoleEnabled&&
                        !ui.roleDetailVisible&&!ui.roleBlockingCurrentContent&&!ui.readMenuVisible&&
                        owner!=null&&owner.bookUrl==bookUrl&&owner.characterBookKey==key&&owner.chapterIndex==0&&
                        owner.chapterUrl==chapter.chapter.url&&owner.chapterKey==ui.chapterKey&&owner.isValid()&&
                        expectedRole in ui.roleSheetOccurrences
                }
                tap(ownedReader,"player-feature-characters",3_000)
                await("actual exact role row while first response held",3_000){
                    server.firstHeld()&&server.rows().isEmpty()&&visibleTarget(ownedReader,roleRow)!=null
                }
                check(server.firstHeld()&&server.rows().isEmpty()&&actual(bookUrl)?.let{!it.playing&&it.receipt==null}==true)
            } catch(t:Throwable) {
                failurePanel=runCatching{rolePanelFailure(ownedReader,panel)}.getOrNull()
                throw t
            } finally {
                // Always release, including before the outer finally stops
                // the real service. A failed admission cannot hold a socket.
                server.releaseFirst()
            }
            fun positive(value:Actual?):Boolean{
                val s=value?:return false
                val r=s.receipt?:return false
                return s.playing&&s.musicActive&&s.audioId>0&&s.position>=100&&s.routeId==secondary.id&&
                    s.cacheSha==server.bodyHashes["role"]&&s.state.phase==ReadAloudPlaybackState.PHASE_PLAYING&&
                    r.role==expectedRole&&s.tagReceipt==r&&s.state.roleCueReceiptForDisplay==r&&r.isExactFor(s.state.bookUrl,s.state.chapterIndex,s.state.chapterUrl,s.state.sessionId,
                        s.state.planKey,s.state.cueIndex,s.state.cueKey)&&s.state.bookUrl==bookUrl&&s.state.chapterIndex==0&&
                    main("exact actual planned role item") { s.service.speechItems.getOrNull(s.state.cueIndex)?.let{
                        !it.narrator&&it.cue.key==r.cueKey&&it.roleIdentityForDisplay==expectedRole}==true }&&
                    panelState(panel).roleSpeakingReceipt==r&&visibleTarget(ownedReader,marker)!=null
            }
            phase="playing_exact_role_marker"
            await("actual local PCM exact role marker",25_000){positive(actual(bookUrl))}
            val first=checkNotNull(actual(bookUrl));check(positive(first))
            SystemClock.sleep(350);val second=checkNotNull(actual(bookUrl))
            check(positive(second)&&second.receipt==first.receipt&&second.position>first.position)
            val positiveReceipt=checkNotNull(second.receipt)
            record("playing-exact-role",second,true);settledCapture("01-playing-role"){positive(actual(bookUrl))}
            val exactOwner=PlayerRoleSheetOwner(bookUrl,key,0,positiveReceipt.chapterUrl,"$bookUrl:0")
            fun gated(owner:PlayerRoleSheetOwner,plan:String=positiveReceipt.planKey,cue:Int=positiveReceipt.cueIndex,
                      session:Long=positiveReceipt.sessionId,role:ReadAloudRoleIdentity=expectedRole)=
                currentPlayerRoleReceipt(owner,true,positiveReceipt,bookUrl,0,positiveReceipt.chapterUrl,session,
                    plan,cue,positiveReceipt.cueKey,true,false,positiveReceipt.planKey,positiveReceipt.cueKey,role)
            assertEquals(positiveReceipt,gated(exactOwner))
            assertNull(gated(exactOwner.copy(bookUrl="fixture-foreign-owner")))
            assertNull(gated(exactOwner.copy(chapterUrl="fixture-stale-chapter")))
            assertNull(gated(exactOwner,plan="fixture-stale-plan"))
            assertNull(gated(exactOwner,cue=positiveReceipt.cueIndex+1))
            assertNull(gated(exactOwner,session=positiveReceipt.sessionId+1))
            assertNull(gated(exactOwner,role=expectedRole.copy(entityUuid=BookCharacter.newEntityUuid())))
            phase="pause_exact_role"
            main("pause exact actual service"){ReadAloud.pause(ownedReader)}
            await("actual paused service marker absent"){
                val s=actual(bookUrl);s!=null&&!s.playing&&s.state.phase==ReadAloudPlaybackState.PHASE_PAUSED&&
                    s.receipt==null&&panelState(panel).roleSpeakingReceipt==null&&
                    visibleTarget(ownedReader,roleRow)!=null&&visibleTarget(ownedReader,marker)==null
            }
            record("paused-no-marker",checkNotNull(actual(bookUrl)),false);settledCapture("02-paused-role"){
                val s=actual(bookUrl);s!=null&&!s.playing&&s.state.phase==ReadAloudPlaybackState.PHASE_PAUSED&&s.receipt==null&&
                    panelState(panel).roleSpeakingReceipt==null&&visibleTarget(ownedReader,roleRow)!=null&&visibleTarget(ownedReader,marker)==null
            }
            phase="resume_exact_role"
            main("resume exact actual service"){ReadAloud.resume(ownedReader)}
            await("actual resumed local PCM exact role marker"){positive(actual(bookUrl))}
            record("resumed-role",checkNotNull(actual(bookUrl)),true);settledCapture("03-resumed-role"){positive(actual(bookUrl))}
            phase="seek_exact_narrator"
            val narrator=main("exact current plan narrator cue"){checkNotNull(activeService()).speechItems.first{it.narrator}}
            main("explicit actual seek narrator"){
                ReadAloud.moveToCue(ownedReader,narrator.index,narrator.cue.chapterPosition,expectedChapterIndex=0,play=true)
            }
            await("actual local narrator playing old role marker absent"){
                val s=actual(bookUrl);s!=null&&s.playing&&s.musicActive&&s.state.cueIndex==narrator.index&&
                    s.routeId==primary.id&&s.cacheSha==server.bodyHashes["narrator"]&&s.receipt==null&&
                    panelState(panel).roleSpeakingReceipt==null&&visibleTarget(ownedReader,roleRow)!=null&&visibleTarget(ownedReader,marker)==null
            }
            record("narrator-seek-no-marker",checkNotNull(actual(bookUrl)),false);settledCapture("04-narrator-no-marker"){
                val s=actual(bookUrl);s!=null&&s.playing&&s.state.cueIndex==narrator.index&&s.routeId==primary.id&&s.receipt==null&&
                    panelState(panel).roleSpeakingReceipt==null&&visibleTarget(ownedReader,roleRow)!=null&&visibleTarget(ownedReader,marker)==null
            }
            phase="final_scoped_readback"
            exactLocalRoutes()
            check(appDb.bookCharacterDao.getCharacter(who.id)==actor&&appDb.bookCharacterDao.relations(key).isEmpty())
            check(appDb.aiReadAloudRoleCacheDao.get(roleKeys.single())==cacheBefore)
            check(appDb.aiReadAloudUsageRecordDao.list(bookUrl=bookUrl).sumOf{it.requestCount}==0)
            check(server.rows().filter{it.optString("kind")=="audio"}.any{it.optString("voice")=="role"&&it.optBoolean("complete")})
            check(fixtureOwner())
        } catch(t:Throwable) {
            primaryFailure=t
            firstFailurePhase=phase
            runCatching{persist()}
            throw t
        } finally {
            try {
            cleanupPhase="stop_exact_service"
            server.releaseFirst()
            try {
            reader?.let{ownedReader->
                main("stop only exact synthetic audio"){
                    if(BaseReadAloudService.isRunningForBook(bookUrl)) ReadAloud.stop(ownedReader)
                }
                await("exact synthetic service stopped",12_000){!BaseReadAloudService.isRun&&activeService()==null}
                check(fixtureOwner())
                main("finish exact synthetic reader"){
                    check(ReadBook.callBack===ownedReader&&ReadBook.book?.bookUrl==bookUrl)
                    if(!ownedReader.isFinishing&&!ownedReader.isDestroyed)ownedReader.finish()
                }
                await("actual exact reader detached",12_000){main("detached"){
                    check(ReadBook.book==null||ReadBook.book?.bookUrl==bookUrl)
                    ReadBook.callBack==null&&ownedReader.isDestroyed}}
                main("clear only detached fixture reader"){
                    check(ReadBook.callBack==null&&ownedReader.isDestroyed)
                    if(ReadBook.book?.bookUrl==bookUrl){ReadBook.clearTextChapter();ReadBook.book=null}
                }
            }
            check(!BaseReadAloudService.isRun&&activeService()==null&&fixtureOwner())
            } finally { server.close() }
            cleanupPhase="no_pending_fixture_ai"
            await("no fixture AI keepalive",10_000){!AiTaskKeepAlive.hasActiveTasksForRestore()}
            // Once the exact service/reader is stopped and the owner is
            // proven, keep independent cleanup steps going. Never touch an
            // unexpected row; a row mismatch must not strand scoped prefs.
            var cleanupError:Throwable?=null
            fun cleanupStep(name:String,block:()->Unit) {
                cleanupPhase=name
                try {
                    check(fixtureOwner()&&!BaseReadAloudService.isRun&&activeService()==null)
                    block()
                } catch(t:Throwable) {
                    if(firstCleanupFailurePhase==null)firstCleanupFailurePhase=name
                    val prior=cleanupError
                    if(prior==null)cleanupError=t else prior.addSuppressed(t)
                    runCatching{persist()}
                }
            }
            var zeroAiUsage=false
            cleanupStep("owned_usage") {
                val usage=appDb.aiReadAloudUsageRecordDao.list(bookUrl=bookUrl)
                check(usage.all{it.bookUrl==bookUrl&&it.modelId=="fixture-speaking-cache-key-only"})
                zeroAiUsage=usage.sumOf{it.requestCount}==0
                usage.forEach{appDb.aiReadAloudUsageRecordDao.delete(it.id)}
                check(appDb.aiReadAloudUsageRecordDao.list(bookUrl=bookUrl).isEmpty())
            }
            cleanupStep("owned_role_cache") {
                roleKeys.forEach{cacheKey->
                    appDb.aiReadAloudRoleCacheDao.get(cacheKey)?.let{check(it.bookUrl==book?.characterBookKey());appDb.aiReadAloudRoleCacheDao.deleteByKey(cacheKey)}
                    check(appDb.aiReadAloudRoleCacheDao.get(cacheKey)==null)
                }
                actor?.let{ownedActor->
                    appDb.bookCharacterDao.getCharacter(ownedActor.id)?.let{check(it.bookUrl==ownedActor.bookUrl&&it.entityUuid==ownedActor.entityUuid);appDb.bookCharacterDao.deleteCharacter(it)}
                    check(appDb.bookCharacterDao.getCharacter(ownedActor.id)==null)
                }
            }
            cleanupStep("owned_book_file") {
                (book?:appDb.bookDao.getBook(bookUrl))?.let{owned->
                    val ownedKey=owned.characterBookKey()
                    check(owned.bookUrl==bookUrl&&appDb.aiReadAloudRoleCacheDao.listByBook(ownedKey).isEmpty()&&
                        appDb.bookCharacterDao.characters(ownedKey).isEmpty()&&appDb.bookCharacterDao.relations(ownedKey).isEmpty())
                    appDb.bookChapterDao.getChapterList(bookUrl).forEach{BookHelp.delContent(owned,it)}
                    appDb.bookDao.getBook(bookUrl)?.let{check(it.bookUrl==bookUrl);appDb.bookDao.delete(it)}
                }
                check(appDb.bookDao.getBook(bookUrl)==null)
                check(!file.exists()||file.delete())
            }
            cleanupStep("owned_http_rows") {
                listOfNotNull(narratorSource,roleSource).forEach{src->
                    appDb.httpTTSDao.get(src.id)?.let{check(it.url==src.url);appDb.httpTTSDao.delete(it)}
                    check(appDb.httpTTSDao.get(src.id)==null)
                }
                check(appDb.httpTTSDao.all.sortedBy{it.id}==bundled) {
                    "bundled rows changed or unexpected HTTP rows after exact fixture-ID cleanup"
                }
            }
            cleanupStep("restore_scoped_preferences") {
                main("restore exact scoped preferences"){
                    AppConfig.textReadEngine=oldEngine
                    pref.edit().also{e->keys.forEach{e.remove(it)};saved.forEach{(k,v)->when(v){
                        is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v)
                        is Long->e.putLong(k,v);is Float->e.putFloat(k,v);else->error("unexpected scoped pref type")
                    }}}.commit()
                    LocalConfig.edit().also{e->helpKeys.forEach{e.remove(it)};helpSaved.forEach{(k,v)->if(v is Int)e.putInt(k,v)}}.commit()
                    ReadAloud.refreshReadAloudClass();ReadAloud.httpTTS=oldHttp
                    check(saved==pref.all.filterKeys{it in keys})
                    check(helpSaved==LocalConfig.all.filterKeys{it in helpKeys})
                }
                check(bundled.all{TtsEngineMetadataStore.isHttpArchived(it.id)==archiveBefore[it.id]})
                check(appDb.httpTTSDao.all.sortedBy{it.id}==bundled)
            }
            cleanupStep("owned_cache_files") {
                // Same known initially empty fixture-only cache dirs as prior cold-next.
                for(dir in cacheDirs){
                    check(!java.nio.file.Files.isSymbolicLink(dir.toPath()))
                    dir.listFiles()?.forEach{check(it.isFile&&!java.nio.file.Files.isSymbolicLink(it.toPath())&&
                        it.canonicalFile.parentFile==dir.canonicalFile);check(it.delete())}
                    if(originallyExisting[dir]==false&&dir.exists())check(dir.delete())
                }
            }
            cleanupStep("request_audit") {
                check(zeroAiUsage&&server.rows().all{it.optString("kind")=="audio"&&it.optInt("code")==200})
                // No request-count success claim on an earlier failed phase.
                if(primaryFailure==null) check(server.rows().size in 2..8)
            }
            persist()
            cleanupError?.let { throw it }
            File(out,"cleanup.txt").writeText("exact_fixture_service_stopped=1\nexact_fixture_rows_removed=1\nscoped_preferences_restored=1\nno_ai_requests=1\n")
            } catch(cleanup:Throwable) {
                if(firstCleanupFailurePhase==null)firstCleanupFailurePhase=cleanupPhase
                runCatching{persist()}
                if(primaryFailure!=null) primaryFailure!!.addSuppressed(cleanup) else throw cleanup
            }
        }
    }
}
