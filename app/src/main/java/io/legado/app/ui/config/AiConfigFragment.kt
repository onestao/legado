package io.legado.app.ui.config

import android.content.Intent
import android.os.Bundle
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.help.ai.AiToolRegistry
import io.legado.app.help.ai.AiFreeWebSearch
import io.legado.app.help.config.AppConfig
import io.legado.app.help.http.newCallResponse
import io.legado.app.help.http.importHttpClient as okHttpClient
import io.legado.app.ui.config.compose.ComposeSettingFragment
import io.legado.app.ui.config.compose.SettingActionSpec
import io.legado.app.ui.config.compose.SettingItemSpec
import io.legado.app.ui.widget.compose.AppManagementListRow
import io.legado.app.ui.widget.compose.AppManagementMenuAction
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import io.legado.app.ui.widget.compose.showComposeChoiceListDialog
import io.legado.app.ui.config.compose.SettingPageSpec
import io.legado.app.ui.config.compose.SettingSectionSpec
import io.legado.app.ui.config.compose.SettingSwitchSpec
import io.legado.app.ui.widget.compose.showComposeActionListDialog
import io.legado.app.ui.widget.compose.showComposeConfirmDialog
import io.legado.app.ui.widget.compose.showComposeMultiChoiceDialog
import io.legado.app.ui.widget.compose.showComposeNumberPickerDialog
import io.legado.app.ui.widget.compose.showComposeTextInputDialog
import io.legado.app.ui.widget.compose.showComposeTextFormDialogWithChecks
import io.legado.app.ui.main.ai.AiModelConfig
import io.legado.app.ui.main.ai.AiMcpServerConfig
import io.legado.app.ui.main.ai.AiImageGalleryActivity
import io.legado.app.ui.main.ai.AiSkillConfig
import io.legado.app.ui.file.FileManageActivity
import io.legado.app.utils.observeEvent
import io.legado.app.utils.postEvent
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class AiConfigFragment : ComposeSettingFragment() {

    private val defaultSkillUrls = listOf(
        "https://raw.githubusercontent.com/DandanLLab/legadoSkill/main/.trae/skills/legado-book-source-tamer/SKILL.md",
        "https://raw.githubusercontent.com/DandanLLab/legadoSkill/main/skills/SKILLV0.7.md",
        "https://raw.githubusercontent.com/DandanLLab/legadoSkill/main/SKILL.md"
    )

    private companion object {
        const val KEY_IMPORT_DEFAULT_SKILL = "aiImportDefaultSkill"
        const val KEY_MANAGE_NATIVE_TOOLS = "aiManageNativeTools"
        const val KEY_AI_WORKSPACE = "aiWorkspace"
        const val KEY_WORLD_BOOK_MANAGE = "aiWorldBookManage"
        const val KEY_DEFAULT_MODEL_SETTINGS = "aiDefaultModelSettings"
        const val KEY_IMAGE_GALLERY = "aiImageGallery"
        const val KEY_IMAGE_PROVIDER_MANAGE = "aiImageProviderManage"
        const val KEY_MANAGE_PROVIDERS = "aiManageProviders"
        const val KEY_ADD_MCP_SERVER = "aiAddMcpServer"
        const val KEY_MANAGE_MCP_SERVERS = "aiManageMcpServers"
    }

    override fun onViewCreated(view: android.view.View, savedInstanceState: android.os.Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        observeEvent<Boolean>(EventBus.AI_CONFIG_CHANGED) {
            refreshUi()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    private var section = AiSettingsSection.ROOT
    private var openTargetItem = true
    override val autoOpenTargetItem: Boolean get() = openTargetItem

    override val titleRes: Int get() = section.titleRes

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val intent = requireActivity().intent
        val target = intent.getStringExtra("targetKey")?.trim()
        section = AiSettingsRoutes.resolve(intent.getStringExtra(AiSettingsRoutes.EXTRA_SECTION), target)
        openTargetItem = target == null || target !in AiSettingsRoutes.landingOnlyTargets
        // Intent is the single source of routing for recreation/process restore;
        // consuming the one-shot search target never sends the user back to root.
        intent.putExtra(AiSettingsRoutes.EXTRA_SECTION, section.id)
    }

    override fun normalizeTargetKey(rawKey: String): String =
        if (rawKey == "aiContextCompression") PreferKey.aiContextCompressionEnabled else rawKey

    private fun openSection(section: AiSettingsSection) {
        startActivity(Intent(requireContext(), ConfigActivity::class.java)
            .putExtra("configTag", ConfigTag.AI_CONFIG)
            .putExtra(AiSettingsRoutes.EXTRA_SECTION, section.id))
    }

    private fun entrance(key: String, destination: AiSettingsSection, summary: CharSequence) =
        SettingActionSpec(key = key, title = getString(destination.titleRes),
            summary = summary, onClick = { openSection(destination) })

    private fun group(@StringRes title: Int, vararg items: SettingItemSpec) =
        SettingSectionSpec(title = getString(title), items = items.toList())

    private fun stateLabel(enabled: Boolean) =
        getString(if (enabled) R.string.enabled else R.string.disabled)

    private fun sceneModelRow(key: String, @StringRes title: Int, model: AiModelConfig?,
        setter: (String?) -> Unit) = SettingActionSpec(
        key = key, title = getString(title), summary = sceneModelLabel(key, model),
        onClick = { selectDefaultModel(getString(title), AppConfig.aiExplicitSceneModelId(key), setter) }
    )

    override fun buildPageSpec(): SettingPageSpec {
        val canEnable = AppConfig.aiCurrentModelConfig != null
        val mcpServers = AppConfig.aiMcpServerList
        val enabledMcpCount = mcpServers.count { it.enabled }
        val imageProviders = AppConfig.aiImageProviderList
        val skills = AppConfig.aiSkillList
        val enabledSkillCount = skills.count { it.enabled }
        val worldBooks = AppConfig.aiWorldBookList
        val sections = when (section) {
            AiSettingsSection.ROOT -> listOf(
                group(R.string.ai_assistant,
                    SettingSwitchSpec(
                        key = PreferKey.aiAssistantEnabled,
                        title = getString(R.string.ai_enable),
                        summary = getString(
                            if (canEnable) {
                                R.string.ai_enable_summary
                            } else {
                                R.string.ai_enable_summary_disabled
                            }
                        ),
                        checked = AppConfig.aiAssistantEnabled,
                        enabled = canEnable,
                        onCheckedChange = { AppConfig.aiAssistantEnabled = it }
                    )
                ),
                group(R.string.ai_nav_models_services,
                    SettingActionSpec(
                        key = KEY_MANAGE_PROVIDERS,
                        title = getString(R.string.ai_nav_providers),
                        summary = if (AppConfig.aiProviderList.isEmpty()) {
                            getString(R.string.ai_no_providers)
                        } else {
                            buildString {
                                append(modelLabel(AppConfig.aiCurrentModelConfig))
                                append(" · ")
                                append(getString(R.string.ai_manage_providers_summary, AppConfig.aiProviderList.size))
                            }
                        },
                        onClick = {
                            startActivity(Intent(requireContext(), AiProviderManageActivity::class.java))
                        }
                    ),
                    entrance(KEY_DEFAULT_MODEL_SETTINGS, AiSettingsSection.MODELS, getString(R.string.ai_nav_models_summary)),
                    entrance(AiSettingsRoutes.IMAGE, AiSettingsSection.IMAGE, imageProviderLabel())
                ),
                group(R.string.ai_nav_web_and_tools,
                    entrance(AiSettingsRoutes.WEB, AiSettingsSection.WEB,
                        getString(R.string.ai_nav_web_summary, stateLabel(AppConfig.aiFreeSearchEnabled), stateLabel(AppConfig.aiTavilyEnabled))),
                    entrance(AiSettingsRoutes.TOOLS, AiSettingsSection.TOOLS,
                        getString(R.string.ai_nav_tools_summary, AiToolRegistry.effectiveEnabledToolNames().size)),
                    entrance(KEY_MANAGE_MCP_SERVERS, AiSettingsSection.MCP,
                        getString(R.string.ai_manage_mcp_servers_summary, enabledMcpCount, mcpServers.size))
                ),
                group(R.string.ai_nav_knowledge_extensions,
                    SettingActionSpec(
                        key = KEY_WORLD_BOOK_MANAGE,
                        title = "世界书管理",
                        summary = if (worldBooks.isEmpty()) {
                            "未配置世界书"
                        } else {
                            "${worldBooks.count { it.enabled }}/${worldBooks.size} 启用 · ${worldBooks.sumOf { it.entries.size }} 条目"
                        },
                        onClick = {
                            startActivity(Intent(requireContext(), AiWorldBookManageActivity::class.java))
                        }
                    ),
                    entrance(PreferKey.aiSkillPrompt, AiSettingsSection.SKILLS,
                        getString(R.string.ai_skill_prompt_summary, enabledSkillCount, skills.size)),
                    SettingActionSpec(
                        key = KEY_AI_WORKSPACE,
                        title = "AI 工作区",
                        summary = "查看 Agent 创建、编辑和备份的文件",
                        onClick = ::openAiWorkspace
                    )
                ),
                group(R.string.ai_nav_advanced,
                    entrance(AiSettingsRoutes.ADVANCED, AiSettingsSection.ADVANCED, getString(R.string.ai_nav_advanced_summary))
                )
            )
            AiSettingsSection.MODELS -> listOf(
                group(R.string.ai_nav_feature_models,
                    sceneModelRow(PreferKey.aiAskModelId, R.string.ai_nav_ask_model, AppConfig.aiAskModelConfig) { AppConfig.aiAskModelId = it },
                    sceneModelRow(PreferKey.aiSummaryModelId, R.string.ai_nav_summary_model, AppConfig.aiSummaryModelConfig) { AppConfig.aiSummaryModelId = it },
                    sceneModelRow(PreferKey.aiReadAloudRoleModelId, R.string.ai_nav_role_model, AppConfig.aiReadAloudRoleModelConfig) { AppConfig.aiReadAloudRoleModelId = it }
                )
            )
            AiSettingsSection.IMAGE -> listOf(
                group(R.string.ai_nav_image,
                    SettingActionSpec(key = PreferKey.aiCurrentImageProviderId, title = getString(R.string.ai_nav_image_default),
                        summary = imageProviderLabel(), onClick = ::selectDefaultImageProvider),
                    SettingActionSpec(
                        key = KEY_IMAGE_PROVIDER_MANAGE,
                        title = getString(R.string.ai_image_provider_manage),
                        summary = if (imageProviders.isEmpty()) {
                            getString(R.string.ai_image_provider_summary_empty)
                        } else {
                            getString(
                                R.string.ai_image_provider_summary,
                                imageProviders.count { it.enabled },
                                imageProviders.size
                            )
                        },
                        onClick = {
                            startActivity(Intent(requireContext(), AiImageProviderManageActivity::class.java))
                        }
                    ),
                    SettingActionSpec(
                        key = KEY_IMAGE_GALLERY,
                        title = getString(R.string.ai_image_gallery),
                        summary = getString(R.string.ai_image_gallery_summary),
                        onClick = {
                            startActivity(Intent(requireContext(), AiImageGalleryActivity::class.java))
                        }
                    )
                )
            )
            AiSettingsSection.WEB -> listOf(
                group(R.string.ai_nav_free_search,
                    SettingSwitchSpec(
                        key = PreferKey.aiFreeSearchEnabled,
                        title = getString(R.string.ai_free_search_enable),
                        summary = getString(R.string.ai_free_search_enable_summary),
                        checked = AppConfig.aiFreeSearchEnabled,
                        onCheckedChange = { AppConfig.aiFreeSearchEnabled = it; refreshUi() }
                    ),
                    SettingActionSpec(
                        key = PreferKey.aiFreeSearchEngine,
                        title = getString(R.string.ai_free_search_engine),
                        summary = if (AppConfig.aiFreeSearchEngine == AiFreeWebSearch.AUTO)
                            getString(R.string.ai_free_search_auto)
                        else AiFreeWebSearch.Engine.fromId(AppConfig.aiFreeSearchEngine)?.let(::freeSearchLabel).orEmpty(),
                        onClick = ::showFreeSearchEngineDialog
                    ),
                    SettingActionSpec(
                        key = PreferKey.aiFreeSearchPool,
                        title = getString(R.string.ai_free_search_pool),
                        summary = AiFreeWebSearch.engines.filter { it.id in AppConfig.aiFreeSearchPool }
                            .joinToString(" · ") { it.label }.ifBlank { getString(R.string.ai_free_search_empty) },
                        onClick = ::showFreeSearchPoolDialog
                    ),
                    SettingActionSpec(
                        key = "aiFreeSearchTest",
                        title = getString(R.string.ai_free_search_test),
                        summary = getString(R.string.ai_free_search_test_summary),
                        onClick = ::showFreeSearchTestDialog
                    ),
                    SettingActionSpec(
                        key = PreferKey.aiFreeSearchSearxngUrl,
                        title = "SearXNG",
                        summary = AppConfig.aiFreeSearchSearxngUrl.ifBlank { getString(R.string.ai_free_search_instance) },
                        onClick = { showFreeSearchInstanceDialog(true) }
                    ),
                    SettingActionSpec(
                        key = PreferKey.aiFreeSearchDegoogUrl,
                        title = "Degoog",
                        summary = AppConfig.aiFreeSearchDegoogUrl.ifBlank { getString(R.string.ai_free_search_instance) },
                        onClick = { showFreeSearchInstanceDialog(false) }
                    )
                ),
                group(R.string.ai_nav_tavily,
                    SettingSwitchSpec(
                        key = PreferKey.aiTavilyEnabled,
                        title = getString(R.string.ai_tavily_enable),
                        summary = getString(
                            if (AppConfig.aiTavilyApiKey.isBlank()) {
                                R.string.ai_tavily_enable_summary_missing
                            } else {
                                R.string.ai_tavily_enable_summary
                            }
                        ),
                        checked = booleanSetting(PreferKey.aiTavilyEnabled, false),
                        onCheckedChange = { updateBooleanSetting(PreferKey.aiTavilyEnabled, it) }
                    ),
                    SettingActionSpec(
                        key = PreferKey.aiTavilyApiKey,
                        title = getString(R.string.ai_tavily_api_key),
                        summary = if (AppConfig.aiTavilyApiKey.isBlank()) {
                            getString(R.string.ai_tavily_api_key_summary)
                        } else {
                            getString(R.string.ai_tavily_api_key_summary_ready)
                        },
                        onClick = ::showTavilyApiKeyDialog
                    ),
                    SettingActionSpec(
                        key = PreferKey.aiTavilyBaseUrl,
                        title = getString(R.string.ai_tavily_base_url),
                        summary = AppConfig.aiTavilyBaseUrl,
                        onClick = ::showTavilyBaseUrlDialog
                    ),
                    SettingActionSpec(
                        key = PreferKey.aiTavilyTopic,
                        title = getString(R.string.ai_tavily_topic),
                        summary = tavilyTopicLabel(),
                        onClick = ::showTavilyTopicDialog
                    ),
                    SettingActionSpec(
                        key = PreferKey.aiTavilySearchDepth,
                        title = getString(R.string.ai_tavily_search_depth),
                        summary = tavilySearchDepthLabel(),
                        onClick = ::showTavilySearchDepthDialog
                    ),
                    SettingActionSpec(
                        key = PreferKey.aiTavilyMaxResults,
                        title = getString(R.string.ai_tavily_max_results),
                        summary = AppConfig.aiTavilyMaxResults.toString(),
                        onClick = ::showTavilyMaxResultsDialog
                    )
                )
            )
            AiSettingsSection.TOOLS -> listOf(
                group(R.string.ai_nav_tools,
                    SettingActionSpec(
                        key = KEY_MANAGE_NATIVE_TOOLS,
                        title = getString(R.string.ai_manage_native_tools),
                        summary = "${getString(R.string.ai_manage_native_tools_summary)} · ${AiToolRegistry.effectiveEnabledToolNames().size}",
                        onClick = ::showManageNativeToolsDialog
                    ),
                    SettingActionSpec(
                        key = PreferKey.aiReadToolMode,
                        title = "正文问 AI 工具范围",
                        summary = readToolModeLabel(),
                        onClick = ::showReadToolModeDialog
                    ),
                    SettingActionSpec(
                        key = PreferKey.aiAgentMaxToolRounds,
                        title = "AI 工具轮次上限",
                        summary = "${AppConfig.aiAgentMaxToolRounds} 轮",
                        onClick = ::showAgentMaxToolRoundsDialog
                    )
                )
            )
            AiSettingsSection.MCP -> listOf(
                SettingSectionSpec(items = mcpServers.map { server ->
                    SettingActionSpec(key = "mcp:${server.id}", title = server.name, onClick = {
                        AppConfig.aiMcpServerList.firstOrNull { it.id == server.id }?.let { showEditMcpServerDialog(it) }
                    })
                }),
                group(R.string.ai_nav_mcp,
                    SettingActionSpec(
                        key = KEY_ADD_MCP_SERVER,
                        title = getString(R.string.ai_add_mcp_server),
                        summary = getString(R.string.ai_add_mcp_server_summary),
                        onClick = { showEditMcpServerDialog() }
                    )
                )
            )
            AiSettingsSection.SKILLS -> listOf(
                SettingSectionSpec(items = skills.map { skill ->
                    SettingActionSpec(key = "skill:${skill.id}", title = skill.name, onClick = {
                        AppConfig.aiSkillList.firstOrNull { it.id == skill.id }?.let { showSkillEditDialog(it) }
                    })
                }),
                group(R.string.ai_nav_skills,
                    SettingActionSpec(key = AiSettingsRoutes.ADD_SKILL, title = getString(R.string.ai_add_skill_manual),
                        onClick = { showSkillEditDialog() }),
                    SettingActionSpec(
                        key = KEY_IMPORT_DEFAULT_SKILL,
                        title = getString(R.string.ai_import_default_skill),
                        summary = getString(R.string.ai_import_default_skill_summary),
                        onClick = ::importDefaultSkill
                    )
                )
            )
            AiSettingsSection.ADVANCED -> listOf(
                group(R.string.ai_nav_conversation,
                    switch(
                        key = PreferKey.aiEnterToSend,
                        title = getString(R.string.ai_enter_to_send),
                        summary = getString(R.string.ai_enter_to_send_summary),
                        defaultValue = true
                    ),
                    switch(
                        key = PreferKey.aiThinkingToolbarEnabled,
                        title = "显示思考工具栏",
                        summary = "关闭后聊天页不显示思考和工具调用过程卡片，不影响后台执行",
                        defaultValue = true
                    )
                ),
                group(R.string.ai_context_compression,
                    SettingSwitchSpec(key = PreferKey.aiContextCompressionEnabled, title = getString(R.string.ai_context_compression_enabled),
                        summary = getString(R.string.ai_context_compression_summary_default),
                        checked = AppConfig.aiContextCompressionEnabled,
                        onCheckedChange = { AppConfig.aiContextCompressionEnabled = it; refreshUi() }),
                    SettingActionSpec(key = PreferKey.aiContextWindowTokens, title = getString(R.string.ai_context_tokens),
                        summary = AppConfig.aiContextWindowTokens.toString(), onClick = { showTokenSelector(true) }),
                    SettingActionSpec(key = PreferKey.aiThinkingContextTokens, title = getString(R.string.ai_thinking_context_tokens),
                        summary = AppConfig.aiThinkingContextTokens.toString(), onClick = { showTokenSelector(false) })
                )
            )
        }
        return SettingPageSpec(titleRes = titleRes, sections = sections)
    }

    override fun pageHeaderKeys(page: SettingPageSpec): Set<String> =
        page.sections.flatMap { it.items }.map { it.key }
            .filter { it.startsWith("mcp:") || it.startsWith("skill:") }.toSet()

    @Composable
    override fun PageHeader(page: SettingPageSpec, onItemClick: (SettingItemSpec) -> Unit) {
        val palette = rememberAppManagementPalette()
        val records = page.sections.flatMap { it.items }.associateBy { it.key }
        Column {
            if (section == AiSettingsSection.MCP) AppConfig.aiMcpServerList.forEach { server ->
                key(server.id) {
                    val spec = records["mcp:${server.id}"]
                    if (spec != null) AppManagementListRow(
                        modifier = Modifier.testTag(spec.key), palette = palette,
                        title = server.name, subtitle = listOfNotNull(stateLabel(server.enabled),
                            runCatching { android.net.Uri.parse(server.endpoint).host }.getOrNull()?.takeIf { it.isNotBlank() }
                        ).joinToString(" · "),
                        selectionVisible = false, drawPanelImage = false,
                        onClick = { onItemClick(spec) }, switchChecked = server.enabled,
                        onSwitchChange = { enabled ->
                            val current = AppConfig.aiMcpServerList
                            if (current.any { it.id == server.id && it.enabled != enabled }) {
                                AppConfig.aiMcpServerList = current.map {
                                    if (it.id == server.id) it.copy(enabled = enabled) else it
                                }
                                refreshUi()
                            }
                        },
                        moreActions = listOf(AppManagementMenuAction(getString(R.string.ai_remove_mcp_server), danger = true) {
                            AppConfig.aiMcpServerList.firstOrNull { it.id == server.id }?.let(::confirmRemoveMcpServer)
                        })
                    )
                }
            }
            if (section == AiSettingsSection.SKILLS) AppConfig.aiSkillList.forEach { skill ->
                key(skill.id) {
                    val spec = records["skill:${skill.id}"]
                    if (spec != null) AppManagementListRow(
                        modifier = Modifier.testTag(spec.key), palette = palette,
                        title = skill.name, subtitle = stateLabel(skill.enabled),
                        selectionVisible = false, drawPanelImage = false,
                        onClick = { onItemClick(spec) }, switchChecked = skill.enabled,
                        onSwitchChange = { enabled ->
                            val current = AppConfig.aiSkillList
                            if (current.any { it.id == skill.id && it.enabled != enabled }) {
                                AppConfig.aiSkillList = current.map {
                                    if (it.id == skill.id) it.copy(enabled = enabled) else it
                                }
                                refreshUi()
                            }
                        },
                        moreActions = listOf(AppManagementMenuAction(getString(R.string.delete), danger = true) {
                            AppConfig.aiSkillList.firstOrNull { it.id == skill.id }?.let(::confirmRemoveSkill)
                        })
                    )
                }
            }
        }
    }

    override fun onSettingPreferenceChanged(key: String) {
        when (key) {
            PreferKey.aiAssistantEnabled -> refreshUi(notifyMain = true)
            PreferKey.aiAskModelId,
            PreferKey.aiSummaryModelId,
            PreferKey.aiReadAloudRoleModelId,
            PreferKey.aiCurrentImageProviderId -> refreshUi()
            PreferKey.aiReadToolMode -> refreshUi()
        }
    }

    private fun openAiWorkspace() {
        val root = File(requireContext().filesDir, "ai_workspace").apply { mkdirs() }
        startActivity(
            Intent(requireContext(), FileManageActivity::class.java)
                .putExtra(FileManageActivity.EXTRA_ROOT_PATH, root.absolutePath)
                .putExtra(FileManageActivity.EXTRA_TITLE, "AI 工作区")
        )
    }

    private fun showAgentMaxToolRoundsDialog() {
        showComposeNumberPickerDialog(
            title = "AI 工具轮次上限",
            value = AppConfig.aiAgentMaxToolRounds,
            minValue = 4,
            maxValue = 64,
            onValue = { value ->
                AppConfig.aiAgentMaxToolRounds = value
                refreshUi()
            }
        )
    }

    private fun switch(
        key: String,
        title: String,
        summary: String,
        defaultValue: Boolean
    ): SettingSwitchSpec {
        return SettingSwitchSpec(
            key = key,
            title = title,
            summary = summary,
            checked = booleanSetting(key, defaultValue),
            onCheckedChange = { updateBooleanSetting(key, it) }
        )
    }

    private fun readToolModeLabel(): String {
        return when (AppConfig.aiReadToolMode) {
            AppConfig.AI_READ_TOOL_MODE_ALL -> "全量工具"
            AppConfig.AI_READ_TOOL_MODE_SAFE -> "阅读安全工具"
            else -> "使用已启用工具"
        }
    }

    private fun tavilyTopicLabel(): String {
        return getString(
            when (AppConfig.aiTavilyTopic) {
                "news" -> R.string.ai_tavily_topic_news
                "finance" -> R.string.ai_tavily_topic_finance
                else -> R.string.ai_tavily_topic_general
            }
        )
    }

    private fun tavilySearchDepthLabel(): String {
        return getString(
            when (AppConfig.aiTavilySearchDepth) {
                "advanced" -> R.string.ai_tavily_search_depth_advanced
                "ultra-fast" -> R.string.ai_tavily_search_depth_ultra_fast
                else -> R.string.ai_tavily_search_depth_basic
            }
        )
    }

    private fun showReadToolModeDialog() {
        val values = listOf(
            AppConfig.AI_READ_TOOL_MODE_ENABLED,
            AppConfig.AI_READ_TOOL_MODE_SAFE,
            AppConfig.AI_READ_TOOL_MODE_ALL
        )
        val labels = listOf(
            "使用已启用工具",
            "阅读安全工具",
            "全量工具"
        )
        showComposeActionListDialog(
            title = "正文问 AI 工具范围",
            labels = labels.mapIndexed { index, label ->
                if (values[index] == AppConfig.aiReadToolMode) "$label ✓" else label
            }
        ) { index ->
            AppConfig.aiReadToolMode = values[index]
            refreshUi()
        }
    }

    private fun selectDefaultModel(
        title: String,
        currentId: String?,
        onSelect: (String?) -> Unit
    ) {
        val providers = AppConfig.aiProviderList
        val order = providers.mapIndexed { index, provider -> provider.id to index }.toMap()
        val models = AppConfig.aiModelConfigList.sortedBy { order[it.providerId] ?: Int.MAX_VALUE }
        if (models.isEmpty()) {
            toastOnUi(R.string.ai_no_models)
            return
        }
        val providerNameMap = providers.associateBy({ it.id }, { it.name })
        showComposeChoiceListDialog(
            title = title,
            labels = listOf(getString(R.string.ai_follow_default_model)) + models.map { model ->
                val label = providerNameMap[model.providerId]?.takeIf { it.isNotBlank() }
                    ?.let { "${model.modelId} - $it" } ?: model.modelId
                label
            },
            selectedIndex = if (currentId == null) 0 else models.indexOfFirst { it.id == currentId }
                .takeIf { it >= 0 }?.plus(1) ?: -1
        ) { index ->
            if (index == 0) onSelect(null) else {
                val id = models.getOrNull(index - 1)?.id ?: return@showComposeChoiceListDialog
                if (AppConfig.aiModelConfigList.none { it.id == id }) return@showComposeChoiceListDialog
                onSelect(id)
            }
            refreshUi()
        }
    }

    private fun selectDefaultImageProvider() {
        val providers = AppConfig.aiEnabledImageProviders
        if (providers.isEmpty()) {
            toastOnUi(R.string.ai_image_provider_summary_empty)
            return
        }
        val currentId = AppConfig.aiCurrentImageProvider?.id
        showComposeActionListDialog(
            title = "图像生成供应商",
            labels = providers.map { provider ->
                val label = provider.displayName()
                if (provider.id == currentId) "$label ✓" else label
            }
        ) { index ->
            AppConfig.aiCurrentImageProviderId = providers[index].id
            refreshUi()
        }
    }

    private fun sceneModelLabel(key: String, model: AiModelConfig?): String =
        if (AppConfig.aiExplicitSceneModelId(key) == null) getString(R.string.ai_follow_default_model_summary, modelLabel(model)) else modelLabel(model)

    private fun modelLabel(model: AiModelConfig?): String {
        model ?: return "未配置"
        val providerName = AppConfig.aiProviderList.firstOrNull { it.id == model.providerId }
            ?.name
            ?.takeIf { it.isNotBlank() }
        return providerName?.let { "${model.modelId} - $it" } ?: model.modelId
    }

    private fun imageProviderLabel(): String {
        return AppConfig.aiCurrentImageProvider?.displayName() ?: "未配置"
    }

    private fun showEditMcpServerDialog(server: AiMcpServerConfig? = null) {
        showComposeTextFormDialogWithChecks(
            title = getString(
                if (server == null) R.string.ai_add_mcp_server else R.string.ai_edit_mcp_server
            ),
            labels = listOf(
                getString(R.string.ai_mcp_server_name),
                getString(R.string.ai_mcp_server_endpoint),
                getString(R.string.ai_api_key)
            ),
            initialValues = listOf(
                server?.name.orEmpty(),
                server?.endpoint.orEmpty(),
                server?.apiKey.orEmpty()
            ),
            passwordFields = setOf(2),
            checkboxLabels = listOf(getString(R.string.ai_mcp_server_enabled)),
            checkedIndices = if (server?.enabled != false) setOf(0) else emptySet(),
            validateInput = { values ->
                val name = values.getOrNull(0).orEmpty().trim()
                val endpoint = values.getOrNull(1).orEmpty().trim()
                when {
                    name.isEmpty() -> {
                        toastOnUi(R.string.ai_mcp_server_name_required)
                        false
                    }
                    endpoint.isEmpty() -> {
                        toastOnUi(R.string.ai_mcp_server_endpoint_required)
                        false
                    }
                    else -> true
                }
            },
            onPositive = { values, checked ->
                val name = values[0].trim()
                val endpoint = values[1].trim()
                val apiKey = values[2].trim()
                val enabled = checked.getOrElse(0) { true }
                val servers = AppConfig.aiMcpServerList.toMutableList()
                val updated = server?.copy(
                    name = name,
                    endpoint = endpoint,
                    apiKey = apiKey,
                    enabled = enabled
                ) ?: AiMcpServerConfig(
                    name = name,
                    endpoint = endpoint,
                    apiKey = apiKey,
                    enabled = enabled
                )
                val targetIndex = servers.indexOfFirst { it.id == updated.id }
                if (server != null && targetIndex < 0) return@showComposeTextFormDialogWithChecks
                if (targetIndex >= 0) {
                    servers[targetIndex] = updated
                } else {
                    servers.add(updated)
                }
                AppConfig.aiMcpServerList = servers
                refreshUi()
                toastOnUi(R.string.ai_mcp_server_saved)
            }
        )
    }

    private fun confirmRemoveMcpServer(server: AiMcpServerConfig) {
        showComposeConfirmDialog(
            title = server.name,
            message = getString(R.string.ai_remove_mcp_server_confirm),
            onPositive = {
                AppConfig.aiMcpServerList = AppConfig.aiMcpServerList.filterNot { it.id == server.id }
                refreshUi()
                toastOnUi(R.string.ai_mcp_server_removed)
            }
        )
    }


    private fun showTokenSelector(contextWindow: Boolean) {
        val values = if (contextWindow) {
            listOf(32_000, 64_000, 128_000, 258_000, 512_000, 1_000_000)
        } else {
            listOf(0, 32_000, 64_000, 128_000, 258_000)
        }
        showComposeActionListDialog(
            title = if (contextWindow) getString(R.string.ai_context_tokens) else getString(R.string.ai_thinking_context_tokens),
            labels = values.map { it.toString() }
        ) { index ->
            if (contextWindow) AppConfig.aiContextWindowTokens = values[index]
            else AppConfig.aiThinkingContextTokens = values[index]
            refreshUi()
        }
    }

    private fun showManageNativeToolsDialog() {
        lifecycleScope.launch {
            val tools = runCatching { AiToolRegistry.resolveAllToolNamesForManage() }
                .getOrDefault(emptyList())
            if (tools.isEmpty()) {
                toastOnUi(R.string.not_available)
                return@launch
            }
            val groupedTools = tools.map { AiToolRegistry.metaOfTool(it) }
                .groupBy { it.group }
                .toSortedMap(compareBy { groupOrder(it) })
            val toolNames = mutableListOf<String>()
            val toolLabels = mutableListOf<String>()
            groupedTools.forEach { (group, groupTools) ->
                toolNames.add("__group_$group")
                toolLabels.add("--- $group ---")
                groupTools.sortedBy { it.label }.forEach { tool ->
                    toolNames.add(tool.name)
                    toolLabels.add(tool.label)
                }
            }
            val enabledToolNames = AiToolRegistry.effectiveEnabledToolNames()
            val checkedIndices = toolNames.indices
                .filter { i -> toolNames[i] in enabledToolNames }
                .toSet()
            showComposeMultiChoiceDialog(
                title = getString(R.string.ai_manage_native_tools),
                labels = toolLabels,
                checkedIndices = checkedIndices,
                positiveText = getString(android.R.string.ok),
                negativeText = getString(R.string.cancel),
                onPositive = { checked ->
                    val newEnabled = mutableSetOf<String>()
                    checked.forEachIndexed { index, isChecked ->
                        if (isChecked && !toolNames[index].startsWith("__group_")) {
                            newEnabled.add(toolNames[index])
                        }
                    }
                    AppConfig.aiEnabledToolNames = newEnabled
                    refreshUi()
                }
            )
        }
    }

    private fun groupOrder(group: String): Int {
        return when (group) {
            "书架" -> 0
            "AI workspace" -> 1
            "书源" -> 2
            "阅读" -> 3
            "阅读网络" -> 4
            "联网搜索" -> 5
            "AI 生图" -> 6
            "角色资料" -> 7
            "设置" -> 8
            "MCP 工具" -> 9
            else -> 9
        }
    }

    private fun freeSearchLabel(engine: AiFreeWebSearch.Engine): String =
        engine.label + if (engine.experimental) " · " + getString(R.string.ai_free_search_experimental) else ""

    private fun showFreeSearchEngineDialog() {
        val engines = AiFreeWebSearch.engines
        showComposeActionListDialog(
            title = getString(R.string.ai_free_search_engine),
            labels = listOf(getString(R.string.ai_free_search_auto)) + engines.map(::freeSearchLabel)
        ) { index ->
            AppConfig.aiFreeSearchEngine = if (index == 0) AiFreeWebSearch.AUTO else engines[index - 1].id
            refreshUi()
        }
    }

    private fun showFreeSearchPoolDialog() {
        val engines = AiFreeWebSearch.engines
        showComposeMultiChoiceDialog(
            title = getString(R.string.ai_free_search_pool),
            labels = engines.map(::freeSearchLabel),
            checkedIndices = engines.indices.filter { engines[it].id in AppConfig.aiFreeSearchPool }.toSet(),
            positiveText = getString(android.R.string.ok),
            negativeText = getString(R.string.cancel),
            onPositive = { checked ->
                AppConfig.aiFreeSearchPool = engines.indices.filter { checked[it] }.map { engines[it].id }.toSet()
                refreshUi()
            }
        )
    }

    private fun showFreeSearchTestDialog() {
        val engines = AiFreeWebSearch.engines
        showComposeActionListDialog(
            title = getString(R.string.ai_free_search_test),
            labels = engines.map(::freeSearchLabel)
        ) { index ->
            val engine = engines[index]
            toastOnUi(getString(R.string.ai_free_search_testing, engine.label))
            lifecycleScope.launch {
                val result = AiFreeWebSearch.test(engine.id)
                val count = result.optJSONArray("results")?.length() ?: 0
                val status = result.optJSONArray("attempts")?.optJSONObject(0)?.optString("status").orEmpty()
                if (result.optBoolean("ok") && count > 0) {
                    toastOnUi(getString(R.string.ai_free_search_test_ok, engine.label, count))
                } else {
                    toastOnUi(getString(R.string.ai_free_search_test_failed, engine.label, status))
                }
            }
        }
    }

    private fun showFreeSearchInstanceDialog(searxng: Boolean) {
        showComposeTextInputDialog(
            title = if (searxng) "SearXNG" else "Degoog",
            hint = "https://search.example.org",
            initialValue = if (searxng) AppConfig.aiFreeSearchSearxngUrl else AppConfig.aiFreeSearchDegoogUrl,
            onPositive = { value ->
                if (searxng) AppConfig.aiFreeSearchSearxngUrl = value
                else AppConfig.aiFreeSearchDegoogUrl = value
                refreshUi()
            }
        )
    }

    private fun showTavilyApiKeyDialog() {
        showComposeTextFormDialogWithChecks(
            title = getString(R.string.ai_tavily_api_key),
            labels = listOf(getString(R.string.ai_tavily_api_key)),
            initialValues = listOf(AppConfig.aiTavilyApiKey),
            passwordFields = setOf(0),
            checkboxLabels = emptyList(),
            checkedIndices = emptySet(),
            onPositive = { values, _ ->
                AppConfig.aiTavilyApiKey = values.getOrElse(0) { "" }
                refreshUi()
            }
        )
    }

    private fun showTavilyBaseUrlDialog() {
        showComposeTextInputDialog(
            title = getString(R.string.ai_tavily_base_url),
            hint = "https://api.tavily.com/search",
            initialValue = AppConfig.aiTavilyBaseUrl,
            neutralText = getString(R.string.restore_default),
            onPositive = { text ->
                AppConfig.aiTavilyBaseUrl = text
                refreshUi()
            },
            onNeutral = {
                AppConfig.aiTavilyBaseUrl = "https://api.tavily.com/search"
                refreshUi()
            }
        )
    }

    private fun showTavilyTopicDialog() {
        val values = listOf("general", "news", "finance")
        val labels = listOf(
            getString(R.string.ai_tavily_topic_general),
            getString(R.string.ai_tavily_topic_news),
            getString(R.string.ai_tavily_topic_finance)
        )
        showComposeActionListDialog(
            title = getString(R.string.ai_tavily_topic),
            labels = labels
        ) { index ->
            AppConfig.aiTavilyTopic = values[index]
            refreshUi()
        }
    }

    private fun showTavilySearchDepthDialog() {
        val values = listOf("basic", "advanced", "ultra-fast")
        val labels = listOf(
            getString(R.string.ai_tavily_search_depth_basic),
            getString(R.string.ai_tavily_search_depth_advanced),
            getString(R.string.ai_tavily_search_depth_ultra_fast)
        )
        showComposeActionListDialog(
            title = getString(R.string.ai_tavily_search_depth),
            labels = labels
        ) { index ->
            AppConfig.aiTavilySearchDepth = values[index]
            refreshUi()
        }
    }

    private fun showTavilyMaxResultsDialog() {
        showComposeNumberPickerDialog(
            title = getString(R.string.ai_tavily_max_results),
            value = AppConfig.aiTavilyMaxResults,
            minValue = 1,
            maxValue = 10,
            onValue = { value ->
                AppConfig.aiTavilyMaxResults = value
                refreshUi()
            }
        )
    }

    private fun importDefaultSkill() {
        toastOnUi(R.string.ai_skill_importing)
        lifecycleScope.launch {
            val result = withContext(IO) {
                runCatching {
                    var lastError = ""
                    defaultSkillUrls.forEach { skillUrl ->
                        okHttpClient.newCallResponse {
                            url(skillUrl)
                        }.use { response ->
                            if (response.isSuccessful) {
                                return@runCatching skillUrl to response.body.string()
                            }
                            lastError = "${response.code} ${response.message}"
                        }
                    }
                    error(lastError.ifBlank { "No available SKILL.md" })
                }
            }
            result.onSuccess { (skillUrl, skill) ->
                if (skill.isBlank()) {
                    toastOnUi(R.string.ai_skill_import_empty)
                    return@onSuccess
                }
                val skillConfig = parseSkillConfig(skill, skillUrl)
                AppConfig.aiSkillList = AppConfig.aiSkillList
                    .filterNot { it.sourceUrl == skillConfig.sourceUrl || it.name == skillConfig.name }
                    .plus(skillConfig)
                refreshUi()
                toastOnUi(R.string.ai_skill_imported)
            }.onFailure {
                toastOnUi(getString(R.string.ai_skill_import_failed, it.localizedMessage ?: "Error"))
            }
        }
    }

    private fun showSkillEditDialog(skill: AiSkillConfig? = null) {
        showComposeTextInputDialog(
            title = getString(R.string.ai_skill_prompt),
            hint = getString(R.string.ai_skill_prompt_hint),
            initialValue = skill?.content.orEmpty(),
            minLines = 8,
            maxLines = 16,
            validateInput = { text ->
                if (text.isBlank()) {
                    toastOnUi(R.string.ai_skill_import_empty)
                    false
                } else {
                    true
                }
            },
            onPositive = { content ->
                val updated = parseSkillConfig(content, skill?.sourceUrl.orEmpty(), skill)
                val skills = AppConfig.aiSkillList.toMutableList()
                val index = skills.indexOfFirst { it.id == updated.id }
                if (skill != null && index < 0) return@showComposeTextInputDialog
                if (index >= 0) {
                    skills[index] = updated
                } else {
                    skills.add(updated)
                }
                AppConfig.aiSkillList = skills
                refreshUi()
            }
        )
    }

    private fun confirmRemoveSkill(skill: AiSkillConfig) {
        showComposeConfirmDialog(
            title = skill.name,
            message = getString(R.string.ai_remove_skill_confirm),
            onPositive = {
                AppConfig.aiSkillList = AppConfig.aiSkillList.filterNot { it.id == skill.id }
                refreshUi()
            }
        )
    }

    private fun parseSkillConfig(
        content: String,
        sourceUrl: String = "",
        oldSkill: AiSkillConfig? = null
    ): AiSkillConfig {
        val name = Regex("""(?m)^\s*name:\s*["']?([^"'\n]+)["']?\s*$""")
            .find(content)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            .orEmpty()
        val description = Regex("""(?m)^\s*description:\s*["']?([^"'\n]+)["']?\s*$""")
            .find(content)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            .orEmpty()
        return (oldSkill ?: AiSkillConfig(
            name = name.ifBlank { getString(R.string.ai_skill_default_name) },
            content = content
        )).copy(
            name = name.ifBlank { oldSkill?.name ?: getString(R.string.ai_skill_default_name) },
            description = description.ifBlank { oldSkill?.description.orEmpty() },
            content = content.trim(),
            sourceUrl = sourceUrl.ifBlank { oldSkill?.sourceUrl.orEmpty() },
            enabled = oldSkill?.enabled ?: true
        )
    }

    private fun refreshUi(notifyMain: Boolean = false) {
        val canEnable = AppConfig.aiCurrentModelConfig != null
        val storedEnabled = booleanSetting(PreferKey.aiAssistantEnabled, false)
        if (!canEnable && storedEnabled) {
            AppConfig.aiAssistantEnabled = false
        }
        refreshSettings()
        if (notifyMain || (!canEnable && storedEnabled)) {
            postEvent(EventBus.NOTIFY_MAIN, false)
        }
    }

}
