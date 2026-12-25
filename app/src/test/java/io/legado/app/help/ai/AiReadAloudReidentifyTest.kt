package io.legado.app.help.ai

import android.app.Application
import io.legado.app.data.entities.AiReadAloudRoleCache
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.help.readaloud.speech.HttpTtsProbeStatus
import io.legado.app.help.readaloud.speech.HttpTtsSingleRequestExecutor
import io.legado.app.ui.book.read.isSameReidentifyContext
import io.legado.app.ui.book.read.page.entities.TextChapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class AiReadAloudReidentifyTest {

    @After
    fun tearDown() {
        AiReadAloudRoleService.resetReidentifyTestState()
    }

    @Test
    fun httpErrorClassifierDistinguishesTimeoutAuthAndRedactsSecrets() {
        val (timeoutStatus, timeoutReason) = HttpTtsSingleRequestExecutor.classifyThrowable(
            SocketTimeoutException("connect timed out")
        )
        assertEquals(HttpTtsProbeStatus.TRANSIENT_FAILURE, timeoutStatus)
        assertTrue(timeoutReason.contains("超时"))

        val (cfgStatus, cfgReason) = HttpTtsSingleRequestExecutor.classifyThrowable(
            IllegalArgumentException("Bearer secret-xyz missing apiKey=123")
        )
        assertEquals(HttpTtsProbeStatus.NEED_AUTH_OR_CONFIG, cfgStatus)
        assertFalse(cfgReason.contains("secret-xyz"))
        assertFalse(cfgReason.contains("123"))
    }

    @Test
    fun reidentifyBypassesExactCacheAndReplacesAtomicallyWithoutWritingRunning() = runBlocking {
        val backend = FakeReidentifyBackend("cache-1")
        val oldCache = successCache("cache-1", "旧旁白")
        backend.rows["cache-1"] = oldCache
        val executorCalls = AtomicInteger(0)
        var statusDuringRun: String? = null

        AiReadAloudRoleService.batchAssignmentExecutorOverride = { _, _, _, _ ->
            executorCalls.incrementAndGet()
            statusDuringRun = backend.rows["cache-1"]?.status
            AiReadAloudRoleService.RequestResult(
                segments = listOf(segment("新角色")),
                aiRequired = true,
                aiSatisfied = true
            )
        }

        val result = AiReadAloudRoleService.reidentifyChapterWithBackend(
            book = testBook(),
            textChapter = testChapter(),
            paragraphs = listOf("“你好。”"),
            backend = backend
        )

        assertEquals(AiReadAloudRoleState.STATUS_SUCCESS, result.status)
        assertEquals(1, executorCalls.get())
        assertEquals(AiReadAloudRoleCache.STATUS_SUCCESS, statusDuringRun)
        assertEquals(0, backend.rows["cache-1"]?.retryCount)
        assertTrue(backend.rows["cache-1"]?.segmentsJson.orEmpty().contains("新角色"))
        assertTrue(backend.upsertStatuses.none { it == AiReadAloudRoleCache.STATUS_RUNNING })
    }

    @Test
    fun reidentifyBypassesRetryCapOfThreeAndResetsRetryCountOnSuccess() = runBlocking {
        val backend = FakeReidentifyBackend("cache-retry")
        backend.rows["cache-retry"] = AiReadAloudRoleCache(
            cacheKey = "cache-retry",
            bookUrl = "book-key",
            chapterKey = "ch-1",
            chapterIndex = 0,
            chapterTitle = "第一章",
            contentHash = "hash",
            mode = "full",
            paragraphCount = 1,
            status = AiReadAloudRoleCache.STATUS_FAILED,
            retryCount = 3,
            lastError = "上次超时",
            segmentsJson = ""
        )
        val executorCalls = AtomicInteger(0)
        AiReadAloudRoleService.batchAssignmentExecutorOverride = { _, _, _, _ ->
            executorCalls.incrementAndGet()
            AiReadAloudRoleService.RequestResult(
                segments = listOf(segment("主角")),
                aiRequired = true,
                aiSatisfied = true
            )
        }

        val result = AiReadAloudRoleService.reidentifyChapterWithBackend(
            book = testBook(),
            textChapter = testChapter(),
            paragraphs = listOf("“出发。”"),
            backend = backend
        )

        assertEquals(AiReadAloudRoleState.STATUS_SUCCESS, result.status)
        assertEquals(1, executorCalls.get())
        assertEquals(0, backend.rows["cache-retry"]?.retryCount)
        assertEquals(AiReadAloudRoleCache.STATUS_SUCCESS, backend.rows["cache-retry"]?.status)
    }

    @Test
    fun reidentifyDeduplicatesConcurrentRequestsForSameCacheKey() = runBlocking {
        val backend = FakeReidentifyBackend("cache-sf")
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val executorCalls = AtomicInteger(0)

        AiReadAloudRoleService.batchAssignmentExecutorOverride = { _, _, _, _ ->
            executorCalls.incrementAndGet()
            started.complete(Unit)
            gate.await()
            AiReadAloudRoleService.RequestResult(
                segments = listOf(segment("甲")),
                aiRequired = true,
                aiSatisfied = true
            )
        }

        val first = async {
            AiReadAloudRoleService.reidentifyChapterWithBackend(
                book = testBook(),
                textChapter = testChapter(),
                paragraphs = listOf("“开始。”"),
                backend = backend
            )
        }
        started.await()
        val second = AiReadAloudRoleService.reidentifyChapterWithBackend(
            book = testBook(),
            textChapter = testChapter(),
            paragraphs = listOf("“开始。”"),
            backend = backend
        )
        assertEquals(AiReadAloudRoleState.STATUS_RUNNING, second.status)
        gate.complete(Unit)
        assertEquals(AiReadAloudRoleState.STATUS_SUCCESS, first.await().status)
        assertEquals(1, executorCalls.get())
    }

    @Test
    fun reidentifyFailureAndCancellationPreserveExistingSuccessRow() = runBlocking {
        val backend = FakeReidentifyBackend("cache-keep")
        val original = successCache("cache-keep", "手动修正角色", updatedAt = 100L)
        backend.rows["cache-keep"] = original

        AiReadAloudRoleService.batchAssignmentExecutorOverride = { _, _, _, _ ->
            throw RuntimeException("timeout")
        }
        val failed = AiReadAloudRoleService.reidentifyChapterWithBackend(
            book = testBook(),
            textChapter = testChapter(),
            paragraphs = listOf("“继续。”"),
            backend = backend
        )
        assertEquals(AiReadAloudRoleState.STATUS_FAILED, failed.status)
        assertTrue(failed.error.contains("已保留原结果"))
        assertEquals(original, backend.rows["cache-keep"])

        AiReadAloudRoleService.batchAssignmentExecutorOverride = { _, _, _, _ ->
            throw CancellationException("user cancelled")
        }
        val cancelled = runCatching {
            AiReadAloudRoleService.reidentifyChapterWithBackend(
                book = testBook(),
                textChapter = testChapter(),
                paragraphs = listOf("“继续。”"),
                backend = backend
            )
        }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
        assertEquals(original, backend.rows["cache-keep"])
    }

    @Test
    fun reidentifyRejectsCommitWhenManualEditOccursMidFlight() = runBlocking {
        val backend = FakeReidentifyBackend("cache-manual")
        val initial = successCache("cache-manual", "初始角色", updatedAt = 100L)
        backend.rows["cache-manual"] = initial
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()

        AiReadAloudRoleService.batchAssignmentExecutorOverride = { _, _, _, _ ->
            started.complete(Unit)
            gate.await()
            AiReadAloudRoleService.RequestResult(
                segments = listOf(segment("旧AI结果")),
                aiRequired = true,
                aiSatisfied = true
            )
        }

        val job = async {
            AiReadAloudRoleService.reidentifyChapterWithBackend(
                book = testBook(),
                textChapter = testChapter(),
                paragraphs = listOf("“我改了。”"),
                backend = backend
            )
        }
        started.await()
        val manualRow = successCache("cache-manual", "用户最新手改", updatedAt = 200L)
        backend.rows["cache-manual"] = manualRow
        AiReadAloudRoleService.bumpManualEditVersionForTest("cache-manual")
        gate.complete(Unit)

        val result = job.await()
        assertEquals(AiReadAloudRoleState.STATUS_SKIPPED, result.status)
        assertTrue(backend.rows["cache-manual"]?.segmentsJson.orEmpty().contains("用户最新手改"))
        assertEquals(0, backend.persistCount)
        assertEquals(0, backend.effectCount)
    }

    @Test
    fun staleContextGuardDetectsBookChapterUrlOrModelSwitch() {
        assertTrue(
            isSameReidentifyContext("bookA", 2, "ch2", "m1", "bookA", 2, "ch2", "m1")
        )
        assertFalse(
            isSameReidentifyContext("bookB", 2, "ch2", "m1", "bookA", 2, "ch2", "m1")
        )
        assertFalse(
            isSameReidentifyContext("bookA", 3, "ch2", "m1", "bookA", 2, "ch2", "m1")
        )
        assertFalse(
            isSameReidentifyContext("bookA", 2, "ch2-new", "m1", "bookA", 2, "ch2", "m1")
        )
        assertFalse(
            isSameReidentifyContext("bookA", 2, "ch2", "m2", "bookA", 2, "ch2", "m1")
        )
    }

    private fun testBook() = Book(bookUrl = "https://book.invalid/1", name = "测试书")

    private fun testChapter() = TextChapter(
        chapter = BookChapter(url = "ch-1", title = "第一章", bookUrl = "https://book.invalid/1", index = 0),
        position = 0,
        title = "第一章",
        chaptersSize = 1,
        sameTitleRemoved = false,
        isVip = false,
        isPay = false,
        effectiveReplaceRules = null
    ).apply { isCompleted = true }

    private fun segment(name: String) = AiReadAloudRoleService.Segment(
        paragraphIndex = 0,
        start = 0,
        end = 4,
        roleType = "character",
        characterName = name,
        confidence = 0.95
    )

    private fun successCache(cacheKey: String, characterName: String, updatedAt: Long = 100L) =
        AiReadAloudRoleCache(
            cacheKey = cacheKey,
            bookUrl = "book-key",
            chapterKey = "ch-1",
            chapterIndex = 0,
            chapterTitle = "第一章",
            contentHash = "hash",
            mode = "full",
            paragraphCount = 1,
            status = AiReadAloudRoleCache.STATUS_SUCCESS,
            retryCount = 0,
            segmentsJson = """{"segments":[{"paragraphIndex":0,"start":0,"end":4,"roleType":"character","characterName":"$characterName","characterId":0,"emotionName":"","emotionTag":"","confidence":1.0}]}""",
            updatedAt = updatedAt
        )

    private class FakeReidentifyBackend(private val cacheKey: String) : AiReadAloudRoleService.ReidentifyBackend {
        val rows = LinkedHashMap<String, AiReadAloudRoleCache>()
        val upsertStatuses = mutableListOf<String>()
        var persistCount = 0
        var effectCount = 0
        var contextValid = true

        override fun isEnabled(): Boolean = true
        override fun hasValidModel(): Boolean = true
        override fun migrateBook(book: Book) = Unit
        override fun buildRoleKey(book: Book, chapter: TextChapter, paragraphs: List<String>) =
            AiReadAloudRoleService.RoleCacheKey(
                cacheKey = cacheKey,
                promptCacheKey = "prompt-key",
                bookKey = "book-key",
                mode = "full",
                legacyMode = "full",
                prompt = "",
                contentHash = "hash",
                contextParagraphs = 0,
                mergeGapParagraphs = 0
            )
        override fun getExactCache(cacheKey: String): AiReadAloudRoleCache? = rows[cacheKey]
        override fun getLatestSuccessCache(
            book: Book,
            chapter: TextChapter,
            roleKey: AiReadAloudRoleService.RoleCacheKey
        ): AiReadAloudRoleCache? = rows[cacheKey]?.takeIf { it.status == AiReadAloudRoleCache.STATUS_SUCCESS }
        override fun upsertCache(cache: AiReadAloudRoleCache) {
            upsertStatuses += cache.status
            rows[cache.cacheKey] = cache
        }
        override fun commitIfUnchanged(
            expectedRows: Map<String, AiReadAloudRoleCache?>,
            stillAllowed: () -> Boolean,
            buildCache: () -> AiReadAloudRoleCache
        ): Boolean = synchronized(this) {
            if (!stillAllowed() || expectedRows.any { (key, row) -> rows[key] != row }) return@synchronized false
            val newCache = buildCache()
            if (!stillAllowed()) return@synchronized false
            upsertStatuses += newCache.status
            rows[newCache.cacheKey] = newCache
            true
        }
        override fun contextCurrent(book: Book, chapter: TextChapter, roleKey: AiReadAloudRoleService.RoleCacheKey,
            paragraphs: List<String>, stage: String) = contextValid
        override fun prepareCharacters(
            characterBookKey: String,
            segments: List<AiReadAloudRoleService.Segment>,
            candidates: List<AiReadAloudRoleService.CharacterCandidate>,
            paragraphs: List<String>
        ): () -> AiReadAloudRoleService.PersistedCharacters = {
            persistCount++
            AiReadAloudRoleService.PersistedCharacters(segments, emptyList())
        }
        override fun afterCharacterCommit(characterBookKey: String, sourceBookUrl: String, stage: String,
            result: AiReadAloudRoleService.PersistedCharacters) { effectCount++ }
        override fun characterHash(bookKey: String): String = "char-hash"
        override fun voiceHash(bookKey: String): String = "voice-hash"
        override fun buildPreview(
            bookKey: String,
            segments: List<AiReadAloudRoleService.Segment>,
            paragraphs: List<String>,
            source: String
        ): List<AiReadAloudRolePreviewSegment> = emptyList()
        override fun retainKeepAlive(book: Book, chapter: TextChapter, stage: String): String = "keep-1"
        override fun updateKeepAlive(
            taskId: String?,
            book: Book,
            chapter: TextChapter,
            stage: String,
            status: String,
            message: String,
            paragraphCount: Int,
            segmentCount: Int,
            usageSnapshot: AiReadAloudRoleService.RoleUsageSnapshot
        ) = Unit
        override fun releaseKeepAlive(taskId: String?) = Unit
        override fun postState(
            book: Book,
            chapter: TextChapter,
            stage: String,
            status: String,
            message: String,
            paragraphCount: Int,
            segmentCount: Int,
            createdCharacterCount: Int,
            newCharacterCandidateCount: Int,
            previewSource: String,
            previewSegments: List<AiReadAloudRolePreviewSegment>,
            error: String,
            usageSnapshot: AiReadAloudRoleService.RoleUsageSnapshot
        ) = Unit
        override fun logError(message: String, throwable: Throwable) = Unit
    }
}
