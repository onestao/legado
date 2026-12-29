package io.legado.app.ui.config

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiProviderEditorBackPolicyTest {
    // Synthetic form values; no real provider configuration or endpoints.
    private val opening = listOf<Any>("name", "url", "key", "headers", false, "chat")

    private fun intercept(
        initial: List<Any>? = opening,
        current: List<Any> = opening,
        configTab: Boolean = true,
        fetching: Boolean = false
    ) = AiProviderEditorBackPolicy.interceptBack(initial, current, configTab, fetching)

    @Test fun platformRootOnlyOnSupportedNonEinkPlatform() {
        assertFalse(AiProviderEditorBackPolicy.usePlatformRoot(35, false))
        assertFalse(AiProviderEditorBackPolicy.usePlatformRoot(36, true))
        assertTrue(AiProviderEditorBackPolicy.usePlatformRoot(36, false))
        assertTrue(AiProviderEditorBackPolicy.usePlatformRoot(37, false))
    }

    @Test fun missingInitialOwnerAndEachRawFieldChangeRetainLocalBack() {
        assertTrue(intercept(initial = null))
        assertFalse(intercept())
        for (index in opening.indices) {
            val values = opening.toMutableList()
            values[index] = if (index == 4) true else "changed"
            assertTrue("field $index must retain Back", intercept(current = values))
            values[index] = opening[index]
            assertFalse("field $index exact revert may delegate", intercept(current = values))
        }
        assertTrue(intercept(current = opening.toMutableList().apply { this[0] = "name " }))
    }

    @Test fun modelTabAndOutstandingFetchAlwaysRetainRootOwner() {
        assertTrue(intercept(configTab = false))
        assertTrue(intercept(fetching = true))
        assertTrue(intercept(configTab = false, fetching = true))
        assertFalse(intercept(configTab = true, fetching = false))
    }

    @Test fun newOpeningPresetAndSuccessfulSavedRebindHaveExactIndependentBaseline() {
        val preset = opening.toMutableList().apply { this[0] = "preset"; this[1] = "preset URL" }.toList()
        assertFalse(intercept(initial = preset, current = preset))
        val edited = preset.toMutableList().apply { this[0] = "edited name" }.toList()
        assertTrue(intercept(initial = preset, current = edited))
        // Failed save leaves the previous opening values; only a caller's actual
        // successful normalized rebind can supply a new opening comparison.
        assertTrue(intercept(initial = preset, current = edited))
        assertFalse(intercept(initial = edited, current = edited))
        assertTrue(intercept(initial = edited, current = preset))
    }
}
