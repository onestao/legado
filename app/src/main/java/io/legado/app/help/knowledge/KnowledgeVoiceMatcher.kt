package io.legado.app.help.knowledge

import java.text.Normalizer
import java.util.Locale

/** Catalog snapshot only. The host must resolve key back to an actual, still playable route. */
data class KnowledgeLocalVoice(
    val key: String,
    val hint: KnowledgeVoiceHint,
    val gender: String = "",
    val age: String = "",
    val tags: List<String> = emptyList(),
    val available: Boolean = true,
    val enabledGroups: List<KnowledgeCastingGroup> = emptyList(),
    /** Only explicit, previously user-confirmed identity mappings. Not guessed name aliases. */
    val confirmedIdentities: List<KnowledgeVoiceHint> = emptyList(),
    /** Exact configured instance/voice identity supplied by the local catalog adapter. */
    val physicalAllocationId: String = ""
)

data class KnowledgeCastingGroup(
    val id: String,
    val name: String,
    val gender: String = "",
    val age: String = ""
)

enum class KnowledgeMatchStatus { EXACT, AMBIGUOUS, SIMILAR, MISSING }

data class KnowledgeVoiceCandidate(
    val voiceKey: String,
    val displayName: String,
    val engine: String,
    val score: Int,
    val reason: String
)

data class KnowledgeVoiceMatch(
    val status: KnowledgeMatchStatus,
    val candidates: List<KnowledgeVoiceCandidate>,
    val reason: String
) {
    /** Similarity is NEVER identity. The importer may auto-suggest only a unique exact identity. */
    val exactVoiceKey: String? get() =
        if (status == KnowledgeMatchStatus.EXACT) candidates.singleOrNull()?.voiceKey else null
}

object KnowledgeVoiceMatcher {
    fun match(review: KnowledgeVoiceReview, local: List<KnowledgeLocalVoice>): KnowledgeVoiceMatch =
        match(review.voice, local, review.gender, review.age, review.tags + review.style)

    fun match(
        hint: KnowledgeVoiceHint,
        local: List<KnowledgeLocalVoice>,
        gender: String = "",
        age: String = "",
        tags: List<String> = emptyList()
    ): KnowledgeVoiceMatch {
        // A duplicate key with conflicting metadata cannot be safely dereferenced.
        val available = local.groupBy { it.key }.values
            .mapNotNull { rows -> rows.distinct().singleOrNull() }
            .filter { it.key.isNotBlank() && it.available }
        val exact = mutableListOf<KnowledgeLocalVoice>()
        val uncertain = mutableListOf<Pair<KnowledgeLocalVoice, String>>()
        for (voice in available) {
            if (baseIdentity(hint, voice.hint)) {
                val conflict = qualification(hint, voice.hint)
                if (conflict == null) exact += voice
                else uncertain += voice to conflict
            } else if (voice.confirmedIdentities.any { alias ->
                    baseIdentity(hint, alias) && qualification(hint, alias) == null &&
                        qualification(hint, voice.hint) == null
                }) {
                exact += voice
            } else if (hint.voiceId.isNotBlank() && hint.voiceId.trim() == voice.hint.voiceId.trim()) {
                // ID alone is not globally unique. Especially common among independent engines.
                uncertain += voice to "音色 ID 相同，但引擎或来源不同／未知"
            }
        }
        if (exact.size == 1 && uncertain.none { (v, _) ->
                // A second route for the same engine/ID with missing mode/version is a real ambiguity.
                baseIdentity(hint, v.hint) && qualification(hint, v.hint)?.contains("未知") == true
            }) {
            return KnowledgeVoiceMatch(
                KnowledgeMatchStatus.EXACT,
                listOf(candidate(exact.single(), 100, "引擎、音色 ID 及已提供的身份限定一致")),
                "唯一可核验的同一音色身份；外部测评仍需用户确认后应用"
            )
        }
        if (exact.isNotEmpty() || uncertain.isNotEmpty()) {
            val options = exact.map { candidate(it, 100, "同一身份候选；存在多个或不完整的路由") } +
                uncertain.map { (v, reason) -> candidate(v, 60, reason) }
            return KnowledgeVoiceMatch(
                KnowledgeMatchStatus.AMBIGUOUS,
                options.sortedWith(compareByDescending<KnowledgeVoiceCandidate> { it.score }.thenBy { it.voiceKey }),
                "身份不唯一或限定冲突，需要人工确认；不自动附着测量数据"
            )
        }
        val similar = available.mapNotNull { v ->
            val score = similarity(hint, v, gender, age, tags)
            if (score <= 0) null else candidate(v, score, "本机相似候选（不是同一音色）")
        }.sortedWith(compareByDescending<KnowledgeVoiceCandidate> { it.score }.thenBy { it.voiceKey }).take(20)
        return if (similar.isEmpty()) KnowledgeVoiceMatch(KnowledgeMatchStatus.MISSING, emptyList(), "本机没有符合条件的候选")
        else KnowledgeVoiceMatch(KnowledgeMatchStatus.SIMILAR, similar, "仅推荐替代音色，不继承原音色的实测值")
    }

    /** Model-proposed keys can only reorder the existing candidates, never create identity. */
    fun reorder(match: KnowledgeVoiceMatch, proposedKeys: List<String>): KnowledgeVoiceMatch {
        if (match.status == KnowledgeMatchStatus.EXACT) return match
        val byKey = match.candidates.associateBy { it.voiceKey }
        val ordered = proposedKeys.distinct().mapNotNull(byKey::get)
        return match.copy(candidates = ordered + match.candidates.filter { it.voiceKey !in proposedKeys })
    }

    internal fun baseIdentity(a: KnowledgeVoiceHint, b: KnowledgeVoiceHint): Boolean =
        a.engine.isNotBlank() && a.voiceId.isNotBlank() && b.engine.isNotBlank() && b.voiceId.isNotBlank() &&
            engine(a.engine) == engine(b.engine) && a.voiceId.trim() == b.voiceId.trim()

    /** Any declared qualifier must be verifiable. Conflicting or one-sided version/mode is not exact. */
    internal fun qualification(a: KnowledgeVoiceHint, b: KnowledgeVoiceHint): String? {
        val pairs = listOf(
            Triple("运行模式", mode(a.mode), mode(b.mode)),
            Triple("模型版本", a.modelVersion.trim(), b.modelVersion.trim()),
            Triple("模型指纹", a.modelFingerprint.trim().lowercase(Locale.ROOT), b.modelFingerprint.trim().lowercase(Locale.ROOT))
        )
        for ((label, left, right) in pairs) {
            if (left.isBlank() && right.isBlank()) continue
            if (left.isBlank() || right.isBlank()) return "$label 未知"
            if (left != right) return "$label 冲突"
        }
        if (a.language.isNotBlank() || b.language.isNotBlank()) {
            if (a.language.isBlank() || b.language.isBlank()) return "语言 未知"
            if (!languageCompatible(a.language,b.language)) return "语言 冲突"
        }
        return null
    }

    /** A generic language label can match a declared locale, but two different explicit locales cannot. */
    internal fun languageCompatible(a: String,b: String): Boolean {
        fun language(value: String): String = when (val normalized = value.trim().lowercase(Locale.ROOT).replace('_','-')) {
            "中文", "汉语", "普通话", "chinese" -> "zh"
            "英文", "英语", "english" -> "en"
            else -> normalized
        }
        val left=language(a); val right=language(b)
        if(left.isBlank() || right.isBlank()) return false
        return left==right || (left.indexOf('-')<0 && right.startsWith("$left-")) ||
            (right.indexOf('-')<0 && left.startsWith("$right-"))
    }

    private fun engine(value: String): String = Normalizer.normalize(value.trim(), Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT)

    private fun mode(value: String): String = when (normalized(value)) {
        "在线", "online" -> "online"
        "离线", "offline" -> "offline"
        else -> normalized(value)
    }

    internal fun normalized(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT).trim()
            .replace(Regex("[\\p{P}\\p{S}\\s]+"), "")

    internal fun voiceGender(value: String): String {
        val v = value.trim().lowercase(Locale.ROOT)
        return when (v) {
            "m", "male", "man", "男", "男性", "男声" -> "male"
            "f", "female", "woman", "女", "女性", "女声" -> "female"
            "neutral", "中性", "未知", "旁白", "unknown" -> "neutral"
            else -> ""
        }
    }

    internal fun ageBand(text: String): String {
        val v = text.lowercase(Locale.ROOT)
        return when {
            listOf("幼", "儿童", "童声", "孩子", "child", "kid").any(v::contains) -> "child"
            listOf("少年", "少女", "teen").any(v::contains) -> "teen"
            listOf("中年", "大叔", "大妈", "middle").any(v::contains) -> "middle"
            listOf("老年", "老人", "老者", "elder", "senior", "old").any(v::contains) -> "old"
            listOf("青年", "年轻", "young").any(v::contains) -> "young"
            listOf("成年", "adult").any(v::contains) -> "adult"
            else -> ""
        }
    }

    internal fun similarity(hint: KnowledgeVoiceHint, v: KnowledgeLocalVoice, gender: String, age: String, tags: List<String>): Int {
        val g = voiceGender(gender)
        val vg = voiceGender(v.gender)
        if (g in setOf("male", "female") && vg.isNotBlank() && vg != g) return 0
        if (hint.language.isNotBlank() && v.hint.language.isNotBlank() &&
            normalized(hint.language) != normalized(v.hint.language)) return 0
        val name = normalized(hint.displayName)
        val localName = normalized(v.hint.displayName)
        var score = 0
        if (name.isNotBlank() && name == localName) score += 45
        else if (name.length >= 2 && localName.length >= 2 && (name.contains(localName) || localName.contains(name))) score += 20
        if (hint.engine.isNotBlank() && engine(hint.engine) == engine(v.hint.engine)) score += 10
        if (g.isNotBlank() && vg == g) score += 12
        val a = ageBand(age)
        if (a.isNotBlank() && a == ageBand(v.age)) score += 12
        val haystack = normalized((v.tags + v.hint.group).joinToString(" "))
        score += tags.map(::normalized).filter { it.length >= 2 }.distinct().count(haystack::contains).coerceAtMost(5) * 2
        return score.coerceAtMost(89)
    }

    private fun candidate(v: KnowledgeLocalVoice, score: Int, reason: String) =
        KnowledgeVoiceCandidate(v.key, v.hint.displayName, v.hint.engine, score, reason)
}
