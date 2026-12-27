package io.legado.app.help.knowledge

import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.KnowledgeRecord
import io.legado.app.data.entities.ReadAloudSpeakerGroup
import io.legado.app.data.appDb
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechVoiceGroupRepository
import io.legado.app.utils.GSON

/** Candidate generation and identity confirmation are deliberately separate from writes. */
object KnowledgeVoiceWorkflow {
    /** Stable partition: a persisted usable association is stronger than a preview choice. */
    internal fun adaptationPriority(saved: Boolean, chosen: Boolean): Int = when {
        saved -> 0
        chosen -> 1
        else -> 2
    }

    internal fun <T> adaptationOrder(rows: List<T>, priority: (T) -> Int): List<T> =
        rows.sortedBy(priority)

    internal fun savedAssociationUsable(voice: KnowledgeLocalVoice?, identity: KnowledgeVoiceHint): Boolean =
        voice?.available == true && KnowledgeVoiceCatalog.sameIdentity(identity, voice.hint)

    internal fun sameExternal(hint: KnowledgeVoiceHint, other: KnowledgeVoiceHint, sameSource: Boolean): Boolean =
        (sameSource && hint == other && (hint.voiceId.isNotBlank() || hint.displayName.isNotBlank())) ||
            (KnowledgeVoiceMatcher.baseIdentity(hint, other) && KnowledgeVoiceMatcher.qualification(hint, other) == null)

    data class ReviewDecision(
        val index: Int,
        val status: String,
        val candidateKeys: List<String>,
        val reason: String,
        val exactKey: String? = null
    )
    data class CastDecision(
        val roleId: Long,
        val candidateKeys: List<String>,
        val preferredKey: String?,
        val reason: String,
        val preserve: Boolean = true
    )
    data class ReviewChoice(val localKey: String, val confirmIdentity: Boolean)
    data class Replacement(
        val externalVoice: KnowledgeVoiceHint,
        val localKey: String,
        val localIdentity: KnowledgeVoiceHint,
        val source: String
    )

    /** A recommendation is an unused, disabled group until the user explicitly enables it later. */
    fun groupRows(catalog: List<KnowledgeVoiceCatalog.Entry>): List<KnowledgeWorkflow.Row> {
        val store = KnowledgeStore.instance
        val oldNames = appDb.readAloudSpeakerGroupDao.groups().map { it.name }.toSet()
        val linked = store.records(KnowledgeStore.VOICE_REVIEW, KnowledgeStore.GLOBAL_SCOPE)
            .mapNotNull { runCatching { GSON.fromJson(it.payload, KnowledgeVoiceLink::class.java) }.getOrNull() }
            .groupBy { it.localKey }
        val byGender = catalog.filter { it.voice.available && linked[it.voice.key].orEmpty().any { link ->
            KnowledgeVoiceCatalog.sameIdentity(link.localIdentity, it.voice.hint)
        } }.groupBy { entry ->
            when (entry.voice.gender.lowercase()) {
                "male", "男", "男性", "男声" -> "男声"
                "female", "女", "女性", "女声" -> "女声"
                "neutral", "中性" -> "中性"
                else -> "未标注性别"
            }
        }
        val now = System.currentTimeMillis()
        return byGender.entries.sortedBy { it.key }.mapIndexed { index, (gender, voices) ->
            val name = "音色资料 · $gender"
            val existed = name in oldNames
            val group = ReadAloudSpeakerGroup(name=name, enabled=false, createdAt=now, updatedAt=now,
                castingGender=when(gender) { "男声" -> "male"; "女声" -> "female"; "中性" -> "neutral"; else -> "auto" })
            val snapshot = KnowledgeStore.VoiceGroupSnapshot(group, voices.distinctBy { it.voice.key }.mapIndexed { order, entry ->
                SpeechVoiceGroupRepository.itemFromOption(0,entry.option,order,now)
            })
            val changes = if (existed) emptyList() else listOf(store.groupChange(snapshot))
            KnowledgeWorkflow.Row("group:$index",name,"${voices.size} 种可用音色",
                if(existed) "UNCHANGED" else "ADD",
                if(existed) "已有同名分组，不覆盖" else "新增后保持停用；可在发言人分组中启用与调整。",
                voices.map { it.option.speakerName + " · " + it.option.engineName },
                changes=changes,defaultSelected=false)
        }
    }

    /** New group preview from an explicit selection in a verified saved/cache
     * snapshot. Existing named groups are not overwritten; neither voices nor
     * groups are enabled by this operation. Host owns the exact commit lease. */
    fun recommendedGroupRows(
        catalog: List<KnowledgeVoiceCatalog.Entry>, selectedVoiceKeys: Set<String>
    ): List<KnowledgeWorkflow.Row> {
        val store = KnowledgeStore.instance
        val oldNames = appDb.readAloudSpeakerGroupDao.groups().map { it.name }.toSet()
        val entries = catalog.groupBy { it.voice.key }
        val drafts = KnowledgeVoiceGroupRules.plan(catalog.map { it.voice }, selectedVoiceKeys)
        val now = System.currentTimeMillis()
        return drafts.mapIndexed { index, draft ->
            val voices = draft.voiceKeys.map { key ->
                requireNotNull(entries[key]?.distinct()?.singleOrNull()?.takeIf { it.voice.available })
            }
            val existed = draft.name in oldNames
            val group = ReadAloudSpeakerGroup(name = draft.name, enabled = false,
                createdAt = now, updatedAt = now, castingGender = draft.castingGender)
            val snapshot = KnowledgeStore.VoiceGroupSnapshot(group, voices.mapIndexed { order, entry ->
                SpeechVoiceGroupRepository.itemFromOption(0, entry.option, order, now)
            })
            KnowledgeWorkflow.Row("group:recommended:$index", draft.name, "${voices.size} 种可用音色",
                if (existed) "UNCHANGED" else "ADD",
                if (existed) "已有同名分组，不覆盖" else "仅创建停用分组；请确认后手动启用",
                voices.map { it.option.speakerName + " · " + it.option.engineName },
                changes = if (existed) emptyList() else listOf(store.groupChange(snapshot)),
                defaultSelected = false)
        }
    }

    fun linkedRows(catalog: List<KnowledgeVoiceCatalog.Entry>): List<KnowledgeWorkflow.Row> {
        val store=KnowledgeStore.instance
        val local=catalog.associateBy { it.voice.key }
        val manual=KnowledgeVoiceCatalog.manualTagRecords()
        val adaptedIds = mutableSetOf<String>()
        val linked=store.records(KnowledgeStore.VOICE_REVIEW,KnowledgeStore.GLOBAL_SCOPE).mapNotNull { row ->
            val link=runCatching { GSON.fromJson(row.payload,KnowledgeVoiceLink::class.java) }.getOrNull() ?: return@mapNotNull null
            val entry=local[link.localKey]?.takeIf { KnowledgeVoiceCatalog.sameIdentity(link.localIdentity,it.voice.hint) }
            if (entry?.voice?.available == true) adaptedIds += "linked:${row.id}"
            val review=link.review
            val detail=listOf(review.gender,review.age,review.style,review.quality,review.scenes.joinToString("、"),
                review.tags.joinToString("、"),"来源：${link.sourceName}（外部测评，非本机实测）",
                review.metrics.entries.joinToString("\n") { "${it.key}：${it.value}" }).filter(String::isNotBlank)
            val deletion=KnowledgeStore.Change(store.recordTarget(row),GSON.toJson(row),null)
            val tag=entry?.let { value -> manual.firstOrNull { it.second.localKey==value.voice.key &&
                KnowledgeVoiceCatalog.sameIdentity(it.second.localIdentity,value.voice.hint) }?.second?.tags.orEmpty().joinToString("、") }
            KnowledgeWorkflow.Row("linked:${row.id}",entry?.option?.speakerName ?: review.voice.displayName.ifBlank { review.voice.voiceId },
                if(entry!=null) entry.option.engineName else "本机音色缺失或身份变化",
                if(entry!=null) "REVIEW" else "MISSING",detail.joinToString("\n"),
                review.evidence.map { listOf(it.source,it.location,it.url).filter(String::isNotBlank).joinToString(" · ") },
                voiceOptions=entry?.let { listOf(KnowledgeWorkflow.Option("voice:${it.voice.key}",it.option.speakerName,it.option.engineName)) }.orEmpty(),
                changes=listOf(deletion),defaultSelected=false,manualTags=tag)
        }
        val linkedKeys=store.records(KnowledgeStore.VOICE_REVIEW,KnowledgeStore.GLOBAL_SCOPE).mapNotNull {
            runCatching { GSON.fromJson(it.payload,KnowledgeVoiceLink::class.java).localKey }.getOrNull()
        }.toSet()
        val rows = linked + manual.filterNot { it.second.localKey in linkedKeys }.map { (record,value) ->
            val entry=local[value.localKey]?.takeIf { KnowledgeVoiceCatalog.sameIdentity(value.localIdentity,it.voice.hint) }
            if (entry?.voice?.available == true) adaptedIds += "tags:${record.id}"
            KnowledgeWorkflow.Row("tags:${record.id}",entry?.option?.speakerName ?: value.localIdentity.displayName,
                "本机人工标签",if(entry==null) "MISSING" else "REVIEW",
                "人工标签：${value.tags.joinToString("、")}；没有外部测评数据。",
                changes=listOf(KnowledgeStore.Change(store.recordTarget(record),GSON.toJson(record),null)),
                defaultSelected=false,manualTags=entry?.let { value.tags.joinToString("、") })
        }
        return adaptationOrder(rows) { row ->
            adaptationPriority(row.id in adaptedIds, false)
        }
    }

    fun manualTagChange(rowId:String, text:String, catalog:List<KnowledgeVoiceCatalog.Entry>): KnowledgeStore.Change? {
        val store=KnowledgeStore.instance
        val record=store.recordById(rowId.substringAfter(':')) ?: return null
        val (key,identity)=when(record.kind) {
            KnowledgeStore.VOICE_REVIEW -> GSON.fromJson(record.payload,KnowledgeVoiceLink::class.java).let { it.localKey to it.localIdentity }
            KnowledgeStore.VOICE_TAGS -> GSON.fromJson(record.payload,KnowledgeManualVoiceTags::class.java).let { it.localKey to it.localIdentity }
            else -> return null
        }
        require(catalog.any { it.voice.key==key && it.voice.available && KnowledgeVoiceCatalog.sameIdentity(identity,it.voice.hint) }) {
            "本机音色身份已变化，不能修改标签"
        }
        val tags=text.split("、","，",",",";","；","\n").map(String::trim).filter(String::isNotBlank).map { it.take(100) }.distinct().take(30)
        val id=KnowledgeVoiceCatalog.manualTagId(key,identity)
        val old=store.recordById(id)
        if(tags.isEmpty()) return old?.let { KnowledgeStore.Change(store.recordTarget(it),GSON.toJson(it),null) }
        val next=KnowledgeStore.record(KnowledgeStore.VOICE_TAGS,KnowledgeStore.GLOBAL_SCOPE,id,KnowledgeManualVoiceTags(key,identity,tags))
        if(old!=null && KnowledgeStore.equalSnapshot(old.payload,next.payload)) return null
        return store.recordChange(next,old)
    }

    fun reviewRows(
        draft: KnowledgeDraft,
        decisions: List<ReviewDecision>,
        catalog: List<KnowledgeVoiceCatalog.Entry>,
        choices: Map<Int, ReviewChoice> = emptyMap()
    ): List<KnowledgeWorkflow.Row> {
        val local = catalog.filter { it.voice.available }.associateBy { it.voice.key }
        val store = KnowledgeStore.instance
        // Only currently usable, identity-validated saved links count as completed adaptation.
        // Read and index records once; never alter the selected choices or existing mappings.
        fun usable(key: String, identity: KnowledgeVoiceHint): Boolean =
            savedAssociationUsable(local[key]?.voice, identity)
        val savedReviews = store.records(KnowledgeStore.VOICE_REVIEW, KnowledgeStore.GLOBAL_SCOPE)
            .mapNotNull { row -> runCatching { GSON.fromJson(row.payload, KnowledgeVoiceLink::class.java) }.getOrNull() }
            .filter { usable(it.localKey, it.localIdentity) }
            .groupBy { it.review.voice.voiceId.trim() }
        val savedMappings = store.records(KnowledgeStore.MAPPING, KnowledgeStore.GLOBAL_SCOPE)
            .mapNotNull { row -> runCatching { GSON.fromJson(row.payload, Replacement::class.java) }.getOrNull() }
            .filter { usable(it.localKey, it.localIdentity) }
            .groupBy { it.externalVoice.voiceId.trim() }
        val rows = decisions.mapNotNull { decision ->
            val review = draft.voiceReviews.getOrNull(decision.index) ?: return@mapNotNull null
            val hint = review.voice
            val alreadyAdapted = savedReviews[hint.voiceId.trim()].orEmpty().any {
                sameExternal(hint, it.review.voice, it.sourceName == draft.sourceName)
            } || savedMappings[hint.voiceId.trim()].orEmpty().any {
                sameExternal(hint, it.externalVoice, it.source == draft.sourceName)
            }
            val id = "review:${decision.index}"
            val keys = decision.candidateKeys.distinct().filter { it in local }
            fun canConfirm(key: String): Boolean {
                val localVoice = local[key]?.voice ?: return false
                if (decision.status !in setOf("EXACT", "AMBIGUOUS")) return false
                val actual = localVoice.hint
                return (KnowledgeVoiceMatcher.baseIdentity(hint, actual) ||
                    localVoice.confirmedIdentities.any { KnowledgeVoiceMatcher.baseIdentity(hint, it) &&
                        KnowledgeVoiceMatcher.qualification(hint, it) == null }) &&
                    KnowledgeVoiceMatcher.qualification(hint, actual) == null
            }
            val choice = choices[decision.index]?.takeIf { it.localKey in keys && (!it.confirmIdentity || canConfirm(it.localKey)) }
                ?: decision.exactKey?.takeIf { decision.status == "EXACT" && it in keys && canConfirm(it) }
                    ?.let { ReviewChoice(it, true) }
            val entry = choice?.let { local[it.localKey] }
            val changes = mutableListOf<KnowledgeStore.Change>()
            if (entry != null && choice != null) {
                if (choice.confirmIdentity) {
                    val candidateRecord = KnowledgeVoiceCatalog.reviewRecord(entry, review, draft.sourceName)
                    val old = store.recordById(candidateRecord.id)
                    val oldLink = old?.let { runCatching { GSON.fromJson(it.payload, KnowledgeVoiceLink::class.java) }.getOrNull() }
                    val newLink = GSON.fromJson(candidateRecord.payload, KnowledgeVoiceLink::class.java)
                    if (oldLink == null || oldLink.copy(confirmedAt = 0) != newLink.copy(confirmedAt = 0)) {
                        changes += store.recordChange(candidateRecord, old)
                    }
                } else {
                    // Similar replacements are NOT assigned the imported measurement or identity.
                    val replacement = Replacement(hint, entry.voice.key, KnowledgeVoiceCatalog.identity(entry.option), draft.sourceName)
                    val recordId = KnowledgeStore.stableRecordId(KnowledgeStore.MAPPING, KnowledgeStore.GLOBAL_SCOPE,
                        draft.sourceName, hint.engine, hint.voiceId, hint.displayName, entry.voice.key)
                    val row = KnowledgeStore.record(KnowledgeStore.MAPPING, KnowledgeStore.GLOBAL_SCOPE, recordId, replacement)
                    val old = store.recordById(recordId)
                    if (old == null || !KnowledgeStore.equalSnapshot(old.payload, row.payload)) {
                        changes += store.recordChange(row, old)
                    }
                }
            }
            val options = keys.flatMap { key ->
                val option = local.getValue(key).option
                val label = option.speakerName.ifBlank { option.engineName }
                val subtitle = listOf(option.engineName, option.toneID).filter(String::isNotBlank).joinToString(" · ")
                listOfNotNull(
                    KnowledgeWorkflow.Option("same:$key", "$label（确认同一音色）", subtitle).takeIf { canConfirm(key) },
                    KnowledgeWorkflow.Option("similar:$key", "$label（仅作相似替代）", subtitle)
                )
            }
            val status = when {
                changes.isNotEmpty() && choice?.confirmIdentity == true -> "MERGE"
                changes.isNotEmpty() -> "REVIEW"
                choice != null -> "UNCHANGED"
                else -> decision.status
            }
            adaptationPriority(alreadyAdapted, entry != null) to KnowledgeWorkflow.Row(id, hint.displayName.ifBlank { hint.voiceId },
                listOf(hint.engine, hint.voiceId, review.gender, review.age, review.style).filter(String::isNotBlank).joinToString(" · "),
                status, decision.reason + if (choice?.confirmIdentity == false) "\n仅保存替代映射，不转移测评数据。" else "",
                review.evidence.map { listOf(it.source, it.location, it.url).filter(String::isNotBlank).joinToString(" · ") },
                options = options, changes = changes, defaultSelected = changes.isNotEmpty())
        }
        return adaptationOrder(rows) { it.first }.map { it.second }
    }

    /** Raw unknown/legacy bindings are never treated as empty. Reassignment needs a verified
     * current binding and a separate explicit choice; manual-default remains locked. */
    internal fun canCastRole(role: BookCharacter, existingVerified: Boolean, explicitReassign: Boolean): Boolean =
        BookCharacter.validEntityUuid(role.entityUuid) &&
            (role.mayAutoAssignVoice() ||
                (role.voiceBindingPolicy == BookCharacter.VOICE_BINDING_LEGACY &&
                    role.speechRouteJson.isNotBlank() && existingVerified && explicitReassign))

    /** New UI mode admission. No imported label or unverified route can grant
     * replacement rights. A legacy blank-source but verified binding may be
     * changed only after an exact per-role explicit choice. */
    internal fun castAccess(
        role: BookCharacter, existingVerified: Boolean, mode: KnowledgeCastingMode,
        autoSelected: Boolean = false, explicitChoice: Boolean = false
    ): KnowledgeCastAccess = KnowledgeCastingPolicyRules.evaluate(
        validIdentity = BookCharacter.validEntityUuid(role.entityUuid),
        legacyPolicy = role.voiceBindingPolicy == BookCharacter.VOICE_BINDING_LEGACY,
        manualDefault = role.voiceBindingPolicy == BookCharacter.VOICE_BINDING_MANUAL_DEFAULT,
        blankRoute = role.mayAutoAssignVoice(), existingVerified = existingVerified,
        source = SpeechRoute.fromJson(role.speechRouteJson).source, mode = mode,
        autoSelected = autoSelected, explicitChoice = explicitChoice
    )

    /** Exact full-book identity/occupancy, including rows outside the selected changes. */
    internal fun requireSameCastingRows(expected: List<BookCharacter>, actual: List<BookCharacter>) {
        check(expected.all { BookCharacter.validEntityUuid(it.entityUuid) } &&
            expected.sortedBy { it.id } == actual.sortedBy { it.id }) {
            "角色资料或配音占用已变化，请重新预览。"
        }
    }

    internal fun requireSameCastingMetadata(expected: List<KnowledgeRecord>, actual: List<KnowledgeRecord>) {
        check(expected.sortedBy { it.id } == actual.sortedBy { it.id }) {
            "角色或音色资料已变化，请重新预览。"
        }
    }

    fun castRows(
        bookKey: String,
        roles: List<BookCharacter>,
        decisions: List<CastDecision>,
        catalog: List<KnowledgeVoiceCatalog.Entry>,
        manualRoutes: Map<Long, String> = emptyMap(),
        reassign: Boolean = false,
        mode: KnowledgeCastingMode = if (reassign) KnowledgeCastingMode.REASSIGN_EXPLICIT else KnowledgeCastingMode.FILL_BLANKS,
        autoRoleIds: Set<Long> = emptySet()
    ): List<KnowledgeWorkflow.Row> {
        val local = KnowledgeVoiceCatalog.canonicalEntries(catalog).filter { it.voice.available }.associateBy { it.voice.key }
        require(roles.map { it.id }.distinct().size == roles.size &&
            decisions.map { it.roleId }.distinct().size == decisions.size &&
            decisions.map { it.roleId }.toSet() == roles.map { it.id }.toSet()) {
            "角色预览身份冲突，请重新核对。"
        }
        val byId = roles.associateBy { it.id }
        if (mode == KnowledgeCastingMode.REASSIGN_AUTO) {
            require(reassign && autoRoleIds.all { id ->
                val role = byId[id] ?: return@all false
                val route = SpeechRoute.fromJson(role.speechRouteJson)
                val verified = route.isConfigured &&
                    route.engineType in setOf(SpeechRoute.ENGINE_SYSTEM, SpeechRoute.ENGINE_HTTP, SpeechRoute.ENGINE_PLUGIN) &&
                    SpeechVoiceGroupRepository.routeKey(route) in local
                id > 0 && castAccess(role, verified, mode, autoSelected = true).editable
            }) { "自动重配范围已变化，请重新预览。" }
        }
        val store = KnowledgeStore.instance
        return decisions.mapNotNull { decision ->
            val role = byId[decision.roleId] ?: return@mapNotNull null
            require(role.bookUrl == bookKey)
            val current = SpeechRoute.fromJson(role.speechRouteJson)
            val oldKey = current.takeIf { it.isConfigured }?.let(SpeechVoiceGroupRepository::routeKey)
            val existingVerified = oldKey != null && oldKey in local && current.engineType in setOf(
                SpeechRoute.ENGINE_SYSTEM, SpeechRoute.ENGINE_HTTP, SpeechRoute.ENGINE_PLUGIN)
            val explicit = manualRoutes[role.id]
            val keys = decision.candidateKeys.distinct().filter { it in local }
            val access = castAccess(role, existingVerified, mode, role.id in autoRoleIds,
                explicitChoice = explicit != null)
            val editable = access.editable
            val selected = decision.preferredKey?.takeIf {
                editable && !decision.preserve && it in keys &&
                    (mode != KnowledgeCastingMode.REASSIGN_EXPLICIT || it == explicit)
            }
            val target = selected?.let(local::get)
            val changed = target != null && selected != oldKey
            val alterations = if (changed && target != null) listOf(store.roleChange(bookKey,
                role.copy(speechRouteJson = target.route.copy(source = if (selected == explicit && mode != KnowledgeCastingMode.REASSIGN_AUTO)
                    SpeechRoute.SOURCE_MANUAL else SpeechRoute.SOURCE_AUTO).toJson(),
                    updatedAt = System.currentTimeMillis()), role))
            else emptyList()
            val oldLabel = oldKey?.let { local[it]?.option?.speakerName ?: "原音色（未在可用目录）" }
                ?: if (role.speechRouteJson.isNotBlank()) "原绑定（无法识别）"
                else if (role.voiceBindingPolicy == BookCharacter.VOICE_BINDING_MANUAL_DEFAULT) "已锁定默认音色" else "未分配"
            val newLabel = target?.option?.speakerName ?: oldLabel
            val canOffer = mode != KnowledgeCastingMode.REASSIGN_AUTO &&
                castAccess(role, existingVerified, mode, role.id in autoRoleIds,
                    explicitChoice = mode == KnowledgeCastingMode.REASSIGN_EXPLICIT).editable
            KnowledgeWorkflow.Row("cast:${role.id}", role.name, "$oldLabel → $newLabel",
                when { changed -> "MERGE"; decision.preserve || !editable -> "UNCHANGED"; keys.isEmpty() -> "MISSING"; else -> "REVIEW" },
                if (!editable && !canOffer) access.label else decision.reason, voiceOptions = keys.filter { canOffer }.map { key ->
                    val option = local.getValue(key).option
                    KnowledgeWorkflow.Option(key, option.speakerName.ifBlank { option.engineName },
                        listOf(option.engineName, option.toneID).filter(String::isNotBlank).joinToString(" · "))
                }, changes = alterations, defaultSelected = changed)
        }
    }
}
