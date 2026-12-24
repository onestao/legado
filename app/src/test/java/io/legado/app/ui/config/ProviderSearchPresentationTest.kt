package io.legado.app.ui.config

import org.junit.Assert.*
import org.junit.Test

class ProviderSearchPresentationTest {
    @Test fun blankMatchesAll() = assertTrue(providerSearchMatches("  ", "", ""))
    @Test fun modelIdCaseInsensitive() = assertTrue(providerSearchMatches("  DEEPSEEK-V3  ", "vendor/deepseek-v3", "网关"))
    @Test fun providerOrGatewayMatch() = assertTrue(providerSearchMatches("自定义", "自定义网关", "https://example.com/v1"))
    @Test fun exactSlashIsNotNormalized() = assertFalse(providerSearchMatches("vendor-model", "vendor/model", "other"))
    @Test fun duplicateModelAcrossGatewaysCanBeDistinguishedByProviderSearch() {
        assertTrue(providerSearchMatches("网关甲", "gemini-2.5", "网关甲"))
        assertFalse(providerSearchMatches("网关甲", "gemini-2.5", "网关乙"))
    }
    @Test fun noCredentialFieldIsRequired() = assertFalse(providerSearchMatches("synthetic-key", "服务名", "https://example.com"))
}
