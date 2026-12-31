package io.legado.app.model

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.AiReadAloudRoleCache
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.ai.AiReadAloudRoleService
import io.legado.app.help.ai.AiTaskKeepAlive
import io.legado.app.help.book.characterBookKey
import io.legado.app.help.book.BookHelp
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.TextReadEnginePolicy
import io.legado.app.help.readaloud.plugin.TtsVoicePackRepository
import io.legado.app.help.readaloud.plugin.FileTtsHostAdapter
import io.legado.app.help.readaloud.plugin.file.android.AndroidKeystoreSecretKeyProvider
import io.legado.app.help.readaloud.plugin.file.android.FileTtsStorageLayout
import io.legado.app.help.readaloud.ReadAloudPlaybackState
import io.legado.app.help.readaloud.role.ReadAloudRolePreprocessor
import io.legado.app.help.readaloud.speech.ReadAloudOfflinePolicy
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.storage.RestorePendingArchives
import io.legado.app.model.localBook.LocalBook
import io.legado.app.service.AudioPlayService
import io.legado.app.service.BaseReadAloudService
import io.legado.app.service.HttpReadAloudService
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.book.read.page.entities.buildReadAloudCues
import io.legado.app.ui.book.read.page.entities.TextChapter
import io.legado.app.ui.main.ai.AiModelConfig
import io.legado.app.ui.main.ai.AiProviderConfig
import io.legado.app.ui.main.ai.AI_API_MODE_CHAT_COMPLETIONS
import io.legado.app.utils.FileDoc
import io.legado.app.utils.GSON
import io.legado.app.utils.MD5Utils
import io.legado.app.utils.defaultSharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.KeyStore
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger

/**
 * Review-HOLD OFF03 R3/A1 device witness. Actual native reader, service, real platform
 * TTS, no injected service/policy/voice state. Only read-only diagnostic Exo tag
 * observation (same exact fields as previous actual continuity fixture).
 * Two separately owned disposable guests: "local" with a real verified voice,
 * "no-local" with no installed TTS services or offline APK resources.
 */
@RunWith(AndroidJUnit4::class)
class ReadAloudOfflineDeviceTest {
    private val inst=InstrumentationRegistry.getInstrumentation()
    private val ctx=inst.targetContext.applicationContext
    private val args=InstrumentationRegistry.getArguments()
    private val audio get()=ctx.getSystemService(AudioManager::class.java)!!
    private fun <T> main(block:()->T):T {
        val task=FutureTask(Callable{block()})
        inst.runOnMainSync(task)
        return task.get(6,TimeUnit.SECONDS)
    }
    private fun shell(command:String):String {
        val pipe=inst.uiAutomation.executeShellCommand("$command && printf '\\nOFF03_OK\\n'")
        val task=FutureTask(Callable {
            ParcelFileDescriptor.AutoCloseInputStream(pipe).use {
                val output=java.io.ByteArrayOutputStream();val buffer=ByteArray(4096)
                while(true){val n=it.read(buffer);if(n<0)break;check(output.size()+n<=65536);output.write(buffer,0,n)}
                output.toString("UTF-8").trim()
            }
        })
        Thread(task,"off03-readonly-shell").apply{isDaemon=true;start()}
        val text=try{task.get(8,TimeUnit.SECONDS)}finally{runCatching{pipe.close()}}
        check(text.endsWith("OFF03_OK"))
        return text.removeSuffix("OFF03_OK").trim()
    }
    private fun offline(){
        check(shell("settings get global airplane_mode_on")=="1")
        check(shell("ip -4 route show table all").lineSequence().none{it.trimStart().startsWith("default ")})
        check(shell("ip -6 route show table all").lineSequence().none{it.trimStart().startsWith("default ")})
        check(checkNotNull(ctx.getSystemService(ConnectivityManager::class.java)).activeNetwork==null)
    }
    private fun defaultRoot()=File(ctx.noBackupFilesDir.canonicalFile,FileTtsStorageLayout.DEFAULT_NO_BACKUP_SUBDIR)
    private fun defaultHostStructure():Map<String,Long>{
        val snapshot=FileTtsHostAdapter.initializationSnapshot()
        check(snapshot.initialized&&snapshot.publishedCount==0)
        val root=defaultRoot()
        val expected=mapOf("" to setOf("writer.lock","repo","secrets"),
            "repo" to setOf("blobs","staging"),"repo/blobs" to emptySet<String>(),
            "repo/staging" to emptySet<String>(),"secrets" to emptySet<String>())
        val structure=expected.mapValues{(relative,names)->
            val dir=if(relative.isEmpty())root else File(root,relative)
            check(dir.absoluteFile==dir.canonicalFile&&dir.isDirectory)
            check(dir.list()?.toSet()==names){"unexpected default file TTS host structure"}
            dir.lastModified()
        }
        val lease=File(root,"writer.lock")
        check(lease.absoluteFile==lease.canonicalFile&&lease.isFile&&lease.length()==0L)
        check(!KeyStore.getInstance(AndroidKeystoreSecretKeyProvider.ANDROID_KEYSTORE).apply{load(null)}
            .containsAlias(AndroidKeystoreSecretKeyProvider.DEFAULT_KEY_ALIAS))
        return structure
    }
    private fun gate():Triple<String,String,Map<String,Long>>{
        assumeTrue("explicit OFF03 isolated fixture opt-in",args.containsKey("off03_fixture"))
        check(args.getString("off03_fixture")=="disposable-emulator-only")
        check(args.getString("off03_host_mode")=="integrated-a1-prelaunch-v1")
        val owner=args.getString("off03_owner").orEmpty();check(owner.matches(Regex("[a-f0-9]{48}")))
        val scenario=args.getString("off03_case").orEmpty();check(scenario in setOf("local","no-local"))
        check(ctx.packageName=="io.legado.app.tts.test"&&inst.context.packageName==ctx.packageName+".test"&&ctx.applicationInfo.uid==Process.myUid())
        check(ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0)
        check(Build.VERSION.SDK_INT==36&&args.getString("off03_fingerprint")==Build.FINGERPRINT)
        check(shell("getprop ro.kernel.qemu")=="1"&&shell("am get-current-user")=="0")
        offline()
        val marker=File(File(ctx.applicationInfo.dataDir).canonicalFile,"off03-fixture-owner")
        check(marker.absoluteFile==marker.canonicalFile&&marker.isFile&&marker.length()==48L&&marker.readText(Charsets.US_ASCII)==owner)
        // Separately host-attested: fresh install, default path absent before first launch.
        val prelaunch=File(marker.parentFile,"off03-fixture-prelaunch")
        val expected="integrated-a1-prelaunch-v1\n"+owner
        check(prelaunch.absoluteFile==prelaunch.canonicalFile&&prelaunch.isFile&&
            prelaunch.length()==expected.length.toLong()&&prelaunch.readText(Charsets.US_ASCII)==expected)
        check(!BaseReadAloudService.isRun&&!AudioPlayService.isRun&&ReadBook.book==null&&ReadBook.curTextChapter==null&&ReadBook.callBack==null)
        check(!AiTaskKeepAlive.hasActiveTasksForRestore())
        check(appDb.bookDao.allBookCount==0&&appDb.bookSourceDao.allCount()==0&&RestorePendingArchives.list(ctx).isEmpty())
        check(LocalConfig.all["password"].let{it==null||it is String&&it.isBlank()})
        val raw=ctx.defaultSharedPreferences.all
        check(listOf(PreferKey.aiProviderList,PreferKey.aiModelConfigList,PreferKey.aiModelList).all{key->raw[key].let{it==null||it is String&&(it.isBlank()||it.trim()=="[]")}})
        check(appDb.httpTTSDao.all.isEmpty()&&appDb.bookCharacterDao.allCharacters().isEmpty()&&
            appDb.bookCharacterDao.allRelations().isEmpty()&&appDb.aiReadAloudRoleCacheDao.all().isEmpty())
        check(TtsVoicePackRepository.safeAllSpeakers().isEmpty())
        check(ctx.contentResolver.persistedUriPermissions.isEmpty())
        await("automatic A1 default host ready",15000L){
            val snapshot=FileTtsHostAdapter.initializationSnapshot()
            check(snapshot.publishedCount==0)
            snapshot.initialized
        } // read-only; never ensureReady or managementList
        val defaultBefore=defaultHostStructure()
        offline()
        check(listOf("httpTTS","httpTTS_cache").all{leaf->
            val dir=File(ctx.cacheDir.canonicalFile,leaf)
            dir.absoluteFile==dir.canonicalFile&&(!dir.exists()||dir.isDirectory&&dir.list()?.isEmpty()==true)
        })
        return Triple(owner,scenario,defaultBefore)
    }
    private class Sentinel:AutoCloseable{
        private val server=ServerSocket(0,8,InetAddress.getByName("127.0.0.1")).apply{soTimeout=300}
        val port get()=server.localPort
        val connections=AtomicInteger()
        @Volatile private var closed=false
        private val worker=Thread({
            while(!closed){
                try{server.accept().use{connections.incrementAndGet()}}
                catch(_:SocketTimeoutException){}
                catch(_:Exception){if(!closed)connections.incrementAndGet();break}
            }
        },"off03-deny-loopback").apply{isDaemon=true;start()}
        override fun close(){closed=true;server.close();worker.join(3000);check(!worker.isAlive)}
    }
    private fun await(label:String, timeout:Long=20000, predicate:()->Boolean){
        val end=SystemClock.elapsedRealtime()+timeout
        while(SystemClock.elapsedRealtime()<end){if(predicate())return;SystemClock.sleep(100)}
        error("OFF03 did not observe "+label)
    }
    private fun installedEngines():Set<String> =
        ctx.packageManager.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE),0)
            .mapNotNull{it.serviceInfo?.packageName}.toSet()

    private fun nonSilentPcmWav(file:File):Boolean {
        if(!file.isFile||file.length() !in 45..(4L*1024*1024))return false
        val bytes=file.readBytes()
        if(String(bytes,0,4,Charsets.US_ASCII)!="RIFF"||String(bytes,8,4,Charsets.US_ASCII)!="WAVE")return false
        val buf=java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        var pos=12;var pcm16=false
        while(pos+8<=bytes.size){
            val name=String(bytes,pos,4,Charsets.US_ASCII)
            val len=buf.getInt(pos+4)
            if(len<0||len>bytes.size-pos-8)return false
            if(name=="fmt "&&len>=16)pcm16=buf.getShort(pos+8).toInt()==1&&buf.getShort(pos+22).toInt()==16
            if(name=="data")return pcm16&&len>=2&&(pos+8 until pos+8+len-1 step 2).any{kotlin.math.abs(buf.getShort(it).toInt())>32}
            pos+=8+len+(len and 1)
        }
        return false
    }

    private fun verifyLocalVoices(engine:String,owned:File):Set<String>{
        val init=CountDownLatch(1);var status=TextToSpeech.ERROR
        val tts=main{TextToSpeech(ctx,{status=it;init.countDown()},engine)}
        try{
            check(init.await(10,TimeUnit.SECONDS)&&status==TextToSpeech.SUCCESS){"HOLD: real local engine init"}
            // R3 English chapter has no explicit locale constraint; verify every voice that the
            // production enumerator could consider, not only an English subset.
            val voices=main{tts.voices.orEmpty().filter{!it.isNetworkConnectionRequired&&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()}}
            check(voices.size in 1..12&&voices.any{it.locale.language=="en"}&&
                voices.map{it.name}.distinct().size==voices.size){"HOLD: ambiguous or unbounded local voice inventory"}
            val verified=linkedSetOf<String>()
            for((index,voice) in voices.withIndex()){
                val accepted=main{tts.setVoice(voice)==TextToSpeech.SUCCESS&&tts.voice?.name==voice.name&&tts.voice?.locale==voice.locale&&tts.voice?.isNetworkConnectionRequired==false&&TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in tts.voice?.features.orEmpty()}
                check(accepted){"HOLD: local voice set/readback failed"}
                val done=CountDownLatch(1);var ok=false
                val file=File(owned,"voice-probe-$index.wav")
                val utterance="off03-fixture-$index"
                main{
                    tts.setOnUtteranceProgressListener(object:UtteranceProgressListener(){
                        override fun onStart(utteranceId:String?){}
                        override fun onDone(utteranceId:String?){if(utteranceId==utterance){ok=true;done.countDown()}}
                        override fun onError(utteranceId:String?){if(utteranceId==utterance)done.countDown()}
                    })
                    check(tts.synthesizeToFile("Synthetic local voice test.",android.os.Bundle(),file,utterance)==TextToSpeech.SUCCESS)
                }
                check(done.await(5,TimeUnit.SECONDS)&&ok&&nonSilentPcmWav(file)){"HOLD: local voice did not synthesize actual non-silent PCM"}
                verified+=voice.name
                check(file.delete())
            }
            check(verified.isNotEmpty()){"HOLD: no actual offline synthesis success"}
            return verified
        }finally{main{tts.stop();tts.shutdown()}}
    }
    // Diagnostic only: no writes, no forced service initialization, no bypass.
    private data class Sample(val chapter:Int,val cue:Int,val session:Long,val position:Long,val playing:Boolean,val route:SpeechRoute?,val type:String,val media:Boolean,val paused:Boolean,val roleId:Long?,val noLocalReason:Boolean,val actualCharacterId:Long?,val narrator:Boolean,val offlineNarrator:Boolean,val tagCue:Int?,val tagLocalOnly:Boolean,val tagRoleMatches:Boolean)
    private fun activeService():BaseReadAloudService? =
        BaseReadAloudService::class.java.getDeclaredField("activeInstance").apply{isAccessible=true}.get(null) as? BaseReadAloudService
    private fun sample(bookUrl:String):Sample=main{
        val progress=BaseReadAloudService.activeReadAloudProgress()?.takeIf{it.bookUrl==bookUrl}
        val svc=activeService()
        val http=svc as? HttpReadAloudService
        val player=http?.let{
            val lazy=HttpReadAloudService::class.java.getDeclaredField("exoPlayer\$delegate").apply{isAccessible=true}.get(it) as Lazy<*>
            if(lazy.isInitialized())lazy.value as ExoPlayer else null
        }
        val tag=player?.currentMediaItem?.localConfiguration?.tag
        val route=tag?.javaClass?.getDeclaredMethod("getActualRoute")?.apply{isAccessible=true}?.invoke(tag) as? SpeechRoute
        val role=BaseReadAloudService.activeRoleCueReceiptForDisplay()
        val tagCue=tag?.javaClass?.getDeclaredMethod("getCueIndex")?.apply{isAccessible=true}?.invoke(tag) as? Int
        val tagPolicy=tag?.javaClass?.getDeclaredMethod("getOfflinePolicy")?.apply{isAccessible=true}?.invoke(tag) as? ReadAloudOfflinePolicy.Snapshot
        val tagRole=tag?.javaClass?.getDeclaredMethod("getRoleCueReceiptForDisplay")?.apply{isAccessible=true}?.invoke(tag)
        val item=progress?.let{http?.speechItems?.getOrNull(it.cueIndex)}
        val offlineNarrator=http?.let{BaseReadAloudService::class.java.getDeclaredField("offlineNarratorPlan").apply{isAccessible=true}.getBoolean(it)}==true
        val state=svc?.let{BaseReadAloudService::class.java.getDeclaredField("floatingPlaybackState").apply{isAccessible=true}.get(it) as? ReadAloudPlaybackState}
        Sample(progress?.chapterIndex?:-1,progress?.cueIndex?:-1,progress?.sessionId?:0,player?.currentPosition?:-1,
            player?.isPlaying==true,route,http?.javaClass?.simpleName.orEmpty(),audio.isMusicActive,BaseReadAloudService.pause,role?.role?.characterId,
            state?.phase==ReadAloudPlaybackState.PHASE_PAUSED && state.message=="离线朗读：没有已验证可用的本地系统音色，请安装或启用系统离线语音",
            item?.characterId,item?.narrator==true,offlineNarrator,tagCue,tagPolicy?.localOnly==true,tagRole==role)
    }
    @Test fun actualOfflineNativePlaybackOrNoLocalPause(){
        val(owner,scenario,defaultBefore)=gate()
        val engines=installedEngines()
        if(scenario=="no-local")check(engines.isEmpty()){"HOLD: no-local guest must have zero TTS services"}
        val engine=args.getString("off03_engine").orEmpty()
        if(scenario=="local")check(engine.isNotBlank()&&engines==setOf(engine)){"HOLD: single audited installed engine required"}
        if(scenario=="no-local")check(engine.isBlank())
        val owned=File(ctx.filesDir.canonicalFile,"off03-"+owner)
        val fixturePath=owned.absolutePath
        val defaultPath=defaultRoot().absolutePath
        check(defaultPath!=fixturePath&&!defaultPath.startsWith(fixturePath+File.separator)&&
            !fixturePath.startsWith(defaultPath+File.separator))
        check(owned.absoluteFile==owned.canonicalFile&&!owned.exists()&&owned.mkdir())
        val trace=File(owned,"metrics.txt");check(trace.createNewFile())
        fun record(s:String){trace.appendText(s+"\n")}
        val verified=if(scenario=="local")verifyLocalVoices(engine,owned)else emptySet()
        offline()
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
            PreferKey.readAloudOfflineMode)
        val saved=pref.all.filterKeys{it in keys}
        val oldEngine=AppConfig.textReadEngine
        val oldHttp=ReadAloud.httpTTS
        val helpKeys=listOf("readHelpVersion","readMenuHelpVersion")
        val helpSaved=LocalConfig.all.filterKeys{it in helpKeys}
        val cacheDirs=listOf(File(ctx.cacheDir.canonicalFile,"httpTTS"),File(ctx.cacheDir.canonicalFile,"httpTTS_cache"))
        val cacheExisted=cacheDirs.associateWith{it.exists()}
        val src=File(owned,"fixture.txt").apply{check(createNewFile())}
        val bookUrl=FileDoc.fromUri(Uri.fromFile(src),false).toString()
        check(appDb.bookDao.getBook(bookUrl)==null)
        var ownedBook:Book?=null
        var actorId:Long?=null
        var ownedReader:ReadBookActivity?=null
        val insertedSources=mutableListOf<HttpTTS>()
        var originalFailure:Throwable?=null
        try{Sentinel().use{deny->
            val primary=HttpTTS(id=HttpTTS.nextId{appDb.httpTTSDao.get(it)!=null},name="Fixture narrator",
                url="http://127.0.0.1:${deny.port}/http?q={{java.encodeURI(speakText)}}",contentType="audio/wav",synthesisThreadCount=1,
                speakersJson=JSONArray().put(JSONObject().put("speakerName","Fixture narrator").put("toneID","narrator")).toString())
            insertedSources+=primary;appDb.httpTTSDao.insert(primary)
            val secondary=HttpTTS(id=HttpTTS.nextId{appDb.httpTTSDao.get(it)!=null},name="Fixture role",
                url="http://127.0.0.1:${deny.port}/role?q={{java.encodeURI(speakText)}}",contentType="audio/wav",synthesisThreadCount=1,
                speakersJson=JSONArray().put(JSONObject().put("speakerName","Fixture role").put("toneID","role")).toString())
            insertedSources+=secondary;appDb.httpTTSDao.insert(secondary)
            val provider=AiProviderConfig(name="Fixture deny AI",baseUrl="http://127.0.0.1:${deny.port}/v1",apiMode=AI_API_MODE_CHAT_COMPLETIONS)
            check(provider.apiKey.isNullOrBlank()&&provider.headers.isNullOrBlank())
            val model=AiModelConfig(providerId=provider.id,modelId="fixture-off03")
            main{
                ctx.defaultSharedPreferences.edit().putString(PreferKey.ttsEngine,primary.id.toString())
                    .putBoolean(PreferKey.syncBookProgress,false).putBoolean(PreferKey.syncBookProgressPlus,false)
                    .putInt(PreferKey.ttsTimer,0).putBoolean(PreferKey.streamReadAloudAudio,false)
                    .putBoolean(PreferKey.readAloudByPage,false).putBoolean(PreferKey.aiAssistantEnabled,false)
                    .putBoolean(PreferKey.aiReadAloudRoleEnabled,true).putBoolean(PreferKey.aiReadAloudNextPreanalysis,true)
                    .putBoolean(PreferKey.aiReadAloudBgmEnabled,true).putBoolean(PreferKey.aiReadAloudAutoCreateCharacters,false)
                    .putBoolean(PreferKey.aiReadAloudAutoCreateAvatar,false).putBoolean(PreferKey.readAloudAutoExpandPlayer,false).commit()
                AppConfig.textReadEngine=TextReadEnginePolicy.NATIVE
                LocalConfig.edit().putInt("readHelpVersion",1).putInt("readMenuHelpVersion",1).commit()
                AppConfig.aiProviderList=listOf(provider);AppConfig.aiModelConfigList=listOf(model)
                AppConfig.aiReadAloudRoleMode=AppConfig.AI_READ_ALOUD_ROLE_MODE_FULL
                AppConfig.aiReadAloudRoleModelId=model.id;AppConfig.aiReadAloudRoleBackupModelId=null
                AppConfig.aiReadAloudAudioModelId=model.id;AppConfig.aiReadAloudAudioBackupModelId=null
                AppConfig.readAloudOfflineMode=ReadAloudOfflinePolicy.Mode.LOCAL_ONLY
            }
            src.writeText("Chapter One FIXCURRENT\nFIXCURRENT A fictional narrator starts this isolated test.\nFIXCURRENT A fictional actor says a longer sentence for observation.\n"+
                "Chapter Two FIXNEXT\nFIXNEXT The next fictional chapter starts without any analysis.\nFIXNEXT The narrator ends this synthetic test.\n")
            val book=LocalBook.importFile(Uri.fromFile(src)).also{ownedBook=it}
            check(book.bookUrl==bookUrl)
            book.charset="UTF-8";book.tocUrl="^Chapter (One|Two)[^\\n]*$";book.setTtsEngine(primary.id.toString())
            val chapters=LocalBook.getChapterList(book);check(chapters.size==2)
            appDb.bookDao.update(book);appDb.bookChapterDao.insert(*chapters.toTypedArray())
            val reader=inst.startActivitySync(Intent(ctx,ReadBookActivity::class.java).putExtra("bookUrl",book.bookUrl)
                .putExtra("inBookshelf",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ReadBookActivity
            ownedReader=reader
            try{
                await("native current layout"){main{reader.hasWindowFocus()&&ReadBook.callBack===reader&&ReadBook.book?.bookUrl==book.bookUrl&&ReadBook.curTextChapter?.isCompleted==true&&ReadBook.chapterSize==2&&ReadBook.durChapterIndex==0}}
                val actor=BookCharacter(bookUrl=book.characterBookKey(),name="Fixture actor",gender=BookCharacter.GENDER_MALE,
                    speechRouteJson=SpeechRoute(engineType=SpeechRoute.ENGINE_HTTP,engineValue=secondary.id.toString(),speakerName="Fixture role",toneID="role",source=SpeechRoute.SOURCE_MANUAL).toJson(),
                    entityUuid=BookCharacter.newEntityUuid())
                actor.id=appDb.bookCharacterDao.insertCharacter(actor);actorId=actor.id
                val savedActor=checkNotNull(appDb.bookCharacterDao.getCharacter(actor.id));check(!savedActor.mayAutoAssignVoice())
                val groupSnapshot=appDb.readAloudSpeakerGroupDao.groups() to appDb.readAloudSpeakerGroupDao.items()
                val chapter=main{checkNotNull(ReadBook.curTextChapter)}
                val paragraphs=chapter.buildReadAloudCues(false).map{it.text.trimEnd()}.filter{it.isNotBlank()}
                check(paragraphs.size>=2)
                // Same read-only production key builder as the accepted ColdNext fixture.
                val exactKey=AiReadAloudRoleService::class.java.getDeclaredMethod("buildRoleCacheKey",
                    Book::class.java,TextChapter::class.java,List::class.java).apply{isAccessible=true}
                    .invoke(AiReadAloudRoleService,book,chapter,paragraphs) as AiReadAloudRoleService.RoleCacheKey
                val key=checkNotNull(AiReadAloudRoleService.cacheKeyFor(book,chapter,paragraphs))
                val hash=MD5Utils.md5Encode(paragraphs.joinToString("\n"))
                check(key==exactKey.cacheKey&&hash==exactKey.contentHash&&exactKey.bookKey==book.characterBookKey())
                val segments=paragraphs.mapIndexed{i,text->AiReadAloudRoleService.Segment(i,0,text.length,
                    if(i%2==0)"narrator" else "character",if(i%2==0)"旁白" else actor.name,if(i%2==0)0L else actor.id,confidence=1.0)}
                val row=AiReadAloudRoleCache(cacheKey=key,bookUrl=book.characterBookKey(),chapterKey=chapter.chapter.url.ifBlank{chapter.chapter.title},
                    chapterIndex=0,chapterTitle=chapter.chapter.title,contentHash=hash,mode=exactKey.mode,
                    paragraphCount=paragraphs.size,status=AiReadAloudRoleCache.STATUS_SUCCESS,
                    segmentsJson=JSONObject().put("schemaVersion",4).put("preprocessVersion",ReadAloudRolePreprocessor.VERSION)
                        .put("contentHash",hash).put("segments",JSONArray(GSON.toJson(segments))).put("usage",JSONObject().put("elapsedMillis",0).put("requestCount",0)).toString())
                appDb.aiReadAloudRoleCacheDao.upsert(row)
                check(AiReadAloudRoleService.cacheForPlayback(book,chapter,paragraphs)?.cacheKey==key)
                check(appDb.aiReadAloudRoleCacheDao.successCandidatesByChapterContent(exactKey.bookKey,0,hash,ReadAloudRolePreprocessor.VERSION).single().cacheKey==key)
                check(appDb.aiReadAloudRoleCacheDao.listByChapter(book.characterBookKey(),1).isEmpty())
                await("audio idle"){!audio.isMusicActive}
                main{check(ReadAloud.refreshReadAloudClass()==HttpReadAloudService::class.java);ReadAloud.play(reader,play=true,pageIndex=0,startPos=0)}
                if(scenario=="local"){
                    val observed=mutableSetOf<Int>();val currentCues=mutableSetOf<Int>()
                    var sawActor=false;var sawColdNarrator=false;var last:Sample?=null
                    val roleVoiceByChapter=mutableMapOf<Pair<Int,Long>,String>()
                    await("natural local current and next",70000L){
                        check(deny.connections.get()==0)
                        val s=sample(book.bookUrl)
                        if(s.playing&&s.media&&s.route!=null&&s.position>=120){
                            check(s.type=="HttpReadAloudService"&&s.route.engineType==SpeechRoute.ENGINE_SYSTEM&&s.route.engineValue==engine&&s.route.toneID in verified&&s.tagLocalOnly)
                        }
                        if(s.playing&&s.media&&s.route!=null&&s.position>=120&&s.tagCue==s.cue&&s.tagRoleMatches){
                            check(s.chapter in 0..1&&s.cue>=0&&s.session>0)
                            val p=last
                            if(p!=null){check(s.chapter>=p.chapter);if(s.chapter==p.chapter){check(s.cue>=p.cue&&s.session==p.session);if(s.cue==p.cue)check(s.position+150>=p.position)}}
                            last=s;observed+=s.chapter
                            val roleKey=s.chapter to (if(s.narrator)0L else checkNotNull(s.actualCharacterId))
                            check(roleVoiceByChapter.getOrPut(roleKey){s.route.toneID}==s.route.toneID)
                            if(s.chapter==0){currentCues+=s.cue;if(s.roleId==actor.id&&s.actualCharacterId==actor.id&&!s.narrator&&!s.offlineNarrator)sawActor=true}
                            else {check(s.roleId==null&&s.narrator&&s.offlineNarrator);sawColdNarrator=true}
                        }
                        observed.containsAll(listOf(0,1))&&currentCues.size>=2&&sawActor&&sawColdNarrator
                    }
                    record("local-current-two-cues-natural-next-actual-tag")
                }else{
                    await("actual no-local pause at cue zero",25000){
                        val s=sample(book.bookUrl)
                        BaseReadAloudService.isRun&&s.type=="HttpReadAloudService"&&s.paused&&s.noLocalReason&&!s.playing&&!s.media&&s.chapter==0&&s.cue==0
                    }
                    SystemClock.sleep(1500)
                    val s=sample(book.bookUrl);check(s.chapter==0&&s.cue==0&&s.paused&&s.noLocalReason&&!s.playing&&!s.media)
                    record("no-local-cue-zero-paused")
                }
                check(deny.connections.get()==0)
                check(appDb.bookCharacterDao.getCharacter(actor.id)==savedActor)
                check((appDb.readAloudSpeakerGroupDao.groups() to appDb.readAloudSpeakerGroupDao.items())==groupSnapshot)
                check(appDb.aiReadAloudRoleCacheDao.get(key)==row&&appDb.aiReadAloudRoleCacheDao.listByChapter(book.characterBookKey(),1).isEmpty())
                check(ctx.defaultSharedPreferences.getString(PreferKey.ttsEngine,null)==primary.id.toString())
                check(appDb.bookDao.getBook(bookUrl)?.getTtsEngine()==primary.id.toString())
                check(appDb.aiReadAloudUsageRecordDao.list(bookUrl=book.bookUrl).isEmpty())
                offline();record("no-loopback-requests-original-bindings-cache-preserved")
            }finally{
                main{ReadAloud.stop(reader);reader.finish()}
                await("owned service stopped"){main{!BaseReadAloudService.isRun&&activeService()==null}}
            }
            check(deny.connections.get()==0)
        }}catch(failure:Throwable){originalFailure=failure;throw failure}
        finally{try{
            // Only the known synthetic owner is touched; fail closed if an unexpected owner appeared.
            check(main{!BaseReadAloudService.isRun&&activeService()==null})
            ownedReader?.let { reader -> await("owned reader detached"){ main{reader.isDestroyed&&ReadBook.callBack==null} } }
            main{
                check(ReadBook.callBack==null&&(ReadBook.book==null||ReadBook.book?.bookUrl==bookUrl))
                if(ReadBook.book?.bookUrl==bookUrl){ReadBook.clearTextChapter();ReadBook.book=null}
            }
            await("no active fixture AI tasks"){!AiTaskKeepAlive.hasActiveTasksForRestore()}
            (ownedBook?:appDb.bookDao.getBook(bookUrl))?.let{book->
                check(book.bookUrl==bookUrl)
                val key=book.characterBookKey()
                val rows=appDb.aiReadAloudRoleCacheDao.listByBook(key)
                check(rows.all{it.bookUrl==key});rows.forEach{appDb.aiReadAloudRoleCacheDao.deleteByKey(it.cacheKey)}
                val usage=appDb.aiReadAloudUsageRecordDao.list(bookUrl=bookUrl)
                check(usage.all{it.bookUrl==bookUrl&&it.modelId=="fixture-off03"})
                usage.forEach{appDb.aiReadAloudUsageRecordDao.delete(it.id)}
                actorId?.let{id->appDb.bookCharacterDao.getCharacter(id)?.let{actor->
                    check(actor.bookUrl==key);appDb.bookCharacterDao.deleteCharacterWithRelations(actor)}}
                appDb.bookChapterDao.getChapterList(bookUrl).forEach{BookHelp.delContent(book,it)}
                appDb.bookDao.getBook(bookUrl)?.let{check(it.bookUrl==bookUrl);appDb.bookDao.delete(it)}
                check(appDb.bookDao.getBook(bookUrl)==null&&appDb.aiReadAloudRoleCacheDao.listByBook(key).isEmpty())
            }
            insertedSources.forEach{known->
                appDb.httpTTSDao.get(known.id)?.let{check(it.url==known.url);appDb.httpTTSDao.delete(it)}
                check(appDb.httpTTSDao.get(known.id)==null)
            }
            check(!src.exists()||src.delete())
            main{
                AppConfig.textReadEngine=oldEngine
                val editor=pref.edit();keys.forEach{editor.remove(it)}
                saved.forEach{(k,v)->when(v){
                    is String->editor.putString(k,v);is Boolean->editor.putBoolean(k,v);is Int->editor.putInt(k,v)
                    is Long->editor.putLong(k,v);is Float->editor.putFloat(k,v);else->error("unexpected scoped pref type")
                }}
                check(editor.commit())
                val local=LocalConfig.edit();helpKeys.forEach{local.remove(it)}
                helpSaved.forEach{(k,v)->check(v is Int);local.putInt(k,v)}
                check(local.commit());ReadAloud.refreshReadAloudClass();ReadAloud.httpTTS=oldHttp
                check(saved==pref.all.filterKeys{it in keys}&&helpSaved==LocalConfig.all.filterKeys{it in helpKeys})
            }
            for(dir in cacheDirs){
                check(dir.absoluteFile==dir.canonicalFile)
                // Both caches were verified empty before launch; never recurse through symlinks.
                var seen=0
                fun removeOwnedCache(node:File,depth:Int){
                    check(++seen<=4096&&depth<=10&&node.absoluteFile==node.canonicalFile&&
                        node.absolutePath.startsWith(dir.absolutePath+File.separator))
                    if(node.isDirectory)checkNotNull(node.listFiles()).forEach{removeOwnedCache(it,depth+1)}
                    else check(node.isFile)
                    check(node.delete())
                }
                if(dir.exists()){
                    check(dir.isDirectory)
                    checkNotNull(dir.listFiles()).forEach{removeOwnedCache(it,1)}
                }
                if(cacheExisted[dir]==false&&dir.exists())check(dir.delete())
            }
            check(ctx.contentResolver.persistedUriPermissions.isEmpty())
            assertEquals("default file TTS host changed",defaultBefore,defaultHostStructure())
            offline();record("fixture-owned-rows-removed-scoped-prefs-restored")
        }catch(cleanup:Throwable){if(originalFailure!=null)originalFailure.addSuppressed(cleanup)else throw cleanup}}
        record("off03-fixture-complete")
    }
}
