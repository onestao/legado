package io.legado.app.help.storage

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import io.legado.app.data.entities.AiReadAloudRoleCache
import java.io.StringReader
import java.security.MessageDigest

/** Pure restore planning only. Never consults a source, models, DAO or playback service.
 * SourceProof is authenticated archive material, verified by the caller, not a trust decision
 * from JSON. Current and RoleMapping must be constructed from fresh local service/Room state,
 * never from imported JSON. Candidate is NOT permission to upsert or activate: integration
 * must re-check the same current owner, receipts, local absence and fresh role/catalog facts
 * in the existing CURRENT transaction before an insert-only commit. */
internal object RestoreReadAloudCacheProjection {
    private const val MAX_JSON_CHARS = 4 * 1024 * 1024
    private const val MAX_TEXT_CHARS = 8 * 1024 * 1024
    private const val MAX_SEGMENTS = 20_000
    private const val MAX_PARAGRAPHS = 20_000
    private val shaPattern = Regex("[0-9a-f]{64}")
    private val md5Pattern = Regex("[0-9a-f]{32}")
    private val integer = Regex("0|[1-9][0-9]{0,18}")
    private val gson = Gson()

    data class ContentProof(val md5: String, val sha256: String, val paragraphCount: Int)
    data class SourceProof(
        val rowDigest: String,
        val scope: String,
        val chapterUrl: String,
        val content: ContentProof,
        val preprocessVersion: String,
        val characterHash: String,
        val voiceHash: String,
        val committedCurrent: Boolean
    )
    /** ownerToken is the actual CURRENT service generation/context, not a persisted token. */
    data class Current(
        val ownerToken: String,
        val scope: String,
        val chapterUrl: String,
        val chapterIndex: Int,
        val chapterTitle: String,
        val mode: String,
        val preprocessVersion: String,
        val characterHash: String,
        val voiceHash: String,
        val isCurrent: Boolean
    )
    /** Values from source authenticated role snapshot and freshly queried target role.
     * factsDigest must cover stable identity facts (including manual provenance, voice binding
     * policy and concrete manual route), independent of numeric ID/timestamp. Any changed fact
     * conservatively stays pending; this helper never replaces a role or its voice. */
    data class RoleIdentity(val id: Long, val uuid: String, val scope: String,
                            val name: String, val factsDigest: String)
    /** Adapt ONLY proven A3c RestoreKnowledgeReferences.RoleRef plus actual source/target rows. */
    data class RoleMapping(val sourceId: Long, val targetId: Long, val uuid: String,
                           val sourceScope: String, val targetScope: String,
                           val source: RoleIdentity, val target: RoleIdentity)
    enum class PendingReason { LOCAL_CONTEXT, SOURCE_PROOF, CONTENT_OR_MODE, ROLE_IDENTITY, INVALID_PAYLOAD }
    sealed interface Result {
        data class Pending(val reason: PendingReason) : Result
        data object LocalWins : Result
        data class Candidate internal constructor(val row: AiReadAloudRoleCache, val expectedOwnerToken: String,
                                                  val expectedRoleMappings: List<RoleMapping>,
                                                  val expectedContent: ContentProof) : Result
    }

    private fun digest(algorithm: String, bytes: ByteArray): String =
        MessageDigest.getInstance(algorithm).digest(bytes).joinToString("") { "%02x".format(it) }
    private fun sha(raw: String) = digest("SHA-256", raw.toByteArray(Charsets.UTF_8))
    private fun md5(raw: String) = digest("MD5", raw.toByteArray(Charsets.UTF_8))
    /** Runtime MD5 uses joinToString newline. SHA binds each normalized paragraph boundary too. */
    fun contentProof(paragraphs: List<String>): ContentProof? {
        if (paragraphs.size !in 1..MAX_PARAGRAPHS || paragraphs.sumOf { it.length.toLong() } > MAX_TEXT_CHARS) return null
        val clean = paragraphs.map { it.trimEnd() }.filter { it.isNotBlank() }
        if (clean.isEmpty() || clean.any { !validUtf16(it) }) return null
        val md = MessageDigest.getInstance("SHA-256")
        clean.forEach {
            val bytes = it.toByteArray(Charsets.UTF_8)
            md.update(bytes.size.toString().toByteArray(Charsets.US_ASCII)); md.update(0.toByte()); md.update(bytes)
        }
        return ContentProof(md5(clean.joinToString("\n")), md.digest().joinToString("") { "%02x".format(it) }, clean.size)
    }
    /** Includes every actual entity field; source archive must authenticate this digest. */
    fun rowDigest(row: AiReadAloudRoleCache): String = sha(gson.toJson(listOf(
        row.cacheKey, row.bookUrl, row.chapterKey, row.chapterIndex, row.chapterTitle,
        row.contentHash, row.mode, row.paragraphCount, row.status, row.retryCount, row.lastError,
        row.createdCharacterIdsJson, row.characterHash, row.voiceHash, row.segmentsJson,
        row.createdAt, row.updatedAt
    )))
    /** Explicit field order, independent of Gson reflection/R8 and numeric IDs. */
    data class RoleFacts(val gender: String, val identity: String, val skills: String,
                         val attributes: String, val appearance: String, val personality: String,
                         val biography: String, val speechRouteJson: String, val autoCreated: Boolean,
                         val source: String, val roleLevel: Int, val voiceBindingPolicy: Int,
                         val roleLevelSource: Int)
    fun roleFactsDigest(facts: RoleFacts): String? {
        if (facts.voiceBindingPolicy !in 0..1 || facts.roleLevel !in 0..2 || facts.roleLevelSource !in 0..3 ||
            (facts.voiceBindingPolicy == 1 && facts.speechRouteJson.isNotBlank())) return null
        val fields = listOf(facts.gender, facts.identity, facts.skills, facts.attributes, facts.appearance,
            facts.personality, facts.biography, facts.speechRouteJson, facts.source)
        if (fields.sumOf { it.length.toLong() } > MAX_JSON_CHARS || fields.any { !validUtf16(it) }) return null
        return sha(gson.toJson(fields + listOf(facts.autoCreated, facts.roleLevel, facts.voiceBindingPolicy, facts.roleLevelSource)))
    }
    private fun key(scope: String, index: Int, contentHash: String) =
        md5("read-aloud-role-playback|$scope|$index|$contentHash|playback-v1")

    fun project(
        row: AiReadAloudRoleCache,
        source: SourceProof,
        current: Current,
        actualParagraphs: List<String>,
        provenScopes: Map<String, String>,
        roleMappings: Map<Long, RoleMapping>,
        localEntryExistsOrReceipt: Boolean
    ): Result {
        if (localEntryExistsOrReceipt) return Result.LocalWins // even local pending/deleted identity wins
        if (!current.isCurrent || current.ownerToken.isBlank() || current.chapterIndex < 0 || current.scope.isBlank() ||
            current.chapterUrl.isBlank() || current.mode.isBlank() || current.preprocessVersion.isBlank() ||
            !md5Pattern.matches(current.characterHash) || !md5Pattern.matches(current.voiceHash))
            return Result.Pending(PendingReason.LOCAL_CONTEXT)
        if (row.segmentsJson.length > MAX_JSON_CHARS || row.createdCharacterIdsJson.length > MAX_JSON_CHARS ||
            row.lastError.length > 4096 || row.chapterTitle.length > 4096 || row.mode.length > 4096 ||
            row.bookUrl.length > 8192 || row.chapterKey.length > 8192 || row.cacheKey.length > 128)
            return Result.Pending(PendingReason.INVALID_PAYLOAD)
        if (!source.committedCurrent || row.status != AiReadAloudRoleCache.STATUS_SUCCESS ||
            source.scope.isBlank() || source.chapterUrl.isBlank() || source.preprocessVersion.isBlank() ||
            source.scope != row.bookUrl || source.chapterUrl != row.chapterKey ||
            source.characterHash != row.characterHash || source.voiceHash != row.voiceHash ||
            !md5Pattern.matches(source.characterHash) || !md5Pattern.matches(source.voiceHash) ||
            !shaPattern.matches(source.rowDigest) || source.rowDigest != rowDigest(row) ||
            provenScopes[source.scope] != current.scope)
            return Result.Pending(PendingReason.SOURCE_PROOF)
        val proof = contentProof(actualParagraphs) ?: return Result.Pending(PendingReason.CONTENT_OR_MODE)
        if (proof != source.content || row.paragraphCount != proof.paragraphCount || row.contentHash != proof.md5 ||
            row.cacheKey != key(row.bookUrl, row.chapterIndex, proof.md5) || current.chapterIndex != row.chapterIndex ||
            current.chapterUrl != source.chapterUrl || current.mode != row.mode ||
            current.preprocessVersion != source.preprocessVersion)
            return Result.Pending(PendingReason.CONTENT_OR_MODE)
        val clean = actualParagraphs.map { it.trimEnd() }.filter { it.isNotBlank() }
        val used = linkedMapOf<Long, RoleMapping>()
        val targetOwners = hashSetOf<Long>()
        val uuids = hashSetOf<String>()
        fun mapped(id: Long, name: String?): RoleMapping? {
            used[id]?.let { return it.takeIf { name == null || name == it.source.name } }
            val m = roleMappings[id] ?: return null
            val a = m.source; val b = m.target
            if (id <= 0 || m.sourceId != id || a.id != id || m.targetId != b.id || b.id <= 0 ||
                !md5Pattern.matches(m.uuid) || a.uuid != m.uuid || b.uuid != m.uuid ||
                m.sourceScope != source.scope || a.scope != source.scope ||
                m.targetScope != current.scope || b.scope != current.scope ||
                a.name.isBlank() || a.name != b.name || (name != null && name != a.name) ||
                !shaPattern.matches(a.factsDigest) || a.factsDigest != b.factsDigest ||
                b.id in targetOwners || b.uuid in uuids) return null
            used[id] = m
            targetOwners.add(b.id); uuids.add(b.uuid)
            return m
        }
        val payload: JsonObject
        val rewrittenCreated = JsonArray()
        try {
            payload = parseStrict(row.segmentsJson).asJsonObject
            require(payload.keySet() == setOf("schemaVersion", "preprocessVersion", "contentHash", "usage", "segments"))
            require(long(payload["schemaVersion"]) == 4L)
            require(str(payload["preprocessVersion"], 256) == current.preprocessVersion)
            require(str(payload["contentHash"], 32) == proof.md5)
            val usage = payload["usage"].asJsonObject
            require(usage.keySet() == setOf("elapsedMillis", "requestCount", "inputTokens", "cachedInputTokens", "outputTokens", "totalTokens"))
            usage.entrySet().forEach { long(it.value) }
            val segments = payload["segments"].asJsonArray
            require(segments.size() in 1..MAX_SEGMENTS)
            val intervals = mutableMapOf<Int, MutableList<Pair<Int, Int>>>()
            for (element in segments) {
                val item = element.asJsonObject
                require(item.keySet() == setOf("paragraphIndex", "start", "end", "roleType", "characterName", "characterId", "emotionName", "emotionTag", "confidence"))
                val p = long(item["paragraphIndex"]); val start = long(item["start"]); val end = long(item["end"])
                require(p < clean.size && start < end && end <= clean[p.toInt()].length)
                val paragraph = clean[p.toInt()]
                require(boundary(paragraph, start.toInt()) && boundary(paragraph, end.toInt()))
                intervals.getOrPut(p.toInt()) { mutableListOf() }.add(start.toInt() to end.toInt())
                val type = str(item["roleType"], 16)
                require(type in setOf("narrator", "character", "thought", "other"))
                val name = str(item["characterName"], 80)
                val id = long(item["characterId"])
                str(item["emotionName"], 40); str(item["emotionTag"], 40)
                require(item["confidence"].isJsonPrimitive && item["confidence"].asJsonPrimitive.isNumber)
                require(item["confidence"].asDouble.isFinite() && item["confidence"].asDouble in 0.0..1.0)
                if (id == 0L) {
                    // Never let a restored name-only segment enter the normal planner's name fallback.
                    if (name.isNotEmpty() || type !in setOf("narrator", "other")) return Result.Pending(PendingReason.ROLE_IDENTITY)
                } else {
                    val mapping = mapped(id, name) ?: return Result.Pending(PendingReason.ROLE_IDENTITY)
                    item.addProperty("characterId", mapping.targetId)
                }
            }
            intervals.values.forEach { ranges ->
                var end = -1
                ranges.sortedBy { it.first }.forEach { (a, b) -> require(a >= end); end = b }
            }
            val created = parseStrict(row.createdCharacterIdsJson).asJsonArray
            require(created.size() <= MAX_SEGMENTS)
            val seen = hashSetOf<Long>()
            for (element in created) {
                val id = long(element)
                require(id > 0 && seen.add(id))
                val mapping = mapped(id, null) ?: return Result.Pending(PendingReason.ROLE_IDENTITY)
                rewrittenCreated.add(mapping.targetId)
            }
        } catch (_: IllegalArgumentException) { return Result.Pending(PendingReason.INVALID_PAYLOAD) }
          catch (_: IllegalStateException) { return Result.Pending(PendingReason.INVALID_PAYLOAD) }
          catch (_: java.io.IOException) { return Result.Pending(PendingReason.INVALID_PAYLOAD) }
          catch (_: NullPointerException) { return Result.Pending(PendingReason.INVALID_PAYLOAD) }
        return Result.Candidate(row.copy(cacheKey = key(current.scope, current.chapterIndex, proof.md5),
            bookUrl = current.scope, chapterKey = current.chapterUrl, chapterTitle = current.chapterTitle, segmentsJson = gson.toJson(payload),
            createdCharacterIdsJson = gson.toJson(rewrittenCreated), characterHash = current.characterHash,
            voiceHash = current.voiceHash, retryCount = 0, lastError = ""), current.ownerToken, used.values.toList(), proof)
    }

    private fun boundary(text: String, offset: Int): Boolean = offset == 0 || offset == text.length ||
        !(Character.isHighSurrogate(text[offset - 1]) && Character.isLowSurrogate(text[offset]))
    private fun validUtf16(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            if (Character.isHighSurrogate(text[i])) {
                if (i + 1 == text.length || !Character.isLowSurrogate(text[i + 1])) return false
                i++
            } else if (Character.isLowSurrogate(text[i])) return false
            i++
        }
        return true
    }
    private fun long(value: JsonElement): Long {
        require(value.isJsonPrimitive && value.asJsonPrimitive.isNumber && integer.matches(value.asString))
        return value.asString.toLong()
    }
    private fun str(value: JsonElement, max: Int): String {
        require(value.isJsonPrimitive && value.asJsonPrimitive.isString)
        return value.asString.also { require(it.length <= max && validUtf16(it)) }
    }
    /** Strict streaming decoder rejects duplicate keys, coercion, extra members and trailing data. */
    private fun parseStrict(raw: String): JsonElement {
        require(raw.length in 1..MAX_JSON_CHARS)
        var nodes = 0
        JsonReader(StringReader(raw)).use { reader ->
            reader.strictness = Strictness.STRICT
            fun read(depth: Int): JsonElement {
                require(depth <= 6 && ++nodes <= 220_000)
                return when (reader.peek()) {
                    JsonToken.BEGIN_OBJECT -> JsonObject().apply {
                        reader.beginObject()
                        while (reader.hasNext()) {
                            val name = reader.nextName()
                            require(name.length <= 128 && !has(name))
                            add(name, read(depth + 1))
                        }
                        reader.endObject()
                    }
                    JsonToken.BEGIN_ARRAY -> JsonArray().apply {
                        reader.beginArray()
                        while (reader.hasNext()) { require(size() < MAX_SEGMENTS); add(read(depth + 1)) }
                        reader.endArray()
                    }
                    JsonToken.STRING -> JsonPrimitive(reader.nextString())
                    JsonToken.NUMBER -> {
                        val value = reader.nextString(); require(value.length <= 64)
                        // Keep exact number spelling/precision; integer fields reject exponent/decimals.
                        JsonPrimitive(object : Number() {
                            override fun toByte() = value.toByte()
                            override fun toDouble() = value.toDouble()
                            override fun toFloat() = value.toFloat()
                            override fun toInt() = value.toInt()
                            override fun toLong() = value.toLong()
                            override fun toShort() = value.toShort()
                            override fun toString() = value
                        })
                    }
                    else -> throw IllegalArgumentException("unsupported cache token")
                }
            }
            return read(0).also { require(reader.peek() == JsonToken.END_DOCUMENT) }
        }
    }
}
