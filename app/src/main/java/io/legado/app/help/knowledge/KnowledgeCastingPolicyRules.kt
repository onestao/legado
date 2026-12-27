package io.legado.app.help.knowledge

enum class KnowledgeCastAccess(val editable: Boolean, val label: String) {
    BLANK(true, "未分配，可自动补空"),
    AUTO_REASSIGN(true, "已有自动配音，可批量重新分配"),
    EXPLICIT_REASSIGN(true, "已明确选择本角色的新音色"),
    INVALID_ID(false, "角色身份不明确，保留原配置"),
    MANUAL_DEFAULT(false, "已手动锁定默认音色"),
    UNVERIFIED(false, "原绑定未知或当前不可用，保留原配置"),
    UNKNOWN_SOURCE(false, "原绑定来源不明，保留原配置"),
    EXISTING_AUTO(false, "已有自动配音，补空模式保留"),
    EXISTING_MANUAL(false, "已有手选或旧版配音，须逐项明确选择"),
    AUTO_NOT_SELECTED(false, "本角色未选入批量重新配音"),
    BLANK_OTHER_MODE(false, "未配音；请使用自动补空或逐项选择"),
    EXPLICIT_NOT_CHOSEN(false, "保留现有配音；请明确选择本角色的音色")
}

object KnowledgeCastingPolicyRules {
    fun evaluate(
        validIdentity: Boolean, legacyPolicy: Boolean, manualDefault: Boolean,
        blankRoute: Boolean, existingVerified: Boolean, source: String,
        mode: KnowledgeCastingMode, autoSelected: Boolean = false, explicitChoice: Boolean = false
    ): KnowledgeCastAccess {
        if (!validIdentity) return KnowledgeCastAccess.INVALID_ID
        if (manualDefault) return KnowledgeCastAccess.MANUAL_DEFAULT
        if (!legacyPolicy) return KnowledgeCastAccess.UNVERIFIED
        if (blankRoute) return when (mode) {
            KnowledgeCastingMode.FILL_BLANKS -> KnowledgeCastAccess.BLANK
            KnowledgeCastingMode.REASSIGN_EXPLICIT -> if (explicitChoice) KnowledgeCastAccess.EXPLICIT_REASSIGN
                else KnowledgeCastAccess.BLANK_OTHER_MODE
            KnowledgeCastingMode.REASSIGN_AUTO -> KnowledgeCastAccess.BLANK_OTHER_MODE
        }
        if (!existingVerified) return KnowledgeCastAccess.UNVERIFIED
        if (source !in setOf("", "auto", "manual")) return KnowledgeCastAccess.UNKNOWN_SOURCE
        return when (mode) {
            KnowledgeCastingMode.FILL_BLANKS -> if (source == "auto") KnowledgeCastAccess.EXISTING_AUTO
                else KnowledgeCastAccess.EXISTING_MANUAL
            KnowledgeCastingMode.REASSIGN_AUTO -> if (source != "auto") KnowledgeCastAccess.EXISTING_MANUAL
                else if (autoSelected) KnowledgeCastAccess.AUTO_REASSIGN else KnowledgeCastAccess.AUTO_NOT_SELECTED
            KnowledgeCastingMode.REASSIGN_EXPLICIT -> if (explicitChoice) KnowledgeCastAccess.EXPLICIT_REASSIGN
                else KnowledgeCastAccess.EXPLICIT_NOT_CHOSEN
        }
    }
}
