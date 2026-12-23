package io.legado.app.help.knowledge

import io.legado.app.data.appDb
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.BookCharacterRelation
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.utils.GSON

/**
 * Converts read-only candidate decisions to per-row, selectable, stable mutation plans.
 * The UI never writes role/voice data directly. The confirmed batch is validated again by KnowledgeStore.
 */
object KnowledgeWorkflow {
    data class Option(val id: String, val title: String, val subtitle: String = "")
    data class Row(
        val id: String,
        val title: String,
        val subtitle: String,
        val status: String,
        val details: String = "",
        val evidence: List<String> = emptyList(),
        val options: List<Option> = emptyList(),
        val voiceOptions: List<Option> = emptyList(),
        val changes: List<KnowledgeStore.Change> = emptyList(),
        val dependencies: Set<String> = emptySet(),
        val defaultSelected: Boolean = changes.isNotEmpty(),
        val manualTags: String? = null
    )

    fun roleMeta(bookKey: String): List<KnowledgeRoleMetadata> =
        KnowledgeStore.instance.records(KnowledgeStore.ROLE_META, bookKey).mapNotNull {
            runCatching { GSON.fromJson(it.payload, KnowledgeRoleMetadata::class.java) }.getOrNull()
        }

    fun relationMeta(bookKey: String): List<KnowledgeRelationMetadata> =
        KnowledgeStore.instance.records(KnowledgeStore.RELATION_META, bookKey).mapNotNull {
            runCatching { GSON.fromJson(it.payload, KnowledgeRelationMetadata::class.java) }.getOrNull()
        }

    fun roleRows(bookKey: String, input: KnowledgeDraft, manualMatches: Map<Int, Long> = emptyMap(),
                 voiceOverrides: Map<Int, SpeechRoute> = emptyMap(), readCutoff: Int? = null): List<Row> {
        val draft = KnowledgeIdentityResolver.resolve(input)
        val strict = draft.analysisKind == "chapter_ai"
        // Until the legacy reading/graph presentation supports historical projections, never
        // write facts from unread chapters into its globally visible character/relation rows.
        fun eligible(evidence: List<KnowledgeEvidence>): Boolean = !strict ||
            (readCutoff != null && evidence.isNotEmpty() && evidence.all {
                it.chapterIndex != null && it.chapterIndex in 0..readCutoff &&
                    it.startOffset != null && it.endOffset != null && it.endOffset > it.startOffset &&
                    it.spanId.isNotBlank()
            })
        val store = KnowledgeStore.instance
        val dao = appDb.bookCharacterDao
        val chars = dao.characters(bookKey)
        val relations = dao.relations(bookKey)
        val localById = chars.associateBy { it.id }
        val metadata = roleMeta(bookKey)
        val aliases = chars.associate { role -> role.id to metadata.filter {
            if (!it.entityUuid.isNullOrBlank()) it.entityUuid == role.entityUuid
            else !strict && it.name == role.name
        }.flatMap { meta ->
            if (strict) meta.role.assertions.orEmpty().filter {
                it.field == "alias" && it.factuality == "confirmed" && eligible(it.evidence.orEmpty()) &&
                    it.revealChapter?.let { chapter -> readCutoff != null && chapter <= readCutoff } == true
            }.map { it.value } else meta.role.aliases.orEmpty()
        }.distinct() }
        val sameEvidence = if (strict) {
            val idByUuid = chars.associate { it.entityUuid to it.id }
            fun evidenceKey(e: KnowledgeEvidence) = listOf(e.spanId,e.chapterIndex,e.startOffset,e.endOffset,e.excerpt)
            val evidenceIndex = mutableMapOf<List<Any?>, MutableSet<Long>>()
            metadata.forEach { meta ->
                val id = meta.entityUuid?.let(idByUuid::get) ?: return@forEach
                meta.role.evidence.orEmpty().filter { eligible(listOf(it)) }.forEach { old ->
                    evidenceIndex.getOrPut(evidenceKey(old)) { mutableSetOf() }.add(id)
                }
            }
            draft.roles.associate { role ->
                role.externalId to role.evidence.orEmpty().filter { eligible(listOf(it)) }
                    .flatMap { evidenceIndex[evidenceKey(it)].orEmpty() }.toSet()
            }
        } else emptyMap()
        val plan = KnowledgeRolePlanner.plan(bookKey, draft, chars, relations, aliases, manualMatches,
            confirmedEvidenceMatches = sameEvidence)
        val names = mutableMapOf<String, String>()
        val uuids = mutableMapOf<String, String>()
        val blocked = mutableSetOf<String>()
        val required = mutableMapOf<String, String>()
        val rows = mutableListOf<Row>()
        val now = System.currentTimeMillis()
        val source = draft.sourceName.ifBlank { "导入资料" }
        for (decision in plan.roles) {
            val id = "role:${decision.index}"
            val current = decision.current
            val proposed = decision.proposed
            val sourceRole = decision.source
            val inScope = eligible(sourceRole.evidence.orEmpty()) &&
                (!strict || sourceRole.assertions.orEmpty().filter { it.factuality == "confirmed" }
                    .all { eligible(it.evidence.orEmpty()) && it.revealChapter?.let { chapter ->
                        readCutoff != null && chapter <= readCutoff
                    } == true })
            val status = if (inScope) decision.status.name else "UNRESOLVED"
            val rowChanges = mutableListOf<KnowledgeStore.Change>()
            val canMerge = inScope && status in setOf("ADD", "MERGE", "UNCHANGED") && proposed != null
            if (!inScope) decision.key?.let(blocked::add)
            if (canMerge && proposed != null) {
                val base = voiceOverrides[decision.index]?.let { proposed.copy(speechRouteJson = it.toJson()) } ?: proposed
                val value = base.copy(entityUuid = current?.entityUuid ?: BookCharacter.newEntityUuid())
                decision.key?.let { key ->
                    names[key] = value.name
                    uuids[key] = value.entityUuid
                    if (current == null) required[key] = id
                }
                val normalized = value.copy(bookUrl = bookKey, createdAt = current?.createdAt ?: now,
                    updatedAt = current?.updatedAt ?: value.updatedAt)
                if (current == null || KnowledgeStore.roleJson(current) != KnowledgeStore.roleJson(normalized)) {
                    rowChanges += store.roleChange(bookKey, normalized.copy(updatedAt = now), current)
                }
                val recordId = KnowledgeStore.stableRecordId(KnowledgeStore.ROLE_META, bookKey, value.entityUuid, source)
                val old = store.recordById(recordId)
                val previous = old?.let { runCatching { GSON.fromJson(it.payload, KnowledgeRoleMetadata::class.java) }.getOrNull() }
                val merged = if (strict && previous != null && previous.entityUuid == value.entityUuid) {
                    sourceRole.copy(
                        evidence = (previous.role.evidence.orEmpty() + sourceRole.evidence).distinct(),
                        assertions = (previous.role.assertions.orEmpty() + sourceRole.assertions).distinct(),
                        aliases = (previous.role.aliases.orEmpty() + sourceRole.aliases).distinct()
                    )
                } else sourceRole
                val metadata = KnowledgeRoleMetadata(bookKey, value.name, merged, source, draft.book.coverage, value.entityUuid)
                val row = KnowledgeStore.record(KnowledgeStore.ROLE_META, bookKey, recordId, metadata, now)
                if (old == null || !KnowledgeStore.equalSnapshot(old.payload, row.payload)) rowChanges += store.recordChange(row, old)
            } else if (current != null) {
                decision.key?.let { names[it] = current.name; uuids[it] = current.entityUuid }
            }
            val options = decision.candidateIds.mapNotNull { candidate ->
                localById[candidate]?.let { Option(it.id.toString(), it.name, it.identity.take(120)) }
            }
            val voiceHint = sourceRole.voice?.let { it.displayName.ifBlank { it.voiceId } }.orEmpty()
            rows += Row(id, sourceRole.name, listOf(sourceRole.gender, sourceRole.age, sourceRole.group,
                voiceHint.takeIf { it.isNotBlank() }?.let { "推荐音色：$it" }.orEmpty()).filter { it.isNotBlank() }.joinToString(" · "),
                status, (decision.conflicts + if (inScope) emptyList() else listOf("有尚未读到或无法定位的证据，本次仅可查看，暂不写入角色档案")).joinToString("；"),
                sourceRole.evidence.map(::evidenceLabel),
                options = options, changes = rowChanges, defaultSelected = canMerge && rowChanges.isNotEmpty())
        }
        // Existing characters can be referenced even when they are not in an imported role list.
        chars.forEach { names.putIfAbsent("local:${it.id}", it.name); uuids.putIfAbsent("local:${it.id}", it.entityUuid) }
        val labels = draft.roles.associate { it.externalId to it.name }
        fun label(id: String): String = labels[id] ?: if (strict) "未确定人物" else id
        for (decision in plan.relations) {
            val sourceRel = decision.source
            val id = "relation:${decision.index}"
            val fromName = decision.fromKey?.let(names::get)
            val toName = decision.toKey?.let(names::get)
            val fromUuid = decision.fromKey?.let(uuids::get)
            val toUuid = decision.toKey?.let(uuids::get)
            val inScope = !strict || (sourceRel.factuality == "confirmed" &&
                eligible(sourceRel.evidence.orEmpty()) && sourceRel.revealChapter?.let {
                    readCutoff != null && it <= readCutoff
                } == true && decision.fromKey?.let { it !in blocked } == true &&
                    decision.toKey?.let { it !in blocked } == true)
            val status = if (inScope) decision.status.name else "UNRESOLVED"
            val rowChanges = mutableListOf<KnowledgeStore.Change>()
            val canMerge = decision.reason != "重复关系" && status in setOf("ADD", "MERGE", "UNCHANGED") &&
                fromName != null && toName != null && fromName != toName &&
                fromUuid != null && toUuid != null && fromUuid != toUuid
            if (canMerge && fromName != null && toName != null && fromUuid != null && toUuid != null) {
                val name = sourceRel.name.trim()
                if (name.isNotBlank()) {
                    val existing = decision.existing
                    if (existing == null && status == "ADD") {
                        val description = if (strict) sourceRel.description.take(2000) else listOf(sourceRel.description,
                            sourceRel.evidence.map(::evidenceLabel).filter { it.isNotBlank() }.take(3)
                                .joinToString("\n")).filter { it.isNotBlank() }.joinToString("\n").take(2000)
                        val row = BookCharacterRelation(bookUrl = bookKey, relationName = name,
                            relationType = sourceRel.type, description = description,
                            strength = sourceRel.strength?.coerceIn(0, 100) ?: 50, updatedAt = now)
                        rowChanges += store.relationChange(bookKey, fromName, toName, row,
                            fromEntityUuid = fromUuid, toEntityUuid = toUuid)
                    }
                    val recordId = KnowledgeStore.stableRecordId(KnowledgeStore.RELATION_META, bookKey, fromUuid, toUuid, name, source)
                    val old = store.recordById(recordId)
                    val previous = old?.let { runCatching { GSON.fromJson(it.payload, KnowledgeRelationMetadata::class.java) }.getOrNull() }
                    val combined = if (strict && previous != null && previous.fromEntityUuid == fromUuid && previous.toEntityUuid == toUuid) {
                        sourceRel.copy(
                            evidence = (previous.relation.evidence.orEmpty() + sourceRel.evidence).distinct(),
                            revealChapter = listOfNotNull(previous.relation.revealChapter, sourceRel.revealChapter).minOrNull()
                        )
                    } else sourceRel
                    val meta = KnowledgeRelationMetadata(bookKey, fromName, toName, combined, source, draft.book.coverage, fromUuid, toUuid)
                    val row = KnowledgeStore.record(KnowledgeStore.RELATION_META, bookKey, recordId, meta, now)
                    if (old == null || !KnowledgeStore.equalSnapshot(old.payload, row.payload)) rowChanges += store.recordChange(row, old)
                }
            }
            rows += Row(id, "${fromName ?: label(sourceRel.from)} → ${toName ?: label(sourceRel.to)}",
                sourceRel.name, status, if (inScope) decision.reason else "关系未核实、人物未确定或超出已读范围，仅供查看",
                sourceRel.evidence.map(::evidenceLabel),
                changes = rowChanges, dependencies = listOfNotNull(decision.fromKey?.let(required::get), decision.toKey?.let(required::get)).toSet(),
                defaultSelected = canMerge && rowChanges.isNotEmpty())
        }
        if (strict) draft.unconfirmedRelations.orEmpty().forEachIndexed { i, relation ->
            rows += Row("unconfirmed:$i", "${label(relation.from)} → ${label(relation.to)}", relation.name,
                "UNRESOLVED", "证据不足或正文仅提及传闻、否定等，不能作为已确认关系应用。",
                relation.evidence.orEmpty().map(::evidenceLabel), defaultSelected = false)
        }
        return rows
    }

    fun preview(title: String, scope: String, rows: List<Row>, selected: Set<String>): KnowledgeStore.Plan {
        val chosen = rows.filter { it.id in selected && it.changes.isNotEmpty() }
        require(chosen.all { selected.containsAll(it.dependencies) }) { "请同时选择该关系依赖的新角色，或暂时跳过关系" }
        return KnowledgeStore.instance.plan(title, scope, chosen.flatMap { it.changes })
    }

    private fun evidenceLabel(evidence: KnowledgeEvidence): String =
        listOf(evidence.source, evidence.chapter, evidence.location, evidence.url, evidence.excerpt.take(140))
            .filter { it.isNotBlank() }.distinct().joinToString(" · ")
}
