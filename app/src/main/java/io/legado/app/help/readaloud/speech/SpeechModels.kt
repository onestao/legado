package io.legado.app.help.readaloud.speech

import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.character.BookCharacterProfileMeta
import io.legado.app.help.readaloud.plugin.FileTtsHostIdentity
import org.json.JSONArray
import org.json.JSONObject

data class SpeechSpeaker(
    val speakerName: String = "",
    val toneID: String = "",
    val groupId: String = "",
    val groupName: String = "",
    val tags: List<String> = emptyList()
) {
    val valid: Boolean
        get() = speakerName.isNotBlank() && toneID.isNotBlank()
}

data class SpeechEmotion(
    val emotionName: String = "",
    val emotionTag: String = "",
    val groupId: String = "",
    val groupName: String = ""
) {
    val valid: Boolean
        get() = emotionName.isNotBlank() && emotionTag.isNotBlank()
}

data class SpeechCatalogGroup<T>(
    val groupId: String = "",
    val groupName: String = "",
    val items: List<T> = emptyList()
)

data class SpeechRoute(
    val engineType: String = ENGINE_DEFAULT,
    val engineValue: String = "",
    val speakerName: String = "",
    val toneID: String = "",
    val emotionName: String = "",
    val emotionTag: String = "",
    val groupId: String = "",
    val groupName: String = "",
    val source: String = ""
) {
    val isConfigured: Boolean
        get() = engineValue.isNotBlank() || toneID.isNotBlank() || speakerName.isNotBlank()

    fun withEmotion(emotion: SpeechEmotion?): SpeechRoute {
        return if (emotion?.valid == true) {
            copy(emotionName = emotion.emotionName, emotionTag = emotion.emotionTag)
        } else {
            this
        }
    }

    fun toJson(): String {
        if (!isConfigured && emotionName.isBlank() && emotionTag.isBlank()) return ""
        return JSONObject().apply {
            put("engineType", engineType)
            put("engineValue", engineValue)
            put("speakerName", speakerName)
            put("toneID", toneID)
            put("emotionName", emotionName)
            put("emotionTag", emotionTag)
            put("groupId", groupId)
            put("groupName", groupName)
            put("source", source)
        }.toString()
    }

    companion object {
        const val ENGINE_DEFAULT = "default"
        const val ENGINE_SYSTEM = "system"
        const val ENGINE_HTTP = "http"
        const val ENGINE_PLUGIN = "plugin"
        const val SOURCE_AUTO = "auto"
        const val SOURCE_MANUAL = "manual"

        fun fromJson(json: String?): SpeechRoute {
            if (json.isNullOrBlank()) return SpeechRoute()
            return runCatching {
                val obj = JSONObject(json)
                val parsed = SpeechRoute(
                    engineType = obj.optString("engineType", ENGINE_DEFAULT),
                    engineValue = obj.optString("engineValue"),
                    speakerName = obj.optString("speakerName"),
                    toneID = obj.optString("toneID").ifBlank { obj.optString("toneId") },
                    emotionName = obj.optString("emotionName"),
                    emotionTag = obj.optString("emotionTag"),
                    groupId = obj.optString("groupId"),
                    groupName = obj.optString("groupName"),
                    source = obj.optString("source")
                )
                // A malformed/wrong-type file reference cannot be dispatched as system or
                // legacy HTTP TTS. Preserve the exact engine code, but require the user to
                // select a concrete file speaker rather than invent one.
                if (FileTtsHostIdentity.reserved(parsed.engineValue) && parsed.engineType != ENGINE_PLUGIN)
                    parsed.copy(engineType = ENGINE_PLUGIN, toneID = "")
                else parsed
            }.getOrDefault(SpeechRoute())
        }

        fun fromTtsEngineValue(value: String?): SpeechRoute {
            // Do not trim a reserved raw ID into a different canonical route, and
            // never fall back to Android's default TTS for a bare file identifier.
            if (value != null && FileTtsHostIdentity.reserved(value)) {
                return SpeechRoute(engineType = ENGINE_PLUGIN, engineValue = value, source = SOURCE_MANUAL)
            }
            val raw = value?.trim().orEmpty()
            if (raw.isBlank()) {
                return SpeechRoute(
                    engineType = ENGINE_SYSTEM,
                    engineValue = "",
                    speakerName = "系统默认",
                    source = SOURCE_MANUAL
                )
            }
            if (raw.toLongOrNull() != null) {
                return SpeechRoute(
                    engineType = ENGINE_HTTP,
                    engineValue = raw,
                    source = SOURCE_MANUAL
                )
            }
            return runCatching {
                val obj = JSONObject(raw)
                if (
                    obj.has("engineType") ||
                    FileTtsHostIdentity.reserved(obj.optString("engineValue")) ||
                    obj.has("speakerName") ||
                    obj.has("toneID") ||
                    obj.has("toneId") ||
                    obj.has("emotionTag")
                ) {
                    fromJson(raw)
                } else {
                    SpeechRoute(
                        engineType = ENGINE_SYSTEM,
                        engineValue = raw,
                        speakerName = obj.optString("title").ifBlank { "系统默认" },
                        source = SOURCE_MANUAL
                    )
                }
            }.getOrDefault(
                SpeechRoute(
                    engineType = ENGINE_SYSTEM,
                    engineValue = raw,
                    speakerName = "系统默认",
                    source = SOURCE_MANUAL
                )
            )
        }
    }
}

data class SpeechSegment(
    val paragraphIndex: Int,
    val start: Int,
    val end: Int,
    val roleType: String,
    val characterId: Long = 0L,
    val characterName: String = "",
    val emotionName: String = "",
    val emotionTag: String = "",
    val confidence: Double = 0.0
)

data class SpeechCharacterCandidate(
    val name: String,
    val identity: String = "",
    val roleLevel: Int = BookCharacter.ROLE_NORMAL,
    val confidence: Double = 0.0,
    val evidence: String = ""
)

object SpeechVoiceCatalogParser {

    fun parseSpeakerGroups(json: String?): List<SpeechCatalogGroup<SpeechSpeaker>> {
        return parseGroups(json, ::speakerFromJson).map { group ->
            group.copy(items = group.items.filter { it.valid })
        }.filter { it.items.isNotEmpty() }
    }

    fun parseEmotionGroups(json: String?): List<SpeechCatalogGroup<SpeechEmotion>> {
        return parseGroups(json, ::emotionFromJson).map { group ->
            group.copy(items = group.items.filter { it.valid })
        }.filter { it.items.isNotEmpty() }
    }

    fun flattenSpeakers(json: String?): List<SpeechSpeaker> {
        return parseSpeakerGroups(json).flatMap { it.items }
    }

    fun flattenEmotions(json: String?): List<SpeechEmotion> {
        return parseEmotionGroups(json).flatMap { it.items }
    }

    private fun <T> parseGroups(
        json: String?,
        itemParser: (JSONObject, String, String) -> T
    ): List<SpeechCatalogGroup<T>> {
        if (json.isNullOrBlank()) return emptyList()
        val array = runCatching { JSONArray(json) }.getOrNull()
            ?: runCatching { JSONArray().put(JSONObject(json)) }.getOrNull()
            ?: return emptyList()
        val groups = mutableListOf<SpeechCatalogGroup<T>>()
        val flatItems = mutableListOf<T>()
        for (index in 0 until array.length()) {
            val obj = array.optJSONObject(index) ?: continue
            val items = obj.optJSONArray("items")
            if (items == null) {
                flatItems += itemParser(obj, "", "")
            } else {
                val groupId = obj.optString("groupId").ifBlank { obj.optString("id") }
                val groupName = obj.optString("groupName").ifBlank { obj.optString("name") }
                val parsedItems = mutableListOf<T>()
                for (itemIndex in 0 until items.length()) {
                    val item = items.optJSONObject(itemIndex) ?: continue
                    parsedItems += itemParser(item, groupId, groupName)
                }
                groups += SpeechCatalogGroup(groupId, groupName, parsedItems)
            }
        }
        if (flatItems.isNotEmpty()) {
            groups.add(0, SpeechCatalogGroup(groupName = "默认", items = flatItems))
        }
        return groups
    }

    private fun speakerFromJson(
        obj: JSONObject,
        groupId: String,
        groupName: String
    ): SpeechSpeaker {
        return SpeechSpeaker(
            speakerName = obj.optString("speakerName").ifBlank { obj.optString("name") },
            toneID = obj.optString("toneID")
                .ifBlank { obj.optString("toneId") }
                .ifBlank { obj.optString("tone_id") },
            groupId = groupId,
            groupName = groupName,
            tags = obj.optJSONArray("tags")?.let { tags ->
                buildList {
                    for (index in 0 until tags.length()) {
                        tags.optString(index).takeIf { it.isNotBlank() }?.let(::add)
                    }
                }
            }.orEmpty()
        )
    }

    private fun emotionFromJson(
        obj: JSONObject,
        groupId: String,
        groupName: String
    ): SpeechEmotion {
        return SpeechEmotion(
            emotionName = obj.optString("emotionName").ifBlank { obj.optString("name") },
            emotionTag = obj.optString("emotionTag")
                .ifBlank { obj.optString("tag") }
                .ifBlank { obj.optString("value") },
            groupId = groupId,
            groupName = groupName
        )
    }
}

object SpeechVoiceAssigner {

    fun assignRoute(character: BookCharacter, httpTtsList: List<HttpTTS>): SpeechRoute =
        forCatalog(httpTtsList)(character)

    /** Compatibility preview API; writers use PreparedCastingCatalog in their Room transaction. */
    fun forCatalog(httpTtsList: List<HttpTTS>): (BookCharacter) -> SpeechRoute {
        val groups = SpeechVoiceGroupRepository.managedGroups(httpTtsList)
        return { character ->
            selectRoute(character, groups, io.legado.app.data.appDb.bookCharacterDao.characters(character.bookUrl))
        }
    }

    internal fun selectRoute(
        character: BookCharacter,
        groups: List<ManagedSpeechVoiceGroup>,
        occupiedCharacters: Collection<BookCharacter> = emptyList()
    ): SpeechRoute {
        val gender = BookCharacter.normalizeGender(character.gender)
        // Explicit profile age is authoritative; descriptions can mention other characters.
        val explicitAge = BookCharacterProfileMeta.ageOf(character)
        val age = ageTags(explicitAge.ifBlank {
            listOf(character.identity, character.attributes, character.biography).joinToString(" ")
        })
        val eligible = groups
            .filter { it.group.enabled && !SpeechVoiceGroupRepository.isInvalidGroup(it.group) }
            .filter { SpeakerCastingGender.accepts(it.group.castingGender, it.group.name, gender) }
        val matching = eligible.filter { group -> ageTags(group.group.name).any { it in age } }
        val generic = eligible.filter { ageTags(it.group.name).isEmpty() }
        // Retain the compatible-age tier even if all voices there are used. Never force a
        // conflicting explicit age tier just to find an unused speaker.
        val tier = when {
            matching.any { it.routes.any(SpeechRoute::isConfigured) } -> matching
            age.isNotEmpty() -> generic
            explicitAge.isNotBlank() -> generic
            generic.any { it.routes.any(SpeechRoute::isConfigured) } -> generic
            else -> eligible // No age was known: retain legacy same-gender-only behavior.
        }
        val candidates = tier.flatMap { it.routes }.filter { it.isConfigured }
            .distinctBy(::stableRouteKey).sortedBy(::stableRouteKey)
        if (candidates.isEmpty()) return SpeechRoute()
        val counts = occupiedCharacters.asSequence()
            .filter { it.bookUrl == character.bookUrl }
            .filterNot { character.id > 0L && it.id == character.id }
            .map { SpeechRoute.fromJson(it.speechRouteJson) }
            .filter { it.isConfigured }
            .groupingBy(::stableRouteKey).eachCount()
        val least = candidates.minOf { counts[stableRouteKey(it)] ?: 0 }
        val available = candidates.filter { (counts[stableRouteKey(it)] ?: 0) == least }
        val stableKey = "${character.bookUrl}|${character.id}|${character.name}"
        val index = Math.floorMod(stableKey.hashCode(), available.size)
        return available[index].copy(source = SpeechRoute.SOURCE_AUTO)
    }

    // Exact provider identity, not the display/engine name or membership group. A blank tone
    // can identify a legacy named voice; don't coalesce distinct named voices without IDs.
    internal fun stableRouteKey(route: SpeechRoute): String {
        val engine = when (route.engineType) {
            SpeechRoute.ENGINE_PLUGIN -> route.engineValue.lowercase()
            SpeechRoute.ENGINE_HTTP -> route.engineValue.toLongOrNull()?.toString() ?: route.engineValue
            else -> route.engineValue
        }
        return listOf(route.engineType, engine, route.toneID,
            if (route.toneID.isBlank()) route.speakerName else "").joinToString("") { "${it.length}:$it" }
    }

    private fun ageTags(text: String): Set<String> {
        val lower = text.lowercase()
        return buildSet {
            fun has(vararg keys: String) = keys.any { lower.contains(it) }
            if (has("幼", "儿童", "小孩", "孩子", "萝莉", "正太", "child", "kid")) add("child")
            if (has("少年", "少女", "青少年", "teen", "boy", "girl")) add("teen")
            if (has("青年", "年轻", "young")) add("young")
            if (has("中年", "大叔", "大妈", "叔", "阿姨", "middle")) add("middle")
            if (has("老人", "老年", "老者", "老头", "老太", "婆婆", "爷爷", "奶奶", "old")) add("old")
        }
    }
}
