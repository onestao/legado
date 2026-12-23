package io.legado.app.help.knowledge

import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.BookCharacterRelation
import io.legado.app.help.character.BookCharacterProfileMeta
import java.util.Locale

/** Candidate-only planning; never touches DAOs, voices, or user data. */
object KnowledgeRolePlanner {
    enum class Status { ADD, MERGE, UNCHANGED, CONFLICT, UNRESOLVED }

    data class RoleDecision(
        val index: Int,
        val source: KnowledgeRole,
        val key: String?,
        val status: Status,
        val current: BookCharacter? = null,
        val proposed: BookCharacter? = null,
        val conflicts: List<String> = emptyList(),
        val candidateIds: List<Long> = emptyList()
    )

    data class RelationDecision(
        val index: Int,
        val source: KnowledgeRelation,
        val fromKey: String?,
        val toKey: String?,
        val status: Status,
        val existing: BookCharacterRelation? = null,
        val reason: String = ""
    )

    data class Plan(
        val roles: List<RoleDecision>,
        val relations: List<RelationDecision>,
        val issues: List<KnowledgeIssue> = emptyList()
    )

    fun plan(
        bookKey: String,
        draft: KnowledgeDraft,
        existing: List<BookCharacter>,
        existingRelations: List<BookCharacterRelation>,
        confirmedAliases: Map<Long, List<String>> = emptyMap(),
        manualMatches: Map<Int, Long> = emptyMap(),
        targetBook: KnowledgeBook? = null,
        allowBookMismatch: Boolean = false,
        confirmedEvidenceMatches: Map<String, Set<Long>> = emptyMap()
    ): Plan {
        require(bookKey.isNotBlank())
        val strict = draft.analysisKind == "chapter_ai"
        val local = existing.filter { it.bookUrl == bookKey && it.id > 0 }.associateBy { it.id }
        val byName = local.values.groupBy { normalized(it.name) }
        val aliasToIds = mutableMapOf<String, MutableSet<Long>>()
        for ((id, aliases) in confirmedAliases) if (id in local) {
            for (alias in aliases.map(::normalized).filter(String::isNotBlank)) aliasToIds.getOrPut(alias) { mutableSetOf() }.add(id)
        }
        val roles = draft.roles
        val duplicateIds = roles.map { normalized(it.externalId) }.filter(String::isNotBlank)
            .groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        val duplicateNames = roles.map { normalized(it.name) }.filter(String::isNotBlank)
            .groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        val uncertainIds = draft.identityLinks.filter { it.kind == "uncertain" }
            .flatMap { listOf(it.from,it.to) }.toSet()
        val mismatch = targetBook?.let { target ->
            listOf(draft.book.title to target.title, draft.book.author to target.author, draft.book.edition to target.edition)
                .any { (a,b) -> a.isNotBlank() && b.isNotBlank() && normalized(a) != normalized(b) }
        } == true && !allowBookMismatch
        val decisions = roles.mapIndexed { index, role ->
            val name = normalized(role.name)
            val ext = normalized(role.externalId)
            val nameIds = byName[name].orEmpty().map { it.id }
            val aliasIds = aliasToIds[name].orEmpty()
            val attestedAliases = if (strict) role.aliases.map(::normalized).flatMap {
                byName[it].orEmpty().map { c -> c.id } + aliasToIds[it].orEmpty()
            } else emptyList()
            val evidenceIds = confirmedEvidenceMatches[role.externalId].orEmpty().filter { it in local }
            val candidates = (nameIds + aliasIds + attestedAliases + evidenceIds).distinct().sorted()
            val manual = manualMatches[index]
            fun conflict(reason: String) = RoleDecision(index, role, null, Status.CONFLICT,
                conflicts = listOf(reason), candidateIds = candidates)
            if (mismatch) return@mapIndexed conflict("资料书籍与当前书籍不一致，请先确认版本")
            if (role.name.isBlank()) return@mapIndexed conflict("缺少角色名称")
            if (strict && role.externalId in uncertainIds && manual == null)
                return@mapIndexed conflict("同人证据存在矛盾，需人工确认")
            if (strict && KnowledgeIdentityResolver.generic(role.name) && manual == null)
                return@mapIndexed conflict("仅有称谓，人物身份尚未确认")
            if (ext.isNotBlank() && ext in duplicateIds) return@mapIndexed conflict("资料角色 ID 重复")
            if (name in duplicateNames && manual == null) return@mapIndexed conflict("资料角色重名")
            if (manual != null && manual !in local && manual != 0L) return@mapIndexed conflict("手动匹配角色已不存在")
            if (manual == 0L && (nameIds.isNotEmpty() || name in duplicateNames)) return@mapIndexed conflict("同名角色已存在，不能新增")
            if (manual == null && candidates.size > 1) return@mapIndexed conflict("名称或已确认别名存在歧义")
            val id = manual?.takeIf { it > 0 } ?: if (manual == 0L) null else candidates.singleOrNull()
            val current = id?.let(local::get)
            if (strict && current != null && manual == null && current.id !in aliasIds &&
                current.id !in attestedAliases && current.id !in evidenceIds &&
                !(role.identity.isNotBlank() && normalized(role.identity) == normalized(current.identity))) {
                return@mapIndexed conflict("本机存在同名角色，但缺少可证明为同一人物的资料，请确认匹配")
            }
            if (current == null) {
                val added = BookCharacter(bookUrl = bookKey, name = role.name.trim(),
                    gender = BookCharacter.normalizeGender(role.gender), identity = role.identity.trim(),
                    biography = role.description.trim(),
                    attributes = BookCharacterProfileMeta.mergeAgeIntoAttributes(role.age, ""),
                    roleLevel = when (role.roleType) {
                        "主角" -> BookCharacter.ROLE_MAIN
                        "主要角色", "重要角色", "重要配角", "核心配角" -> BookCharacter.ROLE_IMPORTANT
                        else -> BookCharacter.ROLE_NORMAL
                    }, source = "knowledge_import", createdAt = 0L, updatedAt = 0L)
                return@mapIndexed RoleDecision(index, role, "new:$index", Status.ADD, proposed = added)
            }
            val changes = mutableListOf<String>()
            fun merge(field: String, before: String, after: String, identityCritical: Boolean = false): String {
                if (after.isBlank()) return before
                if (before.isBlank()) return after.trim()
                // Identity, age and biography evolve. In chapter mode their evidence remains
                // in metadata; never overwrite a manually maintained value or block the person.
                if (normalized(before) != normalized(after) && (!strict || identityCritical)) changes += field
                return before
            }
            val age = BookCharacterProfileMeta.ageOf(current)
            val mergedAge = merge("年龄", age, role.age)
            val proposed = current.copy(
                gender = merge("性别", current.gender, BookCharacter.normalizeGender(role.gender), true),
                identity = merge("身份", current.identity, role.identity),
                biography = merge("简介", current.biography, role.description),
                attributes = if (age != mergedAge) BookCharacterProfileMeta.mergeAgeIntoAttributes(mergedAge, current.attributes) else current.attributes
            )
            RoleDecision(index, role, "local:${current.id}",
                if (changes.isNotEmpty()) Status.CONFLICT else if (proposed == current) Status.UNCHANGED else Status.MERGE,
                current, proposed, changes, candidates)
        }.toMutableList()
        // Two source rows cannot implicitly update the same local character.
        val duplicateKeys = decisions.mapNotNull { it.key }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        for (i in decisions.indices) if (decisions[i].key?.let { it in duplicateKeys } == true) {
            val row = decisions[i]
            decisions[i] = row.copy(status = Status.CONFLICT, key = null, conflicts = row.conflicts + "多个来源角色指向同一本机角色")
        }

        val references = mutableMapOf<String, MutableSet<String>>()
        fun ref(raw: String, key: String) {
            normalized(raw).takeIf(String::isNotBlank)?.let { references.getOrPut(it) { mutableSetOf() }.add(key) }
        }
        local.values.forEach { c ->
            ref(c.name, "local:${c.id}")
            confirmedAliases[c.id].orEmpty().forEach { ref(it, "local:${c.id}") }
        }
        val blockedTokens = mutableSetOf<String>()
        decisions.forEach { d ->
            val tokens = if (strict) listOf(d.source.externalId)
                else listOf(d.source.externalId, d.source.name) + d.source.aliases
            val key = d.key
            if (key == null || d.status == Status.CONFLICT) {
                blockedTokens.addAll(tokens.map(::normalized).filter(String::isNotBlank))
            } else {
                tokens.forEach { ref(it, key) }
            }
        }
        fun resolve(token: String): String? {
            val value = normalized(token)
            return if (value.isBlank() || value in blockedTokens) null else references[value]?.singleOrNull()
        }
        val existingEdges = existingRelations.filter { it.bookUrl == bookKey && it.fromCharacterId in local && it.toCharacterId in local }
            .associateBy { Triple("local:${it.fromCharacterId}", "local:${it.toCharacterId}", normalized(it.relationName)) }
        val seen = mutableMapOf<Triple<String, String, String>, KnowledgeRelation>()
        val relations = draft.relations.mapIndexed { i, source ->
            val from = resolve(source.from)
            val to = resolve(source.to)
            val name = normalized(source.name)
            when {
                mismatch -> RelationDecision(i, source, from, to, Status.CONFLICT, reason = "资料书籍不一致")
                from == null || to == null -> RelationDecision(i, source, from, to, Status.UNRESOLVED, reason = "关系端点缺失或有歧义")
                from == to || name.isBlank() -> RelationDecision(i, source, from, to, Status.UNRESOLVED, reason = "关系名称为空或端点相同")
                else -> {
                    val key = Triple(from, to, name)
                    val old = existingEdges[key]
                    val previous = seen.putIfAbsent(key, source)
                    if (previous != null) {
                        val differs = listOf(previous.type to source.type, previous.description to source.description)
                            .any { (a,b) -> a.isNotBlank() && b.isNotBlank() && normalized(a) != normalized(b) }
                            || (previous.strength != null && source.strength != null && previous.strength != source.strength)
                        RelationDecision(i, source, from, to, if (differs) Status.CONFLICT else Status.UNCHANGED,
                            old, if (differs) "同一关系有不同来源资料" else "重复关系")
                    }
                    else if (old == null) RelationDecision(i, source, from, to, Status.ADD)
                    else {
                        val conflict = !strict && (listOf(old.relationType to source.type, old.description to source.description)
                            .any { (a,b) -> a.isNotBlank() && b.isNotBlank() && normalized(a) != normalized(b) }
                            || (source.strength != null && source.strength != old.strength))
                        RelationDecision(i, source, from, to, if (conflict) Status.CONFLICT else Status.UNCHANGED,
                            old, if (conflict) "已有关系资料不同，需选择保留或更新" else "关系已存在")
                    }
                }
            }
        }
        return Plan(decisions, relations, draft.issues)
    }

    private fun normalized(value: String): String = value.trim().lowercase(Locale.ROOT)
}
