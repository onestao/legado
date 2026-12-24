package io.legado.app.help.knowledge

import com.google.gson.JsonObject
import com.google.gson.GsonBuilder
import com.google.gson.Strictness
import java.util.Locale

/** The strict chapter protocol is separate from the permissive file importer.
 * Offsets are UTF-16, half-open, relative to the unmodified cached chapter. */
internal object KnowledgeChapterDraftProtocol {
    const val ANALYSIS_KIND = "chapter_ai"
    private const val RESPONSE_LIMIT = 240_000
    private const val LIMIT_PER_KIND = 40
    private val allowedLevels = setOf("confirmed", "claim", "rumor", "negated", "hypothesis", "fiction", "uncertain")
    private val allowedFields = setOf("gender", "age", "group", "roleType", "identity", "description", "alias")
    private val idPattern = Regex("[A-Za-z0-9_-]{1,40}")
    private val uncertainty = Regex("不是|并非|从未|没有|未曾|非其|据说|传闻|听说|听闻|也许|可能|怀疑|似乎|假如|如果|梦见|梦中|戏中")
    private val explicitAlias = Regex("原名|化名|又名|人称|叫作|本名|曾用名|改名|就是|便是|即是|自称|名叫|旧名|绰号")


    private val differentCue = Regex("另一个|另一位|也有一位|同名|两位|两人|分别|面对面")
    // Conservative deterministic gate in addition to model review. Literal custom predicates
    // remain supported; common paraphrases have small transparent families of lexical cues.
    private val predicateFamilies = listOf(
        Regex("师父|师傅|老师|导师|徒弟|弟子|师徒|师生") to Regex("师父|师傅|导师|老师|徒弟|弟子|师徒|师生|拜.{0,40}为师|收.{0,40}为徒|拜师|收徒|授业"),
        Regex("亲属|父亲|母亲|儿子|女儿|父子|母子|父女|母女|父母|子女") to Regex("父亲|母亲|儿子|女儿|父子|母子|父女|母女|父母|亲生|子女|生父|生母"),
        Regex("兄弟|姐妹|兄妹|姐弟|哥哥|弟弟|姐姐|妹妹") to Regex("兄弟|姐妹|兄妹|姐弟|哥哥|弟弟|姐姐|妹妹|手足|胞兄|胞弟|胞姐|胞妹"),
        Regex("夫妻|丈夫|妻子|配偶|伴侣|情侣|恋人|婚约|未婚") to Regex("夫妻|丈夫|妻子|配偶|伴侣|情侣|恋人|爱人|婚约|未婚|结婚|嫁给|娶"),
        Regex("朋友|好友|友谊|好友") to Regex("朋友|好友|友谊|挚友|知交|故交|交情"),
        Regex("敌人|敌对|仇人|仇敌|死敌") to Regex("敌人|敌对|仇人|仇敌|死敌|仇恨|为敌|死对头"),
        Regex("同门|同事|同僚|同伴|同学") to Regex("同门|同事|同僚|同伴|同学|师兄|师弟|师姐|师妹"),
        Regex("上司|下属|主仆|主人|仆人|手下|从属") to Regex("上司|下属|主仆|主人|仆人|手下|属下|部下|侍奉|团长"),
        Regex("盟友|同盟|合作|搭档") to Regex("盟友|同盟|合作|搭档|结盟|联手"),
        Regex("认识|相识|初见|相见|会面|相遇") to Regex("认识|相识|初见|相见|会面|相遇|遇见|见面|拜访"),
        Regex("帮助|救助|救命|援助|相救") to Regex("帮助|救助|救命|援助|相救|救下|救了|相助|出手救")
    )

    data class Chunk(val chapter: Int, val title: String, val offset: Int, val text: String) {
        val prefix: String get() = "c${chapter}o${offset}:"
    }

    data class Check(val id: String, val kind: String, val statement: String, val evidence: List<KnowledgeEvidence>,
                     val factuality: String, val priorContext: String = "")

    /** Remove exact *standalone leading* title lines only. Keep the original offset;
     * a later identical narrative sentence or inline heading prefix is not stripped. */
    fun chunks(fragment: KnowledgeAiDraftService.ChapterFragment, limit: Int, overlap: Int = 256): List<Chunk> {
        require(limit > overlap * 2 && overlap >= 0)
        val text = fragment.content
        val title = fragment.title.trim().removePrefix("\uFEFF")
        var start = 0
        var sawHeading = false
        while (start < text.length) {
            val newline = text.indexOf('\n', start).let { if (it < 0) text.length else it }
            val line = text.substring(start, newline).trim().removePrefix("\uFEFF").trim()
            if (line.isBlank() || title.isNotBlank() && line == title) {
                if (line == title && title.isNotBlank()) sawHeading = true
                start = if (newline == text.length) newline else newline + 1
            } else break
        }
        if (!sawHeading) start = 0
        if (start >= text.length || text.substring(start).isBlank()) return emptyList()
        val out = mutableListOf<Chunk>()
        fun boundary(index: Int): Boolean = index > 0 && text[index - 1] in "。！？；!?;\n"
        fun safeCut(index: Int): Int = if (index in 1 until text.length &&
            Character.isHighSurrogate(text[index - 1]) && Character.isLowSurrogate(text[index])) index - 1 else index
        while (start < text.length) {
            val max = minOf(text.length, start + limit)
            val end = if (max == text.length) max else
                safeCut(((start + limit / 2)..max).lastOrNull(::boundary) ?: max)
            if (text.substring(start, end).isNotBlank())
                out += Chunk(fragment.index, fragment.title, start, text.substring(start, end))
            if (end == text.length) break
            // Include a small bounded overlap with a sentence/paragraph boundary where possible.
            val minStart = maxOf(start + 1, end - overlap)
            val newStart = (minStart..end).firstOrNull(::boundary) ?: minStart
            start = safeCut(newStart).coerceAtLeast(start + 1)
        }
        return out
    }

    fun decode(arguments: String, book: KnowledgeBook, chunk: Chunk, prior: List<KnowledgeRole>,
               conditions: String): KnowledgeDraft {
        val issues = mutableListOf<KnowledgeIssue>()
        fun issue(id: String, reason: String) { issues += KnowledgeIssue(id, reason) }
        fun empty() = KnowledgeDraft(book = book, issues = issues, sourceName = "AI 章节资料",
            additionalConditions = conditions, analysisKind = ANALYSIS_KIND)
        val root = parseObject(arguments) ?: run { issue("第 ${chunk.chapter + 1} 章", "模型草案结构无效"); return empty() }
        val roleRows = rows(root, "roles")
        val edgeRows = rows(root, "relations")
        val linkRows = rows(root, "identityLinks")
        if (root.keySet() != setOf("roles","relations","identityLinks") || roleRows == null || edgeRows == null || linkRows == null) {
            issue("第 ${chunk.chapter + 1} 章", "模型草案缺少严格角色、关系或身份列表"); return empty()
        }
        val roles = mutableListOf<KnowledgeRole>()
        val ids = linkedMapOf<String, String>()
        val priorById = prior.filter { it.externalId.isNotBlank() }.associateBy { it.externalId }
        val duplicates = roleRows.map { it.string("id") }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        for (r in roleRows) {
            val id = r.string("id")
            val name = r.string("name")
            if (!validKeys(r,setOf("id","name","evidence","assertions")) || !id.matches(idPattern) || id in duplicates || name.isBlank() || name.length > 200) {
                issue(name.ifBlank { "人物" }, "候选 ID 重复或人物名称无效，已排除"); continue
            }
            val mentionEvidence = evidence(r, chunk)
            if (mentionEvidence.isEmpty() || !containsName(mentionEvidence, name)) {
                issue(name, "缺少正文人物提及，已排除"); continue
            }
            val claims = rows(r, "assertions",8)
            if (claims == null) issue(name, "人物属性缺乏结构化逐条证据")
            val attributes = claims.orEmpty().mapNotNull { a ->
                val field = a.string("field")
                val value = a.string("value")
                val ev = evidence(a, chunk)
                if (!validKeys(a,setOf("field","value","factuality","evidence"),setOf("effectiveFromChapter")) ||
                    a.string("factuality") !in allowedLevels || field !in allowedFields || value.isBlank() || value.length > 1000 ||
                    ev.isEmpty() || !containsName(ev, name)) {
                    issue(name, "人物属性缺少合格原文，已排除"); null
                } else {
                    KnowledgeAttributeAssertion(field = field, value = value, factuality = level(a.string("factuality")),
                        evidence = ev, revealChapter = chunk.chapter,
                        effectiveFromChapter = effectiveChapter(a, chunk))
                }
            }.distinct()
            val key = chunk.prefix + id
            ids[id] = key
            roles += KnowledgeRole(externalId = key, name = name, evidence = mentionEvidence,
                assertions = attributes)
        }
        val byId = priorById + roles.associateBy { it.externalId }
        fun resolve(token: String): String? = ids[token] ?: token.takeIf { it in priorById }
        fun endpoints(row: JsonObject): Pair<String, String>? {
            val from = resolve(row.string("from")); val to = resolve(row.string("to"))
            // Reject self-links and assertions only about previous fragments; there must be a current mention.
            return if (from != null && to != null && from != to && (from in ids.values || to in ids.values))
                from to to else null
        }
        val edges = edgeRows.mapNotNull { e ->
            val pair = endpoints(e); val name = e.string("name"); val ev = evidence(e, chunk)
            if (!validKeys(e,setOf("from","to","name","factuality","evidence"),setOf("type","effectiveFromChapter")) ||
                e.string("factuality") !in allowedLevels || pair == null || name.isBlank() || name.length > 200 || ev.isEmpty() ||
                !containsEndpointNames(ev, byId[pair.first]!!, byId[pair.second]!!)) {
                issue(name.ifBlank { "关系" }, "端点或正文证据无法核验，已排除"); null
            } else {
                KnowledgeRelation(pair.first, pair.second, name, type = e.string("type").take(200),
                    description = "", strength = null, evidence = ev,
                    factuality = level(e.string("factuality")), revealChapter = chunk.chapter,
                    effectiveFromChapter = effectiveChapter(e, chunk))
            }
        }.distinct()
        val links = linkRows.mapNotNull { e ->
            val pair = endpoints(e); val kind = e.string("kind").lowercase(Locale.ROOT)
            val ev = evidence(e, chunk)
            if (!validKeys(e,setOf("from","to","kind","evidence")) ||
                pair == null || kind !in setOf("same","different","uncertain") || ev.isEmpty() ||
                !containsEndpointNames(ev, byId[pair.first]!!, byId[pair.second]!!)) {
                issue("身份", "身份引用或正文证据无效，已排除"); null
            } else KnowledgeIdentityLink(pair.first,pair.second,kind,ev)
        }.distinct()
        return KnowledgeDraft(book = book, roles = roles, relations = edges, issues = issues,
            sourceName = "AI 章节资料", additionalConditions = conditions, identityLinks = links,
            analysisKind = ANALYSIS_KIND)
    }

    fun checks(draft: KnowledgeDraft, prior: List<KnowledgeRole>): List<Check> {
        val byId = (prior + draft.roles).associateBy { it.externalId }
        fun label(id: String): String = byId[id]?.name ?: id
        fun context(vararg ids: String): String = ids.mapNotNull { id ->
            byId[id]?.let { role ->
                id + " " + role.name + " " + role.aliases.joinToString("、") + " " +
                    role.assertions.filter { it.factuality == "confirmed" }.take(4)
                        .joinToString("；") { it.field + "=" + it.value } + "；此前原文：" +
                    role.evidence.take(2).joinToString("；") { it.excerpt.take(200) }
            }
        }.joinToString("\n").take(800)
        val candidates = buildList {
            // Identity and edges are higher-risk than decorative profile fields.
            draft.identityLinks.forEachIndexed { i, l ->
                add(Check("i-$i","identity", label(l.from) + " [${l.from}] " +
                    l.kind + " " + label(l.to) + " [${l.to}]", l.evidence,
                    if (l.kind == "uncertain") "uncertain" else "confirmed",context(l.from,l.to)))
            }
            draft.relations.forEachIndexed { i, r ->
                add(Check("r-$i","relation", label(r.from) + " → " + r.name + " → " + label(r.to) +
                    (r.effectiveFromChapter?.let { "；故事自第${it + 1}章起成立" } ?: ""),
                    r.evidence,r.factuality,context(r.from,r.to)))
            }
            draft.roles.forEachIndexed { i, r ->
                r.assertions.forEachIndexed { j, a ->
                    add(Check("a-$i-$j","attribute", r.name + "：" + a.field + "=" + a.value +
                        (a.effectiveFromChapter?.let { "；故事自第${it + 1}章起成立" } ?: ""),
                        a.evidence, a.factuality, context(r.externalId)))
                }
            }
        }
        var size = 0
        return candidates.take(MAX_CHECKS).takeWhile {
            size += it.statement.length + it.priorContext.length + it.evidence.sumOf { e -> e.excerpt.length } + 300
            size <= 40_000
        }
    }

    /** No missing/duplicated verdict counts as support. Non-factual assertions stay non-factual even
     * when a verifier says the text supports the *existence of a rumor or denial*. */
    fun adjudicate(draft: KnowledgeDraft, prior: List<KnowledgeRole>, verifyArguments: String?,
                   sentIds: Set<String> = checks(draft, prior).map { it.id }.toSet()): KnowledgeDraft {
        val output = verifyArguments?.let(::parseObject)
        val raw = output?.takeIf { it.keySet() == setOf("checks") }?.let { rows(it,"checks",MAX_CHECKS) }.orEmpty()
        val groups = raw.groupBy { it.string("id") }
        val verdicts = groups.mapNotNull { (id, values) ->
            val value = values.singleOrNull() ?: return@mapNotNull null
            if (!validKeys(value,setOf("id","verdict","factuality"))) return@mapNotNull null
            val state = value.string("verdict")
            val level = value.string("factuality")
            if (state !in setOf("supported","unsupported","uncertain") || level !in allowedLevels) null
            else id to (state to level)
        }.toMap()
        val issues = draft.issues.toMutableList()
        val byId = (prior + draft.roles).associateBy { it.externalId }
        fun supported(id: String): Boolean = id in sentIds && verdicts[id] == ("supported" to "confirmed")
        fun uncertainEvidence(evidence: List<KnowledgeEvidence>): Boolean =
            evidence.all { uncertainty.containsMatchIn(it.excerpt) }
        val roles = draft.roles.mapIndexed { i, r ->
            val assertions = r.assertions.mapIndexed { j, a ->
                val good = supported("a-$i-$j") && a.factuality == "confirmed" &&
                    !uncertainEvidence(a.evidence) && (a.field != "alias" ||
                    (containsName(a.evidence,a.value) && a.evidence.any { explicitAlias.containsMatchIn(it.excerpt) }))
                a.copy(factuality = if (good) "confirmed" else a.factuality.takeUnless { it == "confirmed" } ?: "uncertain",
                    effectiveFromChapter = a.effectiveFromChapter.takeIf { good })
            }
            fun values(field: String) = assertions.filter { it.field == field && it.factuality == "confirmed" }
                .map { it.value }.distinct()
            // An incompatible pair is reviewed at claim level, not folded into an arbitrary legacy value.
            fun one(field: String) = values(field).singleOrNull().orEmpty()
            r.copy(assertions = assertions, aliases = values("alias"), gender = one("gender"), age = one("age"),
                group = one("group"), roleType = one("roleType"), identity = one("identity"),
                description = values("description").joinToString("；").take(3000))
        }
        val confirmed = mutableListOf<KnowledgeRelation>()
        val unconfirmed = draft.unconfirmedRelations.toMutableList()
        draft.relations.forEachIndexed { i, r ->
            if (r.factuality == "confirmed" && supported("r-$i") && !uncertainEvidence(r.evidence) &&
                containsPredicate(r.name,r.evidence))
                confirmed += r
            else {
                unconfirmed += r.copy(factuality = r.factuality.takeUnless { it == "confirmed" } ?: "uncertain", effectiveFromChapter = null)
                issues += KnowledgeIssue(r.name,"关系断言未经正文语义确认，未列为确定关系")
            }
        }
        val links = draft.identityLinks.mapIndexed { i, l ->
            val from = byId[l.from]!!; val to = byId[l.to]!!
            val supported = supported("i-$i") && !uncertainEvidence(l.evidence)
            val safeSame = l.kind != "same" || sameHasMoreThanName(from,to,l.evidence)
            val safeDifferent = l.kind != "different" || from.name != to.name || l.evidence.any {
                differentCue.containsMatchIn(it.excerpt) || it.excerpt.indexOf(from.name) != it.excerpt.lastIndexOf(from.name)
            }
            if (l.kind == "uncertain" || !supported || !safeSame || !safeDifferent) l.copy(kind = "uncertain") else l
        }
        if (verifyArguments == null && checks(draft,prior).isNotEmpty())
            issues += KnowledgeIssue("正文复核","语义复核未完成；不确定的属性、身份和关系没有自动确认")
        return draft.copy(roles = roles, relations = confirmed, unconfirmedRelations = unconfirmed.distinct(),
            identityLinks = links, issues = issues.distinct())
    }

    private fun containsPredicate(name: String,evidence: List<KnowledgeEvidence>): Boolean {
        val predicate = name.removeSuffix("关系").trim()
        if (predicate.isBlank()) return false
        val familyCues = predicateFamilies.filter { it.first.containsMatchIn(predicate) }.map { it.second }
        return evidence.any { e -> e.excerpt.contains(predicate,ignoreCase = true) ||
            familyCues.any { it.containsMatchIn(e.excerpt) } }
    }

    private fun sameHasMoreThanName(a: KnowledgeRole,b: KnowledgeRole,evidence: List<KnowledgeEvidence>): Boolean {
        if (a.name != b.name) return evidence.any { explicitAlias.containsMatchIn(it.excerpt) } ||
            a.aliases.contains(b.name) || b.aliases.contains(a.name)
        // Identical evidence offsets in overlapping chunks are concrete same-mention evidence.
        if (a.evidence.any { x -> b.evidence.any { y ->
                x.spanId.isNotBlank() && x.spanId == y.spanId && x.excerpt.indexOf(a.name) == x.excerpt.lastIndexOf(a.name) ||
                    x.chapterIndex == y.chapterIndex && x.chapterIndex != null &&
                    x.startOffset != null && x.endOffset != null && y.startOffset != null && y.endOffset != null &&
                    x.excerpt.indexOf(a.name) >= 0 && y.excerpt.indexOf(a.name) >= 0 &&
                    x.excerpt.indexOf(a.name) == x.excerpt.lastIndexOf(a.name) &&
                    y.excerpt.indexOf(a.name) == y.excerpt.lastIndexOf(a.name) &&
                    x.startOffset + x.excerpt.indexOf(a.name) == y.startOffset + y.excerpt.indexOf(a.name)
            } }) return true
        // A prior confirmed alias/identity/group that also occurs in the new proof can disambiguate.
        val descriptors = (a.aliases + b.aliases + listOf(a.identity,b.identity,a.group,b.group))
            .filter { it.length >= 2 && it != a.name && it != b.name }
        return descriptors.any { d -> evidence.any { it.excerpt.contains(d,ignoreCase = true) } } ||
            evidence.any { explicitAlias.containsMatchIn(it.excerpt) }
    }

    private fun evidence(row: JsonObject, chunk: Chunk): List<KnowledgeEvidence> {
        val rows = rows(row,"evidence",4) ?: return emptyList()
        val out = rows.mapNotNull { r ->
            if (!validKeys(r,setOf("chapter","excerpt"),setOf("startOffset")) ||
                r.integer("chapter") != chunk.chapter) return@mapNotNull null
            val quote = r.string("excerpt", trim = false)
            if (quote.isBlank() || quote.length > 600) return@mapNotNull null
            val first = chunk.text.indexOf(quote)
            if (first < 0) return@mapNotNull null
            val claimed = r.integer("startOffset")
            if (r.has("startOffset") && claimed == null) return@mapNotNull null
            val local = if (claimed != null) {
                val relative = claimed - chunk.offset
                if (relative !in 0..chunk.text.length || !chunk.text.startsWith(quote,relative)) return@mapNotNull null
                relative
            } else {
                if (chunk.text.indexOf(quote,first+1) >= 0) return@mapNotNull null
                first
            }
            val start = local + chunk.offset; val end = start + quote.length
            KnowledgeEvidence(source = "正文", location = chunk.title, excerpt = quote, chapter = chunk.chapter.toString(),
                startOffset = start, endOffset = end, spanId = "c${chunk.chapter}:$start:$end",
                chapterIndex = chunk.chapter)
        }
        // Reject partially broken citation arrays rather than turning them into misleading evidence.
        return if (out.size == rows.size) out.distinct() else emptyList()
    }

    private fun effectiveChapter(row: JsonObject, chunk: Chunk): Int? =
        row.integer("effectiveFromChapter")?.takeIf { it in 0..chunk.chapter }
    private fun containsEndpointNames(evidence: List<KnowledgeEvidence>, from: KnowledgeRole, to: KnowledgeRole) =
        (listOf(from.name) + from.aliases).any { containsName(evidence,it) } &&
            (listOf(to.name) + to.aliases).any { containsName(evidence,it) }
    private fun containsName(evidence: List<KnowledgeEvidence>, name: String) =
        name.isNotBlank() && evidence.any { it.excerpt.contains(name,ignoreCase = true) }
    private fun level(value: String) = value.takeIf { it in allowedLevels } ?: "uncertain"

    const val MAX_CHECKS = 60
    private fun rows(root: JsonObject, name: String, max: Int = LIMIT_PER_KIND): List<JsonObject>? {
        val array = root.get(name)?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        if (array.size() > max || array.any { !it.isJsonObject }) return null
        return array.map { it.asJsonObject }
    }
    private fun JsonObject.string(key: String, trim: Boolean = true): String {
        val value = get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString.orEmpty()
        return if (trim) value.trim() else value
    }
    private fun JsonObject.integer(key: String): Int? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asString
            ?.takeIf { it.matches(Regex("[0-9]{1,10}")) }?.toIntOrNull()

    private fun validKeys(obj: JsonObject, mandatory: Set<String>, optional: Set<String> = emptySet()) =
        obj.keySet().containsAll(mandatory) && obj.keySet().all { it in mandatory || it in optional }

    private fun parseObject(raw: String): JsonObject? {
        if (raw.length > RESPONSE_LIMIT) return null
        var depth = 0; var quoted = false; var escaped = false
        for (c in raw) {
            if (quoted) {
                if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') quoted = false
            } else when (c) {
                '"' -> quoted = true
                '{','[' -> { depth++; if (depth > 24) return null }
                '}',']' -> { depth--; if (depth < 0) return null }
            }
        }
        if (depth != 0 || quoted) return null
        return runCatching { GsonBuilder().setStrictness(Strictness.STRICT).create().fromJson(raw, JsonObject::class.java) }.getOrNull()
    }
}
