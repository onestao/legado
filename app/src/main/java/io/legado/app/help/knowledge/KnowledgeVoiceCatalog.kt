package io.legado.app.help.knowledge

import android.content.Context
import androidx.annotation.Keep
import io.legado.app.data.appDb
import io.legado.app.data.entities.KnowledgeRecord
import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.entities.ReadAloudSpeakerGroup
import io.legado.app.data.entities.ReadAloudSpeakerGroupItem
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.help.readaloud.speech.SpeakerCastingGender
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechSelection
import io.legado.app.help.readaloud.speech.SpeechVoiceCatalogRepository
import io.legado.app.help.readaloud.speech.SpeechVoiceGroupRepository
import io.legado.app.help.readaloud.speech.SpeechVoiceOption
import io.legado.app.help.readaloud.speech.SpeechVoiceEngineGroup
import io.legado.app.utils.GSON
import io.legado.tts.plugin.api.TtsSpeakerDescriptor

@Keep data class KnowledgeVoiceLink(
    val localKey: String,
    val localIdentity: KnowledgeVoiceHint,
    val review: KnowledgeVoiceReview,
    val sourceName: String,
    val confirmedAt: Long
)

@Keep data class KnowledgeManualVoiceTags(
    val localKey: String,
    val localIdentity: KnowledgeVoiceHint,
    val tags: List<String>
)

@Keep data class KnowledgeRoleMetadata(
    val bookKey: String,
    val name: String,
    val role: KnowledgeRole,
    val sourceName: String,
    val coverage: String,
    val entityUuid: String? = null
)

@Keep data class KnowledgeRelationMetadata(
    val bookKey: String,
    val fromName: String,
    val toName: String,
    val relation: KnowledgeRelation,
    val sourceName: String,
    val coverage: String,
    val fromEntityUuid: String? = null,
    val toEntityUuid: String? = null
)

/** Reads the existing catalogue; no requests to synthesis engines and no source configuration changes. */
object KnowledgeVoiceCatalog {
    data class Entry(val voice: KnowledgeLocalVoice, val option: SpeechVoiceOption, val route: SpeechRoute)

    /** A private immutable-by-copy exact local source lease. No raw HTTP
     * configuration is exposed to the UI or printed. Revalidate inside the
     * same Room transaction as group creation. This is NOT a dispatch grant. */
    internal class SavedRecommendationCatalog internal constructor(
        val entries: List<Entry>,
        private val http: List<HttpTTS>,
        private val groups: List<ReadAloudSpeakerGroup>,
        private val items: List<ReadAloudSpeakerGroupItem>,
        private val records: List<KnowledgeRecord>,
        private val metadataVersion: Long
    ) {
        fun matchesSource(): Boolean {
            val dao = appDb.readAloudSpeakerGroupDao
            return http == appDb.httpTTSDao.all.sortedBy { it.id } &&
                groups == dao.groups().sortedBy { it.id } &&
                items == dao.items().sortedBy { it.id } &&
                records == KnowledgeVoiceCatalog.recommendationRecords() &&
                metadataVersion == TtsEngineMetadataStore.version.value
        }
    }

    private fun recommendationRecords(): List<KnowledgeRecord> =
        (KnowledgeStore.instance.records(KnowledgeStore.VOICE_REVIEW, KnowledgeStore.GLOBAL_SCOPE) +
            KnowledgeStore.instance.records(KnowledgeStore.VOICE_TAGS, KnowledgeStore.GLOBAL_SCOPE))
            .sortedBy { it.id }

    /** Deliberately narrower than the normal browser: stored HTTP speaker
     * declarations only. No TextToSpeech constructor, plugin provider,
     * built-in discovery, login, pack validation, synthesis or network.
     * Plugin/system entries need a separately proven saved-cache guard. */
    internal fun prepareSavedRecommendations(): SavedRecommendationCatalog {
        val dao = appDb.readAloudSpeakerGroupDao
        val http = appDb.httpTTSDao.all.sortedBy { it.id }.map { it.copy() }
        val groups = dao.groups().sortedBy { it.id }.map { it.copy() }
        val items = dao.items().sortedBy { it.id }.map { it.copy() }
        val records = recommendationRecords().map { it.copy() }
        val metadataVersion = TtsEngineMetadataStore.version.value
        val invalid = groups.filter(SpeechVoiceGroupRepository::isInvalidGroup).map { it.id }.toSet()
        val blocked = items.filter { it.groupId in invalid }.map(SpeechVoiceGroupRepository::itemKey).toSet()
        val reviews = records.filter { it.kind == KnowledgeStore.VOICE_REVIEW }.mapNotNull {
            runCatching { GSON.fromJson(it.payload, KnowledgeVoiceLink::class.java) }.getOrNull()
        }.groupBy { it.localKey }
        val manual = records.filter { it.kind == KnowledgeStore.VOICE_TAGS }.mapNotNull {
            runCatching { GSON.fromJson(it.payload, KnowledgeManualVoiceTags::class.java) }.getOrNull()
                ?.takeIf { value -> value.tags.size <= 30 }
        }.groupBy { it.localKey }
        val candidates = SpeechVoiceCatalogRepository.httpGroups(http)
            .filter { it.warning.isBlank() }
            .flatMap { it.options }.mapNotNull { option ->
                if (option.engineType != SpeechRoute.ENGINE_HTTP || !option.explicitSpeaker ||
                    option.toneID.isBlank() || option.engineValue.toLongOrNull() == null) return@mapNotNull null
                val key = SpeechVoiceGroupRepository.optionKey(option)
                val route = option.toRoute()
                if (!route.isConfigured || key in blocked) return@mapNotNull null
                val hint = identity(option)
                val confirmed = reviews[key].orEmpty().filter { sameIdentity(it.localIdentity, hint) }
                val tags = manual[key].orEmpty().filter { sameIdentity(it.localIdentity, hint) }
                    .flatMap { it.tags }
                val declaredGender = when (option.gender) {
                    TtsSpeakerDescriptor.GENDER_MALE -> "male"
                    TtsSpeakerDescriptor.GENDER_FEMALE -> "female"
                    TtsSpeakerDescriptor.GENDER_NEUTRAL -> "neutral"
                    else -> null
                }
                val gender = declaredGender ?: (confirmed.map { it.review.gender } + tags)
                    .mapNotNull(KnowledgeVoiceGroupRules::declaredGender).distinct().singleOrNull().orEmpty()
                val age = (confirmed.map { it.review.age } + tags)
                    .mapNotNull(KnowledgeVoiceGroupRules::declaredAge).distinct().singleOrNull().orEmpty()
                val local = KnowledgeLocalVoice(key, hint, gender, age,
                    (option.tags + tags + confirmed.flatMap {
                        it.review.tags + it.review.scenes + it.review.style
                    }).filter(String::isNotBlank).distinct(),
                    available = true, confirmedIdentities = confirmed.map { it.review.voice },
                    physicalAllocationId = physicalAllocationId(route))
                Entry(local, option, route)
            }.groupBy { it.voice.key }.values.mapNotNull { it.distinct().singleOrNull() }
            .sortedBy { it.voice.key }
        return SavedRecommendationCatalog(candidates, http, groups, items, records, metadataVersion).also {
            check(it.matchesSource()) { "音色资料或音源配置已变化，请重新预览。" }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    internal fun loadSavedForRecommendations(context: Context): List<Entry> =
        prepareSavedRecommendations().entries

    fun manualTagRecords(): List<Pair<KnowledgeRecord, KnowledgeManualVoiceTags>> =
        KnowledgeStore.instance.records(KnowledgeStore.VOICE_TAGS, KnowledgeStore.GLOBAL_SCOPE).mapNotNull { record ->
            runCatching { GSON.fromJson(record.payload,KnowledgeManualVoiceTags::class.java).takeIf {
                it.localKey.isNotBlank() && it.localIdentity.engine.isNotBlank() && it.tags.size <= 30
            } }.getOrNull()
                ?.let { record to it }
        }

    fun manualTagId(localKey: String, identity: KnowledgeVoiceHint): String =
        KnowledgeStore.stableRecordId(KnowledgeStore.VOICE_TAGS, KnowledgeStore.GLOBAL_SCOPE,
            localKey,identity.engine,identity.voiceId,identity.mode,identity.modelVersion,identity.modelFingerprint,identity.language)

    /** Never infer physical identity from provider name or speaker label.
     * A configured account/instance is its exact persisted identifier.
     * A default voice is scoped to that same instance, not a global alias. */
    internal fun physicalAllocationId(route: SpeechRoute): String {
        val instance = when (route.engineType) {
            SpeechRoute.ENGINE_SYSTEM -> SpeechSelection.systemPackage(route.engineValue)
            SpeechRoute.ENGINE_HTTP -> route.engineValue.toLongOrNull()?.toString() ?: return ""
            SpeechRoute.ENGINE_PLUGIN -> route.engineValue.trim().lowercase(java.util.Locale.ROOT).takeIf { it.isNotBlank() } ?: return ""
            else -> return ""
        }
        return "configured:" + listOf(route.engineType, instance, route.toneID)
            .joinToString("|") { "${it.length}:$it" }
    }

    internal fun canonicalEntries(entries: List<Entry>): List<Entry> {
        require(entries.all {
            it.voice.key.isNotBlank() &&
                it.voice.key == SpeechVoiceGroupRepository.optionKey(it.option) &&
                it.voice.key == SpeechVoiceGroupRepository.routeKey(it.route) &&
                it.voice.physicalAllocationId == physicalAllocationId(it.route) &&
                it.voice.physicalAllocationId.isNotBlank()
        }) { "音色目录标识不一致，请重新核对。" }
        return KnowledgeVoiceGroupRules.uniqueExact(entries) { it.voice.key }
    }

    fun load(context: Context, strictIdentity: Boolean = false): List<Entry> {
        val http = appDb.httpTTSDao.all
        val groups = SpeechVoiceGroupRepository.managedGroups(http)
        val membership = mutableMapOf<String, MutableList<KnowledgeCastingGroup>>()
        for (managed in groups) {
            val casting = KnowledgeCastingGroup(
                managed.group.id.toString(),
                managed.group.name,
                SpeakerCastingGender.effective(managed.group.castingGender, managed.group.name)?.stored.orEmpty()
            )
            for (route in managed.routes) membership.getOrPut(SpeechVoiceGroupRepository.routeKey(route)) {
                mutableListOf()
            }.add(casting)
        }
        val groupDao = appDb.readAloudSpeakerGroupDao
        val invalidGroupIds = groupDao.groups().filter(SpeechVoiceGroupRepository::isInvalidGroup).map { it.id }.toSet()
        val blocked = groupDao.items().filter { it.groupId in invalidGroupIds }
            .map(SpeechVoiceGroupRepository::itemKey).toSet()
        val links = KnowledgeStore.instance.records(KnowledgeStore.VOICE_REVIEW, KnowledgeStore.GLOBAL_SCOPE)
            .mapNotNull { runCatching { GSON.fromJson(it.payload, KnowledgeVoiceLink::class.java) }.getOrNull() }
            .groupBy { it.localKey }
        val entries = SpeechVoiceCatalogRepository.allGroups(context, http)
            .flatMap { group ->
                group.options.map { option ->
                    val key = SpeechVoiceGroupRepository.optionKey(option)
                    val route = option.toRoute()
                    val hint = identity(option)
                    // Only already-confirmed and still matching local identity can enrich candidates.
                    val confirmed = links[key].orEmpty().filter { sameIdentity(it.localIdentity, hint) }
                    val preferred = confirmed.firstOrNull()?.review
                    val actualGender = when (option.gender) {
                        TtsSpeakerDescriptor.GENDER_MALE -> "male"
                        TtsSpeakerDescriptor.GENDER_FEMALE -> "female"
                        TtsSpeakerDescriptor.GENDER_NEUTRAL -> "neutral"
                        else -> ""
                    }
                    val local = KnowledgeLocalVoice(
                        key = key,
                        hint = hint,
                        gender = actualGender.ifBlank { preferred?.gender.orEmpty() },
                        age = preferred?.age.orEmpty(),
                        tags = (option.tags + confirmed.flatMap { review ->
                            review.review.tags + review.review.scenes + listOf(review.review.style, review.review.quality)
                        }).filter { it.isNotBlank() }.distinct(),
                        available = group.warning.isBlank() && key !in blocked,
                        enabledGroups = membership[key].orEmpty().distinctBy { it.id },
                        confirmedIdentities = confirmed.map { it.review.voice },
                        physicalAllocationId = physicalAllocationId(route)
                    )
                    Entry(local, option, route)
                }
            }
        return if (strictIdentity) canonicalEntries(entries) else entries.distinctBy { it.voice.key }
    }

    fun identity(option: SpeechVoiceOption): KnowledgeVoiceHint {
        val engine = if (option.engineType == SpeechRoute.ENGINE_PLUGIN) option.engineValue
            else option.engineName
        val mode = when (option.engineType) {
            SpeechRoute.ENGINE_HTTP -> "online"
            SpeechRoute.ENGINE_PLUGIN -> option.groupId.takeIf { it in setOf("online", "offline") }.orEmpty()
            else -> ""
        }
        return KnowledgeVoiceHint(engine = engine, voiceId = option.toneID, displayName = option.speakerName,
            mode = mode, group = option.groupName, language = option.locale)
    }

    /**
     * Add confirmed external labels to the existing user-facing picker, without changing
     * actual route identity or representing outside measurements as device measurements.
     */
    fun enrichGroups(groups: List<SpeechVoiceEngineGroup>): List<SpeechVoiceEngineGroup> {
        val links = runCatching {
            KnowledgeStore.instance.records(KnowledgeStore.VOICE_REVIEW, KnowledgeStore.GLOBAL_SCOPE)
                .mapNotNull { runCatching { GSON.fromJson(it.payload, KnowledgeVoiceLink::class.java) }.getOrNull() }
                .groupBy { it.localKey }
        }.getOrDefault(emptyMap())
        val manual = runCatching { manualTagRecords().map { it.second }.groupBy { it.localKey } }.getOrDefault(emptyMap())
        if (links.isEmpty() && manual.isEmpty()) return groups
        return groups.map { group -> group.copy(options = group.options.map { option ->
            val key = SpeechVoiceGroupRepository.optionKey(option)
            val matched = links[key].orEmpty()
                .filter { sameIdentity(it.localIdentity, identity(option)) }
            val userTags = manual[key].orEmpty().filter { sameIdentity(it.localIdentity,identity(option)) }
                .flatMap { it.tags }.filter(String::isNotBlank).distinct()
            if (matched.isEmpty() && userTags.isEmpty()) option else {
                val first = matched.firstOrNull()?.review
                val summary = listOf(first?.gender.orEmpty(), first?.age.orEmpty(), first?.style.orEmpty(), first?.quality.orEmpty())
                    .filter(String::isNotBlank).joinToString(" · ")
                val added = listOf(first?.gender.orEmpty(),first?.age.orEmpty(),first?.style.orEmpty(),first?.quality.orEmpty()) +
                    first?.tags.orEmpty() + first?.scenes.orEmpty()
                option.copy(
                    description = listOf(option.description,
                        if (matched.isEmpty()) "" else if (summary.isBlank()) "已关联外部音色测评" else "外部音色测评：$summary",
                        userTags.takeIf { it.isNotEmpty() }?.joinToString("、",prefix="人工标签：").orEmpty())
                        .filter(String::isNotBlank).joinToString("\n"),
                    tags = (userTags + option.tags + added).filter(String::isNotBlank).distinct()
                )
            }
        }) }
    }

    /** Never transfer confirmed measurements to a renamed/different engine without revalidation. */
    fun sameIdentity(saved: KnowledgeVoiceHint, current: KnowledgeVoiceHint): Boolean {
        if (saved.engine.isBlank() || saved.voiceId.isBlank()) return false
        if (!saved.engine.equals(current.engine, ignoreCase = true) || saved.voiceId != current.voiceId) return false
        if (saved.mode.isNotBlank() && saved.mode != current.mode) return false
        if (saved.language.isNotBlank() && !KnowledgeVoiceMatcher.languageCompatible(saved.language,current.language)) return false
        if (saved.modelFingerprint.isNotBlank() && saved.modelFingerprint != current.modelFingerprint) return false
        if (saved.modelVersion.isNotBlank() && saved.modelVersion != current.modelVersion) return false
        return true
    }

    fun reviewRecord(entry: Entry, review: KnowledgeVoiceReview, source: String): KnowledgeRecord {
        val id = KnowledgeStore.stableRecordId(KnowledgeStore.VOICE_REVIEW, KnowledgeStore.GLOBAL_SCOPE,
            entry.voice.key, source, review.voice.engine, review.voice.voiceId, review.voice.displayName)
        return KnowledgeStore.record(KnowledgeStore.VOICE_REVIEW, KnowledgeStore.GLOBAL_SCOPE, id,
            KnowledgeVoiceLink(entry.voice.key, identity(entry.option), review, source, System.currentTimeMillis()))
    }
}
