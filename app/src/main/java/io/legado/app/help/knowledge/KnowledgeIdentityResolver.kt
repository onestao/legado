package io.legado.app.help.knowledge

import java.text.Normalizer
import java.util.Locale

/**
 * Candidate-only identity resolution. Names are labels, not identities. In chapter AI mode
 * only independently verified SAME links can collapse mentions; DIFFERENT links prohibit
 * transitive collapse. Relation endpoints must be scoped mention IDs, never a guessed name.
 */
object KnowledgeIdentityResolver {
    private fun key(value: String) = Normalizer.normalize(value.trim(), Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    internal fun generic(name: String) = key(name) in setOf(
        "老师", "师父", "师傅", "先生", "夫人", "医生", "老板", "掌柜", "队长",
        "老大", "父亲", "母亲", "哥哥", "姐姐", "弟弟", "妹妹", "大人", "路人", "陌生人", "某人", "他", "她"
    )

    fun resolve(draft: KnowledgeDraft): KnowledgeDraft {
        if (draft.analysisKind != "chapter_ai" || draft.identityResolved) return draft
        val roles = draft.roles
        val issues = draft.issues.toMutableList()
        val ids = roles.indices.filter { roles[it].externalId.isNotBlank() }
            .groupBy { roles[it].externalId }
        val unique = ids.filterValues { it.size == 1 }.mapValues { it.value.single() }
        val parent = IntArray(roles.size) { it }
        fun root(x: Int): Int {
            var p = x
            while (parent[p] != p) p = parent[p]
            return p
        }
        fun union(a: Int,b: Int) {
            val x = root(a); val y = root(b)
            if (x != y) parent[maxOf(x,y)] = minOf(x,y)
        }
        val checkedLinks = draft.identityLinks.filter {
            it.verified && it.evidence.isNotEmpty() && it.from in unique && it.to in unique &&
                it.from != it.to && it.kind in setOf("same","different")
        }
        // Overlapping chunks can quote the exact same unique occurrence. This is a
        // repeat mention, not merely a repeated name elsewhere in the book.
        val overlapMentions = mutableMapOf<List<Any?>, Int>()
        roles.forEachIndexed { index, role ->
            if (role.name.isNotBlank() && !generic(role.name)) role.evidence.forEach { e ->
                val first = e.excerpt.indexOf(role.name)
                if (e.spanId.isNotBlank() && e.chapterIndex != null && e.startOffset != null &&
                    e.endOffset != null && first >= 0 && first == e.excerpt.lastIndexOf(role.name)) {
                    val span = listOf(key(role.name),e.chapterIndex,e.startOffset,e.endOffset,e.excerpt)
                    overlapMentions.putIfAbsent(span,index)?.let { other -> union(index,other) }
                }
            }
        }
        for (link in checkedLinks.filter { it.kind == "same" }) union(unique.getValue(link.from), unique.getValue(link.to))
        val prohibited = checkedLinks.filter { it.kind == "different" && root(unique.getValue(it.from)) == root(unique.getValue(it.to)) }
            .map { root(unique.getValue(it.from)) }.toSet()
        val contradictionIds = mutableSetOf<String>()
        val groups = roles.indices.groupBy(::root).values.flatMap { component ->
            if (root(component.first()) in prohibited) {
                issues += KnowledgeIssue(component.joinToString("、") { roles[it].name }, "同人与不同人证据冲突，所有候选保留，需人工核对")
                contradictionIds += component.map { roles[it].externalId }
                component.map { listOf(it) }
            } else listOf(component)
        }
        val mapped = mutableMapOf<String,String>()
        val resolved = groups.map { indexes ->
            val members = indexes.map(roles::get)
            val realNames = members.map { it.name }.filter { it.isNotBlank() && !generic(it) }
            val canonical = members.map { it.canonicalName }.firstOrNull { c -> realNames.any { key(it) == key(c) } }
                ?: realNames.firstOrNull() ?: members.first().name
            val representative = members.minByOrNull { it.externalId } ?: members.first()
            val id = representative.externalId
            members.forEach { if (it.externalId in unique) mapped[it.externalId] = id }
            fun first(f: (KnowledgeRole)->String) = members.map(f).firstOrNull(String::isNotBlank).orEmpty()
            fun combine(f: (KnowledgeRole)->String) = members.map(f).filter(String::isNotBlank).distinctBy(::key).joinToString("；")
            // Preserve evolving factual attributes with their own attested evidence; never overwrite a
            // manual DB field here. The plain strings are display summaries for compatible old UIs.
            val facts = members.flatMap { it.assertions }.distinct()
            val gender = members.map { it.gender }.filter(String::isNotBlank).distinctBy(::key)
            val verifiedAliases = facts.filter { it.field == "alias" && it.factuality == "confirmed" && it.evidence.isNotEmpty() }
                .map { it.value }
            val names = (realNames + verifiedAliases).filter {
                it.isNotBlank() && !generic(it) && key(it) != key(canonical)
            }.distinctBy(::key)
            representative.copy(
                name = canonical, canonicalName = canonical, aliases = names,
                gender = gender.singleOrNull().orEmpty(), age = first { it.age },
                identity = combine { it.identity }, description = combine { it.description },
                group = combine { it.group }, roleType = first { it.roleType },
                voice = null, assertions = facts, evidence = members.flatMap { it.evidence }.distinct()
            )
        }
        val unresolved = draft.unconfirmedRelations.toMutableList()
        val remapped = draft.relations.mapNotNull { rel ->
            val from = mapped[rel.from]; val to = mapped[rel.to]
            if (from == null || to == null || from == to) {
                unresolved += rel
                issues += KnowledgeIssue(rel.name, "关系端点未消歧或归并后成为同一人，未纳入关系")
                null
            } else rel.copy(from = from, to = to)
        }.groupBy { Triple(it.from,it.to,key(it.name)) }.values.map { rows ->
            val first = rows.first()
            // Keep the original directed edge, combine evidence from all attested occurrences.
            // Differing relation facts stay available in the description/chronology rather than duplicating edge.
            first.copy(evidence = rows.flatMap { it.evidence }.distinct(),
                description = rows.map { it.description }.filter(String::isNotBlank).distinctBy(::key).joinToString("；"))
        }
        // Do not retain stale member links: component resolution is a one-time transform.
        return draft.copy(roles = resolved, relations = remapped, unconfirmedRelations = unresolved.distinct(),
            identityResolved = true,
            issues = issues.distinct(), identityLinks = checkedLinks.mapNotNull {
                val from = mapped[it.from]; val to = mapped[it.to]
                if (from == null || to == null || from == to) null else it.copy(from=from,to=to)
            }.map { link ->
                if (link.from in contradictionIds || link.to in contradictionIds)
                    link.copy(kind="uncertain",verified=false) else link
            }.distinct())
    }
}
