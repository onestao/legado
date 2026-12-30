package io.legado.app.ui.config

import io.legado.app.ui.main.ai.AI_API_MODE_CHAT_COMPLETIONS
import io.legado.app.ui.main.ai.AiProviderConfig
import org.junit.Assert.*
import org.junit.Test

class AiProviderEditorSessionTest {
    private val saved = AiProviderConfig(
        id = "synthetic-provider", name = "Synthetic", baseUrl = "https://invalid.example",
        apiKey = "synthetic-secret", headers = "synthetic-header"
    )

    @Test fun rotationRetainsDraftButRevokesFormerHostLease() {
        val owner = AiProviderEditorSession()
        val first = owner.attach()
        owner.providerId = saved.id
        owner.loadedProvider = saved
        owner.bindProvider(saved)
        owner.resetBaseline()
        owner.providerName = "Unsaved"
        val provisional = owner.provisionalId
        assertTrue(owner.isDirty())
        owner.detach(first)
        assertFalse(owner.owns(first))
        val newHost = owner.attach()
        assertFalse(owner.owns(first))
        assertTrue(owner.owns(newHost))
        assertEquals("Unsaved", owner.providerName)
        assertEquals("synthetic-secret", owner.providerApiKey)
        assertEquals("synthetic-header", owner.providerHeaders)
        assertEquals(provisional, owner.provisionalId)
        owner.detach(first) // late old lifecycle callback must not invalidate new host
        assertTrue(owner.owns(newHost))
        assertTrue(owner.isDirty())
    }

    @Test fun onlyExactSavedFormAllowsModelScopeAndBaselineReset() {
        val owner = AiProviderEditorSession()
        owner.attach()
        owner.bindProvider(saved)
        owner.resetBaseline()
        assertFalse(owner.isDirty())
        assertTrue(owner.draftMatches(saved))
        owner.providerHeaders = "changed"
        assertTrue(owner.isDirty())
        assertFalse(owner.draftMatches(saved))
        owner.providerHeaders = saved.headers.orEmpty()
        assertFalse(owner.isDirty())
        owner.promptCache = true
        assertFalse(owner.draftMatches(saved))
        assertTrue(owner.isDirty())
        owner.bindProvider(saved.copy(promptCache = true))
        owner.resetBaseline()
        assertFalse(owner.isDirty())
    }

    @Test fun terminalCloseRevokesAllAuthorityAndClearsSecrets() {
        val owner = AiProviderEditorSession()
        val lease = owner.attach()
        owner.providerId = saved.id
        owner.loadedProvider = saved
        owner.modelScope = saved
        owner.bindProvider(saved)
        owner.resetBaseline()
        owner.close(lease)
        assertFalse(owner.owns(lease))
        assertEquals("", owner.providerApiKey)
        assertEquals("", owner.providerHeaders)
        assertEquals("", owner.providerBaseUrl)
        assertNull(owner.loadedProvider)
        assertNull(owner.modelScope)
        assertNull(owner.openingBackForm)
        assertNull(owner.providerId)
        assertEquals(AI_API_MODE_CHAT_COMPLETIONS, owner.apiMode)
        assertThrows(IllegalStateException::class.java) { owner.attach() }
    }
}
