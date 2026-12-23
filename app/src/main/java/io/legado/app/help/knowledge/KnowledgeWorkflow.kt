package io.legado.app.help.knowledge

import io.legado.app.data.appDb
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

    fun roleRows(bookKey: String, draft: KnowledgeDraft, manualMatches: Map<Int, Long> = emptyMap(),
                 voiceOverrides: Map<Int, SpeechRoute> = emptyMap()): List<Row> {
        val store = KnowledgeStore.instance
        val dao = appDb.bookCharacterDao
        val chars = dao.characters(bookKey)
        val relations = dao.relations(bookKey)
        val localById = chars.associateBy { it.id }
        val aliasByName = roleMeta(bookKey).groupBy { it.name }
        val aliases = chars.associate { role -> role.id to aliasByName[role.name].orEmpty().flatMap {
            it.role.aliases
        }.distinct() }
        val plan = KnowledgeRolePlanner.plan(bookKey, draft, chars, relations, aliases, manualMatches)
        val names = mutableMapOf<String, String>()
        val required = mutableMapOf<String, String>()
        val rows = mutableListOf<Row>()
        val now = System.currentTimeMillis()
        val source = draft.sourceName.ifBlank { "导入资料" }
        for (decision in plan.roles) {
            val id = "role:${decision.index}"
            val current = decision.current
            val proposed = decision.proposed
            val sourceRole = decision.source
            val status = decision.status.name
            val rowChanges = mutableListOf<KnowledgeStore.Change>()
            val canMerge = status in setOf("ADD", "MERGE", "UNCHANGED") && proposed != null
            if (canMerge && proposed != null) {
                val value = voiceOverrides[decision.index]?.let { proposed.copy(speechRouteJson = it.toJson()) } ?: proposed
                decision.key?.let { key ->
                    names[key] = value.name
                    if (current == null) required[key] = id
                }
                val normalized = value.copy(bookUrl = bookKey, createdAt = current?.createdAt ?: now,
                    updatedAt = current?.updatedAt ?: value.updatedAt)
                if (current == null || KnowledgeStore.roleJson(current) != KnowledgeStore.roleJson(normalized)) {
                    rowChanges += store.roleChange(bookKey, normalized.copy(updatedAt = now), current)
                }
                val metadata = KnowledgeRoleMetadata(bookKey, value.name, sourceRole, source, draft.book.coverage)
                val recordId = KnowledgeStore.stableRecordId(KnowledgeStore.ROLE_META, bookKey, value.name, source)
                val old = store.recordById(recordId)
                val row = KnowledgeStore.record(KnowledgeStore.ROLE_META, bookKey, recordId, metadata, now)
                if (old == null || !KnowledgeStore.equalSnapshot(old.payload, row.payload)) rowChanges += store.recordChange(row, old)
            } else if (current != null) {
                decision.key?.let { names[it] = current.name }
            }
            val options = decision.candidateIds.mapNotNull { candidate ->
                localById[candidate]?.let { Option(it.id.toString(), it.name, it.identity.take(120)) }
            }
            val voiceHint = sourceRole.voice?.let { it.displayName.ifBlank { it.voiceId } }.orEmpty()
            rows += Row(id, sourceRole.name, listOf(sourceRole.gender, sourceRole.age, sourceRole.group,
                voiceHint.takeIf { it.isNotBlank() }?.let { "推荐音色：$it" }.orEmpty()).filter { it.isNotBlank() }.joinToString(" · "),
                status, decision.conflicts.joinToString("；"), sourceRole.evidence.map(::evidenceLabel),
                options = options, changes = rowChanges, defaultSelected = canMerge && rowChanges.isNotEmpty())
        }
        // Existing characters can be referenced even when they are not in an imported role list.
        chars.forEach { names.putIfAbsent("local:${it.id}", it.name) }
        for (decision in plan.relations) {
            val sourceRel = decision.source
            val id = "relation:${decision.index}"
            val fromName = decision.fromKey?.let(names::get)
            val toName = decision.toKey?.let(names::get)
            val status = decision.status.name
            val rowChanges = mutableListOf<KnowledgeStore.Change>()
            val canMerge = decision.reason != "重复关系" && status in setOf("ADD", "MERGE", "UNCHANGED") &&
                fromName != null && toName != null && fromName != toName
            if (canMerge && fromName != null && toName != null) {
                val name = sourceRel.name.trim()
                if (name.isNotBlank()) {
                    val existing = decision.existing
                    if (existing == null && status == "ADD") {
                        val description = listOf(sourceRel.description,
                            sourceRel.evidence.map(::evidenceLabel).filter { it.isNotBlank() }.take(3)
                                .joinToString("\n")).filter { it.isNotBlank() }.joinToString("\n").take(2000)
                        val row = BookCharacterRelation(bookUrl = bookKey, relationName = name,
                            relationType = sourceRel.type, description = description,
                            strength = sourceRel.strength?.coerceIn(0, 100) ?: 50, updatedAt = now)
                        rowChanges += store.relationChange(bookKey, fromName, toName, row)
                    }
                    val meta = KnowledgeRelationMetadata(bookKey, fromName, toName, sourceRel, source, draft.book.coverage)
                    val recordId = KnowledgeStore.stableRecordId(KnowledgeStore.RELATION_META, bookKey, fromName, toName, name, source)
                    val old = store.recordById(recordId)
                    val row = KnowledgeStore.record(KnowledgeStore.RELATION_META, bookKey, recordId, meta, now)
                    if (old == null || !KnowledgeStore.equalSnapshot(old.payload, row.payload)) rowChanges += store.recordChange(row, old)
                }
            }
            rows += Row(id, "${fromName ?: sourceRel.from} → ${toName ?: sourceRel.to}",
                sourceRel.name, status, decision.reason, sourceRel.evidence.map(::evidenceLabel),
                changes = rowChanges, dependencies = listOfNotNull(decision.fromKey?.let(required::get), decision.toKey?.let(required::get)).toSet(),
                defaultSelected = canMerge && rowChanges.isNotEmpty())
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
