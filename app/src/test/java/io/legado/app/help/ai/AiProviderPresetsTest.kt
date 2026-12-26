package io.legado.app.help.ai

import android.app.Application
import io.legado.app.ui.main.ai.AI_API_MODE_CHAT_COMPLETIONS
import io.legado.app.ui.main.ai.AI_API_MODE_RESPONSES
import io.legado.app.ui.main.ai.AiChatException
import io.legado.app.ui.main.ai.AiProviderConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class AiProviderPresetsTest {
    private val fixtureKey = "fixture-secret-never-log"
    private fun provider(url: String, headers: String = "") =
        AiProviderConfig(name = "Fixture", baseUrl = url, apiKey = fixtureKey, headers = headers)

    // All requests use an explicitly captured fake authority. Reject unexpected
    // authorities before sockets are opened; then send only to disposable loopback.
    private fun client(server: MockWebServer, expectedHost: String) =
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            check(request.url.host == expectedHost) { "Wrong provider authority" }
            val target = server.url("/").newBuilder()
                .encodedPath(request.url.encodedPath).encodedQuery(request.url.encodedQuery).build()
            chain.proceed(request.newBuilder().url(target).build())
        }.build()

    private fun response(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
    private fun request(server: MockWebServer) = checkNotNull(server.takeRequest(3, TimeUnit.SECONDS))
    private suspend fun failure(action: suspend () -> Unit): AiChatException {
        try { action() } catch (e: AiChatException) { return e }
        throw AssertionError("Expected explicit catalog failure")
    }

    @Test fun catalogPresetIdsAreUniqueAndRegionsRemainDistinct() {
        val all = AiProviderPresets.all
        assertEquals(23, all.size)
        assertEquals(all.size, all.map { it.id }.distinct().size)
        assertEquals(AiProviderCategory.entries.toSet(), all.map { it.category }.toSet())
        assertNotEquals(AiProviderPresets.find("glm-cn")?.baseUrl, AiProviderPresets.find("zai")?.baseUrl)
        assertNotEquals(AiProviderPresets.find("qwen-beijing")?.baseUrl, AiProviderPresets.find("qwen-singapore")?.baseUrl)
        assertEquals(AiProviderCategory.LOCAL, AiProviderPresets.find("ollama")?.category)
        assertEquals(null, AiProviderPresets.find("unverified"))
        assertTrue(all.all { it.apiMode == AI_API_MODE_CHAT_COMPLETIONS })
    }

    @Test fun knownAndCustomVersionedEndpointsPreserveConfiguredOriginAndFullEndpoint() {
        val roots = listOf("https://api.deepseek.com", "https://open.bigmodel.cn/api/paas/v4",
            "https://ark.cn-beijing.volces.com/api/v3", "https://qianfan.baidubce.com/v2",
            "https://generativelanguage.googleapis.com/v1beta/openai", "https://api.groq.com/openai/v1",
            "https://private.example/custom/v3", "http://127.0.0.1:11434/v1")
        roots.forEach { root ->
            assertEquals("$root/chat/completions", AiProviderEndpoints.chatUrl(root, AI_API_MODE_CHAT_COMPLETIONS))
            assertEquals("$root/responses", AiProviderEndpoints.chatUrl("$root/chat/completions", AI_API_MODE_RESPONSES))
            assertEquals("$root/models", AiProviderEndpoints.catalog("$root/responses").url.toString()
                .substringBefore('?'))
        }
        assertEquals("https://private.example/gateway/v1/chat/completions?tenant=a",
            AiProviderEndpoints.chatUrl("https://private.example/gateway?tenant=a", AI_API_MODE_CHAT_COMPLETIONS))
        assertEquals("https://private.example/gateway/models?tenant=a",
            AiProviderEndpoints.catalog("https://private.example/gateway/chat/completions?tenant=a").url.toString())
        assertEquals("gemini", AiProviderPresets.match("https://generativelanguage.googleapis.com/v1beta/openai/models")?.id)
        assertEquals("groq", AiProviderPresets.match("https://api.groq.com/openai/v1/chat/completions")?.id)
    }

    @Test fun workspaceTemplateAndUntrustedHostsNeverBecomeNativeCatalog() {
        val template = checkNotNull(AiProviderPresets.find("qwen-beijing")).baseUrl
        assertTrue(AiProviderPresets.isWorkspaceTemplate(template))
        assertThrows(IllegalArgumentException::class.java) { AiProviderEndpoints.catalog(template) }
        val actual = "https://ws-test.cn-beijing.maas.aliyuncs.com/compatible-mode/v1"
        val catalog = AiProviderEndpoints.catalog(actual)
        assertEquals("ws-test.cn-beijing.maas.aliyuncs.com", catalog.url.host)
        assertEquals(AiProviderEndpoints.CatalogKind.QWEN, catalog.kind)
        assertEquals("/api/v1/models", catalog.url.encodedPath)
        assertEquals("qwen-beijing", AiProviderPresets.match(actual)?.id)
        val spoof = "https://ws-test.cn-beijing.maas.aliyuncs.com.evil.example/compatible-mode/v1"
        assertEquals(null, AiProviderPresets.match(spoof))
        assertEquals(AiProviderEndpoints.CatalogKind.STANDARD, AiProviderEndpoints.catalog(spoof).kind)
        assertThrows(IllegalArgumentException::class.java) { AiProviderEndpoints.catalog("http://api.openai.com/v1") }
        assertThrows(IllegalArgumentException::class.java) { AiProviderEndpoints.catalog("https://key@api.openai.com/v1") }
        assertThrows(IllegalArgumentException::class.java) { AiProviderEndpoints.catalog("https://api.openai.com:444/v1") }
    }

    @Test fun listModelsFiltersExplicitNonTextAndPreservesUnknownAcrossPages() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(response("""{"data":[{"id":"chat/a"},{"id":"embedding-unknown"},{"id":"drop","type":"embedding"}],"has_more":true,"last_id":"a/b +"}"""))
            server.enqueue(response("""{"data":[{"id":"vision","output_modalities":["text","image"]},{"id":"image","architecture":{"output_modalities":["image"]}},{"id":"unknown","type":"new-unknown"}],"has_more":false}"""))
            val actual = AiChatService.fetchModels(provider("https://api.openai.com/v1"), client(server, "api.openai.com"))
            assertEquals(listOf("chat/a", "embedding-unknown", "vision", "unknown"), actual)
            val first = request(server)
            val second = request(server)
            assertEquals("100", first.requestUrl?.queryParameter("limit"))
            assertEquals("a/b +", second.requestUrl?.queryParameter("after"))
            assertEquals("Bearer $fixtureKey", second.getHeader("Authorization"))
            assertEquals(2, server.requestCount)
        }
        MockWebServer().use { server ->
            server.enqueue(response("""{"data":[{"id":"vendor/a"}],"total_count":2,"links":{"next":"https://evil.example"}}"""))
            server.enqueue(response("""{"data":[{"id":"vendor/b"}],"total_count":2}"""))
            assertEquals(listOf("vendor/a", "vendor/b"), AiChatService.fetchModels(
                provider("https://openrouter.ai/api/v1"), client(server, "openrouter.ai")))
            assertEquals("0", request(server).requestUrl?.queryParameter("offset"))
            assertEquals("1", request(server).requestUrl?.queryParameter("offset"))
        }
        MockWebServer().use { server ->
            // Official OpenRouter schema does not require total_count. A full
            // page continues even with a filtered model; offset uses raw count.
            val fullPage = (0 until 100).joinToString(",") {
                if (it == 9) """{"id":"vendor/9","type":"embedding"}""" else """{"id":"vendor/$it"}"""
            }
            server.enqueue(response("""{"data":[$fullPage],"links":{"next":"https://not-authorized.invalid"}}"""))
            server.enqueue(response("""{"data":[{"id":"vendor/final"}],"has_more":true}"""))
            server.enqueue(response("""{"data":[{"id":"vendor/last"}]}"""))
            val actual = AiChatService.fetchModels(provider("https://openrouter.ai/api/v1"), client(server, "openrouter.ai"))
            assertEquals(101, actual.size)
            assertFalse(actual.contains("vendor/9"))
            assertEquals("vendor/last", actual.last())
            for (offset in listOf("0", "100", "101")) {
                val sent = request(server)
                assertEquals(offset, sent.requestUrl?.queryParameter("offset"))
                assertEquals("100", sent.requestUrl?.queryParameter("limit"))
            }
            assertEquals(3, server.requestCount)
        }
        MockWebServer().use { server ->
            server.enqueue(response("""{"data":[{"id":"a"}],"has_more":true}"""))
            server.enqueue(response("""{"data":[]}"""))
            assertTrue(failure { AiChatService.fetchModels(
                provider("https://openrouter.ai/api/v1"), client(server, "openrouter.ai")) }.message.contains("提前结束"))
            assertEquals(2, server.requestCount)
        }
        MockWebServer().use { server ->
            val fullPage = (0 until 100).joinToString(",") { """{"id":"vendor/$it"}""" }
            server.enqueue(response("""{"data":[$fullPage]}"""))
            server.enqueue(response("""{"data":[]}"""))
            assertEquals(100, AiChatService.fetchModels(
                provider("https://openrouter.ai/api/v1"), client(server, "openrouter.ai")).size)
            assertEquals("0", request(server).requestUrl?.queryParameter("offset"))
            assertEquals("100", request(server).requestUrl?.queryParameter("offset"))
            assertEquals(2, server.requestCount)
        }
        MockWebServer().use { server ->
            server.enqueue(response("""{"data":[{"id":"a"},{"id":"b"}],"has_more":true}"""))
            server.enqueue(response("""{"data":[{"id":"b"},{"id":"a"}]}"""))
            assertTrue(failure { AiChatService.fetchModels(
                provider("https://openrouter.ai/api/v1"), client(server, "openrouter.ai")) }.message.contains("重复"))
            assertEquals(2, server.requestCount)
        }
        MockWebServer().use { server ->
            server.enqueue(response("""{"data":[{"id":"a","type":"text2image"},{"id":"b","type":"image2image"},{"id":"c","type":"text2video"},{"id":"d","type":"embeddings"},{"id":"e","type":"rerank"},{"id":"f","type":"chat"},{"id":"image-unknown"}]}"""))
            assertEquals(listOf("f", "image-unknown"), AiChatService.fetchModels(
                provider("https://qianfan.baidubce.com/v2"), client(server, "qianfan.baidubce.com")))
        }
        MockWebServer().use { server ->
            server.enqueue(response("""{"data":[{"id":"known-nonchat","capabilities":{"completion_chat":false}},{"id":"known-chat","capabilities":{"completion_chat":true}},{"id":"unknown"},{"id":"unknown-string","capabilities":{"completion_chat":"false"}}]}"""))
            assertEquals(listOf("known-chat", "unknown", "unknown-string"), AiChatService.fetchModels(
                provider("https://api.mistral.ai/v1"), client(server, "api.mistral.ai")))
        }
        MockWebServer().use { server ->
            server.enqueue(response("""{"data":[{"id":"video-only","output_modalities":["video"]},{"id":"opaque-model"},{"id":"video-unknown"}]}"""))
            assertEquals(listOf("opaque-model", "video-unknown"), AiChatService.fetchModels(
                provider("https://ark.cn-beijing.volces.com/api/v3"), client(server, "ark.cn-beijing.volces.com")))
            assertEquals("/api/v3/models", request(server).requestUrl?.encodedPath)
        }
    }

    @Test fun workspaceCatalogUsesBoundedSameHostPagesAndExactModelIds() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(response("""{"success":true,"output":{"total":3,"page_no":1,"page_size":2,"models":[{"model":"qwen/Exact-A","name":"Not ID"},{"model":"qwen-B"}]}}"""))
            server.enqueue(response("""{"success":true,"output":{"total":3,"page_no":2,"page_size":2,"models":[{"model":"qwen-C"}]}}"""))
            val host = "ws-test.ap-southeast-1.maas.aliyuncs.com"
            val models = AiChatService.fetchModels(provider("https://$host/compatible-mode/v1"), client(server, host))
            assertEquals(listOf("qwen/Exact-A", "qwen-B", "qwen-C"), models)
            val first = request(server)
            val second = request(server)
            assertEquals("/api/v1/models", first.requestUrl?.encodedPath)
            assertEquals("TG", first.requestUrl?.queryParameter("capabilities"))
            assertEquals("1", first.requestUrl?.queryParameter("page_no"))
            assertEquals("100", first.requestUrl?.queryParameter("page_size"))
            assertEquals("2", second.requestUrl?.queryParameter("page_no"))
            assertEquals("2", second.requestUrl?.queryParameter("page_size"))
            assertEquals("Bearer $fixtureKey", second.getHeader("Authorization"))
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun claudeNativeCatalogUsesVersionAndKeyWithoutBearerAndPages() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(response("""{"data":[{"id":"claude-a"}],"has_more":true,"last_id":"claude-a"}"""))
            server.enqueue(response("""{"data":[{"id":"claude-b"}],"has_more":false}"""))
            assertEquals(listOf("claude-a", "claude-b"), AiChatService.fetchModels(
                provider("https://api.anthropic.com/v1"), client(server, "api.anthropic.com")))
            val first = request(server)
            val second = request(server)
            assertEquals("/v1/models", first.requestUrl?.encodedPath)
            assertEquals("claude-a", second.requestUrl?.queryParameter("after_id"))
            listOf(first, second).forEach {
                assertEquals(fixtureKey, it.getHeader("x-api-key"))
                assertEquals("2026-10-21", it.getHeader("anthropic-version"))
                assertNull(it.getHeader("Authorization"))
            }
        }
    }

    @Test fun catalogRejectsRedirectAndRedactsErrorsWithoutSecondRequest() = runBlocking {
        MockWebServer().use { first ->
            MockWebServer().use { second ->
                first.enqueue(MockResponse().setResponseCode(302).setHeader("Location", second.url("/collect")).setBody(fixtureKey))
                val result = failure { AiChatService.fetchModels(provider("https://api.openai.com/v1"), client(first, "api.openai.com")) }
                assertTrue(result.message.contains("302"))
                assertFalse((result.message + result.debugLog).contains(fixtureKey))
                assertEquals(1, first.requestCount)
                assertEquals(0, second.requestCount)
                first.enqueue(MockResponse().setResponseCode(401).setBody(fixtureKey))
                val rejected = failure { AiChatService.fetchModels(provider("https://api.openai.com/v1"), client(first, "api.openai.com")) }
                assertTrue(rejected.message.contains("401"))
                assertFalse((rejected.message + rejected.debugLog).contains(fixtureKey))
                assertEquals(2, first.requestCount)
            }
        }
    }

    @Test fun catalogRejectsRepeatedCursorAndUnboundedPayload() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(response("""{"data":[{"id":"a"}],"has_more":true,"last_id":"a"}"""))
            server.enqueue(response("""{"data":[{"id":"b"}],"has_more":true,"last_id":"a"}"""))
            val c = client(server, "api.openai.com")
            val p = provider("https://api.openai.com/v1")
            assertTrue(failure { AiChatService.fetchModels(p, c) }.message.contains("重复"))
            assertEquals(2, server.requestCount)
            server.enqueue(response("{}").setHeader("Content-Length", "8388609"))
            assertTrue(failure { AiChatService.fetchModels(p, c) }.message.contains("大小"))
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun catalogCancellationStopsWithoutFallbackOrRetry() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(response("""{"data":[{"id":"late"}]}""").setBodyDelay(5, TimeUnit.SECONDS))
            val job = async(Dispatchers.IO) {
                AiChatService.fetchModels(provider("https://api.openai.com/v1"), client(server, "api.openai.com"))
            }
            request(server)
            job.cancelAndJoin()
            assertTrue(job.isCancelled)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun glmListUnavailableUsesExplicitErrorAndNeverCrossesOrigin() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(404).setBody(fixtureKey))
            val result = failure { AiChatService.fetchModels(provider("https://open.bigmodel.cn/api/paas/v4"),
                client(server, "open.bigmodel.cn")) }
            assertTrue(result.message.contains("404"))
            assertTrue(result.message.contains("手动"))
            assertFalse((result.message + result.debugLog).contains(fixtureKey))
            assertEquals("/api/paas/v4/models", request(server).requestUrl?.encodedPath)
            assertEquals(1, server.requestCount)
        }
    }
}
