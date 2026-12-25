package io.legado.app.help.ai

import android.app.Application
import io.legado.app.ui.main.ai.AiChatMessage
import io.legado.app.ui.main.ai.AiModelConfig
import io.legado.app.ui.main.ai.AiProviderConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class FrozenNextRoleProviderTest {
    private fun provider(id: String, server: MockWebServer) =
        AiProviderConfig(id = id, name = id, baseUrl = server.url("/v1").toString(), apiKey = "fixture-$id")
    private fun model(p: AiProviderConfig) = AiModelConfig(id = "model-${p.id}", providerId = p.id, modelId = "id-${p.id}")
    private val messages = listOf(AiChatMessage(role = AiChatMessage.Role.USER, content = "synthetic chapter"))
    private val tool = AiResolvedTool("fixture", JSONObject("""{"type":"function","function":{"name":"fixture","parameters":{"type":"object"}}}""")) { "{}" }
    private fun good() = MockResponse().setResponseCode(200).setBody(
        """data: {"choices":[{"delta":{"content":"fixture output"}}]}""" + "\n\ndata: [DONE]\n\n"
    )
    private fun client() = OkHttpClient.Builder().retryOnConnectionFailure(false).build()

    @Test fun frozenSelectionUsesOnlyChosenProviderAndAccountsActualEndpoint() = runBlocking {
        MockWebServer().use { a ->
            MockWebServer().use { b ->
                a.enqueue(good()); b.enqueue(good())
                val pa = provider("a", a); val pb = provider("b", b)
                val endpoints = mutableListOf<String>()
                val frozen = FrozenAiToolSelection(model(pa), pa, model(pb), pb, 4096) { true }
                val result = AiChatService.requestFrozenSingleToolCall(messages, tool, frozen, null, 5000,
                    clientOverride = client(), onDispatch = { m, p -> endpoints += "${m.modelId}:${p.id}" })
                assertEquals(model(pa), result.modelConfig)
                assertEquals(listOf("id-a:a"), endpoints)
                assertEquals(1, a.requestCount)
                assertEquals(0, b.requestCount)
                val req = a.takeRequest()
                assertEquals("Bearer fixture-a", req.getHeader("Authorization"))
                assertEquals("id-a", JSONObject(req.body.readUtf8()).getString("model"))
            }
        }
    }

    @Test fun changedOrDeletedProviderBeforeSendCallsNeitherEndpointAndRecordsNoDispatch() = runBlocking {
        MockWebServer().use { a ->
            MockWebServer().use { b ->
                val pa = provider("a", a); val pb = provider("b", b)
                val selected = AtomicReference<AiProviderConfig?>(pa)
                val calls = AtomicInteger()
                val frozen = FrozenAiToolSelection(model(pa), pa, model(pb), pb, 4096) { selected.get() == pa }
                selected.set(pb)
                repeat(2) {
                    val error = runCatching {
                        AiChatService.requestFrozenSingleToolCall(messages, tool, frozen, null, 5000,
                            clientOverride = client(), onDispatch = { _, _ -> calls.incrementAndGet() })
                    }.exceptionOrNull()
                    assertTrue(error is CancellationException)
                    selected.set(null)
                }
                assertEquals(0, a.requestCount); assertEquals(0, b.requestCount); assertEquals(0, calls.get())
            }
        }
    }

    @Test fun authorizationRevokedAfterPrimaryFailureNeverRetriesOrUsesFrozenBackup() = runBlocking {
        MockWebServer().use { a ->
            MockWebServer().use { b ->
                val live = AtomicBoolean(true)
                a.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        live.set(false)
                        return MockResponse().setResponseCode(429).setBody("""{"error":{"message":"rate limit"}}""")
                    }
                }
                b.enqueue(good())
                val pa = provider("a", a); val pb = provider("b", b)
                val endpoints = mutableListOf<String>()
                val frozen = FrozenAiToolSelection(model(pa), pa, model(pb), pb, 4096) { live.get() }
                val error = runCatching {
                    AiChatService.requestFrozenSingleToolCall(messages, tool, frozen, null, 5000,
                        clientOverride = client(), onDispatch = { _, p -> endpoints += p.id })
                }.exceptionOrNull()
                assertTrue(error is CancellationException)
                assertEquals(listOf("a"), endpoints)
                assertEquals(1, a.requestCount)
                assertEquals(0, b.requestCount)
            }
        }
    }
}
