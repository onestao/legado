package io.legado.app.help.ai

import android.app.Application
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.main.ai.AiModelConfig
import io.legado.app.ui.main.ai.AiProviderConfig
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import splitties.init.injectAsAppCtx

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class AiProviderPresetPersistenceTest {
    private val a = AiProviderConfig("a", "Account A", "https://a.invalid/v1", "fixture-a")
    private val b = AiProviderConfig("b", "Account B", "https://b.invalid/v1", "fixture-b")
    private val a1 = AiModelConfig("a1", "a", "shared-model")
    private val b1 = AiModelConfig("b1", "b", "shared-model")

    private fun clear() {
        val app = RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        assertTrue(app.defaultSharedPreferences.edit().clear().commit())
    }

    private fun seed() {
        clear()
        AppConfig.aiProviderList = listOf(a,b)
        AppConfig.aiModelConfigList = listOf(a1,b1)
        assertTrue(AppConfig.setDefaultAiProvider("a", "a1"))
        AppConfig.aiReadAloudRoleBackupModelId = "b1"
    }

    @Test fun exactProviderSaveRejectsStaleRemovalAndRetainsOtherAccount() {
        seed()
        val initial = AppConfig.aiProviderList.associateBy { it.id }
        val aOld = initial.getValue("a")
        val bOld = initial.getValue("b")
        val revisedB = bOld.copy(name = "Account B revised")
        assertTrue(AppConfig.saveAiProviderExact(bOld,revisedB))
        val revisedA = aOld.copy(name = "Account A revised")
        assertTrue(AppConfig.saveAiProviderExact(aOld,revisedA))
        assertEquals(listOf(revisedA,revisedB), AppConfig.aiProviderList)
        assertEquals(listOf(a1,b1),AppConfig.aiModelConfigList)
        val prefs = RuntimeEnvironment.getApplication().defaultSharedPreferences
        val before = prefs.all.toMap()
        assertFalse(AppConfig.saveAiProviderExact(aOld,aOld.copy(apiKey = "stale-fixture")))
        assertEquals(before,prefs.all)
        AppConfig.aiProviderList = AppConfig.aiProviderList.filterNot { it.id == "b" }
        val removed = prefs.all.toMap()
        assertFalse(AppConfig.saveAiProviderExact(revisedB,revisedB.copy(name="deleted account")))
        assertEquals(removed,prefs.all)
        assertEquals("a1",AppConfig.aiCurrentModelId)
    }

    @Test fun distinctNamedAccountsAllowedButAmbiguousNewPresetNotMerged() {
        seed()
        val aStored = AppConfig.aiProviderList.single { it.id=="a" }
        val duplicate = aStored.copy(id="other",name=" account a ",baseUrl="https://a.invalid/v1/",apiKey="separate-fixture")
        val prefs = RuntimeEnvironment.getApplication().defaultSharedPreferences
        val before = prefs.all.toMap()
        assertFalse(AppConfig.saveAiProviderExact(null,duplicate))
        assertEquals(before,prefs.all)
        val sameKeyAlias = aStored.copy(id="alias",name="Same account alias",baseUrl="https://a.invalid")
        assertFalse(AppConfig.saveAiProviderExact(null,sameKeyAlias,listOf(aStored)))
        assertEquals(before,prefs.all)
        val distinct = duplicate.copy(name="Account A second key")
        assertFalse(AppConfig.saveAiProviderExact(null,distinct,emptyList()))
        assertEquals(before,prefs.all)
        assertTrue(AppConfig.saveAiProviderExact(null,distinct,listOf(aStored)))
        assertEquals(listOf("a","b","other"),AppConfig.aiProviderList.map { it.id })
        assertEquals("fixture-a",AppConfig.aiProviderList.single { it.id=="a" }.apiKey)
        assertEquals("separate-fixture",AppConfig.aiProviderList.single { it.id=="other" }.apiKey)
        assertEquals("a1",AppConfig.aiCurrentModelId)
    }

    @Test fun exactModelAppendPreservesExistingDefaultReferencesAndRejectsStaleScope() {
        seed()
        val bStored = AppConfig.aiProviderList.single { it.id=="b" }
        assertEquals(2,AppConfig.appendAiModelsExact(bStored,listOf(" shared-model ","new-1","new-1","new-2"," ")) ?: -1)
        assertEquals(listOf("shared-model","new-1","new-2"),AppConfig.aiModelConfigList.filter{it.providerId=="b"}.map{it.modelId})
        assertEquals(listOf(a1,b1),AppConfig.aiModelConfigList.take(2))
        assertEquals("a1",AppConfig.aiCurrentModelId)
        assertEquals("b1",AppConfig.aiReadAloudRoleBackupModelId)
        assertEquals(0,AppConfig.appendAiModelsExact(bStored,listOf("new-1")) ?: -1)
        val revised = bStored.copy(apiKey="updated-fixture")
        assertTrue(AppConfig.saveAiProviderExact(bStored,revised))
        val prefs = RuntimeEnvironment.getApplication().defaultSharedPreferences
        val before = prefs.all.toMap()
        assertNull(AppConfig.appendAiModelsExact(bStored,listOf("stale-model")))
        assertEquals(before,prefs.all)
        AppConfig.aiProviderList = AppConfig.aiProviderList.filterNot { it.id=="b" }
        val removed=prefs.all.toMap()
        assertNull(AppConfig.appendAiModelsExact(revised,listOf("deleted-provider-model")))
        assertEquals(removed,prefs.all)
        assertEquals("a1",AppConfig.aiCurrentModelId)
    }
}
