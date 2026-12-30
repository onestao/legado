package io.legado.app.ui.config

import io.legado.app.ui.main.ai.AiProviderConfig
import org.junit.Assert.*
import org.junit.Test

class AiProviderNavigationTest {
    @Test fun singleEditorIdentityRejectsRapidSecondPushAndStalePop() {
        val owner = AiProviderNavigationOwner()
        owner.restore(null,null,null,null)
        val first = owner.push("existing", null)!!
        assertEquals(listOf(AiProviderNavKey.Providers, first), owner.stack)
        assertNull(owner.push("other", null))
        val session = owner.session(first)!!
        session.providerApiKey = "synthetic"
        assertTrue(owner.pop(first))
        assertEquals("", session.providerApiKey)
        val second = owner.push("existing", null)!!
        assertNotEquals(first.nonce, second.nonce)
        assertFalse(owner.pop(first))
        assertSame(owner.session(second), owner.session(second))
    }

    @Test fun retainedEditorDraftAndSavedIdAreBoundToExactEntry() {
        val owner = AiProviderNavigationOwner()
        owner.restore(null,null,null,null)
        val key = owner.push(null,"fixture-preset")!!
        val session = owner.session(key)!!
        session.providerHeaders = "synthetic"
        owner.saved(key, "unrelated")
        assertNull(owner.savedProviderId)
        owner.saved(key, key.nonce)
        assertEquals(key.nonce, owner.savedProviderId)
        // Recreated Activity attaches the same owner; stale Bundle cannot reset it.
        owner.restore(null,null,null,null)
        assertSame(session, owner.session(key))
        assertEquals("synthetic",session.providerHeaders)
        assertTrue(owner.pop(key))
        assertEquals("",session.providerHeaders)
        assertNull(owner.savedProviderId)
    }

    @Test fun restorationRejectsMalformedOrMixedIdentityAndNoDraftIsRestored() {
        val nonce = java.util.UUID.randomUUID().toString()
        assertEquals(AiProviderNavigation.initial(),AiProviderNavigation.restore("bad",null,null))
        assertEquals(AiProviderNavigation.initial(),AiProviderNavigation.restore(nonce,"provider","preset"))
        val restored = AiProviderNavigationOwner()
        restored.restore(nonce,null,"preset",nonce)
        val key = restored.stack.last() as AiProviderNavKey.Editor
        assertEquals(nonce,key.nonce)
        assertEquals(nonce,restored.savedProviderId)
        assertEquals("",restored.session(key)!!.providerApiKey)
    }

    @Test fun selectionCannotOpenEditorAndNoCredentialsInRoute() {
        val owner = AiProviderNavigationOwner()
        owner.restore(null,null,null,null)
        owner.selectedProviders = listOf(AiProviderConfig(id="p",name="n",baseUrl="fixture.invalid",apiKey="synthetic"))
        assertNull(owner.push("p",null))
        owner.selectedProviders = emptyList()
        val route = owner.push("p",null)!!
        assertFalse(route.toString().contains("synthetic"))
        assertFalse(route.toString().contains("fixture.invalid"))
    }
}
