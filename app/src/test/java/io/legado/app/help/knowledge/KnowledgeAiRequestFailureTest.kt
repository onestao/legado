package io.legado.app.help.knowledge

import io.legado.app.ui.main.ai.AiChatException
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import java.net.SocketTimeoutException

class KnowledgeAiRequestFailureTest {
    @Test fun providerFailureIsActionableButDoesNotExposePayload() {
        val error = AiChatException("sensitive arbitrary response", "url=https://secret.invalid/key\nstatus=401 Unauthorized\nresponse=token")
        val message = knowledgeAiError(error)
        assertTrue(message.contains("401"))
        assertFalse(message.contains("token"))
        assertFalse(message.contains("secret"))
    }
    @Test fun timeoutIsActionable() {
        assertTrue(knowledgeAiError(SocketTimeoutException("private endpoint")).contains("超时"))
    }
    @Test(expected=CancellationException::class)
    fun wrappedCancellationIsNotMisreportedAsProviderFailure() {
        knowledgeAiError(AiChatException("cancelled","",CancellationException("cancel")))
    }
}
