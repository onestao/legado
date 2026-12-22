package io.legado.app.help.readaloud.speech

internal enum class SpeakerCastingGender(val stored: String, val label: String) {
    AUTO("auto", "按分组名称识别"),
    MALE("male", "男"),
    FEMALE("female", "女"),
    NEUTRAL("neutral", "中性（角色性别未知）");

    companion object {
        fun fromStorage(value: String?): SpeakerCastingGender =
            entries.firstOrNull { it.stored == value } ?: AUTO

        // For existing groups, use only the user-authored group name. Never classify from
        // an engine name (which commonly describes a bank of both kinds of voices).
        private val male = Regex("男|少年|正太|公子|大叔|大爷|\\b(?:male|man|boy)\\b", RegexOption.IGNORE_CASE)
        private val female = Regex("女|少女|萝莉|御姐|姐姐|妹妹|姑娘|婆婆|奶奶|\\b(?:female|woman|girl)\\b", RegexOption.IGNORE_CASE)
        private val neutral = Regex("中性|通用|旁白|\\b(?:neutral|narrator)\\b", RegexOption.IGNORE_CASE)
        private val youth = Regex("青少年|少年儿童")

        fun effective(value: String?, groupName: String): SpeakerCastingGender? {
            val explicit = fromStorage(value)
            if (explicit != AUTO) return explicit
            val name = youth.replace(groupName, "")
            val hasMale = male.containsMatchIn(name)
            val hasFemale = female.containsMatchIn(name)
            return when {
                hasMale && hasFemale -> null
                hasMale -> MALE
                hasFemale -> FEMALE
                neutral.containsMatchIn(name) -> NEUTRAL
                else -> null
            }
        }

        fun accepts(value: String?, groupName: String, characterGender: String): Boolean =
            effective(value, groupName) == when (characterGender) {
                "male" -> MALE
                "female" -> FEMALE
                else -> NEUTRAL
            }
    }
}
