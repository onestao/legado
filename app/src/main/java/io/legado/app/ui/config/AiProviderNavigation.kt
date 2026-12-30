package io.legado.app.ui.config

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.navigation3.runtime.NavKey
import io.legado.app.ui.main.ai.AiProviderConfig
import java.util.UUID

/** Only stable IDs, never an endpoint, credential, model list or draft. */
internal sealed interface AiProviderNavKey : NavKey {
    data object Providers : AiProviderNavKey
    data class Editor(val nonce: String, val providerId: String?, val presetId: String?) : AiProviderNavKey
}

internal object AiProviderNavigation {
    fun initial(): List<AiProviderNavKey> = listOf(AiProviderNavKey.Providers)
    fun restore(nonce: String?, provider: String?, preset: String?): List<AiProviderNavKey> {
        if (nonce == null || runCatching { UUID.fromString(nonce).toString() == nonce }.getOrDefault(false).not())
            return initial()
        if (provider != null && preset != null || provider?.isBlank() == true || preset?.isBlank() == true)
            return initial()
        return initial() + AiProviderNavKey.Editor(nonce, provider, preset)
    }
    fun push(stack: List<AiProviderNavKey>, editor: AiProviderNavKey.Editor): List<AiProviderNavKey> =
        if (stack == initial()) stack + editor else stack
    fun pop(stack: List<AiProviderNavKey>, expected: AiProviderNavKey.Editor): List<AiProviderNavKey> =
        if (stack.lastOrNull() == expected) initial() else stack
}

/** Retained host state has no Activity, window, request, callbacks or saved-state handle. */
internal class AiProviderNavigationOwner : ViewModel() {
    var stack by mutableStateOf(AiProviderNavigation.initial())
        private set
    var initialized = false
        private set
    var selectedProviders by mutableStateOf<List<AiProviderConfig>>(emptyList())
    var savedProviderId: String? = null
        private set
    private var editorSession: AiProviderEditorSession? = null

    fun restore(nonce: String?, provider: String?, preset: String?, savedId: String?) {
        if (initialized) return
        initialized = true
        stack = AiProviderNavigation.restore(nonce, provider, preset)
        (stack.last() as? AiProviderNavKey.Editor)?.let {
            editorSession = AiProviderEditorSession().apply { provisionalId = it.nonce }
            savedProviderId = savedId?.takeIf { id -> id == it.providerId || id == it.nonce }
        }
    }
    fun push(providerId: String?, presetId: String?): AiProviderNavKey.Editor? {
        if (stack != AiProviderNavigation.initial() || selectedProviders.isNotEmpty()) return null
        val key = AiProviderNavKey.Editor(UUID.randomUUID().toString(), providerId, presetId)
        editorSession = AiProviderEditorSession().apply { provisionalId = key.nonce }
        savedProviderId = null
        stack = AiProviderNavigation.push(stack, key)
        return key
    }
    fun session(key: AiProviderNavKey.Editor): AiProviderEditorSession? =
        editorSession?.takeIf { stack.lastOrNull() == key }
    fun saved(key: AiProviderNavKey.Editor, id: String) {
        if (stack.lastOrNull() == key && (id == key.providerId || id == key.nonce)) savedProviderId = id
    }
    fun pop(key: AiProviderNavKey.Editor): Boolean {
        val next = AiProviderNavigation.pop(stack, key)
        if (next == stack) return false
        editorSession?.disposeRetainedDraft()
        editorSession = null
        savedProviderId = null
        stack = next
        return true
    }
    override fun onCleared() {
        editorSession?.disposeRetainedDraft()
        editorSession = null
        selectedProviders = emptyList()
        super.onCleared()
    }
}
