package io.legado.app.help.storage

import android.app.Application
import androidx.room.Room
import io.legado.app.constant.PreferKey
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.AiMemoryItem
import io.legado.app.data.entities.AiReadAloudRoleCache
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookAiChapterSummary
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.BookParagraphRule
import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.entities.ParagraphRule
import io.legado.app.data.entities.ReadAloudSpeakerGroup
import io.legado.app.data.entities.ReadAloudSpeakerGroupItem
import io.legado.app.data.entities.ReadMenuCustomButton
import io.legado.app.data.entities.TtsPluginTrust
import io.legado.app.help.ai.AiChapterSummaryService
import io.legado.app.help.book.BookIdentity
import io.legado.app.help.knowledge.KnowledgeStore
import io.legado.app.ui.book.read.ReadMenuButtonConfig
import io.legado.app.utils.GSON
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import splitties.init.injectAsAppCtx
import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory

/** Genuine app paths with two distinct fake keys; no actual app password/network changes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
class ArchiveRestoreCryptoScopesTest {
    @Before fun appContext(){RuntimeEnvironment.getApplication().injectAsAppCtx()}
    private fun db()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),AppDatabase::class.java)
        .allowMainThreadQueries().build()
    private fun archiveCipher()=ArchiveTransferCipher.fromPassword("档案 synthetic 🌏 foreign password".toCharArray())
    private fun localCipher()=ArchiveTransferCipher.fromPassword("本机 independent synthetic receipt key".toCharArray())
    private fun source(digest:String,bookSource:BookSource?=null)=RestoreSourceApproval.Result(
        RestoreIdentityPlan.HttpMapping(),bookSource?.let{setOf(it.bookSourceUrl)}?:emptySet(),emptySet(),emptySet(),
        emptySet(),emptySet(),bookSource?.let{mapOf(it.bookSourceUrl to RestoreSourceApproval.contract(it))}?:emptyMap(),
        emptyMap(),emptySet(),true,digest)
    private val emptyKnowledge=RestoreKnowledgeReferences.Result(emptySet(),emptyMap(),emptyMap(),emptySet(),emptyMap(),0)
    private val emptyAi=RestoreAiPrivateState.Result(emptySet(),emptyMap(),emptyMap(),emptyMap(),0)
    private fun assertLocalMarker(file:File,archive:ArchiveTransferCipher,local:ArchiveTransferCipher,digest:String) {
        assertTrue(file.isFile)
        val cipher=file.readText()
        assertTrue(local.decrypt(cipher).contains(digest))
        assertThrows(IOException::class.java){archive.decrypt(cipher)}
    }

    @Test fun sourceEvidenceUsesArchiveKeyButDurableMappingUsesDeviceKeyAndReplayIsStable() {
        val old=db();val target=db();val root=createTempDirectory("archive-source-split").toFile()
        val dir=File(root,"archive").apply{mkdirs()};val q=File(root,"pending")
        val hash="a".repeat(64);val prefs=emptyMap<String,Any?>()
        try {
            MockWebServer().use { server->
                val incoming=HttpTTS(id=11,name="Foreign",url=server.url("/synthetic-tts").toString(),
                    header="{\"Authorization\":\"synthetic archive-only header\"}")
                old.httpTTSDao.insert(incoming)
                val localRow=incoming.copy(name="Local",url=server.url("/synthetic-local").toString())
                target.httpTTSDao.insert(localRow)
                archiveCipher().use { archive->localCipher().use { local->
                    File(dir,RestoreIdentityPlan.HTTP_FILE).writeText(GSON.toJson(old.httpTTSDao.all))
                    RestoreIdentityPlan.exportEvidence(dir,archive::encrypt,archive::decrypt)
                    val wrong=RestoreSourceApproval.previewWithArchive(target,dir,q,hash,prefs,local::decrypt,local::decrypt)
                    assertTrue(RestoreSourceApproval.Kind.HTTP in wrong.invalidSections)
                    assertTrue(wrong.rows.none{it.state==RestoreSourceApproval.State.APPROVAL})
                    assertFalse(q.exists());assertEquals(1,target.httpTTSDao.count)
                    val preview=RestoreSourceApproval.previewWithArchive(target,dir,q,hash,prefs,archive::decrypt,local::decrypt)
                    val token=preview.rows.single().token
                    assertEquals(RestoreSourceApproval.State.APPROVAL,preview.rows.single().state)
                    val first=RestoreSourceApproval.applyWithArchive(target,dir,q,preview,setOf(token),prefs,
                        archive::decrypt,local::encrypt,local::decrypt)
                    val mapped=first.http.exact.getValue(11L)
                    assertNotEquals(11L,mapped);assertEquals(localRow,target.httpTTSDao.get(11))
                    val marker=File(q,RestoreSourceApproval.mapFile(hash))
                    assertLocalMarker(marker,archive,local,hash)
                    val before=marker.readBytes()
                    val badLocal=RestoreSourceApproval.previewWithArchive(target,dir,q,hash,prefs,archive::decrypt,archive::decrypt)
                    assertTrue(badLocal.rows.none{it.state==RestoreSourceApproval.State.APPROVAL})
                    assertEquals(2,target.httpTTSDao.count);assertArrayEquals(before,marker.readBytes())
                    val replay=RestoreSourceApproval.previewWithArchive(target,dir,q,hash,prefs,archive::decrypt,local::decrypt)
                    val retry=RestoreSourceApproval.applyWithArchive(target,dir,q,replay,emptySet(),prefs,
                        archive::decrypt,local::encrypt,local::decrypt)
                    assertEquals(first.http.exact,retry.http.exact);assertEquals(2,target.httpTTSDao.count)
                    assertEquals(0,server.requestCount)
                }}
            }
        }finally{old.close();target.close();root.deleteRecursively()}
    }

    @Test fun pluginMetadataArchiveDecryptAndQuarantineLocalEncryptNoPlaintextFallback() {
        val old=db();val target=db();val root=createTempDirectory("archive-plugin-split").toFile()
        val dir=File(root,"archive").apply{mkdirs()};val q=File(root,"pending")
        try {
            archiveCipher().use{archive->localCipher().use{local->
                val trust=TtsPluginTrust("fixture.archive.owner",false,"a1".repeat(32))
                old.ttsPluginDao.upsertTrust(trust)
                old.aiReadAloudRoleCacheDao.upsert(AiReadAloudRoleCache(cacheKey="fixture:0",
                    bookUrl="https://fixture.invalid/book",chapterIndex=0,status=AiReadAloudRoleCache.STATUS_SUCCESS,
                    segmentsJson="[{ \"role\": \"synthetic-role\", \"text\": \"private\" }]"))
                ExtendedFeatureBackup.exportAll(old,dir,archive::encrypt,archive::decrypt)
                val plugin=File(dir,ExtendedFeatureBackup.TTS_PLUGINS_FILE)
                val encoded=plugin.readText()
                val plain=archive.decrypt(encoded)
                plugin.writeText(plain)
                val bad=ExtendedFeatureBackup.restoreAllWithArchive(target,dir,q,archive::decrypt,local::encrypt,local::decrypt)
                assertEquals(ExtendedFeatureBackup.Status.ERROR,bad.sections.first().status)
                assertNull(target.ttsPluginDao.getTrust(trust.packageName))
                plugin.writeText(encoded)
                val wrong=ExtendedFeatureBackup.restoreAllWithArchive(target,dir,q,local::decrypt,local::encrypt,local::decrypt)
                assertEquals(ExtendedFeatureBackup.Status.ERROR,wrong.sections.first().status)
                assertNull(target.ttsPluginDao.getTrust(trust.packageName))
                val good=ExtendedFeatureBackup.restoreAllWithArchive(target,dir,q,archive::decrypt,local::encrypt,local::decrypt)
                assertTrue(good.pluginsChanged)
                assertFalse(checkNotNull(target.ttsPluginDao.getTrust(trust.packageName)).enabled)
                val pending=File(q,ExtendedFeatureBackup.AI_ROLE_CACHE_FILE+".pending").readText().split("\n",limit=3)
                assertEquals("legado-quarantine-v1",pending[0])
                assertEquals(File(dir,ExtendedFeatureBackup.AI_ROLE_CACHE_FILE).readText(),local.decrypt(pending[2]))
                assertThrows(IOException::class.java){archive.decrypt(pending[2])}
                assertTrue(target.aiReadAloudRoleCacheDao.all().isEmpty())
            }}
        }finally{old.close();target.close();root.deleteRecursively()}
    }

    @Test fun knowledgeAndExecutableReceiptsAreLocalAndNewRulesRemainDisabled() {
        val old=db();val target=db();val root=createTempDirectory("archive-knowledge-exec-split").toFile()
        val dir=File(root,"archive").apply{mkdirs()};val q=File(root,"pending")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val hash="b".repeat(64);val prefs=emptyMap<String,Any?>()
        try {
            MockWebServer().use{server->
                val src=BookSource(bookSourceUrl=server.url("/source").toString(),bookSourceName="Fixture")
                val book=Book(bookUrl=server.url("/book").toString(),origin=src.bookSourceUrl,name="Fixture",author="Writer")
                old.bookSourceDao.insert(src);target.bookSourceDao.insert(src);old.bookDao.insert(book);target.bookDao.insert(book)
                val http=HttpTTS(id=11,name="Original",url=server.url("/tts").toString(),
                    speakersJson="[{\"speakerName\":\"Voice\",\"toneID\":\"voice\"}]")
                old.httpTTSDao.insert(http);target.httpTTSDao.insert(http.copy(id=92))
                val scope=BookIdentity.key(book)
                val role=BookCharacter(bookUrl=scope,name="Synthetic role",entityUuid=BookCharacter.newEntityUuid(),
                    speechRouteJson="{\"engineType\":\"http\",\"engineValue\":\"11\",\"toneID\":\"voice\"}")
                old.bookCharacterDao.insertCharacter(role)
                val gid=old.readAloudSpeakerGroupDao.insertGroup(ReadAloudSpeakerGroup(name="Fixture group",createdAt=200))
                old.readAloudSpeakerGroupDao.insertItems(listOf(ReadAloudSpeakerGroupItem(groupId=gid,
                    engineType="http",engineValue="11",engineName="Original",speakerName="Voice",toneID="voice")))
                val rule=ParagraphRule(id=11,name="Archived rule",script="java.put('never','run');")
                old.paragraphRuleDao.insert(rule);old.paragraphRuleDao.insertBookRule(BookParagraphRule(book.bookUrl,11,true))
                old.readMenuCustomButtonDao.insert(ReadMenuCustomButton(id=11,name="Archived menu",script="java.put('never','run');"))
                archiveCipher().use{archive->localCipher().use{local->
                    fun write(name:String,data:Any)=File(dir,name).writeText(GSON.toJson(data))
                    write("bookshelf.json",old.bookDao.all);write(RestoreSourceApproval.BOOK_FILE,old.bookSourceDao.all)
                    write(RestoreIdentityPlan.HTTP_FILE,old.httpTTSDao.all);RestoreIdentityPlan.exportEvidence(dir,archive::encrypt,archive::decrypt)
                    write(Backup.bookCharactersFileName,old.bookCharacterDao.allCharacters())
                    val groups=KnowledgeStore(old).groupsWithIdentityForBackup()
                    write(Backup.knowledgeSpeakerGroupsFileName,groups.map{it.second})
                    RestoreKnowledgeReferences.exportGroupIdentity(dir,groups,archive::encrypt,archive::decrypt)
                    ExtendedFeatureBackup.exportAll(old,dir,archive::encrypt,archive::decrypt)
                    val preview=RestoreSourceApproval.previewWithArchive(target,dir,q,hash,prefs,archive::decrypt,local::decrypt)
                    val mapped=RestoreSourceApproval.applyWithArchive(target,dir,q,preview,emptySet(),prefs,
                        archive::decrypt,local::encrypt,local::decrypt)
                    val knowledge=RestoreKnowledgeReferences.restoreWithArchive(target,dir,q,mapped,
                        ExtendedFeatureBackup.PluginIdentityMap(),emptyMap(),{prefs},archive::decrypt,local::encrypt,local::decrypt)
                    assertNotNull(target.bookCharacterDao.getCharacterByUuid(role.entityUuid))
                    val group=knowledge.groups.getValue(gid)
                    assertEquals("92",target.readAloudSpeakerGroupDao.itemsByGroup(group).single().engineValue)
                    assertLocalMarker(File(q,"restore-knowledge-map-v1.$hash.pending"),archive,local,hash)
                    fun restore(approved:Boolean, incoming:(String)->String=archive::decrypt)=
                        RestoreExecutableRules.restoreWithArchive(target,dir,q,mapped,knowledge,approved,false,prefs,
                            incoming,local::encrypt,local::decrypt,{prefs},{_,_->error("Layout must not activate")},{false})
                    assertTrue(restore(false).pendingFiles.isNotEmpty())
                    assertTrue(restore(true,local::decrypt).pendingFiles.isNotEmpty())
                    assertTrue(target.paragraphRuleDao.all().isEmpty())
                    val exec=restore(true)
                    val ruleId=checkNotNull(exec.paragraphs[11]).targetId
                    assertFalse(target.paragraphRuleDao.bookRules(book.bookUrl).single{it.ruleId==ruleId}.enabled)
                    assertTrue(target.paragraphRuleDao.enabledRuleIdsForBook(book.bookUrl).isEmpty())
                    assertLocalMarker(File(q,"restore-executable-map-v1.$hash.pending"),archive,local,hash)
                    assertEquals(0,server.requestCount)
                }}
            }
        }finally{old.close();target.close();root.deleteRecursively()}
    }

    @Test fun privateStateAndMemorySummaryLocalQueuesSurviveArchiveCipherRelease() {
        val app=RuntimeEnvironment.getApplication();app.injectAsAppCtx()
        val old=db();val target=db();val root=createTempDirectory("archive-ai-split").toFile()
        val dir=File(root,"archive").apply{mkdirs()};val q=File(root,"pending")
        val hash="d".repeat(64);val key=PreferKey.aiSystemPrompt
        val localPrefs=linkedMapOf<String,Any?>()
        try {
            MockWebServer().use{server->
                val src=BookSource(bookSourceUrl=server.url("/source").toString(),bookSourceName="Fixture")
                val book=Book(bookUrl=server.url("/book").toString(),origin=src.bookSourceUrl,name="Book",author="Writer")
                val chapter=BookChapter(url=server.url("/chapter").toString(),bookUrl=book.bookUrl,title="Chapter",index=0)
                val input=AiChapterSummaryService.SummaryInput(book,chapter,"synthetic exact final chapter content")
                val summary=BookAiChapterSummary(cacheKey=input.cacheKey,bookUrl=book.bookUrl,bookName=book.name,
                    chapterIndex=0,chapterKey=input.chapterKey,chapterTitle=chapter.title,contentHash=input.contentHash,
                    modelId="old-model",modelName="Historical label",summary="private synthetic summary")
                old.bookSourceDao.insert(src);target.bookSourceDao.insert(src);old.bookDao.insert(book);target.bookDao.insert(book)
                target.bookChapterDao.insert(chapter);old.bookAiChapterSummaryDao.upsert(summary)
                val item=AiMemoryItem(memoryId="archive-fixture-memory",content="sword synthetic memory").let{
                    it.copy(fingerprint=RestoreAiMemoryReferences.fingerprint(it))}
                old.aiMemoryDao.upsertItemWithFts(item)
                File(dir,"bookshelf.json").writeText(GSON.toJson(listOf(book)))
                val mapped=source(hash,src)
                val knowledge=emptyKnowledge.copy(provenScopes=mapOf(book.bookUrl to book.bookUrl))
                localCipher().use{local->
                    archiveCipher().use{archive->
                        RestoreAiPrivateState.export(dir,mapOf(key to "private synthetic prompt"),archive::encrypt,archive::decrypt)
                        ExtendedFeatureBackup.exportAll(old,dir,archive::encrypt,archive::decrypt)
                        fun privateRestore(approved:Boolean)=RestoreAiPrivateState.restoreWithArchive(target,dir,q,mapped,knowledge,
                            ExtendedFeatureBackup.PluginIdentityMap(),emptyMap(),localPrefs.toMap(),approved,
                            archive::decrypt,local::encrypt,local::decrypt,{localPrefs.toMap()},
                            {expected,updates->if(expected.any{(k,v)->localPrefs[k]!=v})false else {localPrefs.putAll(updates);true}},{false})
                        assertTrue(privateRestore(false).pendingFiles.isNotEmpty());assertTrue(localPrefs.isEmpty())
                        val ai=privateRestore(true)
                        assertEquals("private synthetic prompt",localPrefs[key])
                        assertLocalMarker(File(q,"restore-ai-state-map-v1.$hash.pending"),archive,local,hash)
                        val wrong=RestoreAiMemoryReferences.restoreWithArchive(target,dir,q,mapped,knowledge,ai,true,
                            local::decrypt,local::encrypt,local::decrypt,{localPrefs.toMap()},{false})
                        assertEquals(0,wrong.applied);assertEquals(0,wrong.waitingSummaries)
                        val result=RestoreAiMemoryReferences.restoreWithArchive(target,dir,q,mapped,knowledge,ai,true,
                            archive::decrypt,local::encrypt,local::decrypt,{localPrefs.toMap()},{false})
                        assertEquals(1,result.applied);assertEquals(1,result.waitingSummaries)
                        assertEquals(item,target.aiMemoryDao.item(item.memoryId))
                        assertLocalMarker(File(q,"restore-ai-memory-map-v1.$hash.pending"),archive,local,hash)
                        val queued=File(q,"chapter-summary-v1").listFiles()!!.single{it.extension=="pending"}
                        assertTrue(local.decrypt(queued.readText()).contains(input.cacheKey))
                        assertThrows(IOException::class.java){archive.decrypt(queued.readText())}
                    } // archive key deliberately no longer exists
                    assertNull(target.bookAiChapterSummaryDao.get(input.cacheKey))
                    val restored=RestoreAiMemoryReferences.activateSummary(target,q,input,local::encrypt,local::decrypt)
                    assertEquals(summary.copy(modelId=""),restored)
                    assertEquals(restored,target.bookAiChapterSummaryDao.get(input.cacheKey))
                    assertEquals(0,server.requestCount)
                }
            }
        }finally{old.close();target.close();root.deleteRecursively()}
    }
}
