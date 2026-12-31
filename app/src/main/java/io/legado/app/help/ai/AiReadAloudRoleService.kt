package io.legado.app.help.ai

import androidx.annotation.VisibleForTesting
import io.legado.app.constant.AppLog
import io.legado.app.constant.EventBus
import io.legado.app.data.appDb
import io.legado.app.data.entities.AiReadAloudRoleCache
import io.legado.app.data.entities.AiReadAloudUsageRecord
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.KnowledgeRecord
import io.legado.app.help.knowledge.KnowledgeVoiceCatalog
import io.legado.app.help.knowledge.KnowledgeVoiceHint
import io.legado.app.help.book.characterBookKey
import io.legado.app.help.character.BookCharacterIdentityMigrator
import io.legado.app.help.character.BookCharacterProfileMeta
import io.legado.app.help.config.AppConfig
import io.legado.app.help.storage.BackupAES
import io.legado.app.help.storage.RestoreReadAloudCacheProjection
import io.legado.app.help.storage.RestoreRoleCacheReferences
import io.legado.app.help.storage.RestorePendingArchives
import io.legado.app.utils.defaultSharedPreferences
import splitties.init.appCtx
import java.io.File
import io.legado.app.help.readaloud.ReadAloudConfigChangeNotifier
import io.legado.app.help.readaloud.role.ReadAloudRolePreprocessResult
import io.legado.app.help.readaloud.role.ReadAloudRolePreprocessor
import io.legado.app.help.readaloud.role.ReadAloudRoleUnit
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechRouteSanitizer
import io.legado.app.help.readaloud.speech.BookRoleCastingPlan
import io.legado.app.help.readaloud.speech.ReadAloudOfflinePolicy
import io.legado.app.model.ReadBook
import io.legado.app.ui.book.read.page.entities.TextChapter
import io.legado.app.ui.main.ai.AiChatMessage
import io.legado.app.utils.MD5Utils
import io.legado.app.utils.postEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

object AiReadAloudRoleService {

    private const val TOOL_RECORD_SEGMENTS = "record_read_aloud_role_segments"
    private const val TOOL_CONFIRM_UNITS = "confirm_read_aloud_role_units"
    private const val TARGET_GROUP_SIZE = 12
    private const val MAX_SEARCH_BATCH_TARGET_UNITS = 48
    private const val MAX_SEARCH_BATCH_CONTEXT_CHARS = 18_000
    private const val PLAYBACK_ASSIGNMENT_ATTEMPTS = 3
    private const val UNKNOWN_RETRY_ATTEMPTS = 1
    private const val RUNNING_WAIT_STEP_MILLIS = 600L
    private const val RUNNING_WAIT_TIMEOUT_MILLIS = 120_000L
    private const val PLAYBACK_CACHE_SCHEMA_VERSION = "playback-v1"
    private const val MIN_AUTO_CREATE_CHARACTER_CONFIDENCE = 0.62
    private val runningCacheKeys = ConcurrentHashMap.newKeySet<String>()
    private val manualEditVersions = ConcurrentHashMap<String, AtomicLong>()
    private val avatarScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @VisibleForTesting
    internal var batchAssignmentExecutorOverride:
        (suspend (Book, TextChapter, List<String>, ReadAloudRolePreprocessResult) -> RequestResult)? = null

    internal data class RequestResult(
        val segments: List<Segment> = emptyList(),
        val candidates: List<CharacterCandidate> = emptyList(),
        val aiRequired: Boolean = false,
        val aiSatisfied: Boolean = true,
        val errorMessage: String = ""
    )
    private val speechVerbRegex = Regex(
        "([\\p{IsHan}A-Za-z0-9_·]{1,24})\\s*(?:说道|说|道|问道|问|答道|答|笑道|冷声道|沉声道|低声道|怒道|喝道|喊道|叫道|开口道|喃喃道)\\s*[，,、：:]?\\s*$"
    )
    private val invalidCharacterNameKeywordRegex = Regex(
        "(?:说道|问道|答道|笑道|冷声道|沉声道|低声道|怒道|喝道|喊道|叫道|开口道|喃喃道|警告|提醒|告诉|炫耀|得意|有些|突然|已经|正在)"
    )

    data class Segment(
        val paragraphIndex: Int,
        val start: Int,
        val end: Int,
        val roleType: String,
        val characterName: String,
        val characterId: Long = 0L,
        val emotionName: String = "",
        val emotionTag: String = "",
        val confidence: Double
    )

    internal data class CharacterCandidate(
        val name: String,
        val identity: String,
        val gender: String,
        val age: String,
        val appearance: String,
        val roleLevel: Int,
        val confidence: Double,
        val evidence: String,
        val roleLevelSuggested: Boolean = false
    )

    private class RoleUsageTracker {
        private val startAt = System.currentTimeMillis()
        private var requestCounter = 0
        private var usage = AiUsageStats()

        @Synchronized
        fun onRequest() {
            requestCounter += 1
        }

        @Synchronized
        fun onUsage(stats: AiUsageStats) {
            usage += stats
        }

        @Synchronized
        fun snapshot(): RoleUsageSnapshot {
            return RoleUsageSnapshot(
                elapsedMillis = System.currentTimeMillis() - startAt,
                requestCount = requestCounter,
                usage = usage
            )
        }
    }

    internal data class RoleUsageSnapshot(
        val elapsedMillis: Long = 0L,
        val requestCount: Int = 0,
        val usage: AiUsageStats = AiUsageStats()
    )

    private data class UnitResolution(
        val unitId: String,
        val roleType: String,
        val characterName: String,
        val characterId: Long,
        val emotionName: String,
        val emotionTag: String,
        val confidence: Double,
        val status: String = "assigned",
        val evidence: String = ""
    )

    internal data class RoleCacheKey(
        val cacheKey: String,
        val promptCacheKey: String,
        val bookKey: String,
        val mode: String,
        val legacyMode: String,
        val prompt: String,
        val contentHash: String,
        val contextParagraphs: Int,
        val mergeGapParagraphs: Int
    )

    internal data class PersistedCharacters(
        val first: List<Segment>,
        val second: List<Long>,
        val changed: Boolean = false,
        val pendingVoiceMessage: String = ""
    )

    private data class CacheRepairResult(
        val segments: List<Segment>,
        val createdIds: List<Long> = emptyList(),
        val pendingVoiceMessage: String = ""
    )

    private data class UnitAssignmentBatch(
        val index: Int,
        val targetParagraphs: List<Int>,
        val units: List<ReadAloudRoleUnit>
    )

    private data class UnitAssignmentBatchRunResult(
        val batch: UnitAssignmentBatch,
        val result: UnitAssignmentResult,
        val failed: Boolean,
        val errorMessage: String = ""
    )

    private data class UnitAssignmentResult(
        val resolutions: List<UnitResolution> = emptyList(),
        val candidates: List<CharacterCandidate> = emptyList()
    )

    data class EnsureResult(
        val status: String,
        val segmentCount: Int = 0,
        val createdCharacterCount: Int = 0,
        val message: String = "",
        val error: String = "",
        val cacheKey: String = ""
    ) {
        val usable: Boolean
            get() = segmentCount > 0
    }

    data class ManualSegmentAssignment(
        val paragraphIndex: Int,
        val start: Int,
        val end: Int,
        val roleType: String,
        val characterId: Long = 0L,
        val characterName: String = "",
        val emotionName: String = "",
        val emotionTag: String = ""
    )

    data class ManualSegmentAssignmentResult(
        val success: Boolean,
        val message: String,
        val previewSegments: List<AiReadAloudRolePreviewSegment> = emptyList()
    )

    fun cacheKeyFor(
        book: Book?,
        textChapter: TextChapter?,
        paragraphs: List<String>
    ): String? {
        val currentBook = book ?: return null
        val currentChapter = textChapter ?: return null
        BookCharacterIdentityMigrator.migrate(currentBook)
        val cleanParagraphs = paragraphs.map { it.trimEnd() }.filter { it.isNotBlank() }
        if (cleanParagraphs.isEmpty()) return null
        return buildRoleCacheKey(currentBook, currentChapter, cleanParagraphs)?.cacheKey
    }

    fun cacheForPlayback(
        book: Book?,
        textChapter: TextChapter?,
        paragraphs: List<String>
    ): AiReadAloudRoleCache? {
        val currentBook = book ?: return null
        val currentChapter = textChapter ?: return null
        val cleanParagraphs = paragraphs.map { it.trimEnd() }.filter { it.isNotBlank() }
        if (cleanParagraphs.isEmpty()) return null
        val roleKey = buildRoleCacheKey(currentBook, currentChapter, cleanParagraphs) ?: return null
        return appDb.aiReadAloudRoleCacheDao.get(roleKey.cacheKey)
            ?.takeIf { it.status == AiReadAloudRoleCache.STATUS_SUCCESS && it.segmentsJson.isNotBlank() }
            ?: latestSuccessCache(currentBook, currentChapter, roleKey)
    }

    fun updateCachedSegmentAssignment(
        book: Book?,
        textChapter: TextChapter?,
        paragraphs: List<String>,
        assignment: ManualSegmentAssignment
    ): ManualSegmentAssignmentResult {
        val currentBook = book
            ?: return ManualSegmentAssignmentResult(false, "书籍不存在")
        val currentChapter = textChapter
            ?: return ManualSegmentAssignmentResult(false, "章节不存在")
        val cleanParagraphs = paragraphs.map { it.trimEnd() }.filter { it.isNotBlank() }
        if (cleanParagraphs.isEmpty()) {
            return ManualSegmentAssignmentResult(false, "章节内容为空")
        }
        val roleKey = buildRoleCacheKey(currentBook, currentChapter, cleanParagraphs)
            ?: return ManualSegmentAssignmentResult(false, "多角色模型未配置")
        val characterBookKey = roleKey.bookKey
        val cache = appDb.aiReadAloudRoleCacheDao.get(roleKey.cacheKey)
            ?.takeIf { it.segmentsJson.isNotBlank() }
            ?: cacheForPlayback(currentBook, currentChapter, cleanParagraphs)
            ?: appDb.aiReadAloudRoleCacheDao.latestUsableByChapter(
                characterBookKey,
                currentChapter.chapter.index
            )?.takeIf { it.contentHash == roleKey.contentHash }
            ?: return ManualSegmentAssignmentResult(false, "当前章节没有可修改的分配缓存")
        val segments = segmentsFromJson(cache.segmentsJson).toMutableList()
        val targetIndex = segments.indexOfFirst {
            it.paragraphIndex == assignment.paragraphIndex &&
                    it.start == assignment.start &&
                    it.end == assignment.end
        }
        if (targetIndex < 0) {
            return ManualSegmentAssignmentResult(false, "没有找到对应片段")
        }
        val safeRoleType = assignment.roleType
            .takeIf { it in setOf("narrator", "character", "thought", "other") }
            ?: "character"
        val characters = appDb.bookCharacterDao.characters(characterBookKey)
        val selectedCharacter = if (safeRoleType == "narrator") {
            null
        } else {
            when {
                assignment.characterId > 0L -> characters.firstOrNull { it.id == assignment.characterId }
                assignment.characterName.isNotBlank() -> {
                    val byName = charactersByNormalizedName(characters)
                    byName[characterNameKey(assignment.characterName)]
                }
                else -> null
            }
        }
        val old = segments[targetIndex]
        val updated = old.copy(
            roleType = safeRoleType,
            characterId = selectedCharacter?.id ?: 0L,
            characterName = when {
                safeRoleType == "narrator" -> ""
                selectedCharacter != null -> selectedCharacter.name
                else -> assignment.characterName.trim().take(80)
            },
            emotionName = assignment.emotionName.trim().take(40),
            emotionTag = assignment.emotionTag.trim().take(40),
            confidence = 1.0
        )
        segments[targetIndex] = updated
        val now = System.currentTimeMillis()
        val committed = RoleCacheAtomicCommit.mutate(appDb, mapOf(cache.cacheKey to cache), {
            isCurrentRoleContext(currentBook, currentChapter, roleKey, cleanParagraphs, AiReadAloudRoleState.STAGE_CURRENT)
        }) {
            val updatedCache=cache.copy(
                status = AiReadAloudRoleCache.STATUS_SUCCESS,
                retryCount = 0,
                lastError = "",
                segmentsJson = replaceSegmentsInCacheJson(cache.segmentsJson, segments),
                characterHash = characterHash(characterBookKey),
                voiceHash = voiceHash(characterBookKey),
                updatedAt = now
            )
            appDb.aiReadAloudRoleCacheDao.upsert(updatedCache)
            supersedeQueuedRow(appDb,updatedCache)
            manualEditVersions.computeIfAbsent(cache.cacheKey) { AtomicLong(0L) }.incrementAndGet()
            true
        }
        if (committed != true) return ManualSegmentAssignmentResult(false, "章节分配已变化，请刷新后重试")
        return ManualSegmentAssignmentResult(
            success = true,
            message = "已更新片段分配",
            previewSegments = buildPreviewSegments(
                characterBookKey,
                segments,
                cleanParagraphs,
                AiReadAloudRoleState.SOURCE_RESOLVED
            )
        )
    }

    fun isRunningCacheActive(cacheKey: String?, updatedAt: Long): Boolean {
        if (cacheKey.isNullOrBlank() || updatedAt <= 0L) return false
        return cacheKey in runningCacheKeys &&
                System.currentTimeMillis() - updatedAt < 5 * 60 * 1000L
    }

    private fun buildRoleCacheKey(
        book: Book,
        textChapter: TextChapter,
        cleanParagraphs: List<String>
    ): RoleCacheKey? {
        val modelConfig = AppConfig.aiReadAloudRoleModelConfig ?: return null
        val prompt = AppConfig.aiReadAloudRolePrompt.trim()
        val autoCreatePrompt = AppConfig.aiReadAloudAutoCreateCharacterPrompt.trim()
        val baseMode = AppConfig.aiReadAloudRoleMode
        val preprocessRuleHash = MD5Utils.md5Encode(AppConfig.aiReadAloudRolePreprocessRules)
        val contentHash = MD5Utils.md5Encode(cleanParagraphs.joinToString("\n"))
        val promptHash = MD5Utils.md5Encode(prompt)
        val autoCreatePromptHash = MD5Utils.md5Encode(autoCreatePrompt)
        val contextParagraphs = AppConfig.aiReadAloudRoleContextParagraphs
        val mergeGapParagraphs = AppConfig.aiReadAloudRoleMergeGapParagraphs
        val bookKey = book.characterBookKey()
        val legacyMode = "$baseMode|${ReadAloudRolePreprocessor.VERSION}|rules=$preprocessRuleHash"
        val mode = "$legacyMode|ctx=$contextParagraphs|gap=$mergeGapParagraphs|prompt=$promptHash|auto=$autoCreatePromptHash"
        val cacheKey = MD5Utils.md5Encode(
            "read-aloud-role-playback|$bookKey|${textChapter.chapter.index}|$contentHash|$PLAYBACK_CACHE_SCHEMA_VERSION"
        )
        val promptCacheKey = MD5Utils.md5Encode(
            "read-aloud-role-prompt|$bookKey|$mode|ctx=$contextParagraphs|gap=$mergeGapParagraphs|$promptHash|auto=$autoCreatePromptHash|${modelConfig.id}"
        )
        return RoleCacheKey(
            cacheKey = cacheKey,
            promptCacheKey = "read_aloud_role_$promptCacheKey",
            bookKey = bookKey,
            mode = mode,
            legacyMode = legacyMode,
            prompt = prompt,
            contentHash = contentHash,
            contextParagraphs = contextParagraphs,
            mergeGapParagraphs = mergeGapParagraphs
        )
    }

    private fun latestSuccessCache(
        book: Book,
        textChapter: TextChapter,
        roleKey: RoleCacheKey
    ): AiReadAloudRoleCache? {
        val candidates = appDb.aiReadAloudRoleCacheDao.successCandidatesByChapterContent(
            bookUrl = roleKey.bookKey,
            chapterIndex = textChapter.chapter.index,
            contentHash = roleKey.contentHash,
            preprocessVersion = ReadAloudRolePreprocessor.VERSION
        ).filter { cache ->
            cache.status == AiReadAloudRoleCache.STATUS_SUCCESS &&
                    cache.segmentsJson.isNotBlank() &&
                    cache.contentHash == roleKey.contentHash
        }
        return candidates.firstOrNull { it.cacheKey == roleKey.cacheKey }
            ?: candidates.firstOrNull { it.mode == roleKey.mode }
            ?: candidates.firstOrNull { it.mode == roleKey.legacyMode }
            ?: candidates.firstOrNull()
    }

    suspend fun ensurePlayableCache(
        book: Book?,
        textChapter: TextChapter?,
        paragraphs: List<String>,
        stage: String = AiReadAloudRoleState.STAGE_CURRENT,
        allowNewRequest: Boolean = true,
        requestGuard: (() -> Unit)? = null,
        forceGuardedOkHttp: Boolean = false
    ): EnsureResult {
        var lastResult = EnsureResult(AiReadAloudRoleState.STATUS_FAILED, error = "多角色分配失败")
        repeat(if (allowNewRequest) PLAYBACK_ASSIGNMENT_ATTEMPTS else 1) {
            currentCoroutineContext().ensureActive()
            requestGuard?.invoke()
            val result = ensureCache(book, textChapter, paragraphs, stage, allowNewRequest, requestGuard, forceGuardedOkHttp)
            requestGuard?.invoke()
            lastResult = result
            if (result.status == AiReadAloudRoleState.STATUS_SUCCESS ||
                result.status == AiReadAloudRoleState.STATUS_SKIPPED && result.segmentCount > 0
            ) {
                return result.copy(status = AiReadAloudRoleState.STATUS_SUCCESS)
            }
            if (result.status == AiReadAloudRoleState.STATUS_RUNNING) {
                val currentBook = book ?: return result
                val currentChapter = textChapter ?: return result
                val waited = waitForRunningCache(result.cacheKey, currentBook, currentChapter, paragraphs, stage, requestGuard)
                requestGuard?.invoke()
                lastResult = waited ?: result
                if (waited != null && waited.segmentCount > 0) {
                    return waited.copy(status = AiReadAloudRoleState.STATUS_SUCCESS)
                }
                // The old owner may have been cancelled and restored its prior row.
                if (waited == null && result.cacheKey !in runningCacheKeys) return@repeat
                return lastResult
            }
        }
        return lastResult
    }

    fun hasExistingChapterResult(
        book: Book?,
        textChapter: TextChapter?,
        paragraphs: List<String>
    ): Boolean {
        return cacheForPlayback(book, textChapter, paragraphs) != null
    }

    fun buildCachedRoleState(
        book: Book?,
        textChapter: TextChapter?,
        paragraphs: List<String>,
        stage: String = AiReadAloudRoleState.STAGE_CURRENT
    ): AiReadAloudRoleState? {
        val currentBook = book ?: return null
        val currentChapter = textChapter ?: return null
        val cleanParagraphs = paragraphs.map { it.trimEnd() }.filter { it.isNotBlank() }
        if (cleanParagraphs.isEmpty()) return null
        val cache = cacheForPlayback(currentBook, currentChapter, cleanParagraphs) ?: return null
        val segments = segmentsFromJson(cache.segmentsJson)
        if (segments.isEmpty()) return null
        val bookKey = currentBook.characterBookKey()
        val preview = buildPreviewSegments(
            bookKey,
            segments,
            cleanParagraphs,
            AiReadAloudRoleState.SOURCE_CACHE
        )
        val pending = cachedPendingVoiceMessage(bookKey, segments)
        return AiReadAloudRoleState(
            bookUrl = currentBook.bookUrl,
            chapterIndex = currentChapter.chapter.index,
            chapterTitle = currentChapter.chapter.title,
            stage = stage,
            status = AiReadAloudRoleState.STATUS_SUCCESS,
            message = withPendingVoiceMessage(if (pending.isBlank()) "当前章节角色已分配" else "当前章节角色已识别", pending),
            paragraphCount = cleanParagraphs.size,
            segmentCount = preview.size,
            previewSource = AiReadAloudRoleState.SOURCE_CACHE,
            previewSegments = preview
        )
    }

    internal interface ReidentifyBackend {
        fun isEnabled(): Boolean
        fun hasValidModel(): Boolean
        fun migrateBook(book: Book)
        fun buildRoleKey(book: Book, chapter: TextChapter, paragraphs: List<String>): RoleCacheKey?
        fun getExactCache(cacheKey: String): AiReadAloudRoleCache?
        fun getLatestSuccessCache(book: Book, chapter: TextChapter, roleKey: RoleCacheKey): AiReadAloudRoleCache?
        fun upsertCache(cache: AiReadAloudRoleCache)
        fun commitIfUnchanged(
            expectedRows: Map<String, AiReadAloudRoleCache?>,
            stillAllowed: () -> Boolean,
            buildCache: () -> AiReadAloudRoleCache
        ): Boolean
        fun contextCurrent(book: Book, chapter: TextChapter, roleKey: RoleCacheKey, paragraphs: List<String>, stage: String): Boolean
        fun prepareCharacters(
            characterBookKey: String,
            segments: List<Segment>,
            candidates: List<CharacterCandidate>,
            paragraphs: List<String>
        ): () -> PersistedCharacters
        fun afterCharacterCommit(characterBookKey: String, sourceBookUrl: String, stage: String, result: PersistedCharacters)
        fun characterHash(bookKey: String): String
        fun voiceHash(bookKey: String): String
        fun buildPreview(
            bookKey: String,
            segments: List<Segment>,
            paragraphs: List<String>,
            source: String
        ): List<AiReadAloudRolePreviewSegment>
        fun retainKeepAlive(book: Book, chapter: TextChapter, stage: String): String?
        fun updateKeepAlive(
            taskId: String?,
            book: Book,
            chapter: TextChapter,
            stage: String,
            status: String,
            message: String,
            paragraphCount: Int,
            segmentCount: Int,
            usageSnapshot: RoleUsageSnapshot
        )
        fun releaseKeepAlive(taskId: String?)
        fun postState(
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
            usageSnapshot: RoleUsageSnapshot
        )
        fun logError(message: String, throwable: Throwable)
    }

    private val defaultReidentifyBackend = object : ReidentifyBackend {
        override fun isEnabled(): Boolean = AppConfig.aiReadAloudRoleEnabled
        override fun hasValidModel(): Boolean {
            val modelConfig = AppConfig.aiReadAloudRoleModelConfig ?: return false
            return !AppConfig.aiProviderForModel(modelConfig)?.baseUrl.isNullOrBlank()
        }
        override fun migrateBook(book: Book) {
            BookCharacterIdentityMigrator.migrate(book)
        }
        override fun buildRoleKey(book: Book, chapter: TextChapter, paragraphs: List<String>): RoleCacheKey? =
            buildRoleCacheKey(book, chapter, paragraphs)
        override fun getExactCache(cacheKey: String): AiReadAloudRoleCache? =
            appDb.aiReadAloudRoleCacheDao.get(cacheKey)
        override fun getLatestSuccessCache(
            book: Book,
            chapter: TextChapter,
            roleKey: RoleCacheKey
        ): AiReadAloudRoleCache? = latestSuccessCache(book, chapter, roleKey)
        override fun upsertCache(cache: AiReadAloudRoleCache) {
            appDb.aiReadAloudRoleCacheDao.upsert(cache)
        }
        override fun commitIfUnchanged(
            expectedRows: Map<String, AiReadAloudRoleCache?>,
            stillAllowed: () -> Boolean,
            buildCache: () -> AiReadAloudRoleCache
        ): Boolean = RoleCacheAtomicCommit.mutate(appDb, expectedRows, stillAllowed) {
            val row=buildCache()
            appDb.aiReadAloudRoleCacheDao.upsert(row)
            supersedeQueuedRow(appDb,row)
            true
        } == true
        override fun contextCurrent(book: Book, chapter: TextChapter, roleKey: RoleCacheKey, paragraphs: List<String>, stage: String) =
            isCurrentRoleContext(book, chapter, roleKey, paragraphs, stage)
        override fun prepareCharacters(characterBookKey: String, segments: List<Segment>, candidates: List<CharacterCandidate>, paragraphs: List<String>) =
            prepareDetectedCharacters(characterBookKey, segments, candidates, paragraphs)
        override fun afterCharacterCommit(characterBookKey: String, sourceBookUrl: String, stage: String, result: PersistedCharacters) =
            notifyCommittedCharacters(characterBookKey, sourceBookUrl, stage, result)
        override fun characterHash(bookKey: String): String = this@AiReadAloudRoleService.characterHash(bookKey)
        override fun voiceHash(bookKey: String): String = this@AiReadAloudRoleService.voiceHash(bookKey)
        override fun buildPreview(
            bookKey: String,
            segments: List<Segment>,
            paragraphs: List<String>,
            source: String
        ): List<AiReadAloudRolePreviewSegment> = buildPreviewSegments(bookKey, segments, paragraphs, source)
        override fun retainKeepAlive(book: Book, chapter: TextChapter, stage: String): String? =
            AiTaskKeepAlive.retain(
                title = stageMessage(stage, "重新识别角色中"),
                content = "${book.name} · ${chapter.chapter.title}",
                kind = AiTaskKeepAlive.KIND_ROLE_ASSIGN
            )
        override fun updateKeepAlive(
            taskId: String?,
            book: Book,
            chapter: TextChapter,
            stage: String,
            status: String,
            message: String,
            paragraphCount: Int,
            segmentCount: Int,
            usageSnapshot: RoleUsageSnapshot
        ) {
            updateRoleKeepAlive(
                taskId = taskId,
                book = book,
                chapter = chapter,
                stage = stage,
                status = status,
                message = message,
                paragraphCount = paragraphCount,
                segmentCount = segmentCount,
                usageSnapshot = usageSnapshot
            )
        }
        override fun releaseKeepAlive(taskId: String?) {
            AiTaskKeepAlive.release(taskId)
        }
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
            usageSnapshot: RoleUsageSnapshot
        ) {
            this@AiReadAloudRoleService.postState(
                book,
                chapter,
                stage,
                status,
                message,
                paragraphCount,
                segmentCount,
                createdCharacterCount,
                newCharacterCandidateCount,
                previewSource,
                previewSegments,
                error,
                usageSnapshot
            )
        }
        override fun logError(message: String, throwable: Throwable) {
            AppLog.put(message, throwable)
        }
    }

    private fun isCurrentRoleContext(
        book: Book, chapter: TextChapter, roleKey: RoleCacheKey, paragraphs: List<String>, stage: String
    ): Boolean {
        if (!AppConfig.aiReadAloudRoleEnabled || ReadBook.book?.bookUrl != book.bookUrl) return false
        // Existing next-cache work may finish when that very same chapter becomes current.
        // This does not promote a different chapter or permit a late result after a fast jump.
        val target = if (stage == AiReadAloudRoleState.STAGE_NEXT && ReadBook.curTextChapter !== chapter)
            ReadBook.nextTextChapter else ReadBook.curTextChapter
        if (target !== chapter || !chapter.isCompleted) return false
        val latestKey = buildRoleCacheKey(book, chapter, paragraphs) ?: return false
        return latestKey == roleKey
    }

    private fun roleRestoreRoot()=File(appCtx.filesDir.canonicalFile,"restore-quarantine")

    private fun currentRestoreContext(book:Book,chapter:TextChapter,key:RoleCacheKey,
        paragraphs:List<String>,allowed:()->Boolean):RestoreReadAloudCacheProjection.Current? {
        if(!allowed()||chapter.chapter.bookUrl!=book.bookUrl||
            !isCurrentRoleContext(book,chapter,key,paragraphs,AiReadAloudRoleState.STAGE_CURRENT))return null
        val chapterUrl=chapter.chapter.url?.takeIf{it.isNotBlank()}?:return null
        // Actual ReadBook CURRENT chapter identity and current manual version;
        // guard still compares the real chapter object/RoleCacheKey, not this token alone.
        return RestoreReadAloudCacheProjection.Current(
            "${key.cacheKey}:${System.identityHashCode(chapter)}:${ReadBook.directTextRevision}:${manualEditVersions[key.cacheKey]?.get()?:0L}",
            key.bookKey,chapterUrl,chapter.chapter.index,chapter.chapter.title,key.mode,
            ReadAloudRolePreprocessor.VERSION,characterHash(key.bookKey),voiceHash(key.bookKey),true)
    }

    private fun captureAcceptedCurrent(book:Book,chapter:TextChapter,key:RoleCacheKey,
        paragraphs:List<String>,allowed:()->Boolean){
        if(!allowed())return
        val row=appDb.aiReadAloudRoleCacheDao.get(key.cacheKey)?:return
        if(row.status!=AiReadAloudRoleCache.STATUS_SUCCESS)return
        RestoreRoleCacheReferences.observeCurrent(appDb,row,paragraphs,
            {currentRestoreContext(book,chapter,key,paragraphs,allowed)},allowed)
    }

    /** Only actual successful ordinary writes, never transient running/failure
     * or speculative analysis. Exact queued candidate invalidated in Room. */
    private fun supersedeQueuedRow(db:io.legado.app.data.AppDatabase,row:AiReadAloudRoleCache){
        if(row.status!=AiReadAloudRoleCache.STATUS_SUCCESS)return
        val q=roleRestoreRoot()
        if(!RestoreRoleCacheReferences.hasPending(q,row.bookUrl,row.chapterIndex,row.cacheKey))return
        val aes=try{BackupAES()}catch(_:Exception){return}
        RestoreRoleCacheReferences.supersede(db,q,row.bookUrl,row.chapterIndex,row.cacheKey,aes::encryptBase64,aes::decryptStr)
    }

    private fun activateQueuedCurrent(book:Book,chapter:TextChapter,key:RoleCacheKey,
        paragraphs:List<String>,allowed:()->Boolean):AiReadAloudRoleCache? {
        val q=roleRestoreRoot()
        if(!RestoreRoleCacheReferences.hasPending(q,key.bookKey,chapter.chapter.index,key.cacheKey))return null
        val aes=try{BackupAES()}catch(_:Exception){return null}
        return RestoreRoleCacheReferences.activate(appDb,q,key.cacheKey,book,paragraphs,
            {currentRestoreContext(book,chapter,key,paragraphs,allowed)},allowed,
            {io.legado.app.help.readaloud.plugin.TtsPluginManager.installedTrustIdentities()},
            {appCtx.defaultSharedPreferences.all},
            {archive->RestorePendingArchives.list(appCtx).any{it.id==archive&&it.state==RestorePendingArchives.State.READY}},
            aes::encryptBase64,aes::decryptStr)
    }

    private fun appliedRoleState(row:AiReadAloudRoleCache,book:Book,chapter:TextChapter,key:RoleCacheKey,
        paragraphs:List<String>,allowed:()->Boolean):RestoreRoleCacheReferences.AppliedState{
        val q=roleRestoreRoot()
        val indexed=RestoreRoleCacheReferences.hasAppliedIndex(appDb,row)
        if(!indexed&&!RestoreRoleCacheReferences.hasPending(q,row.bookUrl,row.chapterIndex,row.cacheKey))
            return RestoreRoleCacheReferences.AppliedState.LOCAL
        val aes=try{BackupAES()}catch(_:Exception){return if(indexed)RestoreRoleCacheReferences.AppliedState.STALE else RestoreRoleCacheReferences.AppliedState.LOCAL}
        return RestoreRoleCacheReferences.appliedState(appDb,q,row,paragraphs,
            {currentRestoreContext(book,chapter,key,paragraphs,allowed)},allowed,
            {io.legado.app.help.readaloud.plugin.TtsPluginManager.installedTrustIdentities()},
            {appCtx.defaultSharedPreferences.all},aes::encryptBase64,aes::decryptStr)
    }

    private fun snapshotManualVersions(keys: Set<String>): Map<String, Long> =
        keys.associateWith { manualEditVersions[it]?.get() ?: 0L }

    private fun manualVersionsMatch(versions: Map<String, Long>): Boolean =
        versions.all { (key, value) -> !hasManualEditSince(key, value) }

    internal fun hasManualEditSince(cacheKey: String, startVersion: Long): Boolean {
        return (manualEditVersions[cacheKey]?.get() ?: 0L) != startVersion
    }

    @VisibleForTesting
    internal fun bumpManualEditVersionForTest(cacheKey: String) {
        manualEditVersions.computeIfAbsent(cacheKey) { AtomicLong(0L) }.incrementAndGet()
    }

    @VisibleForTesting
    internal fun resetReidentifyTestState() {
        batchAssignmentExecutorOverride = null
        runningCacheKeys.clear()
        manualEditVersions.clear()
    }

    /**
     * Explicit user action to re-identify who speaks in the current chapter.
     * Bypasses exact cache, same-content reuse, and retryCount >= 3 cap for this single run.
     * Keeps prior successful results and manual edits intact on failure, cancel, or concurrent manual edit.
     */
    suspend fun reidentifyChapter(
        book: Book?,
        textChapter: TextChapter?,
        paragraphs: List<String>,
        stage: String = AiReadAloudRoleState.STAGE_CURRENT
    ): EnsureResult = reidentifyChapterWithBackend(book, textChapter, paragraphs, stage, defaultReidentifyBackend)

    internal suspend fun reidentifyChapterWithBackend(
        book: Book?,
        textChapter: TextChapter?,
        paragraphs: List<String>,
        stage: String = AiReadAloudRoleState.STAGE_CURRENT,
        backend: ReidentifyBackend
    ): EnsureResult {
        if (!backend.isEnabled()) {
            return EnsureResult(AiReadAloudRoleState.STATUS_FAILED, error = "多角色模式未开启")
        }
        if (!backend.hasValidModel()) {
            return EnsureResult(AiReadAloudRoleState.STATUS_FAILED, error = "未配置有效的多角色 AI 模型")
        }
        val currentBook = book
            ?: return EnsureResult(AiReadAloudRoleState.STATUS_FAILED, error = "当前未打开书籍")
        val currentChapter = textChapter?.takeIf { it.isCompleted }
            ?: return EnsureResult(AiReadAloudRoleState.STATUS_FAILED, error = "当前章节尚未加载完成")
        backend.migrateBook(currentBook)
        val cleanParagraphs = paragraphs.map { it.trimEnd() }.filter { it.isNotBlank() }
        if (cleanParagraphs.isEmpty()) {
            return EnsureResult(AiReadAloudRoleState.STATUS_FAILED, error = "当前章节无可识别的正文段落")
        }
        val roleKey = backend.buildRoleKey(currentBook, currentChapter, cleanParagraphs)
            ?: return EnsureResult(AiReadAloudRoleState.STATUS_FAILED, error = "未配置多角色 AI 模型")
        val cacheKey = roleKey.cacheKey
        val characterBookKey = roleKey.bookKey
        val mode = roleKey.mode
        val prompt = roleKey.prompt
        val contentHash = roleKey.contentHash
        val contextParagraphs = roleKey.contextParagraphs
        val mergeGapParagraphs = roleKey.mergeGapParagraphs

        // Single-flight guard per cacheKey.
        if (!runningCacheKeys.add(cacheKey)) {
            return EnsureResult(
                status = AiReadAloudRoleState.STATUS_RUNNING,
                message = "当前章节正在重新识别中",
                cacheKey = cacheKey
            )
        }

        val existingExact = backend.getExactCache(cacheKey)
        val existingSuccess = existingExact
            ?.takeIf { it.status == AiReadAloudRoleCache.STATUS_SUCCESS && it.segmentsJson.isNotBlank() }
            ?: backend.getLatestSuccessCache(currentBook, currentChapter, roleKey)
        val existingSegments = existingSuccess?.let { segmentsFromJson(it.segmentsJson) }.orEmpty()
        val expectedRows = linkedMapOf(cacheKey to existingExact).apply {
            if (existingSuccess != null && existingSuccess.cacheKey != cacheKey) put(existingSuccess.cacheKey, existingSuccess)
        }
        val expectedManual = snapshotManualVersions(expectedRows.keys)
        val job = currentCoroutineContext()[Job]
        fun stillAllowed() = job?.isActive != false && manualVersionsMatch(expectedManual) &&
            backend.contextCurrent(currentBook, currentChapter, roleKey, cleanParagraphs, stage)
        val previewBuffer = mutableListOf<AiReadAloudRolePreviewSegment>()
        val usageTracker = RoleUsageTracker()
        var keepAliveId: String? = null

        fun postReidentifyPreview(
            status: String,
            message: String,
            source: String,
            segments: List<AiReadAloudRolePreviewSegment>,
            createdCharacterCount: Int = 0,
            newCharacterCandidateCount: Int = 0,
            error: String = ""
        ) {
            if (!backend.contextCurrent(currentBook, currentChapter, roleKey, cleanParagraphs, stage)) return
            val snapshot = synchronized(previewBuffer) {
                if (source == AiReadAloudRoleState.SOURCE_RESOLVED ||
                    source == AiReadAloudRoleState.SOURCE_CACHE ||
                    source == AiReadAloudRoleState.SOURCE_FALLBACK
                ) {
                    previewBuffer.clear()
                }
                if (segments.isNotEmpty()) {
                    val byKey = (previewBuffer + segments).associateBy { it.key }
                    previewBuffer.clear()
                    previewBuffer += byKey.values.sortedWith(
                        compareBy<AiReadAloudRolePreviewSegment> { it.paragraphIndex }
                            .thenBy { it.start }
                            .thenBy { it.end }
                    )
                }
                previewBuffer.toList()
            }
            backend.postState(
                currentBook,
                currentChapter,
                stage,
                status,
                message,
                cleanParagraphs.size,
                snapshot.size,
                createdCharacterCount,
                newCharacterCandidateCount,
                source,
                snapshot,
                error,
                usageTracker.snapshot()
            )
            backend.updateKeepAlive(
                taskId = keepAliveId,
                book = currentBook,
                chapter = currentChapter,
                stage = stage,
                status = status,
                message = message,
                paragraphCount = cleanParagraphs.size,
                segmentCount = snapshot.size,
                usageSnapshot = usageTracker.snapshot()
            )
        }

        // Never delete or overwrite an existing successful DB row with STATUS_RUNNING!
        keepAliveId = backend.retainKeepAlive(currentBook, currentChapter, stage)
        backend.postState(
            currentBook,
            currentChapter,
            stage,
            AiReadAloudRoleState.STATUS_RUNNING,
            "重新识别本章角色中",
            cleanParagraphs.size,
            segmentCount = existingSegments.size,
            createdCharacterCount = 0,
            newCharacterCandidateCount = 0,
            previewSource = AiReadAloudRoleState.SOURCE_NONE,
            previewSegments = emptyList(),
            error = "",
            usageSnapshot = RoleUsageSnapshot()
        )

        try {
            val preprocess = ReadAloudRolePreprocessor.process(cleanParagraphs)
            val overrideExecutor = batchAssignmentExecutorOverride
            val result = if (overrideExecutor != null) {
                overrideExecutor(currentBook, currentChapter, cleanParagraphs, preprocess)
            } else {
                requestBatchedUnitAssignments(
                    book = currentBook,
                    textChapter = currentChapter,
                    paragraphs = cleanParagraphs,
                    preprocess = preprocess,
                    contextParagraphs = contextParagraphs,
                    mergeGapParagraphs = mergeGapParagraphs,
                    prompt = prompt,
                    promptCacheKey = roleKey.promptCacheKey,
                    usageTracker = usageTracker,
                    fullChapterMode = mode.substringBefore("|") == AppConfig.AI_READ_ALOUD_ROLE_MODE_FULL,
                    onPreview = { preview, candidateCount, source ->
                        postReidentifyPreview(
                            AiReadAloudRoleState.STATUS_RUNNING,
                            if (source == AiReadAloudRoleState.SOURCE_RULE) {
                                "本地预处理 ${preview.size} 个片段"
                            } else {
                                "已确认 ${preview.size} 个分配片段"
                            },
                            source,
                            preview,
                            newCharacterCandidateCount = candidateCount
                        )
                    }
                )
            }
            val aiSegments = result.segments
                .distinctBy { "${it.paragraphIndex}:${it.start}:${it.end}:${it.roleType}:${it.characterName}" }
                .sortedWith(compareBy<Segment> { it.paragraphIndex }.thenBy { it.start }.thenBy { it.end })
            if (aiSegments.isEmpty() || (result.aiRequired && !result.aiSatisfied)) {
                val errorMsg = result.errorMessage.ifBlank {
                    if (aiSegments.isEmpty()) "AI未返回有效分角色片段"
                    else "AI未完整确认本章对话片段"
                }
                if (existingSuccess == null) {
                    val failedAt = System.currentTimeMillis()
                    backend.commitIfUnchanged(expectedRows, ::stillAllowed) {
                        AiReadAloudRoleCache(
                            cacheKey = cacheKey,
                            bookUrl = characterBookKey,
                            chapterKey = currentChapter.chapter.url?.ifBlank { currentChapter.chapter.title }.orEmpty(),
                            chapterIndex = currentChapter.chapter.index,
                            chapterTitle = currentChapter.chapter.title,
                            contentHash = contentHash,
                            mode = mode,
                            paragraphCount = cleanParagraphs.size,
                            status = AiReadAloudRoleCache.STATUS_FAILED,
                            retryCount = 0,
                            lastError = errorMsg.take(400),
                            segmentsJson = "",
                            characterHash = backend.characterHash(characterBookKey),
                            voiceHash = backend.voiceHash(characterBookKey),
                            createdAt = existingExact?.createdAt?.takeIf { it > 0 } ?: failedAt,
                            updatedAt = failedAt
                        )
                    }
                }
                val preservedPreview = if (existingSegments.isNotEmpty()) {
                    backend.buildPreview(
                        characterBookKey,
                        existingSegments,
                        cleanParagraphs,
                        AiReadAloudRoleState.SOURCE_CACHE
                    )
                } else {
                    emptyList()
                }
                val displayError = if (existingSuccess != null) {
                    "$errorMsg，已保留原结果"
                } else {
                    "$errorMsg，请稍后重试"
                }
                postReidentifyPreview(
                    AiReadAloudRoleState.STATUS_FAILED,
                    displayError,
                    if (existingSuccess != null) AiReadAloudRoleState.SOURCE_CACHE else AiReadAloudRoleState.SOURCE_NONE,
                    preservedPreview,
                    error = displayError
                )
                return EnsureResult(
                    status = AiReadAloudRoleState.STATUS_FAILED,
                    segmentCount = existingSegments.size,
                    error = displayError,
                    cacheKey = cacheKey
                )
            }

            val persist = backend.prepareCharacters(characterBookKey, aiSegments, result.candidates, cleanParagraphs)
            currentCoroutineContext().ensureActive()
            var stored: PersistedCharacters? = null
            val committed = backend.commitIfUnchanged(expectedRows, ::stillAllowed) {
                val resolved = persist()
                stored = resolved
                val finalUsage = usageTracker.snapshot()
                val successAt = System.currentTimeMillis()
                val newCacheJson = resolved.first.toCacheJson(
                    preprocessVersion = ReadAloudRolePreprocessor.VERSION,
                    contentHash = contentHash,
                    usageSnapshot = finalUsage
                )
                AiReadAloudRoleCache(
                    cacheKey = cacheKey,
                    bookUrl = characterBookKey,
                    chapterKey = currentChapter.chapter.url?.ifBlank { currentChapter.chapter.title }.orEmpty(),
                    chapterIndex = currentChapter.chapter.index,
                    chapterTitle = currentChapter.chapter.title,
                    contentHash = contentHash,
                    mode = mode,
                    paragraphCount = cleanParagraphs.size,
                    status = AiReadAloudRoleCache.STATUS_SUCCESS,
                    retryCount = 0,
                    lastError = "",
                    segmentsJson = newCacheJson,
                    createdCharacterIdsJson = JSONArray(resolved.second).toString(),
                    characterHash = backend.characterHash(characterBookKey),
                    voiceHash = backend.voiceHash(characterBookKey),
                    createdAt = existingSuccess?.createdAt?.takeIf { it > 0 } ?: successAt,
                    updatedAt = successAt
                )
            }
            if (!committed) {
                val latestSegments = backend.getExactCache(cacheKey)
                    ?.let { segmentsFromJson(it.segmentsJson) }.orEmpty()
                val preservedPreview = backend.buildPreview(
                    characterBookKey,
                    latestSegments,
                    cleanParagraphs,
                    AiReadAloudRoleState.SOURCE_CACHE
                )
                val msg = "识别期间已有新的手动修正，已保留手动修改"
                postReidentifyPreview(
                    AiReadAloudRoleState.STATUS_SKIPPED,
                    msg,
                    AiReadAloudRoleState.SOURCE_CACHE,
                    preservedPreview
                )
                return EnsureResult(
                    status = AiReadAloudRoleState.STATUS_SKIPPED,
                    segmentCount = latestSegments.size,
                    message = msg,
                    cacheKey = cacheKey
                )
            }
            val resolved = checkNotNull(stored)
            if(backend===defaultReidentifyBackend&&stage==AiReadAloudRoleState.STAGE_CURRENT)
                captureAcceptedCurrent(currentBook,currentChapter,roleKey,cleanParagraphs,::stillAllowed)
            if (stillAllowed()) backend.afterCharacterCommit(characterBookKey, currentBook.bookUrl, stage, resolved)
            val resolvedPreview = backend.buildPreview(
                characterBookKey,
                resolved.first,
                cleanParagraphs,
                AiReadAloudRoleState.SOURCE_RESOLVED
            )
            val success = withPendingVoiceMessage("本章角色重新识别完成", resolved.pendingVoiceMessage)
            postReidentifyPreview(
                AiReadAloudRoleState.STATUS_SUCCESS,
                success,
                AiReadAloudRoleState.SOURCE_RESOLVED,
                resolvedPreview,
                createdCharacterCount = resolved.second.size,
                newCharacterCandidateCount = result.candidates.size
            )
            return EnsureResult(
                status = AiReadAloudRoleState.STATUS_SUCCESS,
                segmentCount = resolved.first.size,
                createdCharacterCount = resolved.second.size,
                message = success,
                cacheKey = cacheKey
            )
        } catch (cancelled: CancellationException) {
            if (existingSuccess != null) {
                postReidentifyPreview(
                    AiReadAloudRoleState.STATUS_SKIPPED,
                    "已取消重新识别，已保留原结果",
                    AiReadAloudRoleState.SOURCE_CACHE,
                    backend.buildPreview(
                        characterBookKey,
                        existingSegments,
                        cleanParagraphs,
                        AiReadAloudRoleState.SOURCE_CACHE
                    )
                )
            }
            throw cancelled
        } catch (throwable: Throwable) {
            val errorMsg = throwable.localizedMessage?.take(200) ?: throwable.javaClass.simpleName
            val displayError = if (existingSuccess != null) {
                "重新识别失败（$errorMsg），已保留原结果"
            } else {
                "重新识别失败（$errorMsg），请重试"
            }
            val preservedPreview = if (existingSegments.isNotEmpty()) {
                backend.buildPreview(
                    characterBookKey,
                    existingSegments,
                    cleanParagraphs,
                    AiReadAloudRoleState.SOURCE_CACHE
                )
            } else {
                emptyList()
            }
            postReidentifyPreview(
                AiReadAloudRoleState.STATUS_FAILED,
                displayError,
                if (existingSuccess != null) AiReadAloudRoleState.SOURCE_CACHE else AiReadAloudRoleState.SOURCE_NONE,
                preservedPreview,
                error = displayError
            )
            backend.logError("重新识别本章角色失败\n$errorMsg", throwable)
            return EnsureResult(
                status = AiReadAloudRoleState.STATUS_FAILED,
                segmentCount = existingSegments.size,
                error = displayError,
                cacheKey = cacheKey
            )
        } finally {
            runningCacheKeys.remove(cacheKey)
            backend.releaseKeepAlive(keepAliveId)
        }
    }

    fun clearChapterCache(bookUrl: String?, chapterIndex: Int) {
        if (bookUrl.isNullOrBlank() || chapterIndex < 0) return
        appDb.runInTransaction{
            val q=roleRestoreRoot()
            val aes=if(RestoreRoleCacheReferences.hasChapterPending(q,bookUrl,chapterIndex))runCatching{BackupAES()}.getOrNull()else null
            if(aes!=null)RestoreRoleCacheReferences.supersede(appDb,q,bookUrl,chapterIndex,null,
                aes::encryptBase64,aes::decryptStr)
            appDb.aiReadAloudRoleCacheDao.deleteByChapter(bookUrl, chapterIndex)
        }
    }

    /** Only held by the owning playback session, never saved or exposed as committed roles. */
    internal class NextRoleCandidate internal constructor(
        internal val bookUrl: String,
        internal val chapter: TextChapter,
        internal val key: RoleCacheKey,
        internal val paragraphs: List<String>,
        internal val configFingerprint: String,
        internal val catalogFingerprint: String,
        internal val identityMetadataFingerprint: String,
        internal val expected: Map<String, AiReadAloudRoleCache?>,
        internal val chapterCacheFingerprint: String,
        internal val versions: Map<String, Long>,
        internal val originals: List<BookCharacter>,
        internal val relations: List<io.legado.app.data.entities.BookCharacterRelation>,
        internal val castingLease: CastingLease?,
        internal val detected: DetectedProjection,
        private val cast: CastProjection,
        internal val guardedAuto: Boolean,
        internal val segments: List<Segment>,
        internal val usage: RoleUsageSnapshot,
        internal val priorSuccess: AiReadAloudRoleCache?,
        internal val expiresAt: Long
    ) {
        // Provisional audio is not recognition authority. A stale catalogue
        // can never lend a new role an old voice reference.
        internal val projected: List<BookCharacter>
            get() = if (castingLease?.current() == true) cast.rows else detected.facts

        internal fun audioCastingCurrent(): Boolean =
            detected.targetKeys.isEmpty() ||
                cast.pendingVoiceMessage.isBlank() && castingLease?.current() == true

        internal fun commitCastingAtPromotion(write: (CastProjection) -> PersistedCharacters): PersistedCharacters =
            commitDetectedCasting(key.bookKey, detected, castingLease, cast, write)
    }

    private fun nextConfigFingerprint(): String {
        val primary = AppConfig.aiReadAloudRoleModelConfig
        val backup = AppConfig.aiReadAloudRoleBackupModelConfig
        // Fingerprint only; never log or store provider credentials in a speculative result.
        return MD5Utils.md5Encode(listOf(primary, backup, AppConfig.aiProviderForModel(primary),
            AppConfig.aiProviderForModel(backup), AppConfig.aiReadAloudRoleMode,
            AppConfig.aiReadAloudRolePrompt, AppConfig.aiReadAloudAutoCreateCharacterPrompt,
            AppConfig.aiReadAloudRolePreprocessRules, AppConfig.aiReadAloudAutoCreateCharacters,
            AppConfig.aiReadAloudRoleThreadCount, AppConfig.aiReadAloudRoleContextParagraphs,
            AppConfig.aiReadAloudRoleMergeGapParagraphs, AppConfig.aiReadAloudRoleFirstResponseTimeoutMillis,
            AppConfig.aiContextWindowTokens
        ).joinToString { it.toString() })
    }

    private fun chapterCacheFingerprint(bookKey: String, chapterIndex: Int): String = MD5Utils.md5Encode(
        appDb.aiReadAloudRoleCacheDao.listByChapter(bookKey, chapterIndex)
            .sortedBy { it.cacheKey }.joinToString { it.toString() }
    )

    private fun nextCatalogFingerprint(): String = MD5Utils.md5Encode(listOf(
        appDb.httpTTSDao.all, appDb.readAloudSpeakerGroupDao.groups(), appDb.readAloudSpeakerGroupDao.items(),
        io.legado.app.help.readaloud.plugin.TtsPluginManager.catalogVersion.value,
        io.legado.app.help.readaloud.speech.TtsEngineMetadataStore.version.value
    ).joinToString { it.toString() })

    private fun identityMetadataFingerprint(bookKey: String): String = MD5Utils.md5Encode(listOf(
        appDb.knowledgeDao.scoped(io.legado.app.help.knowledge.KnowledgeStore.ROLE_META, bookKey),
        appDb.knowledgeDao.scoped(io.legado.app.help.knowledge.KnowledgeStore.RELATION_META, bookKey)
    ).joinToString { it.toString() })

    internal suspend fun prepareNextCandidate(
        book: Book, chapter: TextChapter, paragraphs: List<String>,
        onDispatch: () -> Unit = {}, forceGuardedOkHttp: Boolean = false, owner: () -> Boolean
    ): NextRoleCandidate? {
        if (!AppConfig.aiReadAloudNextPreanalysis || !AppConfig.aiReadAloudRoleEnabled || !owner() ||
            !chapter.isCompleted || chapter.chapter.bookUrl != book.bookUrl) return null
        val clean = paragraphs.map { it.trimEnd() }.filter { it.isNotBlank() }
        if (clean.isEmpty() || io.legado.app.help.readaloud.isReadAloudContentFailure(clean.first()) || clean.sumOf { it.length.toLong() } > 80_000L || clean.size > 2000) return null
        val key = buildRoleCacheKey(book, chapter, clean) ?: return null
        val config = nextConfigFingerprint()
        val catalogFingerprint = nextCatalogFingerprint()
        val metadataFingerprint = identityMetadataFingerprint(key.bookKey)
        val primary = AppConfig.aiReadAloudRoleModelConfig ?: return null
        val primaryProvider = AppConfig.aiProviderForModel(primary)?.takeIf { it.baseUrl.isNotBlank() } ?: return null
        val backup = AppConfig.aiReadAloudRoleBackupModelConfig
        val backupProvider = backup?.let { AppConfig.aiProviderForModel(it)?.takeIf { provider -> provider.baseUrl.isNotBlank() } ?: return null }
        val job = currentCoroutineContext()[Job]
        val deadline = android.os.SystemClock.elapsedRealtime() + 10 * 60_000L
        val chapterCacheFingerprint = chapterCacheFingerprint(key.bookKey, chapter.chapter.index)
        val selected = cacheForPlayback(book, chapter, clean)
        val expected = (listOf(key.cacheKey) + listOfNotNull(selected?.cacheKey))
            .distinct().associateWith { appDb.aiReadAloudRoleCacheDao.get(it) }
        if (selected != null && expected[selected.cacheKey] != selected) return null
        val exact = expected[key.cacheKey]
        if (exact?.status == AiReadAloudRoleCache.STATUS_RUNNING ||
            selected == null && (exact?.status == AiReadAloudRoleCache.STATUS_PENDING ||
                (exact?.retryCount ?: 0) >= 3 ||
                exact?.let { it.status == AiReadAloudRoleCache.STATUS_SUCCESS && it.segmentsJson.isNotBlank() } == true)) return null

        // A staged restoration is not a speculative recognition input. Only
        // ordinary CURRENT admission can validate its real content/identity/
        // consent receipt and activate it. Defer the exact key without reading
        // or decrypting the candidate, even if the eventual CURRENT check
        // rejects it. No paid NEXT should replace pending user data.
        fun recognitionStillNeeded(): Boolean = selected != null ||
            (appDb.aiReadAloudRoleCacheDao.get(key.cacheKey) == exact &&
                !hasPendingNextRestore(key, chapter.chapter.index))
        if (!recognitionStillNeeded()) return null
        val versions = snapshotManualVersions(expected.keys)
        val originals = appDb.bookCharacterDao.characters(key.bookKey)
        val relations = appDb.bookCharacterDao.relations(key.bookKey)
        if (originals.size > 2000 || relations.size > 4000) return null
        // Legacy records require normal current-chapter migration, never a speculative write.
        if (io.legado.app.help.book.BookIdentity.legacyKeys(book).any {
                appDb.bookCharacterDao.characters(it).isNotEmpty() ||
                    appDb.bookCharacterDao.relations(it).isNotEmpty()
            }) return null
        // Only a recent already-authorized same-book casting page snapshot.
        // No background enumeration of SDK voices, providers or group members.
        val castingLease = if (selected == null && AppConfig.aiReadAloudAutoCreateCharacters)
            captureCastingLease(key.bookKey) else null
        fun allowed() = job?.isActive != false && owner() && chapter.isCompleted &&
            AppConfig.aiReadAloudNextPreanalysis && AppConfig.aiReadAloudRoleEnabled &&
            AppConfig.aiReadAloudRoleModelConfig == primary && AppConfig.aiProviderForModel(primary) == primaryProvider &&
            AppConfig.aiReadAloudRoleBackupModelConfig == backup && AppConfig.aiProviderForModel(backup) == backupProvider &&
            config == nextConfigFingerprint() && manualVersionsMatch(versions) &&
            android.os.SystemClock.elapsedRealtime() < deadline && recognitionStillNeeded()
        if (!allowed()) return null
        val usage = RoleUsageTracker()
        val result = if (selected != null) {
            RequestResult(segmentsFromJson(selected.segmentsJson))
        } else {
            val taskId = AiTaskKeepAlive.retain("下一章预分析（尚未应用）", "使用配置的 AI，可能产生费用",
                AiTaskKeepAlive.KIND_ROLE_ASSIGN)
            try {
                val preprocess = ReadAloudRolePreprocessor.process(clean)
                requestBatchedUnitAssignments(book, chapter, clean, preprocess, key.contextParagraphs,
                    key.mergeGapParagraphs, key.prompt, key.promptCacheKey, usage,
                    key.mode.substringBefore("|") == AppConfig.AI_READ_ALOUD_ROLE_MODE_FULL,
                    onPreview = { _, _, _ -> },
                    nextRequest = NextRequestContext(
                        FrozenAiToolSelection(primary, primaryProvider, backup, backupProvider,
                            AppConfig.aiContextWindowTokens, forceGuardedOkHttp, ::allowed),
                        AppConfig.aiReadAloudRoleFirstResponseTimeoutMillis, onDispatch))
            } finally { AiTaskKeepAlive.release(taskId) }
        }
        currentCoroutineContext().ensureActive()
        if (!allowed() || result.segments.isEmpty() || result.aiRequired && !result.aiSatisfied) return null
        val segments = result.segments.distinctBy { "${it.paragraphIndex}:${it.start}:${it.end}:${it.roleType}:${it.characterName}" }
            .sortedWith(compareBy<Segment> { it.paragraphIndex }.thenBy { it.start }.thenBy { it.end })
        val detected = if (selected == null && AppConfig.aiReadAloudAutoCreateCharacters)
            projectDetectedFacts(key.bookKey, segments, result.candidates, clean, originals, System.currentTimeMillis())
        else DetectedProjection(originals, emptySet(), System.currentTimeMillis())
        val cast = castWithLease(key.bookKey, detected, castingLease)
        // Don't speculate a second identity when an existing role's stored aliases collide.
        // Full evidence-based alias reconciliation remains in KnowledgeWorkflow, not this audio pipeline.
        val aliases = io.legado.app.help.knowledge.KnowledgeWorkflow.roleMeta(key.bookKey)
            .flatMap { it.role.aliases.orEmpty() }.map(::characterNameKey).toSet()
        if (detected.facts.any { it.id == 0L && characterNameKey(it.name) in aliases }) return null
        val candidate = NextRoleCandidate(book.bookUrl, chapter, key, clean, config, catalogFingerprint,
            metadataFingerprint, expected, chapterCacheFingerprint, versions,
            originals, relations, castingLease, detected, cast, forceGuardedOkHttp,
            resolveSegmentCharacters(segments, detected.facts),
            usage.snapshot(), selected, deadline)
        // A catalogue refresh must not throw away a paid, otherwise valid
        // recognition result. It is an independent restriction on audio.
        return candidate.takeIf { allowed() && nextAnalysisStillValid(it) }
    }

    private fun hasPendingNextRestore(key: RoleCacheKey, chapterIndex: Int): Boolean =
        RestoreRoleCacheReferences.hasPending(roleRestoreRoot(), key.bookKey, chapterIndex, key.cacheKey)

    private fun nextContextMatches(candidate: NextRoleCandidate): Boolean =
        AppConfig.aiReadAloudRoleEnabled && AppConfig.aiReadAloudNextPreanalysis &&
            candidate.chapter.isCompleted && ReadBook.book?.bookUrl == candidate.bookUrl &&
            ReadBook.book?.characterBookKey() == candidate.key.bookKey &&
            nextConfigFingerprint() == candidate.configFingerprint &&
            identityMetadataFingerprint(candidate.key.bookKey) == candidate.identityMetadataFingerprint &&
            manualVersionsMatch(candidate.versions) &&
            android.os.SystemClock.elapsedRealtime() < candidate.expiresAt

    private fun nextAnalysisStillValid(candidate: NextRoleCandidate): Boolean =
        nextContextMatches(candidate) &&
            // Also checked under the Room promotion transaction. Restore
            // staging may have arrived after a paid request already started.
            (candidate.priorSuccess != null ||
                !hasPendingNextRestore(candidate.key, candidate.chapter.chapter.index)) &&
            chapterCacheFingerprint(candidate.key.bookKey, candidate.chapter.chapter.index) == candidate.chapterCacheFingerprint &&
            candidate.expected.all { (key, row) -> appDb.aiReadAloudRoleCacheDao.get(key) == row } &&
            appDb.bookCharacterDao.characters(candidate.key.bookKey) == candidate.originals &&
            appDb.bookCharacterDao.relations(candidate.key.bookKey) == candidate.relations

    // Existing speculative audio callers continue to receive the stricter
    // owner/source check. No speculative audio for unresolved new roles.
    internal fun nextCandidateStillValid(candidate: NextRoleCandidate): Boolean =
        nextAnalysisStillValid(candidate) &&
            nextCatalogFingerprint() == candidate.catalogFingerprint &&
            candidate.audioCastingCurrent()

    /** Current entry only. All local writes occur together; no notification rebuilds a new queue. */
    internal suspend fun promoteNextCandidate(
        candidate: NextRoleCandidate, book: Book?, chapter: TextChapter,
        paragraphs: List<String>, currentOwner: () -> Boolean
    ): EnsureResult? {
        val currentBook = book ?: return null
        val clean = paragraphs.map { it.trimEnd() }.filter { it.isNotBlank() }
        if (currentBook.bookUrl != candidate.bookUrl || chapter !== candidate.chapter ||
            !chapter.isCompleted || clean != candidate.paragraphs ||
            buildRoleCacheKey(currentBook, chapter, clean) != candidate.key) return null
        // Existing real success uses the ordinary playback path (repair still owned there).
        if (candidate.priorSuccess != null) return null
        val job = currentCoroutineContext()[Job]
        fun allowed() = job?.isActive != false && currentOwner() &&
            ReadBook.curTextChapter === chapter && nextContextMatches(candidate)
        val stored = commitNextProjection(appDb, candidate.key.bookKey, candidate.expected,
            candidate.originals, candidate.relations, candidate.detected.facts, candidate.segments,
            ::allowed, { nextAnalysisStillValid(candidate) }, { row->supersedeQueuedRow(appDb,row) },
            commitProjection = candidate::commitCastingAtPromotion) { resolved ->
            val now = System.currentTimeMillis()
            AiReadAloudRoleCache(
                cacheKey = candidate.key.cacheKey, bookUrl = candidate.key.bookKey,
                chapterKey = chapter.chapter.url?.ifBlank { chapter.chapter.title }.orEmpty(),
                chapterIndex = chapter.chapter.index, chapterTitle = chapter.chapter.title,
                contentHash = candidate.key.contentHash, mode = candidate.key.mode,
                paragraphCount = clean.size, status = AiReadAloudRoleCache.STATUS_SUCCESS,
                segmentsJson = resolved.first.toCacheJson(ReadAloudRolePreprocessor.VERSION,
                    candidate.key.contentHash, candidate.usage),
                createdCharacterIdsJson = JSONArray(resolved.second).toString(),
                characterHash = characterHash(candidate.key.bookKey), voiceHash = voiceHash(candidate.key.bookKey),
                createdAt = candidate.expected[candidate.key.cacheKey]?.createdAt ?: now, updatedAt = now)
        } ?: return null
        if (!allowed()) return null
        captureAcceptedCurrent(currentBook,chapter,candidate.key,clean,::allowed)
        // Accounted analysis now belongs to the actual chapter; at most one current-plan build.
        queueAutoCharacterAvatars(candidate.key.bookKey, candidate.bookUrl, stored.second,
            backgroundAvatarOwner(currentBook, chapter, candidate.guardedAuto))
        val success = withPendingVoiceMessage("已使用下一章预分析", stored.pendingVoiceMessage)
        postState(currentBook, chapter, AiReadAloudRoleState.STAGE_CURRENT, AiReadAloudRoleState.STATUS_SUCCESS,
            success, clean.size, stored.first.size, stored.second.size,
            previewSource = AiReadAloudRoleState.SOURCE_RESOLVED,
            previewSegments = buildPreviewSegments(candidate.key.bookKey, stored.first, clean, AiReadAloudRoleState.SOURCE_RESOLVED),
            usageSnapshot = candidate.usage)
        return EnsureResult(AiReadAloudRoleState.STATUS_SUCCESS, stored.first.size, stored.second.size,
            message = success, cacheKey = candidate.key.cacheKey)
    }

    /** Production Room seam; local write is indivisible from exact stale and ownership checks. */
    internal fun commitNextProjection(
        db: io.legado.app.data.AppDatabase, bookKey: String,
        expected: Map<String, AiReadAloudRoleCache?>, originals: List<BookCharacter>,
        relations: List<io.legado.app.data.entities.BookCharacterRelation>,
        projected: List<BookCharacter>, segments: List<Segment>,
        owner: () -> Boolean, snapshotMatches: () -> Boolean,
        afterWrite:(AiReadAloudRoleCache)->Unit={},
        commitProjection: (((CastProjection) -> PersistedCharacters) -> PersistedCharacters)? = null,
        cacheRow: (PersistedCharacters) -> AiReadAloudRoleCache
    ): PersistedCharacters? = RoleCacheAtomicCommit.mutate(db, expected, owner) {
        if (db.bookCharacterDao.characters(bookKey) != originals ||
            db.bookCharacterDao.relations(bookKey) != relations || !snapshotMatches()) {
            return@mutate Promotion(null)
        }
        val write: (CastProjection) -> PersistedCharacters = { chosen ->
            val resolved = persistProjectedCharacters(db, originals, chosen.rows, segments)
                .copy(pendingVoiceMessage = chosen.pendingVoiceMessage)
            val row = cacheRow(resolved)
            check(row.bookUrl == bookKey && row.cacheKey in expected)
            db.aiReadAloudRoleCacheDao.upsert(row)
            afterWrite(row)
            resolved
        }
        Promotion(commitProjection?.invoke(write) ?: write(CastProjection(projected, "")))
    }?.value

    private data class Promotion(val value: PersistedCharacters?)
    private data class NextRequestContext(
        val frozen: FrozenAiToolSelection,
        val timeout: Long,
        val onDispatch: () -> Unit
    )

    suspend fun ensureCache(
        book: Book?,
        textChapter: TextChapter?,
        paragraphs: List<String>,
        stage: String = AiReadAloudRoleState.STAGE_CURRENT,
        allowNewRequest: Boolean = true,
        requestGuard: (() -> Unit)? = null,
        forceGuardedOkHttp: Boolean = false
    ): EnsureResult {
        currentCoroutineContext().ensureActive()
        requestGuard?.invoke()
        if (stage == AiReadAloudRoleState.STAGE_NEXT) {
            return EnsureResult(AiReadAloudRoleState.STATUS_SKIPPED, message = "下一章仅允许会话内预分析")
        }
        if (!AppConfig.aiReadAloudRoleEnabled) {
            return EnsureResult(AiReadAloudRoleState.STATUS_SKIPPED, message = "多角色未开启")
        }
        val modelConfig = AppConfig.aiReadAloudRoleModelConfig
            ?: return EnsureResult(AiReadAloudRoleState.STATUS_SKIPPED, message = "未配置多角色模型")
        if (AppConfig.aiProviderForModel(modelConfig)?.baseUrl.isNullOrBlank()) {
            return EnsureResult(AiReadAloudRoleState.STATUS_SKIPPED, message = "多角色模型供应商不可用")
        }
        val currentBook = book
            ?: return EnsureResult(AiReadAloudRoleState.STATUS_SKIPPED, message = "书籍为空")
        val currentChapter = textChapter
            ?: return EnsureResult(AiReadAloudRoleState.STATUS_SKIPPED, message = "章节为空")
        BookCharacterIdentityMigrator.migrate(currentBook)
        val cleanParagraphs = paragraphs.map { it.trimEnd() }.filter { it.isNotBlank() }
        if (cleanParagraphs.isEmpty()) {
            return EnsureResult(AiReadAloudRoleState.STATUS_SKIPPED, message = "当前章节无可朗读段落")
        }
        val roleKey = buildRoleCacheKey(currentBook, currentChapter, cleanParagraphs)
            ?: return EnsureResult(AiReadAloudRoleState.STATUS_SKIPPED, message = "未配置多角色模型")
        val mode = roleKey.mode
        val prompt = roleKey.prompt
        val contentHash = roleKey.contentHash
        val contextParagraphs = roleKey.contextParagraphs
        val mergeGapParagraphs = roleKey.mergeGapParagraphs
        val cacheKey = roleKey.cacheKey
        val characterBookKey = roleKey.bookKey
        val job = currentCoroutineContext()[Job]
        fun contextAllowed(): Boolean {
            if (job?.isActive == false) return false
            try { requestGuard?.invoke() } catch (_: CancellationException) { return false }
            return isCurrentRoleContext(currentBook, currentChapter, roleKey, cleanParagraphs, stage)
        }
        if (!contextAllowed()) return EnsureResult(AiReadAloudRoleState.STATUS_SKIPPED, message = "章节或模型已变化", cacheKey = cacheKey)
        fun staleResult(): EnsureResult {
            val latest = appDb.aiReadAloudRoleCacheDao.get(cacheKey)
                ?.takeIf { it.status == AiReadAloudRoleCache.STATUS_SUCCESS && it.segmentsJson.isNotBlank() }
            return EnsureResult(AiReadAloudRoleState.STATUS_SKIPPED,
                segmentCount = latest?.let { segmentsFromJson(it.segmentsJson).size } ?: 0,
                message = "章节分配已变化，保留最新结果", cacheKey = cacheKey)
        }
        val previewBuffer = mutableListOf<AiReadAloudRolePreviewSegment>()
        val usageTracker = RoleUsageTracker()
        var keepAliveId: String? = null
        fun postPreview(
            status: String,
            message: String,
            source: String,
            segments: List<AiReadAloudRolePreviewSegment>,
            createdCharacterCount: Int = 0,
            newCharacterCandidateCount: Int = 0,
            error: String = ""
        ) {
            if (!contextAllowed()) return
            val snapshot = synchronized(previewBuffer) {
                if (source == AiReadAloudRoleState.SOURCE_RESOLVED ||
                    source == AiReadAloudRoleState.SOURCE_CACHE ||
                    source == AiReadAloudRoleState.SOURCE_FALLBACK
                ) {
                    previewBuffer.clear()
                }
                if (segments.isNotEmpty()) {
                    val byKey = (previewBuffer + segments).associateBy { it.key }
                    previewBuffer.clear()
                    previewBuffer += byKey.values.sortedWith(
                        compareBy<AiReadAloudRolePreviewSegment> { it.paragraphIndex }
                            .thenBy { it.start }
                            .thenBy { it.end }
                    )
                }
                previewBuffer.toList()
            }
            postState(
                currentBook,
                currentChapter,
                stage,
                status,
                message,
                cleanParagraphs.size,
                snapshot.size,
                createdCharacterCount,
                newCharacterCandidateCount,
                source,
                snapshot,
                error,
                usageTracker.snapshot()
            )
            updateRoleKeepAlive(
                taskId = keepAliveId,
                book = currentBook,
                chapter = currentChapter,
                stage = stage,
                status = status,
                message = message,
                paragraphCount = cleanParagraphs.size,
                segmentCount = snapshot.size,
                usageSnapshot = usageTracker.snapshot()
            )
        }
        val oldCache = appDb.aiReadAloudRoleCacheDao.get(cacheKey)
        fun restoredReuse(cache:AiReadAloudRoleCache):EnsureResult{
            val cachedSegments=segmentsFromJson(cache.segmentsJson)
            captureAcceptedCurrent(currentBook,currentChapter,roleKey,cleanParagraphs,::contextAllowed)
            postPreview(AiReadAloudRoleState.STATUS_SKIPPED,"已核验当前章节角色缓存",
                AiReadAloudRoleState.SOURCE_CACHE,
                buildPreviewSegments(characterBookKey,cachedSegments,cleanParagraphs,AiReadAloudRoleState.SOURCE_CACHE))
            return EnsureResult(AiReadAloudRoleState.STATUS_SKIPPED,cachedSegments.size,
                message="已核验当前章节角色缓存",cacheKey=cacheKey)
        }
        if(oldCache==null&&latestSuccessCache(currentBook,currentChapter,roleKey)==null&&cacheKey !in runningCacheKeys){
            val restored=activateQueuedCurrent(currentBook,currentChapter,roleKey,cleanParagraphs,::contextAllowed)
            if(restored!=null)return restoredReuse(restored)
        }
        fun reuse(cache: AiReadAloudRoleCache): EnsureResult {
            val repair = repairCachedCharactersIfNeeded(
                cache = cache, expectedTarget = oldCache, targetKey = cacheKey,
                characterBookKey = characterBookKey, sourceBookUrl = currentBook.bookUrl,
                paragraphs = cleanParagraphs, mode = mode, stage = stage, stillAllowed = ::contextAllowed,
                avatarOwner = backgroundAvatarOwner(currentBook, currentChapter, forceGuardedOkHttp, requestGuard)
            ) ?: return staleResult()
            val cachedSegments = repair.segments
            captureAcceptedCurrent(currentBook,currentChapter,roleKey,cleanParagraphs,::contextAllowed)
            val success = withPendingVoiceMessage(if (repair.pendingVoiceMessage.isBlank()) "当前章节角色已分配" else "当前章节角色已识别", repair.pendingVoiceMessage)
            postPreview(AiReadAloudRoleState.STATUS_SKIPPED, success,
                AiReadAloudRoleState.SOURCE_CACHE,
                buildPreviewSegments(characterBookKey, cachedSegments, cleanParagraphs, AiReadAloudRoleState.SOURCE_CACHE),
                createdCharacterCount = repair.createdIds.size)
            return EnsureResult(AiReadAloudRoleState.STATUS_SKIPPED, cachedSegments.size, message = success, cacheKey = cacheKey)
        }
        if (oldCache?.status == AiReadAloudRoleCache.STATUS_SUCCESS && oldCache.segmentsJson.isNotBlank()) {
            when(appliedRoleState(oldCache,currentBook,currentChapter,roleKey,cleanParagraphs,::contextAllowed)){
                RestoreRoleCacheReferences.AppliedState.VERIFIED->return restoredReuse(oldCache)
                RestoreRoleCacheReferences.AppliedState.STALE->return EnsureResult(AiReadAloudRoleState.STATUS_FAILED,
                    error="已恢复的角色缓存与当前角色或音色不匹配，请明确重新识别当前章节",cacheKey=cacheKey)
                RestoreRoleCacheReferences.AppliedState.LOCAL->return reuse(oldCache)
            }
        }
        latestSuccessCache(currentBook, currentChapter, roleKey)?.takeIf { it.cacheKey != cacheKey }?.let { return reuse(it) }
        if (oldCache?.status == AiReadAloudRoleCache.STATUS_RUNNING) {
            if (isRunningCacheActive(cacheKey, oldCache.updatedAt)) {
                postState(currentBook, currentChapter, stage, AiReadAloudRoleState.STATUS_RUNNING, stageMessage(stage, "分配角色中"), cleanParagraphs.size)
                return EnsureResult(AiReadAloudRoleState.STATUS_RUNNING, message = "分配角色中", cacheKey = cacheKey)
            }
            if (oldCache.segmentsJson.isNotBlank()) return reuse(oldCache)
            AppLog.putDebug("上次多角色分配中断，重新分配当前章节")
        }
        if ((oldCache?.retryCount ?: 0) >= 3 && oldCache?.segmentsJson?.isNotBlank() == true) {
            val fallbackSegments = segmentsFromJson(oldCache.segmentsJson)
            val preview = buildPreviewSegments(
                characterBookKey,
                fallbackSegments,
                cleanParagraphs,
                AiReadAloudRoleState.SOURCE_FALLBACK
            )
            val count = fallbackSegments.size
            postPreview(
                AiReadAloudRoleState.STATUS_FAILED,
                oldCache.lastError.ifBlank { "AI分角色连续失败，请重新分配当前章节" },
                AiReadAloudRoleState.SOURCE_FALLBACK,
                preview,
                error = oldCache.lastError.ifBlank { "AI分角色连续失败" }
            )
            return EnsureResult(
                AiReadAloudRoleState.STATUS_FAILED,
                error = oldCache.lastError.ifBlank { "AI分角色连续失败" },
                cacheKey = cacheKey
            )
        }
        if ((oldCache?.retryCount ?: 0) >= 3) {
            val error = oldCache?.lastError?.ifBlank { "AI分角色连续失败" } ?: "AI分角色连续失败"
            postState(currentBook, currentChapter, stage, AiReadAloudRoleState.STATUS_FAILED, error, cleanParagraphs.size, error = error)
            return EnsureResult(AiReadAloudRoleState.STATUS_FAILED, error = error, cacheKey = cacheKey)
        }
        // An earlier speculative endpoint may already have been charged.
        // Existing local/restore/running work above is still usable. Never
        // silently dispatch new analysis solely to replace that lost result.
        if (!allowNewRequest) return EnsureResult(AiReadAloudRoleState.STATUS_FAILED,
            error = "当前章节没有可用的角色缓存，点击继续可分析", cacheKey = cacheKey)
        val now = System.currentTimeMillis()
        val versions = snapshotManualVersions(setOf(cacheKey))
        fun ownedContext() = contextAllowed() && manualVersionsMatch(versions)
        val ownedRequestGuard: (() -> Unit)? = requestGuard?.let {
            {
                it()
                if (!ownedContext()) throw CancellationException("Current role request owner changed")
            }
        }
        val runningRow = AiReadAloudRoleCache(
                cacheKey = cacheKey,
                bookUrl = characterBookKey,
                chapterKey = currentChapter.chapter.url?.ifBlank { currentChapter.chapter.title }.orEmpty(),
                chapterIndex = currentChapter.chapter.index,
                chapterTitle = currentChapter.chapter.title,
                contentHash = contentHash,
                mode = mode,
                paragraphCount = cleanParagraphs.size,
                status = AiReadAloudRoleCache.STATUS_RUNNING,
                retryCount = oldCache?.retryCount ?: 0,
                characterHash = characterHash(characterBookKey),
                voiceHash = voiceHash(characterBookKey),
                createdAt = oldCache?.createdAt?.takeIf { it > 0 } ?: now,
                updatedAt = now
            )
        fun mutateOwned(write: () -> AiReadAloudRoleCache): Boolean =
            RoleCacheAtomicCommit.mutate(appDb, mapOf(cacheKey to runningRow), ::ownedContext) {
                val row=write()
                appDb.aiReadAloudRoleCacheDao.upsert(row)
                supersedeQueuedRow(appDb,row)
                true
            } == true
        fun releaseOwnedRunning() {
            RoleCacheAtomicCommit.mutate(appDb, mapOf(cacheKey to runningRow), { manualVersionsMatch(versions) }) {
                if (oldCache == null) appDb.aiReadAloudRoleCacheDao.deleteByKey(cacheKey)
                else appDb.aiReadAloudRoleCacheDao.upsert(oldCache)
                true
            }
        }
        if (!runningCacheKeys.add(cacheKey)) {
            return EnsureResult(AiReadAloudRoleState.STATUS_RUNNING, message = "分配角色中", cacheKey = cacheKey)
        }
        try {
            val claimed = RoleCacheAtomicCommit.mutate(appDb, mapOf(cacheKey to oldCache), ::ownedContext) {
                appDb.aiReadAloudRoleCacheDao.upsert(runningRow)
                true
            } == true
            if (!claimed) return staleResult()
            keepAliveId = AiTaskKeepAlive.retain(
                title = stageMessage(stage, "分配角色中"),
                content = "${currentBook.name} · ${currentChapter.chapter.title}",
                kind = AiTaskKeepAlive.KIND_ROLE_ASSIGN
            )
            postState(currentBook, currentChapter, stage, AiReadAloudRoleState.STATUS_RUNNING, stageMessage(stage, "分配角色中"), cleanParagraphs.size)
            updateRoleKeepAlive(taskId = keepAliveId, book = currentBook, chapter = currentChapter, stage = stage,
                status = AiReadAloudRoleState.STATUS_RUNNING, message = stageMessage(stage, "分配角色中"),
                paragraphCount = cleanParagraphs.size, segmentCount = 0, usageSnapshot = usageTracker.snapshot(), force = true)
            val preprocess = ReadAloudRolePreprocessor.process(cleanParagraphs)
            val result = requestBatchedUnitAssignments(
                book = currentBook,
                textChapter = currentChapter,
                paragraphs = cleanParagraphs,
                preprocess = preprocess,
                contextParagraphs = contextParagraphs,
                mergeGapParagraphs = mergeGapParagraphs,
                prompt = prompt,
                promptCacheKey = roleKey.promptCacheKey,
                usageTracker = usageTracker,
                requestGuard = ownedRequestGuard,
                forceGuardedOkHttp = forceGuardedOkHttp,
                fullChapterMode = mode.substringBefore("|") == AppConfig.AI_READ_ALOUD_ROLE_MODE_FULL,
                onPreview = { preview, candidateCount, source ->
                    postPreview(
                        AiReadAloudRoleState.STATUS_RUNNING,
                        if (source == AiReadAloudRoleState.SOURCE_RULE) "本地预处理 ${preview.size} 个片段" else "已确认 ${preview.size} 个分配片段",
                        source,
                        preview,
                        newCharacterCandidateCount = candidateCount
                    )
                }
            )
            currentCoroutineContext().ensureActive()
            ownedRequestGuard?.invoke()
            val aiSegments = result.segments
                .distinctBy { "${it.paragraphIndex}:${it.start}:${it.end}:${it.roleType}:${it.characterName}" }
                .sortedWith(compareBy<Segment> { it.paragraphIndex }.thenBy { it.start }.thenBy { it.end })
            val successAt = System.currentTimeMillis()
            if (aiSegments.isEmpty() || result.aiRequired && !result.aiSatisfied) {
                val fallback = resolveSegmentCharacters(
                    aiSegments.ifEmpty { buildDefaultSegments(cleanParagraphs) },
                    appDb.bookCharacterDao.characters(characterBookKey)
                )
                val error = if (aiSegments.isEmpty()) {
                    "AI未返回有效分角色片段，已使用默认分角色"
                } else {
                    "AI未完整确认不确定角色片段，请重新分配当前章节"
                }
                if (!mutateOwned {
                    AiReadAloudRoleCache(
                        cacheKey = cacheKey,
                        bookUrl = characterBookKey,
                        chapterKey = currentChapter.chapter.url?.ifBlank { currentChapter.chapter.title }.orEmpty(),
                        chapterIndex = currentChapter.chapter.index,
                        chapterTitle = currentChapter.chapter.title,
                        contentHash = contentHash,
                        mode = mode,
                        paragraphCount = cleanParagraphs.size,
                        status = AiReadAloudRoleCache.STATUS_FAILED,
                        retryCount = ((oldCache?.retryCount ?: 0) + 1).coerceAtMost(3),
                        lastError = error,
                        segmentsJson = fallback.toJsonArray().toString(),
                        characterHash = characterHash(characterBookKey),
                        voiceHash = voiceHash(characterBookKey),
                        createdAt = oldCache?.createdAt?.takeIf { it > 0 } ?: successAt,
                        updatedAt = successAt
                    )
                }) return staleResult()
                postPreview(
                    AiReadAloudRoleState.STATUS_FAILED,
                    if (aiSegments.isEmpty()) "AI未返回有效分角色片段，请重新分配当前章节" else "AI未完整确认不确定角色片段，请重新分配当前章节",
                    AiReadAloudRoleState.SOURCE_FALLBACK,
                    buildPreviewSegments(
                        characterBookKey,
                        fallback,
                        cleanParagraphs,
                        AiReadAloudRoleState.SOURCE_FALLBACK
                    ),
                    error = error
                )
                return EnsureResult(AiReadAloudRoleState.STATUS_FAILED, error = error, cacheKey = cacheKey)
            }
            val persist = prepareDetectedCharacters(characterBookKey, aiSegments, result.candidates, cleanParagraphs)
            currentCoroutineContext().ensureActive()
            var stored: PersistedCharacters? = null
            if (!mutateOwned {
                val resolved = persist()
                stored = resolved
                val finalUsage = usageTracker.snapshot()
                AiReadAloudRoleCache(
                    cacheKey = cacheKey,
                    bookUrl = characterBookKey,
                    chapterKey = currentChapter.chapter.url?.ifBlank { currentChapter.chapter.title }.orEmpty(),
                    chapterIndex = currentChapter.chapter.index,
                    chapterTitle = currentChapter.chapter.title,
                    contentHash = contentHash,
                    mode = mode,
                    paragraphCount = cleanParagraphs.size,
                    status = AiReadAloudRoleCache.STATUS_SUCCESS,
                    retryCount = oldCache?.retryCount ?: 0,
                    segmentsJson = resolved.first.toCacheJson(
                        preprocessVersion = ReadAloudRolePreprocessor.VERSION,
                        contentHash = contentHash,
                        usageSnapshot = finalUsage
                    ),
                    createdCharacterIdsJson = JSONArray(resolved.second).toString(),
                    characterHash = characterHash(characterBookKey),
                    voiceHash = voiceHash(characterBookKey),
                    createdAt = oldCache?.createdAt?.takeIf { it > 0 } ?: successAt,
                    updatedAt = successAt
                )
            }) return staleResult()
            val resolved = checkNotNull(stored)
            captureAcceptedCurrent(currentBook,currentChapter,roleKey,cleanParagraphs,::ownedContext)
            if (ownedContext()) notifyCommittedCharacters(characterBookKey, currentBook.bookUrl, stage, resolved,
                backgroundAvatarOwner(currentBook, currentChapter, forceGuardedOkHttp, requestGuard))
            val success = withPendingVoiceMessage(if (resolved.pendingVoiceMessage.isBlank()) "角色分配完成" else "角色识别完成", resolved.pendingVoiceMessage)
            postPreview(
                AiReadAloudRoleState.STATUS_SUCCESS,
                stageMessage(stage, success),
                AiReadAloudRoleState.SOURCE_RESOLVED,
                buildPreviewSegments(
                    characterBookKey,
                    resolved.first,
                    cleanParagraphs,
                    AiReadAloudRoleState.SOURCE_RESOLVED
                ),
                createdCharacterCount = resolved.second.size,
                newCharacterCandidateCount = result.candidates.size
            )
            return EnsureResult(
                status = AiReadAloudRoleState.STATUS_SUCCESS,
                segmentCount = resolved.first.size,
                createdCharacterCount = resolved.second.size,
                message = success,
                cacheKey = cacheKey
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (throwable: Throwable) {
            currentCoroutineContext().ensureActive()
            ownedRequestGuard?.invoke()
            val failedAt = System.currentTimeMillis()
            val fallback = resolveSegmentCharacters(
                buildDefaultSegments(cleanParagraphs),
                appDb.bookCharacterDao.characters(characterBookKey)
            )
            val error = throwable.localizedMessage ?: throwable.javaClass.simpleName
            if (!mutateOwned {
                    AiReadAloudRoleCache(
                        cacheKey = cacheKey,
                        bookUrl = characterBookKey,
                    chapterKey = currentChapter.chapter.url?.ifBlank { currentChapter.chapter.title }.orEmpty(),
                    chapterIndex = currentChapter.chapter.index,
                    chapterTitle = currentChapter.chapter.title,
                    contentHash = contentHash,
                    mode = mode,
                    paragraphCount = cleanParagraphs.size,
                    status = AiReadAloudRoleCache.STATUS_FAILED,
                    retryCount = ((oldCache?.retryCount ?: 0) + 1).coerceAtMost(3),
                    lastError = error.take(400),
                    segmentsJson = fallback.toJsonArray().toString(),
                        characterHash = characterHash(characterBookKey),
                        voiceHash = voiceHash(characterBookKey),
                    createdAt = oldCache?.createdAt?.takeIf { it > 0 } ?: failedAt,
                    updatedAt = failedAt
                )
            }) return staleResult()
            postPreview(
                AiReadAloudRoleState.STATUS_FAILED,
                "AI分角色失败，请重新分配当前章节",
                AiReadAloudRoleState.SOURCE_FALLBACK,
                buildPreviewSegments(
                    characterBookKey,
                    fallback,
                    cleanParagraphs,
                    AiReadAloudRoleState.SOURCE_FALLBACK
                ),
                error = error
            )
            AppLog.put("AI分角色标注失败\n$error", throwable)
            return EnsureResult(AiReadAloudRoleState.STATUS_FAILED, error = error, cacheKey = cacheKey)
        } finally {
            try { releaseOwnedRunning() } finally {
                runningCacheKeys.remove(cacheKey)
                AiTaskKeepAlive.release(keepAliveId)
            }
        }
    }

    private suspend fun waitForRunningCache(
        cacheKey: String,
        book: Book,
        textChapter: TextChapter,
        paragraphs: List<String>,
        stage: String,
        requestGuard: (() -> Unit)? = null
    ): EnsureResult? {
        if (cacheKey.isBlank()) return null
        val cleanParagraphs = paragraphs.map { it.trimEnd() }.filter { it.isNotBlank() }
        val deadline = System.currentTimeMillis() + RUNNING_WAIT_TIMEOUT_MILLIS
        while (System.currentTimeMillis() < deadline) {
            currentCoroutineContext().ensureActive()
            requestGuard?.invoke()
            val cache = appDb.aiReadAloudRoleCacheDao.get(cacheKey)
            when {
                cache?.status == AiReadAloudRoleCache.STATUS_SUCCESS &&
                        cache.segmentsJson.isNotBlank() -> {
                    val segments = segmentsFromJson(cache.segmentsJson)
                    val pending = cachedPendingVoiceMessage(book.characterBookKey(), segments)
                    val success = withPendingVoiceMessage(if (pending.isBlank()) "角色分配完成" else "角色识别完成", pending)
                    postState(
                        book = book,
                        chapter = textChapter,
                        stage = stage,
                        status = AiReadAloudRoleState.STATUS_SUCCESS,
                        message = stageMessage(stage, success),
                        paragraphCount = cleanParagraphs.size,
                        segmentCount = segments.size,
                        previewSource = AiReadAloudRoleState.SOURCE_CACHE,
                        previewSegments = buildPreviewSegments(
                            book.characterBookKey(),
                            segments,
                            cleanParagraphs,
                            AiReadAloudRoleState.SOURCE_CACHE
                        )
                    )
                    return EnsureResult(
                        status = AiReadAloudRoleState.STATUS_SUCCESS,
                        segmentCount = segments.size,
                        message = success,
                        cacheKey = cacheKey
                    )
                }
                cache?.status == AiReadAloudRoleCache.STATUS_FAILED -> {
                    return EnsureResult(
                        status = AiReadAloudRoleState.STATUS_FAILED,
                        error = cache.lastError.ifBlank { "多角色分配失败" },
                        cacheKey = cacheKey
                    )
                }
            }
            if (cacheKey !in runningCacheKeys) return null
            delay(RUNNING_WAIT_STEP_MILLIS)
        }
        return EnsureResult(AiReadAloudRoleState.STATUS_FAILED, error = "等待多角色分配超时", cacheKey = cacheKey)
    }

    fun routeForCue(
        bookUrl: String?,
        chapterIndex: Int,
        cueIndex: Int,
        cueText: String? = null,
        cacheKey: String? = null
    ): SpeechRoute? {
        if (bookUrl.isNullOrBlank() || cueIndex < 0) return null
        val best = assignedSegmentsForCue(bookUrl, chapterIndex, cueIndex, cacheKey)
            .filter { it.roleType == "character" || it.roleType == "thought" }
            .maxWithOrNull(compareBy<Segment> { it.confidence }.thenBy { it.end - it.start })
            ?: return null
        return routeForSegment(bookUrl, best)
    }

    fun routeForSegment(
        bookUrl: String?,
        segment: Segment
    ): SpeechRoute? {
        if (bookUrl.isNullOrBlank()) return null
        val character = when {
            segment.characterId > 0L -> appDb.bookCharacterDao.getCharacter(segment.characterId)
                ?.takeIf { it.bookUrl == bookUrl }
            segment.characterName.isNotBlank() -> {
                val byName = charactersByNormalizedName(appDb.bookCharacterDao.characters(bookUrl))
                byName[characterNameKey(segment.characterName)]
            }
            else -> null
        } ?: return null
        val route = SpeechRouteSanitizer.validOrNull(SpeechRoute.fromJson(character.speechRouteJson))
            ?: return null
        if (!route.isConfigured) return null
        val emotionName = segment.emotionName.trim()
        val emotionTag = segment.emotionTag.trim()
        return if (emotionName.isNotBlank() || emotionTag.isNotBlank()) {
            route.copy(emotionName = emotionName, emotionTag = emotionTag)
        } else {
            route
        }
    }

    fun segmentsForCue(
        bookUrl: String?,
        chapterIndex: Int,
        cueIndex: Int,
        cueText: String? = null,
        cacheKey: String? = null
    ): List<Segment> {
        return assignedSegmentsForCue(bookUrl, chapterIndex, cueIndex, cacheKey)
            .ifEmpty { cueText?.let { buildDefaultSegments(listOf(it), paragraphOffset = cueIndex) }.orEmpty() }
    }

    fun assignedSegmentsForCue(
        bookUrl: String?,
        chapterIndex: Int,
        cueIndex: Int,
        cacheKey: String? = null
    ): List<Segment> {
        if (cueIndex < 0) return emptyList()
        return assignedSegmentsByCue(bookUrl, chapterIndex, cacheKey)[cueIndex].orEmpty()
    }

    fun assignedSegmentsByCue(
        bookUrl: String?,
        chapterIndex: Int,
        cacheKey: String? = null
    ): Map<Int, List<Segment>> {
        if (bookUrl.isNullOrBlank()) return emptyMap()
        if (cacheKey.isNullOrBlank()) return emptyMap()
        val cache = appDb.aiReadAloudRoleCacheDao.get(cacheKey)
            ?.takeIf { it.status == AiReadAloudRoleCache.STATUS_SUCCESS }
            ?: return emptyMap()
        return segmentsFromJson(cache.segmentsJson)
            .groupBy { it.paragraphIndex }
            .mapValues { (_, segments) ->
                segments.sortedWith(compareBy<Segment> { it.start }.thenBy { it.end })
            }
    }

    fun defaultSegmentsForCue(cueIndex: Int, cueText: String): List<Segment> {
        return buildDefaultSegments(listOf(cueText), paragraphOffset = cueIndex)
    }

    private fun buildDefaultSegments(
        paragraphs: List<String>,
        paragraphOffset: Int = 0
    ): List<Segment> {
        return segmentsFromUnits(ReadAloudRolePreprocessor.process(paragraphs, paragraphOffset).units)
    }

    private fun buildDefaultSegmentsForText(paragraphIndex: Int, text: String): List<Segment> {
        if (text.isBlank()) return emptyList()
        parseSpeakerColonSegment(paragraphIndex, text)?.let { return listOf(it) }
        val speechRanges = parseQuotedSpeechRanges(text)
        if (speechRanges.isEmpty()) {
            return listOf(narratorSegment(paragraphIndex, 0, text.length))
        }
        val result = mutableListOf<Segment>()
        var cursor = 0
        speechRanges.forEach { range ->
            if (range.start > cursor) {
                result += narratorSegment(paragraphIndex, cursor, range.start)
            }
            result += Segment(
                paragraphIndex = paragraphIndex,
                start = range.start,
                end = range.end,
                roleType = "character",
                characterName = range.speakerName,
                confidence = if (range.speakerName.isBlank()) 0.45 else 0.62
            )
            cursor = range.end.coerceAtLeast(cursor)
        }
        if (cursor < text.length) {
            result += narratorSegment(paragraphIndex, cursor, text.length)
        }
        return result.filter { it.start < it.end }
    }

    private data class SpeechRange(
        val start: Int,
        val end: Int,
        val speakerName: String
    )

    private fun parseSpeakerColonSegment(paragraphIndex: Int, text: String): Segment? {
        val colonIndex = text.indexOfFirst { it == '：' || it == ':' }
        if (colonIndex !in 1..24) return null
        val speaker = text.substring(0, colonIndex).trim()
        if (!isLikelySpeakerName(speaker)) return null
        val start = (colonIndex + 1).coerceAtMost(text.length)
        if (start >= text.length) return null
        return Segment(
            paragraphIndex = paragraphIndex,
            start = start,
            end = text.length,
            roleType = "character",
            characterName = speaker,
            confidence = 0.68
        )
    }

    private fun parseQuotedSpeechRanges(text: String): List<SpeechRange> {
        val result = mutableListOf<SpeechRange>()
        var index = 0
        while (index < text.length) {
            val close = when (text[index]) {
                '“' -> '”'
                '‘' -> '’'
                '"' -> '"'
                '\'' -> '\''
                else -> null
            }
            if (close == null) {
                index++
                continue
            }
            val endQuote = text.indexOf(close, index + 1)
            if (endQuote <= index + 1) {
                index++
                continue
            }
            val start = index
            val end = endQuote + 1
            result += SpeechRange(
                start = start,
                end = end,
                speakerName = inferSpeakerNameBeforeQuote(text, index)
            )
            index = endQuote + 1
        }
        return result
    }

    private fun inferSpeakerNameBeforeQuote(text: String, quoteIndex: Int): String {
        val prefix = text.substring((quoteIndex - 48).coerceAtLeast(0), quoteIndex)
        val match = speechVerbRegex.find(prefix) ?: return ""
        val name = match.groupValues.getOrNull(1).orEmpty().trim()
        return name.takeIf(::isLikelySpeakerName).orEmpty()
    }

    private fun narratorSegment(paragraphIndex: Int, start: Int, end: Int): Segment {
        return Segment(
            paragraphIndex = paragraphIndex,
            start = start,
            end = end,
            roleType = "narrator",
            characterName = "旁白",
            confidence = 0.5
        )
    }

    private fun isLikelySpeakerName(value: String): Boolean {
        val name = value.trim().trim('“', '”', '‘', '’', '"', '\'', '，', ',', '。', '：', ':')
        if (name.length !in 2..24) return false
        if (name.any { it.isWhitespace() }) return false
        if (name.any { it in "，。！？；,.!?;、（）()《》<>[]【】" }) return false
        return name !in setOf("旁白", "作者", "读者", "我", "你", "他", "她", "它", "我们", "你们", "他们", "她们", "众人", "有人")
    }

    private fun postState(
        book: Book,
        chapter: TextChapter,
        stage: String,
        status: String,
        message: String,
        paragraphCount: Int,
        segmentCount: Int = 0,
        createdCharacterCount: Int = 0,
        newCharacterCandidateCount: Int = 0,
        previewSource: String = AiReadAloudRoleState.SOURCE_NONE,
        previewSegments: List<AiReadAloudRolePreviewSegment> = emptyList(),
        error: String = "",
        usageSnapshot: RoleUsageSnapshot = RoleUsageSnapshot()
    ) {
        val usage = usageSnapshot.usage
        postEvent(
            EventBus.AI_READ_ALOUD_ROLE_STATE,
            AiReadAloudRoleState(
                bookUrl = book.bookUrl,
                chapterIndex = chapter.chapter.index,
                chapterTitle = chapter.chapter.title,
                stage = stage,
                status = status,
                message = message,
                paragraphCount = paragraphCount,
                segmentCount = segmentCount,
                createdCharacterCount = createdCharacterCount,
                newCharacterCandidateCount = newCharacterCandidateCount,
                previewSource = previewSource,
                previewSegments = previewSegments,
                elapsedMillis = usageSnapshot.elapsedMillis,
                requestCount = usageSnapshot.requestCount,
                inputTokens = usage.inputTokens,
                outputTokens = usage.outputTokens,
                totalTokens = usage.totalTokens,
                cachedInputTokens = usage.cachedInputTokens,
                error = error
            )
        )
    }

    private fun stageMessage(stage: String, action: String): String {
        val prefix = if (stage == AiReadAloudRoleState.STAGE_NEXT) "下一章节" else "当前章节"
        return "$prefix$action"
    }

    private fun updateRoleKeepAlive(
        taskId: String?,
        book: Book,
        chapter: TextChapter,
        stage: String,
        status: String,
        message: String,
        paragraphCount: Int,
        segmentCount: Int,
        usageSnapshot: RoleUsageSnapshot,
        force: Boolean = status != AiReadAloudRoleState.STATUS_RUNNING
    ) {
        if (taskId.isNullOrBlank()) return
        val title = when (status) {
            AiReadAloudRoleState.STATUS_SUCCESS -> stageMessage(stage, "角色分配完成")
            AiReadAloudRoleState.STATUS_FAILED -> stageMessage(stage, "角色分配失败")
            else -> stageMessage(stage, "分配角色中")
        }
        AiTaskKeepAlive.update(
            taskId = taskId,
            title = title,
            content = "${book.name} · ${chapter.chapter.title}",
            progressText = buildRoleKeepAliveProgress(
                message = message,
                paragraphCount = paragraphCount,
                segmentCount = segmentCount,
                usageSnapshot = usageSnapshot
            ),
            force = force
        )
    }

    private fun buildRoleKeepAliveProgress(
        message: String,
        paragraphCount: Int,
        segmentCount: Int,
        usageSnapshot: RoleUsageSnapshot
    ): String {
        return buildList {
            add(message)
            if (segmentCount > 0) add("已确认 $segmentCount 个片段")
            if (paragraphCount > 0) add("$paragraphCount 段")
            if (usageSnapshot.requestCount > 0) add("请求 ${usageSnapshot.requestCount} 次")
            if (usageSnapshot.elapsedMillis > 0) add("${(usageSnapshot.elapsedMillis / 1000L).coerceAtLeast(1L)}s")
        }.joinToString(" · ")
    }

    private fun segmentCount(json: String): Int {
        val text = json.trim()
        if (text.isBlank()) return 0
        if (text.startsWith("{")) {
            return runCatching {
                JSONObject(text).optJSONArray("segments")?.length() ?: 0
            }.getOrDefault(0)
        }
        return runCatching { JSONArray(text).length() }.getOrDefault(0)
    }

    private fun segmentsFromJson(json: String): List<Segment> {
        val text = json.trim()
        if (text.isBlank()) return emptyList()
        val array = if (text.startsWith("{")) {
            runCatching { JSONObject(text).optJSONArray("segments") }.getOrNull()
        } else {
            runCatching { JSONArray(text) }.getOrNull()
        } ?: return emptyList()
        val result = mutableListOf<Segment>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val start = item.optInt("start", -1)
            val end = item.optInt("end", -1)
            if (start < 0 || end <= start) continue
            result += Segment(
                paragraphIndex = item.optInt("paragraphIndex", -1),
                start = start,
                end = end,
                roleType = item.optString("roleType").trim()
                    .takeIf { it in setOf("narrator", "character", "thought", "other") }
                    ?: "other",
                characterName = item.optString("characterName").trim().take(80),
                characterId = item.optLong("characterId", 0L).coerceAtLeast(0L),
                emotionName = item.optString("emotionName").trim().take(40),
                emotionTag = item.optString("emotionTag").trim().take(40),
                confidence = item.optDouble("confidence", 0.0).coerceIn(0.0, 1.0)
            )
        }
        return result.filter { it.paragraphIndex >= 0 }
    }

    private fun buildPreviewSegments(
        bookUrl: String,
        segments: List<Segment>,
        paragraphs: List<String>,
        source: String,
        paragraphOffset: Int = 0
    ): List<AiReadAloudRolePreviewSegment> {
        if (segments.isEmpty()) return emptyList()
        val characters = appDb.bookCharacterDao.characters(bookUrl)
        val byId = characters.associateBy { it.id }
        val byName = charactersByNormalizedName(characters)
        return segments
            .sortedWith(compareBy<Segment> { it.paragraphIndex }.thenBy { it.start }.thenBy { it.end })
            .mapNotNull { segment ->
                val paragraph = paragraphs.getOrNull(segment.paragraphIndex - paragraphOffset)
                    ?: return@mapNotNull null
                val start = segment.start.coerceIn(0, paragraph.length)
                val end = segment.end.coerceIn(start, paragraph.length)
                if (start >= end) return@mapNotNull null
                val character = when {
                    segment.characterId > 0L -> byId[segment.characterId]
                    segment.characterName.isNotBlank() -> byName[characterNameKey(segment.characterName)]
                    else -> null
                }
                val route = character
                    ?.speechRouteJson
                    ?.let(SpeechRoute::fromJson)
                    ?.let { route ->
                        if (segment.emotionName.isNotBlank() || segment.emotionTag.isNotBlank()) {
                            route.copy(
                                emotionName = segment.emotionName.ifBlank { route.emotionName },
                                emotionTag = segment.emotionTag.ifBlank { route.emotionTag }
                            )
                        } else {
                            route
                        }
                    }
                AiReadAloudRolePreviewSegment(
                    paragraphIndex = segment.paragraphIndex,
                    start = start,
                    end = end,
                    text = paragraph.substring(start, end),
                    roleType = segment.roleType,
                    characterName = character?.name
                        ?: segment.characterName.ifBlank {
                            if (segment.roleType == "narrator") "旁白" else ""
                        },
                    characterId = character?.id ?: segment.characterId,
                    matchedCharacter = character != null,
                    emotionName = segment.emotionName.ifBlank { route?.emotionName.orEmpty() },
                    emotionTag = segment.emotionTag.ifBlank { route?.emotionTag.orEmpty() },
                    speakerName = route?.speakerName.orEmpty(),
                    toneID = route?.toneID.orEmpty(),
                    groupName = route?.groupName.orEmpty(),
                    engineType = route?.engineType.orEmpty(),
                    confidence = segment.confidence,
                    source = source
                )
            }
    }

    private suspend fun requestBatchedUnitAssignments(
        book: Book,
        textChapter: TextChapter,
        paragraphs: List<String>,
        preprocess: io.legado.app.help.readaloud.role.ReadAloudRolePreprocessResult,
        contextParagraphs: Int,
        mergeGapParagraphs: Int,
        prompt: String,
        promptCacheKey: String,
        usageTracker: RoleUsageTracker,
        fullChapterMode: Boolean,
        onPreview: (List<AiReadAloudRolePreviewSegment>, Int, String) -> Unit,
        nextRequest: NextRequestContext? = null,
        requestGuard: (() -> Unit)? = null,
        forceGuardedOkHttp: Boolean = false
    ): RequestResult = coroutineScope {
        requestGuard?.invoke()
        val allTargetParagraphs = paragraphs.indices.toSet()
        val localSegments = segmentsFromUnits(preprocess.units, allTargetParagraphs)
        if (localSegments.isNotEmpty() && nextRequest == null) {
            onPreview(
                buildPreviewSegments(
                    book.characterBookKey(),
                    localSegments,
                    paragraphs,
                    AiReadAloudRoleState.SOURCE_RULE
                ),
                0,
                AiReadAloudRoleState.SOURCE_RULE
            )
        }
        val uncertainUnits = preprocess.units.filter { it.needsAi }
        if (uncertainUnits.isEmpty()) {
            return@coroutineScope RequestResult(localSegments, aiRequired = false, aiSatisfied = true)
        }

        val resolutionMap = linkedMapOf<String, UnitResolution>()
        val candidates = mutableListOf<CharacterCandidate>()
        val firstPassBatches = buildUnitAssignmentBatches(
            uncertainUnits,
            paragraphs,
            fullChapterMode,
            contextParagraphs,
            mergeGapParagraphs
        )
        var failedBatches = requestUnitAssignmentBatches(
            book = book,
            textChapter = textChapter,
            paragraphs = paragraphs,
            allUnits = preprocess.units,
            batches = firstPassBatches,
            fullChapterMode = fullChapterMode,
            prompt = prompt,
            promptCacheKey = promptCacheKey,
            attempt = 0,
            knownResolutions = emptyList(),
            candidates = candidates,
            resolutionMap = resolutionMap,
            usageTracker = usageTracker,
            onPreview = onPreview, nextRequest = nextRequest, requestGuard = requestGuard, forceGuardedOkHttp = forceGuardedOkHttp
        )

        repeat(UNKNOWN_RETRY_ATTEMPTS) { retryIndex ->
            requestGuard?.invoke()
            val unresolved = unresolvedUnits(uncertainUnits, resolutionMap)
            val failedUnits = failedBatches.flatMap { it.units }
            val retryUnits = (unresolved + failedUnits)
                .distinctBy { it.id }
                .sortedWith(compareBy<ReadAloudRoleUnit> { it.firstParagraphIndex }.thenBy { it.firstStart })
            if (retryUnits.isEmpty()) {
                return@repeat
            }
            val retryContextParagraphs = expandedRetryContextParagraphs(
                contextParagraphs = contextParagraphs,
                fullChapterMode = fullChapterMode
            )
            val retryBatches = buildUnitAssignmentBatches(
                retryUnits,
                paragraphs,
                fullChapterMode,
                retryContextParagraphs,
                mergeGapParagraphs
            )
            failedBatches = requestUnitAssignmentBatches(
                book = book,
                textChapter = textChapter,
                paragraphs = paragraphs,
                allUnits = preprocess.units,
                batches = retryBatches,
                fullChapterMode = fullChapterMode,
                prompt = prompt,
                promptCacheKey = promptCacheKey,
                attempt = retryIndex + 1,
                knownResolutions = resolutionMap.values.toList(),
                candidates = candidates,
                resolutionMap = resolutionMap,
                usageTracker = usageTracker,
                onPreview = onPreview, nextRequest = nextRequest, requestGuard = requestGuard, forceGuardedOkHttp = forceGuardedOkHttp
            )
        }

        requestGuard?.invoke()
        val stillUnresolved = unresolvedUnits(uncertainUnits, resolutionMap)
        stillUnresolved
            .map(::unknownFinalResolution)
            .forEach { resolutionMap[it.unitId] = it }
        val resolvedUnits = applyUnitResolutions(preprocess.units, resolutionMap.values.toList())
        val resolvedSegments = segmentsFromUnits(resolvedUnits, allTargetParagraphs)
        RequestResult(
            segments = resolvedSegments,
            candidates = candidates.distinctBy { it.name },
            aiRequired = true,
            aiSatisfied = failedBatches.isEmpty() && (nextRequest == null || stillUnresolved.isEmpty()),
            errorMessage = if (failedBatches.isNotEmpty() || nextRequest != null && stillUnresolved.isNotEmpty())
                "部分批次调用模型失败或角色尚未确认" else ""
        )
    }

    private suspend fun requestUnitAssignmentBatches(
        book: Book,
        textChapter: TextChapter,
        paragraphs: List<String>,
        allUnits: List<ReadAloudRoleUnit>,
        batches: List<UnitAssignmentBatch>,
        fullChapterMode: Boolean,
        prompt: String,
        promptCacheKey: String,
        attempt: Int,
        knownResolutions: List<UnitResolution>,
        candidates: MutableList<CharacterCandidate>,
        resolutionMap: MutableMap<String, UnitResolution>,
        usageTracker: RoleUsageTracker,
        onPreview: (List<AiReadAloudRolePreviewSegment>, Int, String) -> Unit,
        nextRequest: NextRequestContext? = null,
        requestGuard: (() -> Unit)? = null,
        forceGuardedOkHttp: Boolean = false
    ): List<UnitAssignmentBatch> = supervisorScope {
        if (batches.isEmpty()) return@supervisorScope emptyList()
        val semaphore = Semaphore(
            if (fullChapterMode || nextRequest != null) 1
            else AppConfig.aiReadAloudRoleThreadCount
        )
        val results = batches.map { batch ->
            async {
                semaphore.withPermit {
                    requestGuard?.invoke()
                    runCatching {
                        UnitAssignmentBatchRunResult(
                            batch = batch,
                            result = requestUnitAssignmentBatch(
                                book = book,
                                textChapter = textChapter,
                                paragraphs = paragraphs,
                                allUnits = allUnits,
                                batch = batch,
                                fullChapterMode = fullChapterMode,
                                prompt = prompt,
                                promptCacheKey = promptCacheKey,
                                attempt = attempt,
                                knownResolutions = knownResolutions,
                                usageTracker = usageTracker, nextRequest = nextRequest, requestGuard = requestGuard, forceGuardedOkHttp = forceGuardedOkHttp
                            ),
                            failed = false
                        )
                    }.getOrElse {
                        if (it is CancellationException) throw it
                        if (nextRequest == null) AppLog.putDebug("多角色分配批次失败，将只重试该批次：batch=${batch.index}", it)
                        UnitAssignmentBatchRunResult(
                            batch = batch,
                            result = UnitAssignmentResult(emptyList(), emptyList()),
                            failed = true,
                            errorMessage = it.localizedMessage ?: it.javaClass.simpleName
                        )
                    }
                }
            }
        }.awaitAll()
        requestGuard?.invoke()
        results.forEach { batchResult ->
            val result = batchResult.result
            result.resolutions.forEach { resolution ->
                resolutionMap[resolution.unitId] = resolution
            }
            candidates += result.candidates
            if (nextRequest != null) return@forEach
            val previewSegments = segmentsFromUnits(
                applyUnitResolutions(allUnits, resolutionMap.values.toList()),
                paragraphs.indices.toSet()
            )
            onPreview(
                buildPreviewSegments(
                    book.characterBookKey(),
                    previewSegments,
                    paragraphs,
                    AiReadAloudRoleState.SOURCE_AI_CONFIRM
                ),
                candidates.distinctBy { it.name }.size,
                AiReadAloudRoleState.SOURCE_AI_CONFIRM
            )
        }
        return@supervisorScope results
            .filter { it.failed }
            .map { it.batch }
    }

    private fun expandedRetryContextParagraphs(
        contextParagraphs: Int,
        fullChapterMode: Boolean
    ): Int {
        if (fullChapterMode) return contextParagraphs
        val safeContext = contextParagraphs.coerceIn(0, 20)
        return (safeContext * 2 + 2).coerceAtMost(20).coerceAtLeast(safeContext)
    }

    private suspend fun requestUnitAssignmentBatch(
        book: Book,
        textChapter: TextChapter,
        paragraphs: List<String>,
        allUnits: List<ReadAloudRoleUnit>,
        batch: UnitAssignmentBatch,
        fullChapterMode: Boolean,
        prompt: String,
        promptCacheKey: String,
        attempt: Int,
        knownResolutions: List<UnitResolution>,
        usageTracker: RoleUsageTracker,
        nextRequest: NextRequestContext? = null,
        requestGuard: (() -> Unit)? = null,
        forceGuardedOkHttp: Boolean = false
    ): UnitAssignmentResult {
        val requestedUnitIds = batch.units.map { it.id }.toSet()
        val collectedCandidates = mutableListOf<CharacterCandidate>()
        val collectedResolutions = mutableListOf<UnitResolution>()
        val tool = AiResolvedTool(TOOL_CONFIRM_UNITS, confirmUnitsDefinition()) { args ->
            val resolutions = parseUnitResolutions(args, requestedUnitIds)
            val candidates = parseCandidates(args)
            collectedResolutions += resolutions
            collectedCandidates += candidates
            JSONObject().apply {
                put("ok", true)
                put("recorded", resolutions.size)
                put("newCharacters", candidates.size)
            }.toString()
        }
        nextRequest?.frozen?.requireAllowed()
        requestGuard?.invoke()
        val requestUsage = AiReadAloudUsageRecorder.Tracker()
        if (nextRequest == null) {
            usageTracker.onRequest()
            requestUsage.onRequest()
        }
        // NEXT accounts only endpoints actually dispatched, retaining the frozen provider identity.
        val dispatched = linkedMapOf<io.legado.app.ui.main.ai.AiModelConfig, Pair<String, AiReadAloudUsageRecorder.Tracker>>()
        fun recordNextUsage(successful: io.legado.app.ui.main.ai.AiModelConfig?, failure: String = "") {
            dispatched.forEach { (model, used) ->
                AiReadAloudUsageRecorder.record(
                    type = AiReadAloudUsageRecord.TYPE_ROLE,
                    status = if (successful == model) AiReadAloudUsageRecord.STATUS_SUCCESS else AiReadAloudUsageRecord.STATUS_FAILED,
                    book = book, chapter = textChapter, cacheKey = promptCacheKey,
                    batchName = "下一章预分析批次 ${batch.index + 1}",
                    modelConfig = model, snapshot = used.second.snapshot(),
                    summary = "targetUnits=${batch.units.size}, attempt=$attempt",
                    error = if (successful == model) "" else failure.ifBlank { "provider fallback" },
                    providerNameOverride = used.first)
            }
        }
        val response = try {
            val messages = listOf(
                    AiChatMessage(
                        role = AiChatMessage.Role.USER,
                        content = buildBatchUnitPrompt(
                            book = book,
                            textChapter = textChapter,
                            paragraphs = paragraphs,
                            allUnits = allUnits,
                            batch = batch,
                            fullChapterMode = fullChapterMode,
                            prompt = prompt,
                            attempt = attempt,
                            knownResolutions = knownResolutions
                        )
                    )
                )
            val onUsage: (AiUsageStats) -> Unit = {
                usageTracker.onUsage(it)
                requestUsage.onUsage(it)
            }
            (if (nextRequest != null) {
                AiChatService.requestFrozenSingleToolCall(messages, tool, nextRequest.frozen, promptCacheKey,
                    nextRequest.timeout,
                    onDispatch = { model, provider ->
                        nextRequest.onDispatch()
                        usageTracker.onRequest()
                        dispatched.getOrPut(model) { provider.name to AiReadAloudUsageRecorder.Tracker() }.second.onRequest()
                    },
                    onEndpointUsage = { model, _, stats ->
                        usageTracker.onUsage(stats)
                        dispatched[model]?.second?.onUsage(stats)
                    })
            } else AiChatService.requestSingleToolCall(
                messages = messages, tool = tool,
                modelConfigOverride = AppConfig.aiReadAloudRoleModelConfig,
                fallbackModelConfig = AppConfig.aiReadAloudRoleBackupModelConfig,
                promptCacheKeyOverride = promptCacheKey,
                firstResponseTimeoutMillis = AppConfig.aiReadAloudRoleFirstResponseTimeoutMillis,
                includeChatContext = false, requestGuard = requestGuard, forceGuardedOkHttp = forceGuardedOkHttp, onUsage = onUsage
            )).also {
                if (nextRequest != null) recordNextUsage(it.modelConfig)
                else AiReadAloudUsageRecorder.record(
                    type = AiReadAloudUsageRecord.TYPE_ROLE,
                    status = AiReadAloudUsageRecord.STATUS_SUCCESS,
                    book = book,
                    chapter = textChapter,
                    cacheKey = promptCacheKey,
                    batchName = if (nextRequest != null) "下一章预分析批次 ${batch.index + 1}" else if (fullChapterMode) "全文批处理" else "并发查找批次 ${batch.index + 1}",
                    modelConfig = it.modelConfig ?: AppConfig.aiReadAloudRoleModelConfig,
                    snapshot = requestUsage.snapshot(),
                    summary = "targetUnits=${batch.units.size}, attempt=$attempt"
                )
            }
        } catch (throwable: Throwable) {
            if (nextRequest != null) recordNextUsage(null, throwable.javaClass.simpleName)
            else AiReadAloudUsageRecorder.record(
                type = AiReadAloudUsageRecord.TYPE_ROLE,
                status = AiReadAloudUsageRecord.STATUS_FAILED,
                book = book,
                chapter = textChapter,
                cacheKey = promptCacheKey,
                batchName = if (nextRequest != null) "下一章预分析批次 ${batch.index + 1}" else if (fullChapterMode) "全文批处理" else "并发查找批次 ${batch.index + 1}",
                modelConfig = AppConfig.aiReadAloudRoleModelConfig,
                snapshot = requestUsage.snapshot(),
                summary = "targetUnits=${batch.units.size}, attempt=$attempt",
                error = if (nextRequest != null) throwable.javaClass.simpleName else throwable.localizedMessage ?: throwable.javaClass.simpleName
            )
            throw throwable
        }
        if (response.hasToolCall) {
            val args = runCatching { JSONObject(response.arguments) }.getOrNull()
            collectedResolutions += parseUnitResolutions(args, requestedUnitIds)
            collectedCandidates += parseCandidates(args)
        }
        if (collectedResolutions.isEmpty()) {
            val fallback = parseUnitFallbackResult(response.content, requestedUnitIds)
            collectedResolutions += fallback.first
            collectedCandidates += fallback.second
        }
        val normalizedResolutions = collectedResolutions
            .map { normalizeUnitResolution(it) }
            .distinctBy { it.unitId }
        collectedCandidates += missingNewCharacterCandidates(
            book = book,
            units = batch.units,
            resolutions = normalizedResolutions,
            candidates = collectedCandidates
        )
        return UnitAssignmentResult(
            resolutions = normalizedResolutions,
            candidates = collectedCandidates.distinctBy { it.name }
        )
    }

    private fun buildUnitAssignmentBatches(
        units: List<ReadAloudRoleUnit>,
        paragraphs: List<String>,
        fullChapterMode: Boolean,
        contextParagraphs: Int,
        mergeGapParagraphs: Int
    ): List<UnitAssignmentBatch> {
        val paragraphCount = paragraphs.size
        if (units.isEmpty() || paragraphCount <= 0) return emptyList()
        val sortedUnits = units.sortedWith(
            compareBy<ReadAloudRoleUnit> { it.firstParagraphIndex }.thenBy { it.firstStart }
        )
        if (fullChapterMode) {
            return listOf(
                UnitAssignmentBatch(
                    index = 0,
                    targetParagraphs = (0 until paragraphCount).toList(),
                    units = sortedUnits
                )
            )
        }
        val safeContext = contextParagraphs.coerceIn(0, 20)
        val safeMergeGap = mergeGapParagraphs.coerceIn(0, 10)
        val batches = mutableListOf<UnitAssignmentBatch>()
        var currentUnits = mutableListOf<ReadAloudRoleUnit>()
        var currentStart = -1
        var currentEnd = -1

        fun contextCharCount(start: Int, end: Int): Int {
            if (start < 0 || end < start) return 0
            return (start..end).sumOf { paragraphs.getOrNull(it)?.length ?: 0 }
        }

        fun flushCurrent() {
            if (currentUnits.isEmpty()) return
            batches += UnitAssignmentBatch(
                index = batches.size,
                targetParagraphs = (currentStart..currentEnd).toList(),
                units = currentUnits.sortedWith(
                    compareBy<ReadAloudRoleUnit> { it.firstParagraphIndex }.thenBy { it.firstStart }
                )
            )
            currentUnits = mutableListOf()
            currentStart = -1
            currentEnd = -1
        }

        sortedUnits.forEach { unit ->
            val firstParagraph = unit.ranges.minOfOrNull { it.paragraphIndex } ?: unit.firstParagraphIndex
            val lastParagraph = unit.ranges.maxOfOrNull { it.paragraphIndex } ?: firstParagraph
            val unitStart = (firstParagraph - safeContext).coerceAtLeast(0)
            val unitEnd = (lastParagraph + safeContext).coerceAtMost(paragraphCount - 1)
            if (currentUnits.isEmpty()) {
                currentUnits += unit
                currentStart = unitStart
                currentEnd = unitEnd
                return@forEach
            }
            val mergedStart = minOf(currentStart, unitStart)
            val mergedEnd = maxOf(currentEnd, unitEnd)
            val contextGap = (unitStart - currentEnd - 1).coerceAtLeast(0)
            val shouldMerge = contextGap <= safeMergeGap &&
                    currentUnits.size < MAX_SEARCH_BATCH_TARGET_UNITS &&
                    contextCharCount(mergedStart, mergedEnd) <= MAX_SEARCH_BATCH_CONTEXT_CHARS
            if (!shouldMerge) {
                flushCurrent()
                currentUnits += unit
                currentStart = unitStart
                currentEnd = unitEnd
            } else {
                currentUnits += unit
                currentStart = mergedStart
                currentEnd = mergedEnd
            }
        }
        flushCurrent()
        return batches
    }

    private fun unresolvedUnits(
        units: List<ReadAloudRoleUnit>,
        resolutions: Map<String, UnitResolution>
    ): List<ReadAloudRoleUnit> {
        return units.filter { unit ->
            val resolution = resolutions[unit.id] ?: return@filter true
            isUnresolvedResolution(resolution)
        }
    }

    private fun isUnresolvedResolution(resolution: UnitResolution): Boolean {
        if (resolution.status == "unknown-final") return false
        if (resolution.status == "unknown") return true
        if (resolution.roleType !in setOf("character", "thought")) return false
        if (resolution.characterName.isBlank()) return true
        return resolution.confidence < 0.62
    }

    private fun unknownFinalResolution(unit: ReadAloudRoleUnit): UnitResolution {
        return UnitResolution(
            unitId = unit.id,
            roleType = unit.roleType.takeIf { it in setOf("character", "thought") } ?: "character",
            characterName = "",
            characterId = 0L,
            emotionName = unit.emotionName,
            emotionTag = unit.emotionTag,
            confidence = unit.confidence.coerceAtLeast(0.45),
            status = "unknown-final",
            evidence = "retry_exhausted"
        )
    }

    private fun normalizeUnitResolution(resolution: UnitResolution): UnitResolution {
        val status = resolution.status.trim().lowercase().ifBlank { "assigned" }
            .takeIf { it in setOf("assigned", "unknown", "unknown-final") }
            ?: "assigned"
        val roleType = resolution.roleType.takeIf { it in setOf("narrator", "character", "thought", "other") }
            ?: "other"
        val rawName = resolution.characterName.trim()
        val characterName = when {
            status.startsWith("unknown") -> ""
            rawName in setOf("unknown", "未知", "不确定", "未识别", "旁白") && roleType != "narrator" -> ""
            roleType == "narrator" -> "旁白"
            else -> rawName
        }
        return resolution.copy(
            roleType = roleType,
            characterName = characterName.take(80),
            status = status,
            confidence = resolution.confidence.coerceIn(0.0, 1.0),
            evidence = resolution.evidence.take(200)
        )
    }

    private fun missingNewCharacterCandidates(
        book: Book,
        units: List<ReadAloudRoleUnit>,
        resolutions: List<UnitResolution>,
        candidates: List<CharacterCandidate>
    ): List<CharacterCandidate> {
        if (!AppConfig.aiReadAloudAutoCreateCharacters || resolutions.isEmpty()) return emptyList()
        val characterBookKey = book.characterBookKey()
        val existingNames = appDb.bookCharacterDao.characters(characterBookKey).map { it.name }.toSet()
        val candidateNames = candidates.map { it.name }.toSet()
        val unitById = units.associateBy { it.id }
        val missing = resolutions
            .asSequence()
            .filter { it.status == "assigned" }
            .filter { it.roleType == "character" || it.roleType == "thought" }
            .filter { it.characterId <= 0L }
            .filter { isCreatableCharacterName(it.characterName) }
            .filterNot { it.characterName in existingNames || it.characterName in candidateNames }
            .groupBy { it.characterName }
        if (missing.isEmpty()) return emptyList()
        val names = missing.keys.sorted()
        AppLog.putDebug(
            "多角色工具未同步返回 newCharacters，已本地兜底候选：${names.joinToString("、")}"
        )
        return missing.mapNotNull { (name, roleResolutions) ->
            val best = roleResolutions.maxByOrNull { it.confidence } ?: return@mapNotNull null
            val evidence = best.evidence
                .ifBlank { unitById[best.unitId]?.text.orEmpty() }
                .trim()
                .take(200)
            if (evidence.isBlank()) return@mapNotNull null
            CharacterCandidate(
                name = name,
                identity = "",
                gender = BookCharacter.inferGender("$name $evidence"),
                age = "",
                appearance = "",
                roleLevel = BookCharacter.ROLE_NORMAL,
                confidence = best.confidence.coerceAtLeast(MIN_AUTO_CREATE_CHARACTER_CONFIDENCE),
                evidence = evidence
            )
        }
    }

    private fun buildBatchUnitPrompt(
        book: Book,
        textChapter: TextChapter,
        paragraphs: List<String>,
        allUnits: List<ReadAloudRoleUnit>,
        batch: UnitAssignmentBatch,
        fullChapterMode: Boolean,
        prompt: String,
        attempt: Int,
        knownResolutions: List<UnitResolution>
    ): String {
        val characters = appDb.bookCharacterDao.characters(book.characterBookKey())
            .sortedWith(compareBy<BookCharacter> { it.name }.thenBy { it.id })
            .joinToString("\n") {
                val detail = listOf(it.genderLabel(), it.identity, it.personality)
                    .filter { value -> value.isNotBlank() && value != "未知" }
                    .joinToString("/")
                "${it.id}|${it.name}|${detail.ifBlank { "-" }}"
            }
            .ifBlank { "无" }
        val targetParagraphSet = batch.units
            .flatMap { unit -> unit.ranges.map { it.paragraphIndex } }
            .toSet()
        val contextParagraphSet = batch.targetParagraphs.toSet()
        val contextText = if (fullChapterMode) {
            paragraphs.mapIndexed { index, text ->
                "P${index + 1}: $text"
            }.joinToString("\n")
        } else {
            batch.targetParagraphs.joinToString("\n") { index ->
                val mark = if (index in targetParagraphSet) "[TARGET]" else "[CONTEXT]"
                "$mark P${index + 1}: ${paragraphs.getOrNull(index).orEmpty()}"
            }
        }
        val relatedUnits = if (fullChapterMode) {
            batch.units
        } else {
            allUnits
                .asSequence()
                .filter { it.needsAi && it.touches(contextParagraphSet) }
                .sortedWith(compareBy<ReadAloudRoleUnit> { it.firstParagraphIndex }.thenBy { it.firstStart })
                .toList()
        }
        val unitSummary = relatedUnits.joinToString("\n") { unit ->
            "${unit.id}|${unit.roleType}|${unitParagraphLabel(unit)}|${unit.reason}|前=${unit.cueBefore.compactForPrompt(50)}|后=${unit.cueAfter.compactForPrompt(50)}|${unit.text.compactForPrompt(220)}"
        }.ifBlank { "无" }
        val targetUnits = batch.units.joinToString("\n") { unit ->
            "${unit.id}|${unit.roleType}|${unitParagraphLabel(unit)}|${unit.text.compactForPrompt(360)}"
        }
        val resolvedSummary = knownResolutions
            .sortedBy { it.unitId }
            .joinToString("\n") { resolution ->
                "${resolution.unitId}=>${resolution.roleType}/${resolution.characterName.ifBlank { "unknown" }}/${resolution.status}/${"%.2f".format(resolution.confidence)}"
            }
            .ifBlank { "无" }
        val retryInstruction = when (attempt) {
            0 -> "首轮：覆盖全部 targetUnitIds。证据不足返回 status=unknown，characterName 空。"
            else -> "补救：只处理未解决 unit；仍无明确证据就 unknown，不猜。"
        }
        val autoCreatePrompt = AppConfig.aiReadAloudAutoCreateCharacterPrompt
        return """
            任务：小说朗读分角色。客户端已切好 unit；只给 targetUnitIds 归因，不新增 unit，不改原文。
            规则：必须调用 $TOOL_CONFIRM_UNITS；units 只含 targetUnitIds 且逐个覆盖。不要标注未列入 targetUnitIds 的旁白，客户端会自动补齐旁白。roleType=narrator 只用于说明某个候选 unit 实际不是台词/心理活动。证据不足 status=unknown、characterName 空。引号和句末符号跟随同一句台词。强调/称号/书名引用不是发言时归旁白。优先用角色卡 name。不要把代词、称呼对象、动作、语气、副词当角色。情绪不明确留空。如果 units 中的 characterName 不在下方角色卡列表，且不是 unknown/旁白，必须在 newCharacters 同步返回该角色；只在当前原文有证据时新增，未知字段留空。
            角色(id|name|info)：
            $characters

            分角色附加提示：
            ${prompt.ifBlank { "无" }}

            自动建卡提示：
            ${autoCreatePrompt.ifBlank { "无" }}

            书：${book.name} / ${book.author}
            章：${textChapter.chapter.title}

            ${if (fullChapterMode) "整章原文（用于上下文缓存和归因，不可改写）" else "局部上下文（只发送当前请求附近段落，[TARGET] 是目标 unit 所在段落）"}：
            $contextText

            相关unit：
            $unitSummary

            已确认结果：
            $resolvedSummary

            $retryInstruction
            batchIndex=${batch.index}
            targetParagraphs=${batch.targetParagraphs.joinToString { "P${it + 1}" }}
            targetUnitIds=${batch.units.joinToString { it.id }}

            本轮目标 unit：
            $targetUnits
        """.trimIndent()
    }

    private suspend fun requestChunkedSegments(
        book: Book,
        textChapter: TextChapter,
        paragraphs: List<String>,
        contextParagraphs: Int,
        prompt: String,
        stage: String,
        onPreview: (List<AiReadAloudRolePreviewSegment>, Int, String) -> Unit
    ): RequestResult = coroutineScope {
        val semaphore = Semaphore(AppConfig.aiReadAloudRoleThreadCount)
        val results = paragraphs.indices
            .chunked(TARGET_GROUP_SIZE)
            .map { targetIndices ->
                async {
                    semaphore.withPermit {
                        val start = (targetIndices.first() - contextParagraphs).coerceAtLeast(0)
                        val end = (targetIndices.last() + contextParagraphs).coerceAtMost(paragraphs.lastIndex)
                        requestSegments(
                            book = book,
                            textChapter = textChapter,
                            paragraphs = paragraphs.subList(start, end + 1),
                            targetIndices = targetIndices,
                            contextTitle = "分线程上下文模式，当前任务只记录目标段落 ${targetIndices.first() + 1}-${targetIndices.last() + 1}",
                            prompt = prompt,
                            paragraphOffset = start,
                            totalParagraphCount = paragraphs.size,
                            stage = stage,
                            onPreview = onPreview
                        )
                    }
                }
            }
            .awaitAll()
        RequestResult(
            segments = results
                .flatMap { it.segments }
                .distinctBy { "${it.paragraphIndex}:${it.start}:${it.end}:${it.roleType}:${it.characterName}" }
                .sortedWith(compareBy<Segment> { it.paragraphIndex }.thenBy { it.start }.thenBy { it.end }),
            candidates = results
                .flatMap { it.candidates }
                .distinctBy { it.name },
            aiRequired = results.any { it.aiRequired },
            aiSatisfied = results.all { it.aiSatisfied }
        )
    }

    private suspend fun requestSegments(
        book: Book,
        textChapter: TextChapter,
        paragraphs: List<String>,
        targetIndices: List<Int>,
        contextTitle: String,
        prompt: String,
        paragraphOffset: Int = 0,
        totalParagraphCount: Int,
        stage: String,
        onPreview: (List<AiReadAloudRolePreviewSegment>, Int, String) -> Unit
    ): RequestResult {
        val preprocess = ReadAloudRolePreprocessor.process(paragraphs, paragraphOffset)
        val targetSet = targetIndices.toSet()
        val targetUnits = preprocess.units.filter { it.touches(targetSet) }
        val localSegments = segmentsFromUnits(targetUnits, targetSet)
        if (localSegments.isNotEmpty()) {
            onPreview(
                buildPreviewSegments(
                    book.characterBookKey(),
                    localSegments,
                    paragraphs,
                    AiReadAloudRoleState.SOURCE_RULE,
                    paragraphOffset
                ),
                0,
                AiReadAloudRoleState.SOURCE_RULE
            )
        }
        val uncertainUnits = targetUnits.filter { it.needsAi }
        if (uncertainUnits.isEmpty()) {
            return RequestResult(localSegments, aiRequired = false, aiSatisfied = true)
        }
        val collectedCandidates = mutableListOf<CharacterCandidate>()
        val collectedResolutions = mutableListOf<UnitResolution>()
        val requestedUnitIds = uncertainUnits.map { it.id }.toSet()
        val tool = AiResolvedTool(TOOL_CONFIRM_UNITS, confirmUnitsDefinition()) { args ->
            val resolutions = parseUnitResolutions(args, requestedUnitIds)
            val candidates = parseCandidates(args)
            collectedResolutions += resolutions
            collectedCandidates += candidates
            val confirmedSegments = segmentsFromUnits(applyUnitResolutions(targetUnits, collectedResolutions), targetSet)
            onPreview(
                buildPreviewSegments(
                    book.characterBookKey(),
                    confirmedSegments,
                    paragraphs,
                    AiReadAloudRoleState.SOURCE_AI_CONFIRM,
                    paragraphOffset
                ),
                collectedCandidates.distinctBy { it.name }.size,
                AiReadAloudRoleState.SOURCE_AI_CONFIRM
            )
            JSONObject().apply {
                put("ok", true)
                put("recorded", resolutions.size)
                put("newCharacters", candidates.size)
            }.toString()
        }
        val response = AiChatService.chatStream(
            messages = listOf(
                AiChatMessage(
                    role = AiChatMessage.Role.USER,
                    content = buildUnitPrompt(
                        book = book,
                        textChapter = textChapter,
                        paragraphs = paragraphs,
                        targetIndices = targetIndices,
                        contextTitle = contextTitle,
                        prompt = prompt,
                        paragraphOffset = paragraphOffset,
                        totalParagraphCount = totalParagraphCount,
                        units = targetUnits,
                        uncertainUnits = uncertainUnits
                    )
                )
            ),
            onPartial = {},
            includeStructuredBlocks = false,
            useAllTools = false,
            extraTools = listOf(tool),
            modelConfigOverride = AppConfig.aiReadAloudRoleModelConfig,
            fallbackModelConfigOverride = AppConfig.aiReadAloudRoleBackupModelConfig,
            firstResponseTimeoutMillis = AppConfig.aiReadAloudRoleFirstResponseTimeoutMillis
        )
        if (collectedResolutions.isEmpty()) {
            val fallback = parseUnitFallbackResult(response, requestedUnitIds)
            collectedResolutions += fallback.first
            collectedCandidates += fallback.second
        }
        val answeredUnitIds = collectedResolutions.map { it.unitId }.toSet()
        val resolvedSegments = segmentsFromUnits(applyUnitResolutions(targetUnits, collectedResolutions), targetSet)
        if (collectedResolutions.isNotEmpty()) {
            onPreview(
                buildPreviewSegments(
                    book.characterBookKey(),
                    resolvedSegments,
                    paragraphs,
                    AiReadAloudRoleState.SOURCE_AI_CONFIRM,
                    paragraphOffset
                ),
                collectedCandidates.distinctBy { it.name }.size,
                AiReadAloudRoleState.SOURCE_AI_CONFIRM
            )
        }
        return RequestResult(
            segments = resolvedSegments,
            candidates = collectedCandidates,
            aiRequired = true,
            aiSatisfied = requestedUnitIds.all { it in answeredUnitIds }
        )
    }

    private fun buildUnitPrompt(
        book: Book,
        textChapter: TextChapter,
        paragraphs: List<String>,
        targetIndices: List<Int>,
        contextTitle: String,
        prompt: String,
        paragraphOffset: Int,
        totalParagraphCount: Int,
        units: List<ReadAloudRoleUnit>,
        uncertainUnits: List<ReadAloudRoleUnit>
    ): String {
        val characters = appDb.bookCharacterDao.characters(book.characterBookKey())
            .joinToString("\n") {
                "- ${it.name}：${listOf(it.genderLabel(), it.identity, it.skills, it.attributes).filter { value -> value.isNotBlank() && value != "未知" }.joinToString("；")}"
            }
            .ifBlank { "暂无角色卡" }
        val indexed = paragraphs.mapIndexed { index, text ->
            val absolute = paragraphOffset + index
            val mark = if (absolute in targetIndices) "[TARGET]" else "[CONTEXT]"
            "$mark 段落${absolute + 1}: $text"
        }.joinToString("\n")
        val localSummary = units.joinToString("\n") { unit ->
            "- ${unit.id} | ${unit.kind}/${unit.roleType} | ${unitParagraphLabel(unit)} | speakerHint=${unit.speakerHint.ifBlank { "无" }} | confidence=${"%.2f".format(unit.confidence)} | text=${unit.text.compactForPrompt(220)}"
        }.ifBlank { "无" }
        val uncertainSummary = uncertainUnits.joinToString("\n") { unit ->
            "- ${unit.id} | reason=${unit.reason} | ${unitParagraphLabel(unit)} | text=${unit.text.compactForPrompt(360)}"
        }
        return """
            你是小说朗读分角色确认器。客户端已经用本地规则把章节切成稳定 unit，已经确定的 unit 不需要你重复标注；你只需要确认“不确定 unit”的朗读身份、说话人和情绪。

            必须遵守：
            1. 必须调用工具 $TOOL_CONFIRM_UNITS 记录结果。
            2. 只处理“不确定 unit 列表”里的 unitId，不要新造 unitId，不要改写原文。
            3. roleType 只能使用 narrator、character、thought、other。
            4. 引号、句末标点、省略号属于同一句台词时，应跟随台词角色，不要把符号单独标为旁白。
            5. ““卧龙”军师”这类强调、称号、书名、外号引用，不是直接发言时应保持 narrator。
            6. 跨段引号如果是同一句直接发言，应使用同一个说话人；无法判断具体角色时 roleType 可为 character，但 characterName 留空。
            7. 优先使用已有角色卡里的准确名称；稳定新角色或路人称谓可以写入 newCharacters，能明确判断性别时填写 gender=male/female，能判断年纪阶段时填写 ageStage=幼童/少年/青年/中年/老年，能从原文看出外貌服饰时填写 appearance；不能判断留空。
            8. 情绪明确时填写 emotionName 和 emotionTag，例如 高兴 / [高兴]；不明确时留空。
            9. 如果工具不可用，最终只输出 JSON：{"units":[...],"newCharacters":[...]}。

            书籍：${book.name}
            作者：${book.author}
            章节：${textChapter.chapter.title}
            模式：$contextTitle
            全章节段落数：$totalParagraphCount
            目标段落：${targetIndices.joinToString { (it + 1).toString() }}

            已有角色卡：
            $characters

            用户附加提示：
            ${prompt.ifBlank { "无" }}

            本地预处理结果：
            $localSummary

            不确定 unit 列表：
            $uncertainSummary

            段落上下文：
            $indexed
        """.trimIndent()
    }

    private fun unitParagraphLabel(unit: ReadAloudRoleUnit): String {
        return unit.ranges
            .map { "P${it.paragraphIndex + 1}" }
            .distinct()
            .joinToString("+")
    }

    private fun String.compactForPrompt(maxLength: Int): String {
        val value = replace("\n", "\\n").trim()
        return if (value.length <= maxLength) value else value.take(maxLength) + "..."
    }

    private fun parseUnitResolutions(
        args: JSONObject?,
        requestedUnitIds: Set<String>
    ): List<UnitResolution> {
        val array = args?.optJSONArray("units")
            ?: args?.optJSONArray("resolutions")
            ?: args?.optJSONArray("segments")
            ?: return emptyList()
        return parseUnitResolutionArray(array, requestedUnitIds)
    }

    private fun parseUnitFallbackResult(
        response: String,
        requestedUnitIds: Set<String>
    ): Pair<List<UnitResolution>, List<CharacterCandidate>> {
        val jsonText = response.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return emptyList<UnitResolution>() to emptyList()
        val array = root.optJSONArray("units")
            ?: root.optJSONArray("resolutions")
            ?: root.optJSONArray("segments")
        return (array?.let { parseUnitResolutionArray(it, requestedUnitIds) }.orEmpty()) to parseCandidates(root)
    }

    private fun parseUnitResolutionArray(
        array: JSONArray,
        requestedUnitIds: Set<String>
    ): List<UnitResolution> {
        val result = mutableListOf<UnitResolution>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val unitId = item.optString("unitId").trim()
            if (unitId !in requestedUnitIds) continue
            val roleType = item.optString("roleType").trim()
                .takeIf { it in setOf("narrator", "character", "thought", "other") }
                ?: "other"
            result += UnitResolution(
                unitId = unitId,
                roleType = roleType,
                characterName = item.optString("characterName").trim().take(80),
                characterId = item.optLong("characterId", 0L).coerceAtLeast(0L),
                emotionName = item.optString("emotionName").trim().take(40),
                emotionTag = item.optString("emotionTag").trim().take(40),
                confidence = item.optDouble("confidence", 0.72).coerceIn(0.0, 1.0),
                status = item.optString("status", "assigned").trim(),
                evidence = item.optString("evidence").trim().take(200)
            )
        }
        return result.distinctBy { it.unitId }
    }

    private fun applyUnitResolutions(
        units: List<ReadAloudRoleUnit>,
        resolutions: List<UnitResolution>
    ): List<ReadAloudRoleUnit> {
        if (resolutions.isEmpty()) return units
        val byId = resolutions.associateBy { it.unitId }
        return units.map { unit ->
            val resolution = byId[unit.id] ?: return@map unit
            val roleType = resolution.roleType.ifBlank { unit.roleType }
            val characterName = when {
                roleType == "narrator" -> "旁白"
                resolution.characterName.isNotBlank() -> resolution.characterName
                roleType == "character" || roleType == "thought" -> ""
                else -> unit.characterName
            }
            unit.copy(
                roleType = roleType,
                characterName = characterName,
                characterId = resolution.characterId.takeIf { it > 0L } ?: unit.characterId,
                emotionName = resolution.emotionName.ifBlank { unit.emotionName },
                emotionTag = resolution.emotionTag.ifBlank { unit.emotionTag },
                confidence = maxOf(unit.confidence, resolution.confidence),
                needsAi = false,
                reason = "ai_confirmed"
            )
        }
    }

    private fun segmentsFromUnits(
        units: List<ReadAloudRoleUnit>,
        paragraphFilter: Set<Int>? = null
    ): List<Segment> {
        return units.flatMap { unit ->
            unit.ranges
                .filter { range -> paragraphFilter == null || range.paragraphIndex in paragraphFilter }
                .mapNotNull { range ->
                if (range.start >= range.end) return@mapNotNull null
                Segment(
                    paragraphIndex = range.paragraphIndex,
                    start = range.start,
                    end = range.end,
                    roleType = unit.roleType.takeIf { it in setOf("narrator", "character", "thought", "other") } ?: "other",
                    characterName = unit.characterName.take(80),
                    characterId = unit.characterId.coerceAtLeast(0L),
                    emotionName = unit.emotionName.take(40),
                    emotionTag = unit.emotionTag.take(40),
                    confidence = unit.confidence.coerceIn(0.0, 1.0)
                )
            }
        }
    }

    private fun buildPrompt(
        book: Book,
        textChapter: TextChapter,
        paragraphs: List<String>,
        targetIndices: List<Int>,
        contextTitle: String,
        prompt: String,
        paragraphOffset: Int
    ): String {
        val characters = appDb.bookCharacterDao.characters(book.characterBookKey())
            .joinToString("\n") { "- ${it.name}：${listOf(it.genderLabel(), it.identity, it.skills, it.attributes).filter { value -> value.isNotBlank() && value != "未知" }.joinToString("；")}" }
            .ifBlank { "暂无角色卡" }
        val indexed = paragraphs.mapIndexed { index, text ->
            val absolute = paragraphOffset + index
            val mark = if (absolute in targetIndices) "[TARGET]" else "[CONTEXT]"
            "$mark 段落${absolute + 1}: $text"
        }.joinToString("\n")
        return """
            你是小说朗读分角色标注器。请为目标段落逐字逐句标注旁白、角色台词、心理活动或其他需要区分朗读身份的片段。

            默认规则：
            1. 必须调用工具 $TOOL_RECORD_SEGMENTS 记录结果。
            2. 只记录 [TARGET] 段落，不要记录 [CONTEXT] 段落。
            3. paragraphIndex 使用从 0 开始的绝对段落索引。
            4. 片段位置使用 Kotlin 字符串字符下标，左闭右开。
            5. 一个段落可以有多个片段，例如“我说‘你好’”应拆成旁白和角色台词。
            6. roleType 只能使用 narrator、character、thought、other。
            7. characterName 不确定时留空；已有角色请优先使用角色卡中的准确名称。
            8. 情绪明确时可填写 emotionName 和 emotionTag，例如 高兴 / [高兴]；不明确时留空。
            9. 如果发现明确新角色或稳定路人称谓，可在 newCharacters 中记录候选；不要把“我、你、他、众人、旁白”当成新角色。能明确判断性别时填写 gender=male/female，能判断年纪阶段时填写 ageStage=幼童/少年/青年/中年/老年，能从原文看出外貌服饰时填写 appearance；不能判断留空。
            10. 如果工具不可用，最终只输出 JSON：{"segments":[...],"newCharacters":[...]}。
            11. 引号内文本优先判断为台词；角色台词片段必须尽量包含紧贴台词的开闭引号、句末标点和省略号，不要把“”“。”等符号单独拆成 narrator。
            12. “张三道/问/笑道/冷声道”等说话提示要反推 speaker，不要把整段标成旁白。
            13. “张三：你好”这类冒号格式应把冒号后的内容标成张三台词。
            14. 第一人称叙述不要直接当作角色名；只有明确“我说/我问”且角色卡能对应时才填角色名。
            15. 不确定说话人时 roleType 仍可标 character，但 characterName 留空，不要改成 narrator。
            16. 不要返回只包含引号、逗号、句号、感叹号、问号、省略号的独立片段。

            书籍：${book.name}
            作者：${book.author}
            章节：${textChapter.chapter.title}
            模式：$contextTitle
            目标段落：${targetIndices.joinToString { (it + 1).toString() }}
            已有角色卡：
            $characters

            用户附加提示：
            ${prompt.ifBlank { "无" }}

            段落：
            $indexed
        """.trimIndent()
    }

    private fun parseSegments(
        args: JSONObject?,
        targetSet: Set<Int>,
        paragraphOffset: Int,
        paragraphs: List<String>
    ): List<Segment> {
        val array = args?.optJSONArray("segments") ?: return emptyList()
        return parseSegmentsArray(array, targetSet, paragraphOffset, paragraphs)
    }

    private fun parseFallbackResult(
        response: String,
        targetSet: Set<Int>,
        paragraphOffset: Int,
        paragraphs: List<String>
    ): RequestResult {
        val jsonText = response.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val root = runCatching {
            JSONObject(jsonText)
        }.getOrNull() ?: return RequestResult()
        val array = runCatching {
            val root = JSONObject(jsonText)
            root.optJSONArray("segments")
        }.getOrNull()
        return RequestResult(
            segments = array?.let { parseSegmentsArray(it, targetSet, paragraphOffset, paragraphs) }.orEmpty(),
            candidates = parseCandidates(root)
        )
    }

    private fun parseSegmentsArray(
        array: JSONArray,
        targetSet: Set<Int>,
        paragraphOffset: Int,
        paragraphs: List<String>
    ): List<Segment> {
        val result = mutableListOf<Segment>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val paragraphIndex = item.optInt("paragraphIndex", -1)
            if (paragraphIndex !in targetSet) continue
            val localIndex = paragraphIndex - paragraphOffset
            val text = paragraphs.getOrNull(localIndex) ?: continue
            val start = item.optInt("start", -1).coerceAtLeast(0)
            val end = item.optInt("end", -1).coerceAtMost(text.length)
            if (start >= end) continue
            val roleType = item.optString("roleType").trim()
                .takeIf { it in setOf("narrator", "character", "thought", "other") }
                ?: "other"
            val characterName = item.optString("characterName").trim().take(80)
            val confidence = if (item.has("confidence")) {
                item.optDouble("confidence", 0.0)
            } else if (characterName.isNotBlank() && roleType in setOf("character", "thought")) {
                0.76
            } else {
                0.5
            }
            result += Segment(
                paragraphIndex = paragraphIndex,
                start = start,
                end = end,
                roleType = roleType,
                characterName = characterName,
                characterId = item.optLong("characterId", 0L).coerceAtLeast(0L),
                emotionName = item.optString("emotionName").trim().take(40),
                emotionTag = item.optString("emotionTag").trim().take(40),
                confidence = confidence.coerceIn(0.0, 1.0)
            )
        }
        return normalizeSegmentBoundaries(result, paragraphs, paragraphOffset)
    }

    private fun parseCandidates(args: JSONObject?): List<CharacterCandidate> {
        val array = args?.optJSONArray("newCharacters")
            ?: args?.optJSONArray("newCharacterCandidates")
            ?: args?.optJSONArray("characterCandidates")
            ?: args?.optJSONArray("characters")
            ?: return emptyList()
        val result = mutableListOf<CharacterCandidate>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val name = item.optString("name")
                .ifBlank { item.optString("characterName") }
                .trim()
                .take(80)
            if (name.isBlank()) continue
            val identity = item.optString("identity").trim().take(200)
            val evidence = item.optString("evidence").trim().take(200)
            val appearance = item.optString("appearance")
                .ifBlank { item.optString("visual") }
                .ifBlank { item.optString("description") }
                .trim()
                .take(240)
            val gender = BookCharacter.normalizeGender(item.optString("gender").trim())
                .ifBlank { BookCharacter.inferGender("$name $identity $appearance $evidence") }
            val age = BookCharacterProfileMeta.sanitizeAge(
                item.optString("ageStage").ifBlank { item.optString("age") }.trim()
            )
            result += CharacterCandidate(
                name = name,
                identity = identity,
                gender = gender,
                age = age,
                appearance = appearance,
                roleLevel = item.optInt("roleLevel", -1).takeIf { it in BookCharacter.ROLE_NORMAL..BookCharacter.ROLE_MAIN } ?: BookCharacter.ROLE_NORMAL,
                roleLevelSuggested = item.optInt("roleLevel", -1) in BookCharacter.ROLE_NORMAL..BookCharacter.ROLE_MAIN,
                confidence = item.optDouble("confidence", 0.72).coerceIn(0.0, 1.0),
                evidence = evidence
            )
        }
        return result
    }

    private fun normalizeSegmentBoundaries(
        segments: List<Segment>,
        paragraphs: List<String>,
        paragraphOffset: Int
    ): List<Segment> {
        if (segments.isEmpty()) return emptyList()
        return segments
            .groupBy { it.paragraphIndex }
            .flatMap { (paragraphIndex, rawSegments) ->
                val text = paragraphs.getOrNull(paragraphIndex - paragraphOffset) ?: return@flatMap emptyList()
                normalizeParagraphSegments(text, rawSegments)
            }
            .sortedWith(compareBy<Segment> { it.paragraphIndex }.thenBy { it.start }.thenBy { it.end })
    }

    private fun normalizeParagraphSegments(text: String, rawSegments: List<Segment>): List<Segment> {
        if (text.isBlank()) return emptyList()
        val expanded = rawSegments
            .map { segment ->
                val start = segment.start.coerceIn(0, text.length)
                val end = segment.end.coerceIn(start, text.length)
                if (segment.roleType == "character" || segment.roleType == "thought") {
                    expandDialogueBoundary(text, segment.copy(start = start, end = end))
                } else {
                    segment.copy(start = start, end = end)
                }
            }
            .filter { it.start < it.end }
        val dialogueRanges = expanded
            .filter { it.roleType == "character" || it.roleType == "thought" }
            .sortedWith(compareBy<Segment> { it.start }.thenByDescending { it.end })
        val result = mutableListOf<Segment>()
        expanded.forEach { segment ->
            if (segment.roleType == "character" || segment.roleType == "thought") {
                if (!text.substring(segment.start, segment.end).isPunctuationOnly()) {
                    result += segment
                }
                return@forEach
            }
            subtractRanges(segment.start, segment.end, dialogueRanges).forEach { (start, end) ->
                val part = text.substring(start, end)
                if (!part.isPunctuationOnly()) {
                    result += segment.copy(start = start, end = end)
                }
            }
        }
        return result
            .distinctBy { "${it.paragraphIndex}:${it.start}:${it.end}:${it.roleType}:${it.characterName}" }
            .sortedWith(compareBy<Segment> { it.start }.thenBy { it.end })
    }

    private fun expandDialogueBoundary(text: String, segment: Segment): Segment {
        var start = segment.start
        var end = segment.end
        while (start > 0 && text[start - 1] in openingQuoteChars) {
            start--
        }
        while (end < text.length && text[end] in closingDialogueChars) {
            end++
        }
        return segment.copy(start = start, end = end)
    }

    private fun subtractRanges(
        start: Int,
        end: Int,
        blockers: List<Segment>
    ): List<Pair<Int, Int>> {
        if (start >= end) return emptyList()
        val result = mutableListOf<Pair<Int, Int>>()
        var cursor = start
        blockers.forEach { blocker ->
            if (blocker.end <= cursor || blocker.start >= end) return@forEach
            if (blocker.start > cursor) {
                result += cursor to blocker.start.coerceAtMost(end)
            }
            cursor = cursor.coerceAtLeast(blocker.end.coerceAtMost(end))
        }
        if (cursor < end) {
            result += cursor to end
        }
        return result.filter { it.first < it.second }
    }

    private fun String.isPunctuationOnly(): Boolean {
        val value = trim()
        return value.isNotEmpty() && value.all { it in punctuationOnlyChars }
    }

    private fun prepareDetectedCharacters(
        characterBookKey: String,
        segments: List<Segment>,
        candidates: List<CharacterCandidate>,
        paragraphs: List<String> = emptyList()
    ): () -> PersistedCharacters {
        val enabled = AppConfig.aiReadAloudAutoCreateCharacters
        val castingLease = if (enabled) captureCastingLease(characterBookKey) else null
        val expectedRoles = if (castingLease != null) appDb.bookCharacterDao.characters(characterBookKey) else null
        return {
            if (enabled && AppConfig.aiReadAloudAutoCreateCharacters) {
                persistDetectedCharactersInTransaction(characterBookKey, segments, candidates, paragraphs,
                    castingLease, expectedRoles)
            } else {
                PersistedCharacters(resolveSegmentCharacters(segments, appDb.bookCharacterDao.characters(characterBookKey)), emptyList())
            }
        }
    }

    private fun persistDetectedCharactersInTransaction(
        characterBookKey: String,
        segments: List<Segment>,
        candidates: List<CharacterCandidate>,
        paragraphs: List<String>,
        castingLease: CastingLease?,
        expectedRoles: List<BookCharacter>?
    ): PersistedCharacters {
        val existing = appDb.bookCharacterDao.characters(characterBookKey)
        val detected = projectDetectedFacts(characterBookKey, segments, candidates, paragraphs,
            existing, System.currentTimeMillis())
        // A concurrent role/occupancy edit does not erase recognition facts.
        // It simply revokes the optional cast from this preparation.
        return commitDetectedCasting(characterBookKey, detected,
            castingLease.takeIf { expectedRoles == existing }, null) { cast ->
            persistProjectedCharacters(appDb, existing, cast.rows, segments)
                .copy(pendingVoiceMessage = cast.pendingVoiceMessage)
        }
    }

    /** Only immutable local evidence previously authorized by this exact book's
     * casting page; neither capture nor validation opens another provider. */
    internal class CastingLease(
        val pool: BookRoleCastingPlan.AuthorizedPool,
        private val metadata: List<KnowledgeRecord>
    ) {
        val hints = BookRoleCastingPlan.importedHints(pool.bookKey, metadata)
        fun current(): Boolean = try {
            pool.requireCurrent()
            metadata == BookRoleCastingPlan.readRoleMetadata(pool.bookKey)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    private fun captureCastingLease(bookKey: String): CastingLease? = try {
        val pool = BookRoleCastingPlan.authorizedPool(bookKey)
        CastingLease(pool, BookRoleCastingPlan.readRoleMetadata(bookKey).map { it.copy() })
            .takeIf { it.current() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    internal data class CastProjection(val rows: List<BookCharacter>, val pendingVoiceMessage: String)

    internal data class DetectedProjection(
        val facts: List<BookCharacter>,
        val targetKeys: Set<String>,
        val detectedAt: Long
    ) {
        fun factsOnly(): CastProjection = CastProjection(facts, if (targetKeys.isEmpty()) "" else
            "${targetKeys.size} 个角色待配音（无有效的本书已核验音色目录或角色资料已变化，请在角色管理刷新音色）")
    }

    private fun withPendingVoiceMessage(message: String, pending: String): String =
        if (pending.isBlank()) message else "$message；$pending"

    // Only report facts; do not acquire a catalogue, mutate a role or
    // reinterpret the user's manual-default blank as pending auto casting.
    private fun cachedPendingVoiceMessage(bookKey: String, segments: List<Segment>): String {
        if (!AppConfig.aiReadAloudAutoCreateCharacters) return ""
        val roles = appDb.bookCharacterDao.characters(bookKey)
        val byId = roles.associateBy { it.id }
        val byName = charactersByNormalizedName(roles)
        val pending = segments.asSequence()
            .filter { it.roleType == "character" || it.roleType == "thought" }
            .mapNotNull { if (it.characterId > 0L) byId[it.characterId] else byName[characterNameKey(it.characterName)] }
            .filter(BookCharacter::mayAutoAssignVoice)
            .map(BookRoleCastingPlan::roleKey).distinct().count()
        return if (pending == 0) "" else "$pending 个角色待配音（角色识别已保留，可在本书角色管理查看）"
    }

    private fun castWithLease(bookKey: String, detected: DetectedProjection, lease: CastingLease?): CastProjection {
        if (detected.targetKeys.isEmpty()) return detected.factsOnly()
        if (lease == null || lease.pool.bookKey != bookKey || !lease.current()) return detected.factsOnly()
        return try {
            val projected = projectDetectedCasting(bookKey, detected, lease.pool.entries, lease.hints)
            if (lease.current()) projected else detected.factsOnly()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // An invalid optional catalog/plan must not re-run a paid recognition.
            detected.factsOnly()
        }
    }

    // Only called in the existing Room transaction. Acquire the same exact
    // process-local pool publication lock as the explicit casting writer;
    // never catch a real persistence failure after the write was entered.
    private fun <T> commitDetectedCasting(
        bookKey: String, detected: DetectedProjection, lease: CastingLease?,
        planned: CastProjection?, write: (CastProjection) -> T
    ): T {
        if (detected.targetKeys.isEmpty() || lease == null || lease.pool.bookKey != bookKey)
            return write(detected.factsOnly())
        var entered = false
        return try {
            lease.pool.whileCurrent {
                val cast = if (lease.current()) planned ?: castWithLease(bookKey, detected, lease)
                    else detected.factsOnly()
                entered = true
                write(cast)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (entered) throw failure
            write(detected.factsOnly())
        }
    }

    // Shared pure fill-only solver; every other role is locked but reserves
    // its configured physical voice. No writes or provider calls here.
    internal fun projectDetectedCasting(
        bookKey: String, detected: DetectedProjection,
        catalog: List<KnowledgeVoiceCatalog.Entry>, hints: Map<String, KnowledgeVoiceHint?>
    ): CastProjection {
        val assignments = BookRoleCastingPlan.fill(bookKey, detected.facts, detected.targetKeys,
            catalog, hints, allowDrafts = true).assignments
            .associateBy { BookRoleCastingPlan.roleKey(it.row) }
        val rows = detected.facts.map { role ->
            val assigned = assignments[BookRoleCastingPlan.roleKey(role)] ?: return@map role
            check(assigned.row == role && role.mayAutoAssignVoice())
            role.copy(speechRouteJson = assigned.route.toJson(), lastDetectedAt = detected.detectedAt,
                updatedAt = detected.detectedAt)
        }
        val pending = detected.targetKeys.size - assignments.size
        return CastProjection(rows, if (pending == 0) "" else
            "$pending 个角色待配音（已核验音色不足或不匹配，未自动复用或改动已有配音）")
    }

    internal fun projectDetectedFacts(
        characterBookKey: String, segments: List<Segment>, candidates: List<CharacterCandidate>,
        paragraphs: List<String>, existing: List<BookCharacter>, now: Long
    ): DetectedProjection {
        val byName = existing.associateBy { it.name }.toMutableMap()
        val targetNames = linkedSetOf<String>()
        val segmentEvidenceByName = segmentEvidenceByName(segments, paragraphs)
        val candidateMap = buildAutoCreateCandidateMap(
            candidates = candidates,
            segments = segments,
            paragraphs = paragraphs,
            existingNames = byName.keys
        )
        candidateMap.values
            .sortedByDescending { it.confidence }
            .take(20)
            .forEach { candidate ->
                targetNames += candidate.name
                val old = byName[candidate.name]
                if (old == null) {
                    val profile = BookCharacter(
                        bookUrl = characterBookKey,
                        name = candidate.name,
                        identity = candidate.identity,
                        gender = candidate.gender,
                        attributes = BookCharacterProfileMeta.mergeAgeIntoAttributes(candidate.age, ""),
                        appearance = candidate.appearance,
                        biography = candidate.evidence.ifBlank { segmentEvidenceByName[candidate.name].orEmpty() },
                        roleLevel = candidate.roleLevel,
                        roleLevelSource = if (candidate.roleLevelSuggested) BookCharacter.ROLE_LEVEL_SOURCE_AI else BookCharacter.ROLE_LEVEL_SOURCE_UNKNOWN,
                        sortOrder = (byName.values.maxOfOrNull { it.sortOrder } ?: -1) + 1,
                        autoCreated = true,
                        source = "ai_read_aloud",
                        lastDetectedAt = now,
                        createdAt = now,
                        updatedAt = now
                    )
                    byName[profile.name] = profile
                } else {
                    // Recognition and casting are independent. Save new profile facts even if
                    // no verified voice exists, and never replace an existing route here.
                    val profile = old.copy(
                        gender = if (BookCharacter.normalizeGender(old.gender).isBlank()) {
                            BookCharacter.normalizeGender(candidate.gender).ifBlank { old.gender }
                        } else old.gender,
                        identity = old.identity.ifBlank { candidate.identity },
                        appearance = old.appearance.ifBlank { candidate.appearance },
                        attributes = if (BookCharacterProfileMeta.ageOf(old).isBlank()) {
                            BookCharacterProfileMeta.mergeAgeIntoAttributes(candidate.age, old.attributes)
                        } else {
                            old.attributes
                        }
                    )
                    if (profile != old) {
                        val dated = profile.copy(lastDetectedAt = now, updatedAt = now)
                        byName[dated.name] = dated
                    }
                }
            }
        segments.asSequence()
            .filter { it.roleType == "character" || it.roleType == "thought" }
            .mapNotNull { byName[it.characterName] }
            .filter(BookCharacter::mayAutoAssignVoice)
            .forEach { targetNames += it.name }
        val targets = targetNames.mapNotNull(byName::get).filter(BookCharacter::mayAutoAssignVoice)
            .map(BookRoleCastingPlan::roleKey).toSet()
        return DetectedProjection(byName.values.toList(), targets, now)
    }

    internal fun persistProjectedCharacters(
        db: io.legado.app.data.AppDatabase, existing: List<BookCharacter>, projected: List<BookCharacter>, segments: List<Segment>
    ): PersistedCharacters {
        val byId = existing.associateBy { it.id }
        val createdIds = mutableListOf<Long>()
        var changed = false
        val stored = projected.map { role ->
            if (role.id == 0L) {
                // Assign ID and immutable identity only at a verified current-chapter commit.
                val draft = role.copy()
                val id = db.bookCharacterDao.insertCharacter(draft)
                createdIds += id
                changed = true
                draft.copy(id = id)
            } else {
                if (role != byId[role.id]) {
                    db.bookCharacterDao.updateCharacter(role)
                    changed = true
                }
                role
            }
        }
        return PersistedCharacters(resolveSegmentCharacters(segments, stored), createdIds, changed)
    }

    internal fun allowsGlobalRoleEffects(stage: String): Boolean =
        stage == AiReadAloudRoleState.STAGE_CURRENT

    private fun notifyCommittedCharacters(characterBookKey: String, sourceBookUrl: String, stage: String,
                                          result: PersistedCharacters, avatarOwner: (() -> Boolean)? = null) {
        // Next chapter work must never rebuild/stop the currently playing audio queue or generate avatars.
        if (!allowsGlobalRoleEffects(stage)) return
        if (result.changed) ReadAloudConfigChangeNotifier.notifySpeech()
        queueAutoCharacterAvatars(characterBookKey, sourceBookUrl, result.second, avatarOwner)
    }

    private fun buildAutoCreateCandidateMap(
        candidates: List<CharacterCandidate>,
        segments: List<Segment>,
        paragraphs: List<String>,
        existingNames: Set<String>
    ): MutableMap<String, CharacterCandidate> {
        val evidenceByName = segmentEvidenceByName(segments, paragraphs)
        val result = linkedMapOf<String, CharacterCandidate>()
        candidates
            .filter { candidate ->
                candidate.confidence >= MIN_AUTO_CREATE_CHARACTER_CONFIDENCE &&
                        isCreatableCharacterName(candidate.name)
            }
            .forEach { candidate ->
                val evidence = candidate.evidence.ifBlank { evidenceByName[candidate.name].orEmpty() }
                if (candidate.name in existingNames || evidence.isNotBlank()) {
                    result[candidate.name] = candidate.copy(evidence = evidence)
                }
            }
        segments.asSequence()
            .filter { it.roleType == "character" || it.roleType == "thought" }
            .filter { it.characterId <= 0L }
            .filter { it.confidence >= MIN_AUTO_CREATE_CHARACTER_CONFIDENCE }
            .filter { isCreatableCharacterName(it.characterName) }
            .filterNot { it.characterName in existingNames || it.characterName in result }
            .groupBy { it.characterName }
            .forEach { (name, roleSegments) ->
                val best = roleSegments.maxByOrNull { it.confidence } ?: return@forEach
                val evidence = evidenceByName[name].orEmpty()
                if (evidence.isBlank()) return@forEach
                result[name] = CharacterCandidate(
                    name = name,
                    identity = "",
                    gender = BookCharacter.inferGender("$name $evidence"),
                    age = "",
                    appearance = "",
                    roleLevel = BookCharacter.ROLE_NORMAL,
                    confidence = best.confidence.coerceAtLeast(MIN_AUTO_CREATE_CHARACTER_CONFIDENCE),
                    evidence = evidence
                )
            }
        return result
    }

    private fun segmentEvidenceByName(
        segments: List<Segment>,
        paragraphs: List<String>
    ): Map<String, String> {
        if (paragraphs.isEmpty()) return emptyMap()
        val result = linkedMapOf<String, String>()
        segments
            .filter { it.roleType == "character" || it.roleType == "thought" }
            .filter { it.characterName.isNotBlank() }
            .sortedWith(compareBy<Segment> { it.paragraphIndex }.thenBy { it.start })
            .forEach { segment ->
                if (segment.characterName in result) return@forEach
                val paragraph = paragraphs.getOrNull(segment.paragraphIndex) ?: return@forEach
                val start = segment.start.coerceIn(0, paragraph.length)
                val end = segment.end.coerceIn(start, paragraph.length)
                val evidence = paragraph.substring(start, end).trim().take(200)
                if (evidence.isNotBlank()) {
                    result[segment.characterName] = evidence
                }
            }
        return result
    }

    private fun repairCachedCharactersIfNeeded(
        cache: AiReadAloudRoleCache,
        expectedTarget: AiReadAloudRoleCache?,
        targetKey: String,
        characterBookKey: String,
        sourceBookUrl: String,
        paragraphs: List<String>,
        mode: String,
        stage: String,
        stillAllowed: () -> Boolean,
        avatarOwner: (() -> Boolean)? = null
    ): CacheRepairResult? {
        val segments = segmentsFromJson(cache.segmentsJson)
        if (segments.isEmpty()) return CacheRepairResult(segments)
        val expected = linkedMapOf<String, AiReadAloudRoleCache?>(cache.cacheKey to cache).apply { put(targetKey, expectedTarget) }
        val versions = snapshotManualVersions(expected.keys)
        val persist = prepareDetectedCharacters(characterBookKey, segments, emptyList(), paragraphs)
        val repaired = RoleCacheAtomicCommit.mutate(appDb, expected, {
            stillAllowed() && manualVersionsMatch(versions)
        }) {
            val result = persist()
            if (targetKey != cache.cacheKey || cache.status != AiReadAloudRoleCache.STATUS_SUCCESS ||
                result.first != segments || result.second.isNotEmpty() || result.changed) {
                val repairedRow=cache.copy(
                    cacheKey = targetKey, bookUrl = characterBookKey, mode = mode,
                    paragraphCount = paragraphs.size, status = AiReadAloudRoleCache.STATUS_SUCCESS,
                    retryCount = 0, lastError = "",
                    segmentsJson = replaceSegmentsInCacheJson(cache.segmentsJson, result.first),
                    createdCharacterIdsJson = mergeCreatedCharacterIds(cache.createdCharacterIdsJson, result.second),
                    characterHash = characterHash(characterBookKey), voiceHash = voiceHash(characterBookKey),
                    updatedAt = System.currentTimeMillis()
                )
                appDb.aiReadAloudRoleCacheDao.upsert(repairedRow)
                supersedeQueuedRow(appDb,repairedRow)
            }
            result
        } ?: return null
        if (stillAllowed() && manualVersionsMatch(versions)) notifyCommittedCharacters(
            characterBookKey, sourceBookUrl, stage, repaired, avatarOwner)
        return CacheRepairResult(repaired.first, repaired.second, repaired.pendingVoiceMessage)
    }

    private fun replaceSegmentsInCacheJson(
        oldJson: String,
        segments: List<Segment>
    ): String {
        val text = oldJson.trim()
        return if (text.startsWith("{")) {
            runCatching {
                JSONObject(text).apply {
                    put("segments", segments.toJsonArray())
                }.toString()
            }.getOrElse {
                segments.toJsonArray().toString()
            }
        } else {
            segments.toJsonArray().toString()
        }
    }

    private fun mergeCreatedCharacterIds(
        oldJson: String,
        newIds: List<Long>
    ): String {
        if (newIds.isEmpty()) return oldJson
        val ids = linkedSetOf<Long>()
        runCatching { JSONArray(oldJson) }.getOrNull()?.let { array ->
            for (index in 0 until array.length()) {
                array.optLong(index, 0L).takeIf { it > 0L }?.let(ids::add)
            }
        }
        ids += newIds.filter { it > 0L }
        return JSONArray(ids.toList()).toString()
    }

    /** Existing explicit avatar behavior is unchanged. Read-aloud owned
     * work cannot use the independent image endpoint in AUTO/LOCAL_ONLY;
     * its transport has no offline permit, so only a live NORMAL owner
     * may enqueue/dispatch. Already-sent remote bytes cannot be recalled. */
    private fun backgroundAvatarOwner(book: Book, chapter: TextChapter,
                                      guardedAuto: Boolean, requestGuard: (() -> Unit)? = null): () -> Boolean {
        val bookUrl = book.bookUrl
        return {
            !guardedAuto && AppConfig.readAloudOfflineMode == ReadAloudOfflinePolicy.Mode.NORMAL &&
                ReadBook.book?.bookUrl == bookUrl && ReadBook.curTextChapter === chapter &&
                try { requestGuard?.invoke(); true } catch (_: CancellationException) { false }
        }
    }

    private fun queueAutoCharacterAvatars(
        characterBookKey: String,
        sourceBookUrl: String,
        characterIds: List<Long>,
        avatarOwner: (() -> Boolean)? = null
    ) {
        if (avatarOwner?.invoke() == false || !AppConfig.aiReadAloudAutoCreateAvatar) return
        if (AiImageService.currentProviderOrNull() == null) return
        val ids = characterIds.distinct().take(6)
        if (ids.isEmpty()) return
        avatarScope.launch {
            ids.forEach { characterId ->
                runCatching {
                    if (avatarOwner?.invoke() == false || !AppConfig.aiReadAloudAutoCreateAvatar ||
                        AiImageService.currentProviderOrNull() == null) {
                        return@forEach
                    }
                    val character = appDb.bookCharacterDao.getCharacter(characterId)
                        ?.takeIf { it.bookUrl == characterBookKey && it.avatar.isBlank() }
                        ?: return@forEach
                    val book = appDb.bookDao.getBook(sourceBookUrl)
                    if (avatarOwner?.invoke() == false) return@forEach
                    val image = AiImageService.generateAndStore(
                        prompt = buildAutoCharacterAvatarPrompt(character),
                        metadata = AiImageGalleryManager.ImageMetadata(
                            bookName = book?.name.orEmpty(),
                            bookAuthor = book?.author.orEmpty(),
                            characterId = character.id,
                            characterName = character.displayName(),
                            sourceType = AiImageGalleryManager.SOURCE_TYPE_CHARACTER_AVATAR,
                            sourceText = "auto_created_character"
                        )
                    )
                    AiImageGalleryManager.setFavorite(image.id, true, null)
                    val latest = appDb.bookCharacterDao.getCharacter(characterId)
                        ?.takeIf { it.bookUrl == characterBookKey && it.avatar.isBlank() }
                        ?: return@forEach
                    appDb.bookCharacterDao.updateCharacter(
                        latest.copy(
                            avatar = image.localPath,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                }.onFailure {
                    AppLog.put("自动生成角色头像失败\n${it.localizedMessage}", it, false)
                }
            }
        }
    }

    private fun buildAutoCharacterAvatarPrompt(character: BookCharacter): String {
        return buildList {
            add("小说角色头像，单人头像，清晰，适合角色卡，不要文字。")
            add("优先表现可见形象、服饰、气质和年龄感；不要把角色名或证据文字画进图片。")
            add("角色名：${character.displayName()}")
            character.genderLabel().takeIf { it != "未知" }?.let { add("性别：$it") }
            BookCharacterProfileMeta.ageOf(character).takeIf { it.isNotBlank() }?.let { add("年纪：$it") }
            character.identity.takeIf { it.isNotBlank() }?.let { add("身份：$it") }
            character.appearance.takeIf { it.isNotBlank() }?.let { add("形象：$it") }
            character.personality.takeIf { it.isNotBlank() }?.let { add("性格：$it") }
            character.biography.takeIf { it.isNotBlank() }?.let { add("章节证据：$it") }
        }.joinToString("\n")
    }

    private fun resolveSegmentCharacters(
        segments: List<Segment>,
        characters: List<BookCharacter>
    ): List<Segment> {
        val byName = charactersByNormalizedName(characters)
        return segments.map { segment ->
            if (segment.characterId > 0 || segment.characterName.isBlank()) {
                segment
            } else if (!isCreatableCharacterName(segment.characterName) && segment.characterName != "旁白") {
                segment.copy(characterName = "", characterId = 0L)
            } else {
                segment.copy(characterId = byName[characterNameKey(segment.characterName)]?.id ?: 0L)
            }
        }
    }

    private fun charactersByNormalizedName(characters: List<BookCharacter>): Map<String, BookCharacter> {
        val result = linkedMapOf<String, BookCharacter>()
        characters.forEach { character ->
            listOf(character.name, character.displayName())
                .map(::characterNameKey)
                .filter { it.isNotBlank() }
                .forEach { key -> result.putIfAbsent(key, character) }
        }
        return result
    }

    private fun characterNameKey(value: String): String {
        return value.trim()
            .replace(Regex("\\s+"), "")
            .trim('《', '》', '“', '”', '"', '\'', '：', ':')
            .lowercase()
    }

    private fun isCreatableCharacterName(name: String): Boolean {
        val value = name.trim()
        if (value.length !in 2..40) return false
        if (value.any { it == '\n' || it == '\r' || it == '\t' }) return false
        if (value.any { it in "，。！？；,.!?;、（）()《》<>[]【】\"“”‘’：" }) return false
        if (invalidCharacterNameKeywordRegex.containsMatchIn(value)) return false
        return value !in setOf("旁白", "作者", "读者", "我", "你", "他", "她", "它", "我们", "你们", "他们", "她们", "众人", "有人")
    }

    private fun characterHash(bookUrl: String): String {
        return MD5Utils.md5Encode(
            appDb.bookCharacterDao.characters(bookUrl)
                .joinToString("|") { "${it.id}:${it.name}:${it.gender}:${BookCharacterProfileMeta.ageOf(it)}:${it.updatedAt}:${it.speechRouteJson}:${it.voiceBindingPolicy}:${it.roleLevelSource}" }
        )
    }

    private fun voiceHash(bookUrl: String): String {
        val characters = appDb.bookCharacterDao.characters(bookUrl)
            .joinToString("|") { "${it.id}:${it.speechRouteJson}:${it.voiceBindingPolicy}" }
        val engines = appDb.httpTTSDao.all
            .joinToString("|") { "${it.id}:${it.speakersJson}:${it.emotionsJson}" }
        val speakerGroups = appDb.readAloudSpeakerGroupDao.groups()
            .joinToString("|") { "${it.id}:${it.name}:${it.enabled}:${it.updatedAt}" }
        val speakerItems = appDb.readAloudSpeakerGroupDao.items()
            .joinToString("|") {
                "${it.groupId}:${it.engineType}:${it.engineValue}:${it.speakerName}:${it.toneID}:${it.updatedAt}"
            }
        val pluginVersion = io.legado.app.help.readaloud.plugin.TtsPluginManager.catalogVersion.value
        val pluginEngines = io.legado.app.help.readaloud.plugin.TtsVoicePackRepository.safeAllEngines()
            .joinToString("|") { "${it.engineCode}:${it.updatedAt}" }
        return MD5Utils.md5Encode("$characters\n$engines\n$speakerGroups\n$speakerItems\n$pluginVersion\n$pluginEngines")
    }

    private fun confirmUnitsDefinition(): JSONObject {
        return JSONObject().apply {
            put("type", "function")
            put("function", JSONObject().apply {
                put("name", TOOL_CONFIRM_UNITS)
                put(
                    "description",
                    "批量确认朗读unit的角色、说话人和情绪。如果 units 里填写了不在已知角色卡列表中的 characterName，必须在 newCharacters 中同步返回该角色。"
                )
                put("parameters", JSONObject().apply {
                    put("type", "object")
                    put("properties", JSONObject().apply {
                        put("units", JSONObject().apply {
                            put("type", "array")
                            put("items", JSONObject().apply {
                                put("type", "object")
                                put("properties", JSONObject().apply {
                                    put("unitId", stringProp("prompt unit id"))
                                    put("roleType", stringProp("narrator/character/thought/other"))
                                    put("characterName", stringProp("known character card name, new character name that is also listed in newCharacters, or blank if unknown"))
                                    put("characterId", intProp("known id or 0"))
                                    put("emotionName", stringProp("optional"))
                                    put("emotionTag", stringProp("optional"))
                                    put("confidence", numberProp("0..1"))
                                    put("status", stringProp("assigned/unknown"))
                                    put("evidence", stringProp("short evidence"))
                                })
                                put("required", JSONArray().put("unitId").put("roleType").put("status"))
                                put("additionalProperties", false)
                            })
                        })
                        put("newCharacters", JSONObject().apply {
                            put("type", "array")
                            put("description", "Required for every assigned characterName that is not already in the injected character card list.")
                            put("items", JSONObject().apply {
                                put("type", "object")
                                put("properties", JSONObject().apply {
                                    put("name", stringProp("new character name"))
                                    put("identity", stringProp("short identity"))
                                    put("gender", stringProp("male/female, blank if unknown"))
                                    put("ageStage", stringProp("life stage such as 少年/青年/中年/老年, blank if unknown"))
                                    put("appearance", stringProp("short visual appearance useful for avatar generation, blank if unknown"))
                                    put("roleLevel", intProp("0 normal, 1 important, 2 main"))
                                    put("confidence", numberProp("0..1"))
                                    put("evidence", stringProp("current chapter evidence"))
                                })
                                put("required", JSONArray().put("name"))
                                put("additionalProperties", false)
                            })
                        })
                    })
                    put("required", JSONArray().put("units"))
                    put("additionalProperties", false)
                })
            })
        }
    }

    private fun recordSegmentsDefinition(): JSONObject {
        return JSONObject().apply {
            put("type", "function")
            put("function", JSONObject().apply {
                put("name", TOOL_RECORD_SEGMENTS)
                put("description", "记录朗读分角色片段标注。")
                put("parameters", JSONObject().apply {
                    put("type", "object")
                    put("properties", JSONObject().apply {
                        put("segments", JSONObject().apply {
                            put("type", "array")
                            put("items", JSONObject().apply {
                                put("type", "object")
                                put("properties", JSONObject().apply {
                                    put("paragraphIndex", intProp("0-based absolute paragraph index."))
                                    put("start", intProp("Inclusive start offset in the paragraph."))
                                    put("end", intProp("Exclusive end offset in the paragraph."))
                                    put("roleType", stringProp("narrator, character, thought, or other."))
                                    put("characterName", stringProp("Character name, blank if unknown."))
                                    put("characterId", intProp("Known character id if available, otherwise 0."))
                                    put("emotionName", stringProp("Optional emotion name, blank if unknown."))
                                    put("emotionTag", stringProp("Optional emotion tag, e.g. [高兴]."))
                                    put("confidence", numberProp("Confidence from 0 to 1."))
                                })
                                put("required", JSONArray().put("paragraphIndex").put("start").put("end").put("roleType"))
                                put("additionalProperties", false)
                            })
                        })
                        put("newCharacters", JSONObject().apply {
                            put("type", "array")
                            put("items", JSONObject().apply {
                                put("type", "object")
                                put("properties", JSONObject().apply {
                                    put("name", stringProp("New character name."))
                                    put("identity", stringProp("Short identity or role hint."))
                                    put("gender", stringProp("male/female, blank if unknown."))
                                    put("ageStage", stringProp("Life stage such as 少年/青年/中年/老年, blank if unknown."))
                                    put("appearance", stringProp("Short visual appearance useful for avatar generation, blank if unknown."))
                                    put("roleLevel", intProp("0 normal, 1 important, 2 main."))
                                    put("confidence", numberProp("Confidence from 0 to 1."))
                                    put("evidence", stringProp("Short evidence from current chapter."))
                                })
                                put("required", JSONArray().put("name"))
                                put("additionalProperties", false)
                            })
                        })
                    })
                    put("required", JSONArray().put("segments"))
                    put("additionalProperties", false)
                })
            })
        }
    }

    private fun List<Segment>.toJsonArray(): JSONArray {
        return JSONArray().also { array ->
            forEach { segment ->
                array.put(JSONObject().apply {
                    put("paragraphIndex", segment.paragraphIndex)
                    put("start", segment.start)
                    put("end", segment.end)
                    put("roleType", segment.roleType)
                    put("characterName", segment.characterName)
                    put("characterId", segment.characterId)
                    put("emotionName", segment.emotionName)
                    put("emotionTag", segment.emotionTag)
                    put("confidence", segment.confidence)
                })
            }
        }
    }

    private fun List<Segment>.toCacheJson(
        preprocessVersion: String,
        contentHash: String,
        usageSnapshot: RoleUsageSnapshot = RoleUsageSnapshot()
    ): String {
        return JSONObject().apply {
            put("schemaVersion", 4)
            put("preprocessVersion", preprocessVersion)
            put("contentHash", contentHash)
            put("usage", JSONObject().apply {
                put("elapsedMillis", usageSnapshot.elapsedMillis)
                put("requestCount", usageSnapshot.requestCount)
                put("inputTokens", usageSnapshot.usage.inputTokens)
                put("cachedInputTokens", usageSnapshot.usage.cachedInputTokens)
                put("outputTokens", usageSnapshot.usage.outputTokens)
                put("totalTokens", usageSnapshot.usage.totalTokens)
            })
            put("segments", toJsonArray())
        }.toString()
    }

    private fun stringProp(description: String) = JSONObject().apply {
        put("type", "string")
        put("description", description)
    }

    private fun intProp(description: String) = JSONObject().apply {
        put("type", "integer")
        put("description", description)
    }

    private fun numberProp(description: String) = JSONObject().apply {
        put("type", "number")
        put("description", description)
    }

    private val openingQuoteChars = setOf('“', '‘', '"', '\'', '「', '『', '（', '(', '【', '[', '《')
    private val closingDialogueChars = setOf(
        '”', '’', '"', '\'', '」', '』',
        '，', ',', '。', '.', '！', '!', '？', '?',
        '；', ';', '：', ':', '、', '…'
    )
    private val punctuationOnlyChars = openingQuoteChars + closingDialogueChars + setOf(
        '）', ')', '】', ']', '》', '—', '-', ' '
    )
}
