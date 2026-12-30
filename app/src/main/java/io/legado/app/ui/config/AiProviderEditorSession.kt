package io.legado.app.ui.config

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import io.legado.app.help.ai.AiProviderPreset
import io.legado.app.ui.main.ai.AI_API_MODE_CHAT_COMPLETIONS
import io.legado.app.ui.main.ai.AiModelConfig
import io.legado.app.ui.main.ai.AiProviderConfig

/** Activity-owned memory only. No SavedStateHandle, host, callbacks or credentials in Bundle. */
internal class AiProviderEditorSession : ViewModel() {
    var currentTab by mutableStateOf("config")
    var providerName by mutableStateOf("")
    var providerBaseUrl by mutableStateOf("")
    var providerApiKey by mutableStateOf("")
    var providerHeaders by mutableStateOf("")
    var promptCache by mutableStateOf(false)
    var apiMode by mutableStateOf(AI_API_MODE_CHAT_COMPLETIONS)
    var modelList by mutableStateOf<List<AiModelConfig>>(emptyList())
    var modelSummary by mutableStateOf("")
    // Exact provider snapshot for the displayed model scope; never saved/logged.
    var modelScope by mutableStateOf<AiProviderConfig?>(null)

    var providerId by mutableStateOf<String?>(null)
    var preset by mutableStateOf<AiProviderPreset?>(null)
    var loadedProvider: AiProviderConfig? = null

    var initialized = false
    var provisionalId: String = java.util.UUID.randomUUID().toString()
    var openingBackForm: List<Any>? = null
    private var lease = 0L
    private var attachedLease: Long? = null
    private var closed = false

    fun attach(): Long {
        check(!closed) { "Editor session is closed" }
        return (++lease).also { attachedLease = it }
    }
    fun owns(token: Long): Boolean = !closed && attachedLease == token
    fun detach(token: Long) {
        if (owns(token)) attachedLease = null
    }

    fun close(token: Long) {
        if (owns(token)) clearDraft()
    }

    private fun clearDraft() {
        closed = true
        attachedLease = null
        ++lease
        providerName = ""
        providerBaseUrl = ""
        providerApiKey = ""
        providerHeaders = ""
        promptCache = false
        openingBackForm = null
        loadedProvider = null
        modelScope = null
        modelList = emptyList()
        preset = null
        modelSummary = ""
        providerId = null
        apiMode = AI_API_MODE_CHAT_COMPLETIONS
        currentTab = "config"
        initialized = false
    }

    internal fun disposeRetainedDraft() = clearDraft()

    override fun onCleared() {
        clearDraft()
        super.onCleared()
    }

    fun formValues(): List<Any> = listOf(
        providerName, providerBaseUrl, providerApiKey, providerHeaders, promptCache, apiMode
    )

    fun isDirty(): Boolean = openingBackForm != formValues()
    fun resetBaseline() { openingBackForm = formValues() }

    fun bindProvider(provider: AiProviderConfig?) {
        providerName = provider?.name.orEmpty()
        providerBaseUrl = provider?.baseUrl.orEmpty()
        providerApiKey = provider?.apiKey.orEmpty()
        providerHeaders = provider?.headers.orEmpty()
        promptCache = provider?.promptCache ?: false
    }

    fun draftMatches(scope: AiProviderConfig): Boolean =
        providerName.trim() == scope.name && providerBaseUrl.trim() == scope.baseUrl &&
            providerApiKey.trim() == scope.apiKey && providerHeaders.trim() == scope.headers.orEmpty().trim() &&
            apiMode == scope.apiMode && promptCache == scope.promptCache
}
