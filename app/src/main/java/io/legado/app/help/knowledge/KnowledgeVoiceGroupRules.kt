package io.legado.app.help.knowledge

/** Local catalog metadata only; does not discover engines, synthesize or send. */
object KnowledgeVoiceGroupRules {
    data class Draft(val name: String, val castingGender: String, val voiceKeys: List<String>)

    // Exact declared labels only: no inference from voice names, vendor,
    // account, price, speaker IDs, group names, or free-form descriptions.
    private fun gender(value: String): Pair<String, String> = when (value.trim().lowercase(java.util.Locale.ROOT)) {
        "m", "male", "man", "男", "男性", "男声" -> "男声" to "male"
        "f", "female", "woman", "女", "女性", "女声" -> "女声" to "female"
        "neutral", "中性", "中性声" -> "中性" to "neutral"
        else -> "未分类" to "auto"
    }

    internal fun declaredGender(value: String): String? =
        gender(value).second.takeUnless { it == "auto" }

    internal fun declaredAge(value: String): String? = age(value).takeIf(String::isNotBlank)

    private fun age(value: String): String = when (value.trim().lowercase(java.util.Locale.ROOT)) {
        "child", "kid", "儿童", "童声" -> "儿童"
        "teen", "少年", "少女" -> "少年"
        "young", "青年", "年轻" -> "青年"
        "adult", "成年" -> "成年"
        "middle", "中年" -> "中年"
        "old", "elder", "senior", "老年" -> "老年"
        else -> ""
    }

    private fun style(value: String): String? = when (value.trim().lowercase(java.util.Locale.ROOT)) {
        "warm", "温暖", "温柔" -> "温暖"
        "calm", "沉稳", "平静" -> "沉稳"
        "bright", "明亮", "活泼" -> "明亮"
        "narration", "旁白", "叙述" -> "叙述"
        "serious", "严肃" -> "严肃"
        else -> null
    }

    internal fun <T> uniqueExact(rows: List<T>, key: (T) -> String): List<T> =
        rows.groupBy(key).map { (id, matches) ->
            require(id.isNotBlank()) { "音色身份为空" }
            requireNotNull(matches.distinct().singleOrNull()) { "音色身份冲突，请核对目录" }
        }

    fun plan(voices: List<KnowledgeLocalVoice>, selectedVoiceKeys: Set<String>): List<Draft> {
        require(selectedVoiceKeys.isNotEmpty() && selectedVoiceKeys.none(String::isBlank))
        val exact = voices.groupBy { it.key }
        val selected = selectedVoiceKeys.sorted().map { key ->
            // Fail closed instead of silently accepting a stale selection,
            // an unavailable voice or an ambiguous catalog identity.
            requireNotNull(exact[key]?.distinct()?.singleOrNull()?.takeIf { it.available })
        }
        return selected.groupBy { voice ->
            val (label, stored) = gender(voice.gender)
            // Keep an undeclared gender unclassified even if other tags
            // are present. A user may later assign an explicit gender.
            val suffix = if (stored == "auto") emptyList() else listOf(
                age(voice.age),
                voice.tags.mapNotNull(::style).distinct().singleOrNull().orEmpty()
            ).filter(String::isNotBlank)
            (listOf("推荐音色", label) + suffix).joinToString(" · ") to stored
        }.entries.sortedBy { it.key.first }.map { (label, rows) ->
            Draft(label.first, label.second, rows.map { it.key }.sorted())
        }
    }
}
