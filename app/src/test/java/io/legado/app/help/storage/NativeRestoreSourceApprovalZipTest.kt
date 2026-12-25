package io.legado.app.help.storage

import android.app.Application
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Looper
import io.legado.app.data.appDb
import io.legado.app.constant.PreferKey
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.HttpTTS
import io.legado.app.service.BaseReadAloudService
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx
import java.io.File
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeRestoreSourceApprovalZipTest {
    @Test fun actualBackupPreviewCancelReselectPlaybackGuardAndApprovedCollision() {
        check(System.getProperty("native.qa.resources.enabled")=="true")
        val app=RuntimeEnvironment.getApplication();app.injectAsAppCtx()
        // Real framework Settings API, isolated synthetic device ID; set
        // before AppConst.androidId is initialized or source login is saved.
        assertTrue(android.provider.Settings.System.putString(app.contentResolver,
            android.provider.Settings.Secure.ANDROID_ID,"0123456789abcdef"))
        @Suppress("DEPRECATION")
        val info=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if(info.signatures.isNullOrEmpty()) info.signatures=arrayOf(Signature(byteArrayOf(1,2,3,4)))
        @Suppress("DEPRECATION")
        assertTrue(!app.packageManager.getPackageInfo(app.packageName,PackageManager.GET_SIGNATURES).signatures.isNullOrEmpty())
        assertEquals("0123456789abcdef",io.legado.app.constant.AppConst.androidId)
        app.defaultSharedPreferences.edit().clear().commit()
        val out=File(app.cacheDir,"approval-original-zip").apply{mkdirs()}
        fun <T> io(label:String,block:suspend()->T):T {
            println("APPROVAL-ZIP $label begin");System.out.flush()
            val job=FutureTask{runBlocking{block()}}
            val worker=Thread(job,"approval-zip-worker").apply{isDaemon=true;start()}
            try {
                repeat(600){step->
                    if(job.isDone)return job.get(2,TimeUnit.SECONDS)
                    if(step%50==0){println("APPROVAL-ZIP $label $step");System.out.flush()}
                    shadowOf(Looper.getMainLooper()).runOneTask()
                    Thread.sleep(20)
                }
                error("Fixture timed out: $label")
            } finally {if(!job.isDone){job.cancel(true);worker.interrupt()}}
        }
        try {
            MockWebServer().use { a -> MockWebServer().use { b ->
                val source=HttpTTS(id=543,name="Foreign source",url=a.url("/tts").toString(),
                    speakersJson="""[{"speakerName":"Fixture voice","toneID":"voice"}]""")
                val local=source.copy(name="Local source",url=b.url("/tts").toString())
                val book=Book(bookUrl="https://fixture.invalid/book",origin="https://fixture.invalid/source",name="Book")
                    .apply{setTtsEngine("543")}
                val prefs=app.defaultSharedPreferences
                val group="c5e6cb19-25c7-4e42-abdc-99e07c1e669d"
                val privatePrompt="synthetic-private-AI-prompt"
                val video=app.getSharedPreferences(io.legado.app.model.VideoPlay.VIDEO_PREF_NAME,android.content.Context.MODE_PRIVATE)
                val ordinarySet=setOf("a<&","中文","")
                prefs.edit().putString(PreferKey.aiSystemPrompt,privatePrompt)
                    .putStringSet("fixture.ordinary.set",ordinarySet).commit()
                video.edit().putLong("fixture.video",123456789012L).putStringSet("fixture.video.set",ordinarySet).commit()
                prefs.edit().putString(PreferKey.ttsEngine,"543")
                    .putString(PreferKey.ttsHttpCustomGroups,"""[{"id":"$group","name":"Synthetic group","sortOrder":0}]""")
                    .putString(PreferKey.ttsHttpGroupMembership,"""{"543":"$group"}""")
                    .putString(PreferKey.ttsVoiceSpeedCorrections,"""{"http:543":1.3}""")
                    .commit()
                val scope=io.legado.app.help.book.BookIdentity.key(book)
                val roleA=io.legado.app.data.entities.BookCharacter(bookUrl=scope,name="Known",
                    entityUuid=io.legado.app.data.entities.BookCharacter.newEntityUuid(),
                    speechRouteJson="""{"engineType":"http","engineValue":"543","toneID":"voice"}""")
                val roleB=roleA.copy(id=0,name="New role",entityUuid=io.legado.app.data.entities.BookCharacter.newEntityUuid())
                var oldGroupId=0L
                io("seed"){
                    appDb.httpTTSDao.insert(source);appDb.bookDao.insert(book)
                    roleA.id=appDb.bookCharacterDao.insertCharacter(roleA)
                    roleB.id=appDb.bookCharacterDao.insertCharacter(roleB)
                    appDb.bookCharacterDao.insertKnowledgeRelation(io.legado.app.data.entities.BookCharacterRelation(
                        bookUrl=scope,fromCharacterId=roleA.id,toCharacterId=roleB.id,relationName="fixture edge"))
                    oldGroupId=appDb.readAloudSpeakerGroupDao.insertGroup(io.legado.app.data.entities.ReadAloudSpeakerGroup(name="Fixture speaker group"))
                    appDb.readAloudSpeakerGroupDao.insertItems(listOf(io.legado.app.data.entities.ReadAloudSpeakerGroupItem(
                        groupId=oldGroupId,engineType="http",engineValue="543",engineName=source.name,
                        speakerName="Fixture voice",toneID="voice")))
                    appDb.bookSourceDao.insert(io.legado.app.data.entities.BookSource(
                        bookSourceUrl=book.origin,bookSourceName="Synthetic"))
                    source.putVariable("source-runtime")
                    assertTrue(source.putLoginInfo("""{"user":"synthetic-source"}"""))
                    assertEquals("synthetic-source",source.getLoginInfoMap()["user"])
                }
                prefs.edit().putString(PreferKey.ttsSpeakerGroupExpandedIds,"[$oldGroupId]").commit()
                io("actual backup"){ProtectedZipFixture.write(app,out.absolutePath)}
                val zip=checkNotNull(out.listFiles()?.singleOrNull{it.extension=="zip"})
                ProtectedZipFixture.inner(zip){archive->
                    assertNotNull(archive.getEntry(RestoreKnowledgeReferences.GROUP_IDENTITY_FILE))
                    val config=archive.getInputStream(checkNotNull(archive.getEntry("config.xml"))).bufferedReader().readText()
                    assertFalse(config.contains(privatePrompt));assertFalse(config.contains(PreferKey.aiSystemPrompt))
                    val encrypted=archive.getInputStream(checkNotNull(archive.getEntry("restoreAiProfilesV1.json"))).bufferedReader().readText()
                    assertFalse(encrypted.contains(privatePrompt))
                    assertTrue(ProtectedZipFixture.decrypt(encrypted).contains(privatePrompt))
                    assertNotNull(archive.getEntry("videoConfig.xml"))
                    assertNull(archive.getEntry(RestoreExecutableRules.OLD_RUNTIME))
                    val rt=archive.getInputStream(checkNotNull(archive.getEntry(RestoreExecutableRules.RUNTIME_V2))).bufferedReader().readText()
                    assertFalse(rt.contains("synthetic-source"));assertTrue(ProtectedZipFixture.decrypt(rt).contains("synthetic-source"))
                }
                assertEquals(privatePrompt,prefs.getString(PreferKey.aiSystemPrompt,null))
                assertEquals(ordinarySet,prefs.getStringSet("fixture.ordinary.set",null))
                assertTrue(prefs.edit().remove(PreferKey.aiSystemPrompt).remove("fixture.ordinary.set").commit())
                assertTrue(video.edit().clear().commit())
                val localManual=roleA.withManualVoiceRoute("").copy(
                    roleLevel=io.legado.app.data.entities.BookCharacter.ROLE_MAIN,
                    roleLevelSource=io.legado.app.data.entities.BookCharacter.ROLE_LEVEL_SOURCE_MANUAL)
                io("target"){
                    appDb.httpTTSDao.insert(local);appDb.bookDao.delete(book)
                    appDb.bookCharacterDao.deleteCharacter(roleB)
                    appDb.bookCharacterDao.updateCharacter(localManual)
                    appDb.readAloudSpeakerGroupDao.deleteItemsByGroup(oldGroupId)
                    appDb.readAloudSpeakerGroupDao.deleteGroup(oldGroupId)
                    local.putVariable("local-runtime")
                    assertTrue(local.putLoginInfo("""{"user":"synthetic-local"}"""))
                    assertEquals("synthetic-local",local.getLoginInfoMap()["user"])
                }
                prefs.edit().remove(PreferKey.ttsEngine).remove(PreferKey.ttsHttpCustomGroups)
                    .remove(PreferKey.ttsHttpGroupMembership)
                    .putString(PreferKey.ttsVoiceSpeedCorrections,"""{"http:543":1.1}""").commit()
                val first=io("preview"){ProtectedZipFixture.prepare(app,zip)}
                assertEquals(RestoreSourceApproval.State.APPROVAL,first.preview.rows.single{it.kind==RestoreSourceApproval.Kind.HTTP}.state)
                io("read only"){assertEquals(local,appDb.httpTTSDao.get(543));assertNull(appDb.bookDao.getBook(book.bookUrl))}
                assertFalse(File(app.filesDir,"restore-quarantine/restore-source-map-v2.pending").exists())
                assertFalse(File(app.filesDir,"restore-quarantine/"+RestoreSourceApproval.mapFile(first.preview.archiveDigest)).exists())
                io("cancel"){Restore.discardPrepared(first)}
                assertFalse(first.directory.exists())
                val stale=io("reselect 1"){ProtectedZipFixture.prepare(app,zip)}
                val selected=io("reselect 2"){ProtectedZipFixture.prepare(app,zip)}
                assertFalse(stale.directory.exists())
                assertTrue(runCatching{io("old consent"){Restore.commitPrepared(stale,stale.preview.rows.map{it.token}.toSet())}}.isFailure)
                assertTrue(selected.directory.isDirectory)
                // Simulate the actual retained service's running state without
                // launching audio, and assert commit does not force-stop it.
                val running=BaseReadAloudService::class.java.getDeclaredField("isRun").apply{isAccessible=true}
                running.setBoolean(null,true)
                try {
                    assertTrue(runCatching{io("playing guard"){Restore.commitPrepared(selected,selected.preview.rows.filter{it.state==RestoreSourceApproval.State.APPROVAL}.map{it.token}.toSet())}}.isFailure)
                    assertTrue(BaseReadAloudService.isRun)
                    io("guard unchanged"){assertEquals(1,appDb.httpTTSDao.count)}
                } finally {running.setBoolean(null,false)}
                // Same consent and still-identical target can now commit.
                io("approved restore"){Restore.commitPrepared(selected,
                    selected.preview.rows.filter{it.state==RestoreSourceApproval.State.APPROVAL}.map{it.token}.toSet()+selected.aiPrivate.token+selected.executable.runtimeToken)}
                assertEquals(privatePrompt,prefs.getString(PreferKey.aiSystemPrompt,null))
                assertEquals(ordinarySet,prefs.getStringSet("fixture.ordinary.set",null))
                assertEquals(123456789012L,video.getLong("fixture.video",0L))
                assertEquals(ordinarySet,video.getStringSet("fixture.video.set",null))
                assertTrue(File(app.applicationInfo.dataDir,"shared_prefs").isDirectory)
                assertFalse(File(Backup.backupPath,"shared_prefs").exists())
                io("actual DB mapping"){
                    val imported=appDb.httpTTSDao.all.single{it.id!=543L}
                    assertTrue(imported.id>0);assertEquals(source.url,imported.url)
                    assertEquals(local,appDb.httpTTSDao.get(543))
                    assertEquals(imported.id.toString(),appDb.bookDao.getBook(book.bookUrl)?.getTtsEngine())
                    assertEquals(imported.id.toString(),prefs.getString(PreferKey.ttsEngine,null))
                    assertEquals("source-runtime",imported.getVariable())
                    assertEquals("synthetic-source",imported.getLoginInfoMap()["user"])
                    assertEquals("local-runtime",local.getVariable())
                    assertEquals("synthetic-local",local.getLoginInfoMap()["user"])
                    val members=org.json.JSONObject(prefs.getString(PreferKey.ttsHttpGroupMembership,"{}"))
                    assertEquals(group,members.getString(imported.id.toString()))
                    val speed=org.json.JSONObject(prefs.getString(PreferKey.ttsVoiceSpeedCorrections,"{}"))
                    assertEquals(1.3,speed.getDouble("http:${imported.id}"),0.001)
                    assertEquals(1.1,speed.getDouble("http:543"),0.001)
                    assertEquals(localManual,appDb.bookCharacterDao.getCharacter(roleA.id))
                    val mappedRole=checkNotNull(appDb.bookCharacterDao.getCharacterByUuid(roleB.entityUuid))
                    assertEquals(imported.id.toString(),org.json.JSONObject(mappedRole.speechRouteJson).getString("engineValue"))
                    assertNotEquals(roleB.id,mappedRole.id)
                    assertNotNull(appDb.bookCharacterDao.getRelation(scope,roleA.id,mappedRole.id,"fixture edge"))
                    val mappedGroup=appDb.readAloudSpeakerGroupDao.groups().single{it.name=="Fixture speaker group"}
                    assertNotEquals(oldGroupId,mappedGroup.id)
                    assertEquals(imported.id.toString(),appDb.readAloudSpeakerGroupDao.itemsByGroup(mappedGroup.id).single().engineValue)
                    val expanded=org.json.JSONArray(prefs.getString(PreferKey.ttsSpeakerGroupExpandedIds,"[]"))
                    assertTrue((0 until expanded.length()).map{expanded.getLong(it)}.containsAll(listOf(oldGroupId,mappedGroup.id)))
                }
                assertFalse(selected.directory.exists())
                // Actual setter and compare helper share the same writer lock.
                // Either ordering must preserve a final manual selection.
                prefs.edit().remove(PreferKey.ttsEngine).commit()
                val start=java.util.concurrent.CountDownLatch(1)
                val restored=FutureTask { start.await();io.legado.app.help.config.AppConfig.restoreTtsEngineIfUnchanged(null,"candidate") }
                val manual=FutureTask { start.await();io.legado.app.help.config.AppConfig.ttsEngine="manual" }
                Thread(restored).apply{isDaemon=true;start()}
                Thread(manual).apply{isDaemon=true;start()}
                start.countDown()
                restored.get(5,TimeUnit.SECONDS);manual.get(5,TimeUnit.SECONDS)
                assertEquals("manual",prefs.getString(PreferKey.ttsEngine,null))
                assertFalse(io.legado.app.help.config.AppConfig.restoreTtsEngineIfUnchanged(null,"stale"))
                assertEquals("manual",prefs.getString(PreferKey.ttsEngine,null))
                assertEquals(0,a.requestCount);assertEquals(0,b.requestCount)
            } }
        } finally {out.deleteRecursively()}
    }
}
