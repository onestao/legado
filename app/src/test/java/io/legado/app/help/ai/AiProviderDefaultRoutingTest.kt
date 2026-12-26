package io.legado.app.help.ai

import android.app.Application
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.main.ai.AiChatMessage
import io.legado.app.ui.main.ai.AiModelConfig
import io.legado.app.ui.main.ai.AiProviderConfig
import io.legado.app.utils.GSON
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import splitties.init.injectAsAppCtx
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class AiProviderDefaultRoutingTest {
    private fun seed(a: String = "https://a.invalid/v1", b: String = "https://b.invalid/v1") {
        val app = RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        val prefs = app.defaultSharedPreferences
        prefs.edit().clear().commit()
        AppConfig.aiProviderList = listOf(
            AiProviderConfig("empty", "空供应商", "https://empty.invalid/v1"),
            AiProviderConfig("a", "同名供应商", a, apiKey = "synthetic-a", headers = "{\"X-Fixture\":\"A\"}"),
            AiProviderConfig("b", "同名供应商", b, apiKey = "synthetic-b", headers = "{\"X-Fixture\":\"B\"}")
        )
        AppConfig.aiModelConfigList = listOf(AiModelConfig("a1", "a", "same-model"),
            AiModelConfig("b1", "b", "same-model"), AiModelConfig("b2", "b", "second-model"))
        assertEquals("a1", AppConfig.aiCurrentModelId)
    }

    @Test fun actualPreferencesDefaultOrderAndSceneIsolation() {
        seed()
        val prefs = RuntimeEnvironment.getApplication().defaultSharedPreferences
        val originalModels = AppConfig.aiModelConfigList
        val originalProviders = AppConfig.aiProviderList.associateBy { it.id }
        AppConfig.aiAskModelId = "a1"
        AppConfig.aiSummaryModelId = null
        AppConfig.aiReadAloudRoleModelId = "a1"
        AppConfig.aiReadAloudRoleBackupModelId = "b1"
        assertTrue(AppConfig.setDefaultAiProvider("b", "b2"))
        assertEquals("b", prefs.getString(PreferKey.aiCurrentProviderId, null))
        assertEquals("b2", prefs.getString(PreferKey.aiCurrentModelId, null))
        assertEquals("a1", AppConfig.aiAskModelId)
        assertEquals("b2", AppConfig.aiSummaryModelId)
        assertEquals("a1", AppConfig.aiReadAloudRoleModelId)
        assertEquals("b1", AppConfig.aiReadAloudRoleBackupModelId)
        assertEquals(AppConfig.AI_FOLLOW_DEFAULT, prefs.getString(PreferKey.aiSummaryModelId, null))
        assertFalse(AppConfig.setDefaultAiProvider("empty"))
        assertFalse(AppConfig.setDefaultAiProvider("a", "b2"))
        assertEquals("b2", AppConfig.aiCurrentModelId)
        assertTrue(AppConfig.reorderAiProviders(listOf("empty", "a", "b"), listOf("b", "empty", "a")))
        assertFalse(AppConfig.reorderAiProviders(listOf("empty", "a", "b"), listOf("a", "b", "empty")))
        assertFalse(AppConfig.reorderAiProviders(listOf("b", "empty", "a"), listOf("b", "b", "a")))
        assertEquals(listOf("b", "empty", "a"), AppConfig.aiProviderList.map { it.id })
        assertEquals(originalProviders, AppConfig.aiProviderList.associateBy { it.id })
        assertEquals(originalModels, AppConfig.aiModelConfigList)
        assertEquals("b2", AppConfig.aiCurrentModelId)
        // Re-read the actual serialized preference state, including explicit follow marker.
        assertEquals(listOf("b", "empty", "a"), GSON.fromJson(prefs.getString(PreferKey.aiProviderList, null), Array<AiProviderConfig>::class.java).map { it.id })
        AppConfig.aiProviderList = AppConfig.aiProviderList.filterNot { it.id == "b" }
        assertEquals("a1", AppConfig.aiCurrentModelId)
        assertEquals("a", AppConfig.aiCurrentProviderId)
        assertEquals("a1", AppConfig.aiAskModelId)
        assertEquals("a1", AppConfig.aiSummaryModelId)
        assertNull(AppConfig.aiReadAloudRoleBackupModelId)
    }

    @Test fun deletionPreviewNamesInheritedAndExplicitRoutesWithoutMutatingPreferences() {
        seed()
        val prefs = RuntimeEnvironment.getApplication().defaultSharedPreferences
        assertTrue(AppConfig.setDefaultAiProvider("b", "b2"))
        AppConfig.aiAskModelId = "a1"
        AppConfig.aiSummaryModelId = null
        AppConfig.aiReadAloudRoleModelId = "a1"
        AppConfig.aiReadAloudRoleBackupModelId = "b1"
        AppConfig.aiReadAloudAudioModelId = null
        AppConfig.aiReadAloudAudioBackupModelId = null
        val before = prefs.all.toMap()
        assertEquals(setOf(PreferKey.aiAskModelId,PreferKey.aiReadAloudRoleModelId,PreferKey.aiReadAloudAudioModelId),
            AppConfig.aiModelDeletionImpact(setOf("a1")).toSet())
        assertEquals(setOf(PreferKey.aiReadAloudRoleBackupModelId,PreferKey.aiReadAloudAudioBackupModelId),
            AppConfig.aiModelDeletionImpact(setOf("b1")).toSet())
        assertEquals(setOf(PreferKey.aiCurrentModelId,PreferKey.aiSummaryModelId),
            AppConfig.aiModelDeletionImpact(setOf("b2")).toSet())
        assertEquals(setOf(PreferKey.aiCurrentModelId,PreferKey.aiSummaryModelId,PreferKey.aiReadAloudRoleBackupModelId,PreferKey.aiReadAloudAudioBackupModelId),
            AppConfig.aiModelDeletionImpact(setOf("b1","b2")).toSet())
        assertTrue(AppConfig.aiModelDeletionImpact(setOf("missing")).isEmpty())
        assertEquals(before,prefs.all)
        // Applying the actual existing deletion route only after the preview changes the
        // affected defaults/backups, while explicit A scenes remain untouched.
        AppConfig.aiModelConfigList = AppConfig.aiModelConfigList.filterNot{ it.id == "b2" }
        assertEquals("b1",AppConfig.aiCurrentModelId)
        assertEquals("b1",AppConfig.aiSummaryModelId)
        assertEquals("a1",AppConfig.aiAskModelId)
        assertEquals("a1",AppConfig.aiReadAloudRoleModelId)
        assertEquals("b1",AppConfig.aiReadAloudRoleBackupModelId)
    }

    @Test fun batchDeleteRefusesCurrentAndSceneReferencesAndRechecksBeforeCommit() {
        seed()
        val providers = AppConfig.aiProviderList.associateBy { it.id }
        val models = AppConfig.aiModelConfigList.associateBy { it.id }
        val prefs = RuntimeEnvironment.getApplication().defaultSharedPreferences
        val active = checkNotNull(AppConfig.previewAiProviderBatch(listOf(providers.getValue("a"))))
        assertTrue(active.blocked)
        assertEquals(AppConfig.AiBatchDeleteResult.REFERENCED, AppConfig.commitAiBatchDelete(active))
        val plan = checkNotNull(AppConfig.previewAiProviderBatch(listOf(providers.getValue("empty"), providers.getValue("b"))))
        assertFalse(plan.blocked)
        assertEquals(2, plan.providerCount)
        assertEquals(2, plan.modelCount)
        AppConfig.aiReadAloudRoleBackupModelId = "b1"
        val before = prefs.all.toMap()
        assertEquals(AppConfig.AiBatchDeleteResult.REFERENCED, AppConfig.commitAiBatchDelete(plan))
        assertEquals(before, prefs.all)
        val scoped = checkNotNull(AppConfig.previewAiModelBatch(providers.getValue("b"), listOf(models.getValue("b1"))))
        assertTrue(scoped.impact.contains(PreferKey.aiReadAloudRoleBackupModelId))
        assertEquals(AppConfig.AiBatchDeleteResult.REFERENCED, AppConfig.commitAiBatchDelete(scoped))
        assertNull(AppConfig.previewAiModelBatch(providers.getValue("b"), listOf(models.getValue("a1"))))
        assertEquals(before, prefs.all)
    }

    @Test fun batchProviderCommitRejectsChangedMembershipAndPreservesUnrelatedEdit() {
        seed()
        val providers = AppConfig.aiProviderList.associateBy { it.id }
        val selected = listOf(providers.getValue("empty"), providers.getValue("b"))
        val plan = checkNotNull(AppConfig.previewAiProviderBatch(selected))
        val extra = AiModelConfig("b3", "b", "new-after-confirmation")
        AppConfig.aiModelConfigList = AppConfig.aiModelConfigList + extra
        assertEquals(AppConfig.AiBatchDeleteResult.STALE, AppConfig.commitAiBatchDelete(plan))
        assertEquals(setOf("empty", "a", "b"), AppConfig.aiProviderList.map { it.id }.toSet())
        assertTrue(extra in AppConfig.aiModelConfigList)
        val current = checkNotNull(AppConfig.previewAiProviderBatch(selected))
        // Both A and B share a display name. Reordering must not retarget
        // the selected provider identities or change the confirmed cascade.
        assertTrue(AppConfig.reorderAiProviders(listOf("empty", "a", "b"), listOf("b", "a", "empty")))
        val updatedA = providers.getValue("a").copy(name = "Unrelated edit", apiKey = "synthetic-updated")
        AppConfig.aiProviderList = AppConfig.aiProviderList.map { if (it.id == "a") updatedA else it }
        assertEquals(AppConfig.AiBatchDeleteResult.REMOVED, AppConfig.commitAiBatchDelete(current))
        assertEquals(listOf(updatedA), AppConfig.aiProviderList)
        assertEquals(listOf("a1"), AppConfig.aiModelConfigList.map { it.id })
        assertEquals("a1", AppConfig.aiCurrentModelId)
        assertEquals(AppConfig.AiBatchDeleteResult.STALE, AppConfig.commitAiBatchDelete(current))
    }

    @Test fun batchModelCommitRejectsChangedOwnerAndIgnoresMatchingForeignLabel() {
        seed()
        val providers = AppConfig.aiProviderList.associateBy { it.id }
        val models = AppConfig.aiModelConfigList.associateBy { it.id }
        val b = providers.getValue("b")
        val selected = listOf(models.getValue("b1"), models.getValue("b2"))
        val plan = checkNotNull(AppConfig.previewAiModelBatch(b, selected))
        AppConfig.aiProviderList = AppConfig.aiProviderList.map { if (it.id == "b") it.copy(apiKey = "synthetic-replaced") else it }
        assertEquals(AppConfig.AiBatchDeleteResult.STALE, AppConfig.commitAiBatchDelete(plan))
        assertEquals(3, AppConfig.aiModelConfigList.size)
        val revisedB = AppConfig.aiProviderList.single { it.id == "b" }
        val current = checkNotNull(AppConfig.previewAiModelBatch(revisedB, selected))
        assertEquals(AppConfig.AiBatchDeleteResult.REMOVED, AppConfig.commitAiBatchDelete(current))
        assertEquals(listOf(models.getValue("a1")), AppConfig.aiModelConfigList)
        assertEquals(revisedB, AppConfig.aiProviderList.single { it.id == "b" })
        assertEquals("a1", AppConfig.aiCurrentModelId)
    }

    @Test fun realHttpCompletionUsesExactProviderAndNeverLeaksStaleOverride() = runBlocking {
        MockWebServer().use { a -> MockWebServer().use { b ->
            a.start(); b.start()
            seed(a.url("/v1").toString(), b.url("/v1").toString())
            val tool = AiResolvedTool("fixture", JSONObject("""{"type":"function","function":{"name":"fixture","parameters":{"type":"object"}}}""")) { "{}" }
            val messages = listOf(AiChatMessage(role = AiChatMessage.Role.USER, content = "synthetic fixture"))
            fun response() = MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\ndata: [DONE]\n\n")
            suspend fun request(model: AiModelConfig? = null) = AiChatService.requestSingleToolCall(messages, tool,
                modelConfigOverride = model, firstResponseTimeoutMillis = 2000, includeChatContext = false)
            fun verify(server: MockWebServer, key: String, model: String, header: String) {
                val req = checkNotNull(server.takeRequest(3, TimeUnit.SECONDS))
                assertEquals("Bearer $key", req.getHeader("Authorization"))
                assertEquals(header, req.getHeader("X-Fixture"))
                assertEquals("/v1/chat/completions", req.path)
                assertEquals(model, JSONObject(req.body.readUtf8()).getString("model"))
            }
            AppConfig.aiAskModelId = "a1"
            assertTrue(AppConfig.setDefaultAiProvider("b", "b2"))
            b.enqueue(response()); request(); verify(b, "synthetic-b", "second-model", "B")
            a.enqueue(response()); request(AppConfig.aiAskModelConfig); verify(a, "synthetic-a", "same-model", "A")
            AppConfig.aiAskModelId = null
            b.enqueue(response()); request(AppConfig.aiAskModelConfig); verify(b, "synthetic-b", "second-model", "B")
            val stale = checkNotNull(AppConfig.aiModelConfigList.firstOrNull { it.id == "a1" })
            AppConfig.aiProviderList = AppConfig.aiProviderList.filterNot { it.id == "a" }
            assertTrue(runCatching { request(stale) }.isFailure)
            assertEquals(1, a.requestCount)
            assertEquals(2, b.requestCount)
        } }
    }
}
