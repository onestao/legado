package io.legado.app.ui.book.character

import io.legado.app.ui.main.ai.AiModelConfig
import io.legado.app.ui.main.ai.AiProviderConfig
import org.junit.Assert.*
import org.junit.Test

class KnowledgeAiModelSelectionTest {
    private val providers = listOf(AiProviderConfig(id="one", name="网关 A", baseUrl="https://example.invalid"),
        AiProviderConfig(id="two", name="网关 B", baseUrl="https://example.invalid"),
        AiProviderConfig(id="broken", name="未完成", baseUrl=""))
    private val models = listOf(AiModelConfig("id1","one","shared/name"),
        AiModelConfig("id2","two","shared/name"), AiModelConfig("id3","broken","unused"),
        AiModelConfig("id4","removed","unused"))
    @Test fun currentDefaultAndExplicitSceneSelectionAreIndependent() {
        val eligible = eligibleKnowledgeModels(models,providers)
        assertEquals(models.take(2),eligible)
        assertEquals(models[0],chooseKnowledgeModel(eligible,null,"id1"))
        assertEquals(models[1],chooseKnowledgeModel(eligible,"id2","id1"))
        assertEquals("shared/name · 网关 B",knowledgeModelLabel(models[1],providers[1]))
    }
    @Test fun removedSelectedModelNeverSilentlyUsesAnotherGateway() {
        val eligible = eligibleKnowledgeModels(models,providers)
        assertNull(chooseKnowledgeModel(eligible,"id4","id1"))
        assertNull(chooseKnowledgeModel(emptyList(),null,"id1"))
    }
}
