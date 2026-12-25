package io.legado.app.help.ai

import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.dao.AiMemoryDao
import io.legado.app.data.entities.AiMemoryFragment
import io.legado.app.data.entities.AiMemoryItem
import io.legado.app.ui.main.ai.AiChatMessage
import io.legado.app.utils.MD5Utils
import org.json.JSONObject
import kotlinx.coroutines.CancellationException

data class AiMemoryContext(
    val scope: String = AiMemoryItem.SCOPE_GLOBAL,
    val bookKey: String = "",
    val sessionId: String = "",
    val companionId: String = "",
    val title: String = ""
)

data class AiRetrievedMemory(
    val items: List<AiMemoryItem> = emptyList(),
    val fragments: List<AiMemoryFragment> = emptyList()
) {
    val isNotEmpty: Boolean
        get() = items.isNotEmpty() || fragments.isNotEmpty()

    fun toSystemPrompt(maxChars: Int = 2_800): String {
        if (!isNotEmpty) return ""
        val builder = StringBuilder("Relevant long-term memories:\n")
        items.forEach { item ->
            val line = buildString {
                append("- ")
                if (item.subject.isNotBlank()) append(item.subject).append(": ")
                append(item.content.ifBlank {
                    listOf(item.subject, item.predicate, item.objectValue)
                        .filter { it.isNotBlank() }
                        .joinToString(" ")
                })
            }.trim()
            if (line.length > 2 && builder.length + line.length < maxChars) {
                builder.append(line.take(360)).append('\n')
            }
        }
        fragments.forEach { fragment ->
            val line = "- ${fragment.title.ifBlank { fragment.sourceType }}: ${fragment.content.replace(Regex("\\s+"), " ").trim()}"
            if (builder.length + line.length < maxChars) {
                builder.append(line.take(520)).append('\n')
            }
        }
        return builder.toString().trim()
    }
}

object AiMemoryStore {

    fun bookKey(bookName: String, author: String): String {
        return listOf(bookName.trim(), author.trim())
            .filter { it.isNotBlank() }
            .joinToString("::")
    }

    fun upsertItem(item: AiMemoryItem) {
        appDb.aiMemoryDao.upsertItemWithFts(item.withFingerprint())
    }

    fun upsertFragment(fragment: AiMemoryFragment) {
        appDb.aiMemoryDao.upsertFragmentWithFts(fragment.withContentHash())
    }

    private fun AiMemoryItem.withFingerprint(): AiMemoryItem {
        if (fingerprint.isNotBlank()) return this
        val raw = listOf(scope, bookKey, sessionId, type, subject, predicate, objectValue, content)
            .joinToString("|")
        return copy(fingerprint = MD5Utils.md5Encode(raw))
    }

    private fun AiMemoryFragment.withContentHash(): AiMemoryFragment {
        if (contentHash.isNotBlank()) return this
        val raw = listOf(scope, bookKey, sessionId, sourceType, title, content, chapterIndex.toString())
            .joinToString("|")
        return copy(contentHash = MD5Utils.md5Encode(raw))
    }
}

object AiMemoryRetriever {

    fun retrieve(
        context: AiMemoryContext?,
        messages: List<AiChatMessage>,
        limit: Int = 8
    ): AiRetrievedMemory {
        if (context == null || limit <= 0) return AiRetrievedMemory()
        return retrieveWithDao(appDb.aiMemoryDao, context, messages, limit)
    }

    /** The production path and private Room fixtures execute the same ranking. */
    internal fun retrieveWithDao(
        dao: AiMemoryDao,
        context: AiMemoryContext?,
        messages: List<AiChatMessage>,
        limit: Int = 8,
        onLookupFailure: (String) -> Unit = { AppLog.put(it) }
    ): AiRetrievedMemory {
        if (context == null || limit <= 0) return AiRetrievedMemory()
        val queryText = messages.takeLast(6).joinToString("\n") { it.content }.take(4_000)
        if (queryText.isBlank()) return AiRetrievedMemory()
        val query = buildFtsQuery(queryText)
        // Only one actual book/session context can request literal scans. MATCH
        // retains the old wildcard filters for intentionally broad contexts.
        val literals = if (context.scope.isNotBlank() &&
            (context.bookKey.isNotBlank() || context.sessionId.isNotBlank())) {
            hanLiteralTerms(queryText)
        } else emptyList()
        // Small pool lets relevance ranking distinguish matching records without
        // bringing the entire memory table into Kotlin. The SQL DAO limit remains
        // exact; final output never exceeds the requested limit.
        val lexicalLimit = limit.coerceIn(1, 20) * 4
        val reported = mutableSetOf<String>()
        fun report(kind: String, error: Exception) {
            if (reported.add(kind)) {
                // Never include SQL/query, exception message/stack, or memory contents.
                onLookupFailure("AI memory $kind search unavailable; fallback used (${error.javaClass.simpleName})")
            }
        }
        val matchingItems = buildList {
            if (query.isNotBlank()) addAll(lookup({ report("item full-text", it) }) {
                dao.searchItems(query, context.scope, context.bookKey, context.sessionId, lexicalLimit)
            })
            for (literal in literals) addAll(lookup({ report("item literal", it) }) {
                dao.searchLiteralItems(literal, context.scope, context.bookKey, context.sessionId, lexicalLimit)
            })
        }.distinctBy { it.memoryId }
        val matchingFragments = buildList {
            if (query.isNotBlank()) addAll(lookup({ report("fragment full-text", it) }) {
                dao.searchFragments(query, context.scope, context.bookKey, context.sessionId, lexicalLimit)
            })
            for (literal in literals) addAll(lookup({ report("fragment literal", it) }) {
                dao.searchLiteralFragments(literal, context.scope, context.bookKey, context.sessionId, lexicalLimit)
            })
        }.distinctBy { it.fragmentId }
        val rankingKeywords = (literals + keywords(queryText)).distinct().take(48)
        val itemHits = matchingItems.mapTo(hashSetOf()) { it.memoryId }
        val fragmentHits = matchingFragments.mapTo(hashSetOf()) { it.fragmentId }
        val rankedItems = (matchingItems + dao.candidateItems(context.scope, context.bookKey, context.sessionId))
            .distinctBy { it.memoryId }
            .sortedWith(compareByDescending<AiMemoryItem> { it.memoryId in itemHits }
                .thenByDescending {
                    score("${it.subject} ${it.predicate} ${it.objectValue} ${it.content}", rankingKeywords) + it.importance
                })
            .take(limit)
        val rankedFragments = (matchingFragments + dao.candidateFragments(context.scope, context.bookKey, context.sessionId))
            .distinctBy { it.fragmentId }
            .sortedWith(compareByDescending<AiMemoryFragment> { it.fragmentId in fragmentHits }
                .thenByDescending {
                    score("${it.title} ${it.chapterTitle} ${it.content}", rankingKeywords) + it.importance
                })
            .take(limit)
        if (rankedItems.isNotEmpty()) dao.markItemsUsed(rankedItems.map { it.memoryId })
        if (rankedFragments.isNotEmpty()) dao.markFragmentsUsed(rankedFragments.map { it.fragmentId })
        return AiRetrievedMemory(rankedItems, rankedFragments)
    }

    private fun <T> lookup(onFailure: (Exception) -> Unit, block: () -> List<T>): List<T> =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            onFailure(error)
            emptyList()
        }

    internal fun buildFtsQuery(text: String): String =
        Regex("[\\p{L}\\p{N}_]{2,64}")
            .findAll(text.take(4_000))
            .map { it.value }
            .filter { word -> word.any { it.isLetterOrDigit() } ||
                word.codePoints().anyMatch { Character.isLetterOrDigit(it) } }
            .distinct()
            .take(8)
            // Allowed token characters contain no quote. Quoting also makes
            // words such as OR and NEAR literal, not user-supplied FTS operators.
            .joinToString(" OR ") { "\"$it\"" }

    /**
     * FTS4 default tokenization doesn't split a Han sentence. Add bounded
     * literal terms, starting with recent short phrases and then samples of
     * longer runs. This is a heuristic, not a Chinese segmentation library.
     */
    internal fun hanLiteralTerms(text: String): List<String> {
        val runs = mutableListOf<String>()
        val source = text.take(4_000)
        var start = -1
        var index = 0
        fun finishRun(end: Int) {
            if (start >= 0) {
                val run = source.substring(start, end)
                if (run.codePointCount(0, run.length) >= 2) runs.add(run)
                start = -1
            }
        }
        while (index < source.length) {
            val point = source.codePointAt(index)
            if (Character.UnicodeScript.of(point) == Character.UnicodeScript.HAN) {
                if (start < 0) start = index
            } else finishRun(index)
            index += Character.charCount(point)
        }
        finishRun(source.length)
        val terms = linkedSetOf<String>()
        val recent = runs.takeLast(4).asReversed()
        // Exact short phrases are stronger than unrelated two-character hits.
        for (run in recent) {
            if (run.codePointCount(0, run.length) <= 8) terms.add(run)
        }
        // Anchor samples across each longer phrase, including its end and middle.
        for (run in recent) {
            val count = run.codePointCount(0, run.length)
            val window = minOf(3, count)
            val last = count - window
            for (offset in listOf(last, last / 2, 0)) {
                if (terms.size >= 6) break
                val from = run.offsetByCodePoints(0, offset)
                terms.add(run.substring(from, run.offsetByCodePoints(from, window)))
            }
            if (terms.size >= 6) break
        }
        return terms.take(6)
    }

    private fun keywords(text: String): List<String> {
        val compact = text.replace(Regex("\\s+"), "")
        val words = Regex("[\\p{L}\\p{N}_]{2,}")
            .findAll(text)
            .map { it.value }
            .toMutableList()
        if (compact.length >= 2) {
            compact.windowed(2, 2, partialWindows = false)
                .take(24)
                .forEach(words::add)
        }
        return words.distinct().take(48)
    }

    private fun score(text: String, keywords: List<String>): Int {
        if (keywords.isEmpty()) return 0
        return keywords.count { keyword -> text.contains(keyword, ignoreCase = true) } * 10
    }
}

object AiMemoryExtractor {

    fun recordConversation(
        context: AiMemoryContext?,
        requestMessages: List<AiChatMessage>,
        assistantContent: String
    ) {
        if (context == null || assistantContent.isBlank()) return
        val userContent = requestMessages.lastOrNull { it.role == AiChatMessage.Role.USER }
            ?.content
            ?.trim()
            .orEmpty()
        if (userContent.isBlank()) return
        val now = System.currentTimeMillis()
        val fragmentContent = buildString {
            append("User: ").append(userContent.take(2_000))
            append("\nAssistant: ").append(assistantContent.trim().take(2_000))
        }
        if (fragmentContent.length >= 40) {
            AiMemoryStore.upsertFragment(
                AiMemoryFragment(
                    scope = context.scope,
                    bookKey = context.bookKey,
                    sessionId = context.sessionId,
                    sourceType = if (context.scope == AiMemoryItem.SCOPE_BOOK) {
                        AiMemoryFragment.SOURCE_READ_AI
                    } else {
                        AiMemoryFragment.SOURCE_CHAT
                    },
                    title = context.title.ifBlank { "AI 对话" },
                    content = fragmentContent,
                    importance = 40,
                    createdAt = now,
                    updatedAt = now
                )
            )
        }
        extractPreference(userContent, context, now)?.let(AiMemoryStore::upsertItem)
    }

    private fun extractPreference(content: String, context: AiMemoryContext, now: Long): AiMemoryItem? {
        val normalized = content.replace(Regex("\\s+"), " ").trim()
        val hit = listOf("我希望", "我喜欢", "我不希望", "我不喜欢", "以后", "记住")
            .firstOrNull { normalized.contains(it) }
            ?: return null
        return AiMemoryItem(
            scope = AiMemoryItem.SCOPE_GLOBAL,
            sessionId = context.sessionId,
            type = AiMemoryItem.TYPE_USER_PREFERENCE,
            subject = "用户偏好",
            predicate = hit,
            objectValue = normalized.take(240),
            content = normalized.take(500),
            confidence = 70,
            importance = 75,
            sourceIds = JSONObject().put("sessionId", context.sessionId).toString(),
            createdAt = now,
            updatedAt = now
        )
    }
}
