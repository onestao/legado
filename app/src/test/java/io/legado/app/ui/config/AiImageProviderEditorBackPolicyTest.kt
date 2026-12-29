package io.legado.app.ui.config

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiImageProviderEditorBackPolicyTest {
    // Synthetic form fields only; no app settings, credentials or provider calls.
    private val opening = listOf<Any>(
        "name", "url", "key", "model", "headers", "300000",
        true, "openai", "params", "style", "script", "library"
    )

    @Test fun nativeRootOnlyOnSupportedNonEinkPlatform() {
        assertFalse(AiImageProviderEditorBackPolicy.usePlatformRoot(35, false))
        assertFalse(AiImageProviderEditorBackPolicy.usePlatformRoot(36, true))
        assertTrue(AiImageProviderEditorBackPolicy.usePlatformRoot(36, false))
        assertTrue(AiImageProviderEditorBackPolicy.usePlatformRoot(37, false))
    }

    @Test fun everyFormFieldChangeClaimsBackAndExactRevertReleasesIt() {
        val policy = AiImageProviderEditorBackPolicy(opening)
        assertFalse(policy.interceptBack(opening))
        for (index in opening.indices) {
            val changed = opening.toMutableList()
            changed[index] = if (index == 6) false else "changed"
            assertTrue("field $index must own dirty Back", policy.interceptBack(changed))
            changed[index] = opening[index]
            assertFalse("field $index exact revert must release", policy.interceptBack(changed))
        }
    }

    @Test fun openingSnapshotCannotBeMutatedByCaller() {
        val values = opening.toMutableList()
        val policy = AiImageProviderEditorBackPolicy(values)
        values[10] = "returned child script"
        assertTrue(policy.interceptBack(values))
        assertFalse(policy.interceptBack(opening))
    }

    @Test fun revertingOneFieldDoesNotReleaseAnotherDirtyField() {
        val policy = AiImageProviderEditorBackPolicy(opening)
        val values = opening.toMutableList()
        values[0] = "changed name"
        values[8] = "returned child params"
        assertTrue(policy.interceptBack(values))
        values[0] = opening[0]
        assertTrue(policy.interceptBack(values))
        values[8] = opening[8]
        assertFalse(policy.interceptBack(values))
    }
}
