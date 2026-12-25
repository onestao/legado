package io.legado.app.ui.config

import androidx.annotation.StringRes
import io.legado.app.R
import io.legado.app.constant.PreferKey

/** Presentation-only routes. Existing preference keys remain the source of truth. */
internal enum class AiSettingsSection(val id: String, @param:StringRes val titleRes: Int) {
    ROOT("root", R.string.ai_setting),
    MODELS("models", R.string.ai_nav_feature_models),
    IMAGE("image", R.string.ai_nav_image),
    WEB("web", R.string.ai_nav_web),
    TOOLS("tools", R.string.ai_nav_tools),
    MCP("mcp", R.string.ai_nav_mcp),
    SKILLS("skills", R.string.ai_nav_skills),
    ADVANCED("advanced", R.string.ai_nav_conversation_performance)
}

internal object AiSettingsRoutes {
    const val EXTRA_SECTION = "aiSettingsSection"
    const val IMAGE = "aiNavImage"
    const val WEB = "aiNavWeb"
    const val TOOLS = "aiNavTools"
    const val ADVANCED = "aiNavAdvanced"
    const val ADD_SKILL = "aiAddSkillManual"

    // All previously indexed keys and previously missing real leaf items map
    // to exactly one destination, including legacy links to old group menus.
    private val targets = mapOf(
        AiSettingsSection.ROOT to setOf(PreferKey.aiAssistantEnabled, "aiManageProviders",
            "aiWorldBookManage", "aiWorkspace"),
        AiSettingsSection.MODELS to setOf("aiDefaultModelSettings", PreferKey.aiAskModelId,
            PreferKey.aiSummaryModelId, PreferKey.aiReadAloudRoleModelId),
        AiSettingsSection.IMAGE to setOf(IMAGE, PreferKey.aiCurrentImageProviderId,
            "aiImageProviderManage", "aiImageGallery"),
        AiSettingsSection.WEB to setOf(WEB, PreferKey.aiFreeSearchEnabled, PreferKey.aiFreeSearchEngine,
            PreferKey.aiFreeSearchPool, "aiFreeSearchTest", PreferKey.aiFreeSearchSearxngUrl,
            PreferKey.aiFreeSearchDegoogUrl, PreferKey.aiTavilyEnabled, PreferKey.aiTavilyApiKey,
            PreferKey.aiTavilyBaseUrl, PreferKey.aiTavilyTopic, PreferKey.aiTavilySearchDepth,
            PreferKey.aiTavilyMaxResults),
        AiSettingsSection.TOOLS to setOf(TOOLS, "aiManageNativeTools",
            PreferKey.aiAgentMaxToolRounds, PreferKey.aiReadToolMode),
        AiSettingsSection.MCP to setOf("aiManageMcpServers", "aiAddMcpServer"),
        AiSettingsSection.SKILLS to setOf(PreferKey.aiSkillPrompt, "aiImportDefaultSkill", ADD_SKILL),
        AiSettingsSection.ADVANCED to setOf(ADVANCED, PreferKey.aiEnterToSend,
            PreferKey.aiThinkingToolbarEnabled, "aiContextCompression", PreferKey.aiContextCompressionEnabled,
            PreferKey.aiContextWindowTokens, PreferKey.aiThinkingContextTokens)
    )
    // Opening a settings location must not run a tool, import a file, test
    // connectivity, or silently toggle a switch (even for a legacy non-search link).
    internal val landingOnlyTargets = setOf(
        PreferKey.aiAssistantEnabled, PreferKey.aiFreeSearchEnabled, PreferKey.aiTavilyEnabled,
        PreferKey.aiEnterToSend, PreferKey.aiThinkingToolbarEnabled,
        "aiContextCompression", PreferKey.aiContextCompressionEnabled,
        "aiImportDefaultSkill", "aiFreeSearchTest", "aiManageNativeTools"
    )

    internal val indexedKeys: Set<String> get() = targets.values.flatten().toSet()

    fun resolve(sectionId: String?, targetKey: String?): AiSettingsSection {
        val target = targetKey?.trim()
        val destination = target?.let { value -> targets.entries.firstOrNull { value in it.value }?.key }
        return destination ?: AiSettingsSection.entries.firstOrNull { it.id == sectionId }
            ?: AiSettingsSection.ROOT
    }
}
