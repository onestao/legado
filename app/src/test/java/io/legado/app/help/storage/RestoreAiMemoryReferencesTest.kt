package io.legado.app.help.storage

import android.app.Application
import androidx.room.Room
import cn.hutool.crypto.symmetric.AES
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.AiMemoryFragment
import io.legado.app.data.entities.AiMemoryItem
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookAiChapterSummary
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookSource
import io.legado.app.help.ai.AiChapterSummaryService
import io.legado.app.help.ai.AiMemoryStore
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
class RestoreAiMemoryReferencesTest {
    private fun db()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),AppDatabase::class.java)
        .allowMainThreadQueries().build()
    private val aes=AES("0123456789abcdef".encodeToByteArray())
    private val encrypt:(String)->String={aes.encryptBase64(it)}
    private val decrypt:(String)->String={aes.decryptStr(it)}
    private val knowledge=RestoreKnowledgeReferences.Result(emptySet(),emptyMap(),emptyMap(),emptySet(),emptyMap(),0)
    private val ai=RestoreAiPrivateState.Result(emptySet(),emptyMap(),emptyMap(),emptyMap(),0)
    private fun source(digest:String,proofs:Map<String,String> = emptyMap())=RestoreSourceApproval.Result(
        RestoreIdentityPlan.HttpMapping(),proofs.keys,emptySet(),emptySet(),emptySet(),emptySet(),
        proofs,emptyMap(),emptySet(),true,digest)

    @Test fun actualTwoRoomFtsAndReceiptRejectCollisionDeleteAndMixedFormat() {
        val original=db();val target=db()
        val root=createTempDirectory("ai-memory-restore").toFile()
        val dir=File(root,"archive").apply{mkdirs()};val q=File(root,"pending")
        val digest="c".repeat(64)
        fun item(id:String,content:String)=AiMemoryItem(memoryId=id,content=content).let{
            it.copy(fingerprint=RestoreAiMemoryReferences.fingerprint(it))
        }
        fun fragment(id:String,content:String)=AiMemoryFragment(fragmentId=id,content=content,title="Fixture").let{
            it.copy(contentHash=RestoreAiMemoryReferences.contentHash(it))
        }
        fun restore(approved:Boolean)=RestoreAiMemoryReferences.restore(target,dir,q,source(digest),knowledge,ai,
            approved,encrypt,decrypt,{emptyMap<String,Any?>()},{false})
        try {
            val wanted=item("memory-new","sword synthetic data")
            val collision=item("memory-collision","sword conflicting incoming")
            val local=item("memory-collision","local preserved")
            val wantedFragment=fragment("fragment-new","sword synthetic fragment")
            val collidingFragment=fragment("foreign-id","sword existing fragment")
            val localFragment=collidingFragment.copy(fragmentId="local-id")
            original.aiMemoryDao.upsertItemWithFts(wanted);original.aiMemoryDao.upsertItemWithFts(collision)
            original.aiMemoryDao.upsertFragmentWithFts(wantedFragment);original.aiMemoryDao.upsertFragmentWithFts(collidingFragment)
            target.aiMemoryDao.upsertItemWithFts(local);target.aiMemoryDao.upsertFragmentWithFts(localFragment)
            ExtendedFeatureBackup.exportAll(original,dir,encrypt,decrypt)
            assertFalse(File(dir,ExtendedFeatureBackup.AI_MEMORY_FILE).exists())
            val cipher=File(dir,RestoreAiMemoryReferences.MEMORY_V1).readText()
            assertFalse(cipher.contains("sword"));assertTrue(decrypt(cipher).contains("sword"))
            assertTrue(RestoreAiMemoryReferences.preview(dir,decrypt).present)
            assertTrue(restore(false).pendingFiles.isNotEmpty())
            assertNull(target.aiMemoryDao.item(wanted.memoryId))
            File(dir,ExtendedFeatureBackup.AI_MEMORY_FILE).writeText(GSON.toJson(ExtendedFeatureBackup.AiMemoryBackupSnapshot(listOf(wanted))))
            assertFalse(RestoreAiMemoryReferences.preview(dir,decrypt).valid)
            assertEquals(0,restore(true).applied);assertNull(target.aiMemoryDao.item(wanted.memoryId))
            File(dir,ExtendedFeatureBackup.AI_MEMORY_FILE).delete()
            val result=restore(true)
            assertEquals(2,result.applied);assertTrue(result.pendingFiles.isNotEmpty())
            assertEquals(wanted,target.aiMemoryDao.item(wanted.memoryId))
            assertEquals(local,target.aiMemoryDao.item(collision.memoryId))
            assertEquals(wantedFragment,target.aiMemoryDao.fragment(wantedFragment.fragmentId))
            assertNull(target.aiMemoryDao.fragment(collidingFragment.fragmentId))
            assertEquals(localFragment,target.aiMemoryDao.fragment(localFragment.fragmentId))
            assertEquals(listOf(wanted.memoryId),target.aiMemoryDao.searchItems("\"sword\"","global","","").map{it.memoryId})
            assertEquals(setOf(wantedFragment.fragmentId,localFragment.fragmentId),
                target.aiMemoryDao.searchFragments("\"sword\"","global","","").map{it.fragmentId}.toSet())
            target.aiMemoryDao.deleteItem(wanted.memoryId)
            val prefix="restore.identity.ai-memory.v1.$digest."
            target.cacheDao.restoreKnowledgeReceipts(prefix).forEach{target.cacheDao.delete(it.key)}
            assertEquals(0,restore(true).applied);assertNull(target.aiMemoryDao.item(wanted.memoryId))
            assertTrue(target.aiMemoryDao.searchItems("\"sword\"","global","","").isEmpty())
        }finally{original.close();target.close();root.deleteRecursively()}
    }

    @Test fun actualBookNameAuthorAndReadSessionMappingNeverUsesUnrelatedSession() {
        val original=db();val target=db()
        val root=createTempDirectory("ai-memory-scope").toFile()
        val dir=File(root,"archive").apply{mkdirs()};val q=File(root,"pending")
        try{
            MockWebServer().use { server->
                val rule=BookSource(bookSourceUrl=server.url("/source").toString(),bookSourceName="Fixture")
                val book=Book(bookUrl=server.url("/book").toString(),origin=rule.bookSourceUrl,name="Title",author="Author")
                original.bookSourceDao.insert(rule);target.bookSourceDao.insert(rule)
                original.bookDao.insert(book);target.bookDao.insert(book)
                File(dir,"bookshelf.json").writeText(GSON.toJson(listOf(book)))
                val key=AiMemoryStore.bookKey(book.name,book.author)
                val good=AiMemoryItem(memoryId="book-memory",scope=AiMemoryItem.SCOPE_BOOK,bookKey=key,
                    sessionId="old-read",type=AiMemoryItem.TYPE_PLOT_FACT,content="sword fact",
                    sourceIds="""{"sessionId":"old-read"}""").let{it.copy(fingerprint=RestoreAiMemoryReferences.fingerprint(it))}
                val unknown=good.copy(memoryId="unproven-session",sessionId="unmapped",sourceIds="""{"sessionId":"unmapped"}""")
                    .let{it.copy(fingerprint=RestoreAiMemoryReferences.fingerprint(it))}
                val fragment=AiMemoryFragment(fragmentId="book-fragment",scope=AiMemoryItem.SCOPE_BOOK,bookKey=key,
                    sessionId="old-read",sourceType=AiMemoryFragment.SOURCE_READ_AI,content="sword fragment")
                    .let{it.copy(contentHash=RestoreAiMemoryReferences.contentHash(it))}
                original.aiMemoryDao.upsertItemWithFts(good);original.aiMemoryDao.upsertItemWithFts(unknown)
                original.aiMemoryDao.upsertFragmentWithFts(fragment)
                ExtendedFeatureBackup.exportAll(original,dir,encrypt,decrypt)
                val scopes=knowledge.copy(provenScopes=mapOf(book.bookUrl to book.bookUrl))
                val mapped=ai.copy(readSessions=mapOf("old-read" to "new-read"))
                val history=io.legado.app.ui.book.read.ReadAiBookHistory(bookUrl=book.bookUrl,sessions=listOf(
                    io.legado.app.ui.book.read.ReadAiSession(id="new-read")))
                val current=mapOf(io.legado.app.constant.PreferKey.aiReadHistoryList to GSON.toJson(listOf(history)))
                val result=RestoreAiMemoryReferences.restore(target,dir,q,
                    source("e".repeat(64),mapOf(rule.bookSourceUrl to RestoreSourceApproval.contract(rule))),scopes,mapped,
                    true,encrypt,decrypt,{current},{false})
                assertEquals(2,result.applied);assertTrue(result.pendingFiles.isNotEmpty())
                val item=checkNotNull(target.aiMemoryDao.item(good.memoryId))
                val saved=checkNotNull(target.aiMemoryDao.fragment(fragment.fragmentId))
                assertEquals("new-read",item.sessionId);assertEquals("new-read",saved.sessionId)
                assertEquals(RestoreAiMemoryReferences.fingerprint(item),item.fingerprint)
                assertEquals(RestoreAiMemoryReferences.contentHash(saved),saved.contentHash)
                assertNull(target.aiMemoryDao.item(unknown.memoryId))
                assertEquals(listOf(item),target.aiMemoryDao.searchItems("\"sword\"","book",key,"new-read"))
                assertTrue(target.aiMemoryDao.searchItems("\"sword\"","book",key,"other-read").isEmpty())
                assertTrue(target.aiMemoryDao.searchFragments("\"sword\"","book","wrong::book","new-read").isEmpty())
                assertEquals(0,server.requestCount)
            }
        }finally{original.close();target.close();root.deleteRecursively()}
    }

    @Test fun actualConsumerInputChecksBookChapterAndContentThenNeverReactivatesDeleted() {
        val original=db();val target=db()
        val root=createTempDirectory("ai-summary-restore").toFile()
        val dir=File(root,"archive").apply{mkdirs()};val q=File(root,"pending")
        try {
            MockWebServer().use { server->
                val rule=BookSource(bookSourceUrl=server.url("/source").toString(),bookSourceName="Fixture")
                val book=Book(bookUrl=server.url("/book").toString(),origin=rule.bookSourceUrl,name="Fixture",author="Writer")
                val chapter=BookChapter(url=server.url("/chapter").toString(),bookUrl=book.bookUrl,title="Chapter",index=0)
                val input=AiChapterSummaryService.SummaryInput(book,chapter,"actual final processed content")
                val summary=BookAiChapterSummary(cacheKey=input.cacheKey,bookUrl=book.bookUrl,bookName=book.name,
                    chapterIndex=0,chapterKey=input.chapterKey,chapterTitle=chapter.title,contentHash=input.contentHash,
                    modelId="old-provider-id",modelName="Historical model",summary="synthetic private summary")
                original.bookSourceDao.insert(rule);target.bookSourceDao.insert(rule)
                original.bookDao.insert(book);target.bookDao.insert(book)
                target.bookChapterDao.insert(chapter)
                original.bookAiChapterSummaryDao.upsert(summary)
                val secondChapter=chapter.copy(index=1,url=server.url("/chapter2").toString(),title="Second")
                val secondInput=AiChapterSummaryService.SummaryInput(book,secondChapter,"second exact content")
                val second=summary.copy(cacheKey=secondInput.cacheKey,chapterIndex=1,chapterKey=secondInput.chapterKey,
                    chapterTitle=secondInput.chapterTitle,contentHash=secondInput.contentHash)
                val thirdChapter=chapter.copy(index=2,url=server.url("/chapter3").toString(),title="Third")
                val thirdInput=AiChapterSummaryService.SummaryInput(book,thirdChapter,"third exact content")
                val third=summary.copy(cacheKey=thirdInput.cacheKey,chapterIndex=2,chapterKey=thirdInput.chapterKey,
                    chapterTitle=thirdInput.chapterTitle,contentHash=thirdInput.contentHash)
                original.bookAiChapterSummaryDao.upsert(second);original.bookAiChapterSummaryDao.upsert(third)
                target.bookChapterDao.insert(secondChapter,thirdChapter)
                File(dir,"bookshelf.json").writeText(GSON.toJson(listOf(book)))
                ExtendedFeatureBackup.exportAll(original,dir,encrypt,decrypt)
                val proof=source("d".repeat(64),mapOf(rule.bookSourceUrl to RestoreSourceApproval.contract(rule)))
                val mapped=knowledge.copy(provenScopes=mapOf(book.bookUrl to book.bookUrl))
                fun restore(approved:Boolean)=RestoreAiMemoryReferences.restore(target,dir,q,proof,mapped,ai,
                    approved,encrypt,decrypt,{emptyMap<String,Any?>()},{false})
                assertFalse(File(dir,ExtendedFeatureBackup.AI_CHAPTER_SUMMARY_FILE).exists())
                assertTrue(restore(false).pendingFiles.isNotEmpty())
                assertNull(RestoreAiMemoryReferences.activateSummary(target,q,input,encrypt,decrypt))
                assertEquals(3,restore(true).waitingSummaries)
                assertNull(target.bookAiChapterSummaryDao.get(input.cacheKey))
                assertNull(RestoreAiMemoryReferences.activateSummary(target,q,input.copy(content="changed"),encrypt,decrypt))
                assertTrue(runCatching{
                    RestoreAiMemoryReferences.saveNormalSummary(target,q,summary.copy(summary="failed cache persistence"),
                        {throw java.io.IOException("synthetic marker failure")},decrypt)
                }.isFailure)
                assertNull(target.bookAiChapterSummaryDao.get(input.cacheKey))
                val saved=RestoreAiMemoryReferences.activateSummary(target,q,input,encrypt,decrypt)
                assertEquals(summary.copy(modelId=""),saved)
                assertEquals(saved,target.bookAiChapterSummaryDao.get(input.cacheKey))
                val refreshed=second.copy(summary="normal generated fresh summary",modelId="current")
                RestoreAiMemoryReferences.saveNormalSummary(target,q,refreshed,encrypt,decrypt)
                assertEquals(refreshed,target.bookAiChapterSummaryDao.get(second.cacheKey))
                // Simulate damaged pending in a separate key: a normal fresh
                // result remains usable, even if the old ciphertext is later repaired.
                val pendingDir=File(q,"chapter-summary-v1")
                val thirdFile=checkNotNull(pendingDir.listFiles()?.single{f->
                    f.extension=="pending"&&decrypt(f.readText()).contains(third.cacheKey)
                })
                val originalCipher=thirdFile.readText()
                thirdFile.writeText("not valid ciphertext")
                val freshThird=third.copy(summary="normal despite damaged old restore",modelId="current")
                RestoreAiMemoryReferences.saveNormalSummary(target,q,freshThird,encrypt,decrypt)
                assertEquals(freshThird,target.bookAiChapterSummaryDao.get(third.cacheKey))
                thirdFile.writeText(originalCipher)
                target.bookAiChapterSummaryDao.deleteByBook(book.bookUrl)
                assertNull(RestoreAiMemoryReferences.activateSummary(target,q,input,encrypt,decrypt))
                assertNull(RestoreAiMemoryReferences.activateSummary(target,q,secondInput,encrypt,decrypt))
                assertNull(RestoreAiMemoryReferences.activateSummary(target,q,thirdInput,encrypt,decrypt))
                assertEquals(0,restore(true).waitingSummaries)
                assertEquals(0,server.requestCount)
            }
        }finally{original.close();target.close();root.deleteRecursively()}
    }
}
