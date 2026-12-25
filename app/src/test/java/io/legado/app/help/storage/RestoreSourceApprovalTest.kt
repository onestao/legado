package io.legado.app.help.storage

import android.app.Application
import androidx.room.Room
import cn.hutool.crypto.symmetric.AES
import io.legado.app.constant.PreferKey
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.entities.RssSource
import io.legado.app.utils.GSON
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
class RestoreSourceApprovalTest {
    private fun db()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),AppDatabase::class.java)
        .allowMainThreadQueries().build()
    @Test fun realTwoRoomApprovalAllocatesOnceAndNeverOverwritesOrExecutesRules() {
        val original=db();val target=db()
        val root=createTempDirectory("restore-source-consent").toFile()
        val dir=File(root,"archive").apply{mkdirs()};val q=File(root,"pending")
        val aes=AES("0123456789abcdef".encodeToByteArray())
        val hash="a".repeat(64)
        val encrypt:(String)->String={aes.encryptBase64(it)}
        val decrypt:(String)->String={aes.decryptStr(it)}
        try {
            MockWebServer().use { a -> MockWebServer().use { b ->
                val incoming=HttpTTS(id=11,name="Source one",url=a.url("/tts").toString(),
                    header="{\"Authorization\":\"synthetic-only\"}")
                val incoming2=incoming.copy(id=12,name="Source two")
                val collision=incoming.copy(name="Local",url=b.url("/tts").toString())
                original.httpTTSDao.insert(incoming,incoming2)
                target.httpTTSDao.insert(collision)
                val book=BookSource(bookSourceUrl=a.url("/book").toString(),bookSourceName="New book",enabled=true,
                    jsLib="fixture-no-execution")
                val bookConflict=BookSource(bookSourceUrl=a.url("/conflicting").toString(),bookSourceName="Foreign",header="old")
                val localBook=bookConflict.copy(bookSourceName="Local book",header="local")
                original.bookSourceDao.insert(book,bookConflict)
                target.bookSourceDao.insert(localBook)
                val rss=RssSource(sourceUrl=a.url("/rss").toString(),sourceName="New RSS",enabled=true,preload=true)
                original.rssSourceDao.insert(rss)
                File(dir,RestoreIdentityPlan.HTTP_FILE).writeText(GSON.toJson(original.httpTTSDao.all))
                RestoreIdentityPlan.exportEvidence(dir,encrypt,decrypt)
                File(dir,RestoreSourceApproval.BOOK_FILE).writeText(GSON.toJson(original.bookSourceDao.all))
                File(dir,RestoreSourceApproval.RSS_FILE).writeText(GSON.toJson(original.rssSourceDao.all))
                val orphan=HttpTTS.nextId()
                val prefs=mapOf(PreferKey.ttsHttpGroupMembership to "{\"$orphan\":\"orphan\"}")
                fun preview()=RestoreSourceApproval.preview(target,dir,q,hash,prefs,decrypt)
                val first=preview()
                assertEquals(4,first.rows.count{it.state==RestoreSourceApproval.State.APPROVAL})
                assertEquals(1,first.rows.count{it.state==RestoreSourceApproval.State.BLOCKED})
                assertFalse(q.exists())
                assertEquals(1,target.httpTTSDao.count)
                val safe=RestoreSourceApproval.apply(target,dir,q,first,emptySet(),prefs,encrypt,decrypt)
                assertTrue(safe.http.exact.isEmpty())
                assertFalse(q.exists())
                assertEquals(1,target.httpTTSDao.count)
                val selected=first.rows.filter{it.state==RestoreSourceApproval.State.APPROVAL}.map{it.token}.toSet()
                val applied=RestoreSourceApproval.apply(target,dir,q,first,selected,prefs,encrypt,decrypt)
                assertEquals(2,applied.http.exact.size)
                assertEquals(2,applied.http.exact.values.distinct().size)
                assertTrue(applied.http.exact.values.all{it>0 && it !in setOf(11L,12L,orphan)})
                assertEquals(collision,target.httpTTSDao.get(11))
                assertEquals("local",target.bookSourceDao.getBookSource(localBook.bookSourceUrl)?.header)
                assertFalse(target.bookSourceDao.getBookSource(book.bookSourceUrl)!!.enabled)
                assertFalse(target.bookSourceDao.getBookSource(book.bookSourceUrl)!!.enabledExplore)
                assertFalse(target.rssSourceDao.getByKey(rss.sourceUrl)!!.enabled)
                assertFalse(target.rssSourceDao.getByKey(rss.sourceUrl)!!.preload)
                val ciphertext=File(q,RestoreSourceApproval.mapFile(hash)).readText()
                assertFalse(ciphertext.contains("synthetic-only"))
                assertTrue(decrypt(ciphertext).contains(hash))
                assertFalse(target.cacheDao.get(RestoreSourceApproval.receiptKey(hash))!!.value!!.contains(a.url("/book").toString()))
                val replay=preview()
                assertEquals(4,replay.rows.count{it.state==RestoreSourceApproval.State.MATCHED})
                val retry=RestoreSourceApproval.apply(target,dir,q,replay,emptySet(),prefs,encrypt,decrypt)
                assertEquals(applied.http.exact,retry.http.exact)
                assertEquals(3,target.httpTTSDao.count)
                // A lost Room receipt is not permission to claim the occupied IDs.
                target.cacheDao.delete(RestoreSourceApproval.receiptKey(hash))
                val noReceipt=preview()
                assertEquals(2,noReceipt.rows.count{it.kind==RestoreSourceApproval.Kind.HTTP &&
                    it.state==RestoreSourceApproval.State.BLOCKED})
                assertEquals(3,target.httpTTSDao.count)
                assertEquals(0,a.requestCount);assertEquals(0,b.requestCount)
            } }
        } finally {original.close();target.close();root.deleteRecursively()}
    }

    @Test fun independentArchivesNeverBlockEachOtherOrResurrectRemovedAllocation() {
        val target=db()
        val root=createTempDirectory("restore-source-per-archive").toFile()
        val q=File(root,"pending")
        val aes=AES("0123456789abcdef".encodeToByteArray())
        val encrypt:(String)->String={aes.encryptBase64(it)}
        val decrypt:(String)->String={aes.decryptStr(it)}
        val firstId="4".repeat(64);val secondId="5".repeat(64)
        val prefs=emptyMap<String,String>()
        try{
            val first=File(root,"first").apply{mkdirs()}
            val second=File(root,"second").apply{mkdirs()}
            File(first,RestoreIdentityPlan.HTTP_FILE).writeText(GSON.toJson(listOf(HttpTTS(id=11,name="first",url="https://fixture.invalid/a"))))
            RestoreIdentityPlan.exportEvidence(first,encrypt,decrypt)
            File(second,RestoreIdentityPlan.HTTP_FILE).writeText(GSON.toJson(listOf(HttpTTS(id=11,name="second",url="https://fixture.invalid/b"))))
            RestoreIdentityPlan.exportEvidence(second,encrypt,decrypt)
            fun preview(dir:File,id:String)=RestoreSourceApproval.preview(target,dir,q,id,prefs,decrypt)
            fun apply(dir:File,id:String):RestoreSourceApproval.Result{
                val choice=preview(dir,id)
                return RestoreSourceApproval.apply(target,dir,q,choice,
                    choice.rows.filter{it.state==RestoreSourceApproval.State.APPROVAL}.map{it.token}.toSet(),prefs,encrypt,decrypt)
            }
            val applied=apply(first,firstId)
            val oldTarget=applied.http.exact.getValue(11)
            val map=File(q,RestoreSourceApproval.mapFile(firstId))
            val old=File(q,"restore-source-map-v2.pending")
            val oldJson=com.google.gson.JsonParser.parseString(decrypt(map.readText())).asJsonObject.apply{addProperty("version",2)}
            old.writeText(encrypt(GSON.toJson(oldJson)))
            val row=checkNotNull(target.cacheDao.get(RestoreSourceApproval.receiptKey(firstId)))
            val oldReceipt=com.google.gson.JsonParser.parseString(row.value).asJsonObject.apply{addProperty("version",2)}
            target.cacheDao.insert(io.legado.app.data.entities.Cache("restore.identity.source.v2",GSON.toJson(oldReceipt),0L))
            assertTrue(map.delete());target.cacheDao.delete(row.key)
            // Historical fixed owner remains valid but does not block a second archive.
            assertEquals(RestoreSourceApproval.State.MATCHED,preview(first,firstId).rows.single().state)
            val oldBytes=old.readBytes()
            val secondApplied=apply(second,secondId)
            val newTarget=secondApplied.http.exact.getValue(11)
            assertNotEquals(oldTarget,newTarget);assertArrayEquals(oldBytes,old.readBytes())
            assertEquals(2,target.httpTTSDao.count)
            assertEquals(RestoreSourceApproval.State.MATCHED,preview(second,secondId).rows.single().state)
            // Local user removal plus lost receipt can never authorize resurrection.
            target.httpTTSDao.delete(checkNotNull(target.httpTTSDao.get(oldTarget)))
            target.cacheDao.delete("restore.identity.source.v2")
            val blocked=preview(first,firstId)
            assertEquals(RestoreSourceApproval.State.BLOCKED,blocked.rows.single().state)
            RestoreSourceApproval.apply(target,first,q,blocked,emptySet(),prefs,encrypt,decrypt)
            assertNull(target.httpTTSDao.get(oldTarget))
            assertEquals(1,target.httpTTSDao.count)
            assertEquals(RestoreSourceApproval.State.MATCHED,preview(second,secondId).rows.single().state)
        }finally{target.close();root.deleteRecursively()}
    }

    @Test fun staleTargetOrInvalidOrphanMetadataCannotAllocateAndCryptoFailureWritesNothing() {
        val target=db();val root=createTempDirectory("restore-source-stale").toFile()
        val dir=File(root,"archive").apply{mkdirs()};val q=File(root,"pending")
        val aes=AES("0123456789abcdef".encodeToByteArray())
        val encrypt:(String)->String={aes.encryptBase64(it)}
        val decrypt:(String)->String={aes.decryptStr(it)}
        val archive="b".repeat(64)
        try {
            val source=HttpTTS(id=11,name="new",url="https://fixture.invalid/tts")
            File(dir,RestoreIdentityPlan.HTTP_FILE).writeText(GSON.toJson(listOf(source)))
            fun preview(prefs:Map<String,*> = emptyMap<String,String>())=
                RestoreSourceApproval.preview(target,dir,q,archive,prefs,decrypt)
            val bad=preview(mapOf(PreferKey.ttsHttpGroupMembership to "{bad"))
            assertEquals(RestoreSourceApproval.State.BLOCKED,bad.rows.single().state)
            val original=preview()
            target.httpTTSDao.insert(HttpTTS(id=11,name="local",url="https://fixture.invalid/local"))
            val token=original.rows.single().token
            assertTrue(runCatching{RestoreSourceApproval.apply(target,dir,q,original,setOf(token),emptyMap<String,String>(),encrypt,decrypt)}.isFailure)
            assertFalse(q.exists())
            val fresh=preview()
            assertTrue(runCatching{RestoreSourceApproval.apply(target,dir,q,fresh,setOf(fresh.rows.single().token),
                emptyMap<String,String>(),{it},{it})}.isFailure)
            assertEquals(1,target.httpTTSDao.count)
            assertNull(target.cacheDao.get(RestoreSourceApproval.receiptKey(archive)))
            assertFalse(File(q,RestoreSourceApproval.mapFile(archive)).exists())
        } finally {target.close();root.deleteRecursively()}
    }
    @Test fun mappedReferencesAndRuntimeKeepLocalValuesAndRejectStaleSameKeyConsent() {
        val original=db();val target=db()
        val root=createTempDirectory("restore-mapped-references").toFile()
        val dir=File(root,"archive").apply{mkdirs()};val q=File(root,"pending")
        val aes=AES("0123456789abcdef".encodeToByteArray())
        val encrypt:(String)->String={aes.encryptBase64(it)}
        val decrypt:(String)->String={aes.decryptStr(it)}
        val hash="c".repeat(64)
        try {
            MockWebServer().use { a -> MockWebServer().use { b ->
                val old=HttpTTS(id=91,name="Source",url=a.url("/tts").toString(),
                    speakersJson="""[{"speakerName":"Voice","toneID":"voice"}]""")
                original.httpTTSDao.insert(old)
                val collision=old.copy(url=b.url("/tts").toString())
                val equivalent=old.copy(id=92)
                target.httpTTSDao.insert(collision,equivalent)
                File(dir,RestoreIdentityPlan.HTTP_FILE).writeText(GSON.toJson(original.httpTTSDao.all))
                RestoreIdentityPlan.exportEvidence(dir,encrypt,decrypt)
                val firstPref=mapOf(PreferKey.ttsVoiceSpeedCorrections to """{"http:92":1.1}""")
                val secondPref=mapOf(PreferKey.ttsVoiceSpeedCorrections to """{"http:92":1.2}""")
                val first=RestoreSourceApproval.preview(target,dir,q,hash,firstPref,decrypt)
                // Same keys, same reserved IDs, but different local value.
                assertNotEquals(first.fingerprint,RestoreSourceApproval.preview(target,dir,q,hash,secondPref,decrypt).fingerprint)
                assertTrue(runCatching{RestoreSourceApproval.apply(target,dir,q,first,emptySet(),secondPref,encrypt,decrypt)}.isFailure)
                val mapped=RestoreSourceApproval.apply(target,dir,q,first,emptySet(),firstPref,encrypt,decrypt)
                assertEquals(mapOf(91L to 92L),mapped.http.exact)
                val noPlugins=ExtendedFeatureBackup.PluginIdentityMap()
                assertEquals("92",RestoreMappedReferences.mapRoute(target,"91",mapped.http,noPlugins,emptyMap(),firstPref))
                val route="""{"engineType":"http","engineValue":"91","toneID":"voice"}"""
                val restored=checkNotNull(RestoreMappedReferences.mapRoute(target,route,mapped.http,noPlugins,emptyMap(),firstPref))
                assertEquals("92",org.json.JSONObject(restored).getString("engineValue"))
                assertNull(RestoreMappedReferences.mapRoute(target,route.replace("\"voice\"","\"missing\""),
                    mapped.http,noPlugins,emptyMap(),firstPref))
                val incoming=mapOf(PreferKey.ttsVoiceSpeedCorrections to """{"http:91":1.4,"http:91#tone:voice":1.3,"http:91#tone:missing":1.5}""",
                    PreferKey.ttsEngine to "91")
                val local=firstPref+(PreferKey.ttsEngine to "91")
                val plan=RestoreMappedReferences.planPreferences(target,incoming,local,mapped.http,noPlugins,emptyMap(),emptySet())
                assertTrue(PreferKey.ttsEngine in plan.deferred)
                assertFalse(PreferKey.ttsEngine in plan.updates)
                val speed=org.json.JSONObject(plan.updates.getValue(PreferKey.ttsVoiceSpeedCorrections))
                assertEquals(1.1,speed.getDouble("http:92"),0.0)
                assertEquals(1.3,speed.getDouble("http:92#tone:voice"),0.0)
                assertFalse(speed.has("http:92#tone:missing"))
                val runtime=File(dir,"sourceRuntime.json")
                runtime.writeText(GSON.toJson(SourceRuntimeBackup(items=listOf(
                    SourceRuntimeBackupItem("httpTts","httpTts:91",mapOf("token" to "source-only"),
                        "incoming",mapOf("new" to "mapped"))
                ))))
                val existing=io.legado.app.data.entities.Cache("userInfo_httpTts:92",encrypt("""{"token":"keep-only"}"""),0L)
                target.cacheDao.insert(existing)
                target.cacheDao.insert(io.legado.app.data.entities.Cache("sourceVariable_httpTts:92","target-only",0L))
                assertFalse(RestoreMappedReferences.restoreRuntime(target,runtime,mapped,encrypt,decrypt,{null},{}))
                assertEquals(existing,target.cacheDao.get(existing.key))
                assertEquals("target-only",target.cacheDao.get("sourceVariable_httpTts:92")?.value)
                assertEquals("mapped",target.cacheDao.get("v_httpTts:92_new")?.value)
                assertNull(target.cacheDao.get("v_httpTts:91_new"))
                assertFalse(RestoreMappedReferences.restoreRuntime(target,runtime,mapped,encrypt,decrypt,{null},{}))
                assertEquals("mapped",target.cacheDao.get("v_httpTts:92_new")?.value)
                assertEquals(0,a.requestCount);assertEquals(0,b.requestCount)
            } }
        } finally {original.close();target.close();root.deleteRecursively()}
    }

}
