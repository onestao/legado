package io.legado.app.ui.book.character

import io.legado.app.ui.main.ai.AiModelConfig
import io.legado.app.ui.main.ai.AiProviderConfig

/** Only models attached to an existing configured provider can be selected. */
internal fun eligibleKnowledgeModels(models: List<AiModelConfig>, providers: List<AiProviderConfig>): List<AiModelConfig> {
    val availableProviders = providers.filter { it.baseUrl.isNotBlank() }.map { it.id }.toSet()
    return models.filter { it.modelId.isNotBlank() && it.providerId in availableProviders }.distinctBy { it.id }
}

/** Never silently switch provider after the user chooses one that was later removed. */
internal fun chooseKnowledgeModel(models: List<AiModelConfig>, selection: String?, current: String?): AiModelConfig? =
    models.firstOrNull { it.id == (selection?.takeIf(String::isNotBlank) ?: current) }

internal fun knowledgeModelLabel(model: AiModelConfig, provider: AiProviderConfig?): String =
    provider?.name?.takeIf(String::isNotBlank)?.let { "${model.modelId} · $it" } ?: model.modelId
