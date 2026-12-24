package io.legado.app

import io.legado.app.help.update.GithubRelease
import io.legado.app.help.update.OfficialUpdatePolicy
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Offline fixture exercises the same Gson array parser used by the updater. */
class UpdateTest {
    private val productionPackage = "io.legado.app.tts"
    private val supportedAbis = listOf("arm64-v8a", "armeabi-v7a")
    private val pluginOnly = """
        {"tag_name":"tts-plugin-api-v2.0.0","draft":false,"prerelease":false,
         "assets":[{"name":"tts-plugin-api-2.0.0.jar","state":"uploaded",
          "content_type":"application/java-archive","size":1024,
          "browser_download_url":"https://github.com/onestao/legado/releases/download/tts-plugin-api-v2.0.0/tts-plugin-api-2.0.0.jar"}]}
    """.trimIndent()
    private val apk = """
        {"tag_name":"archive-v3-3.26.12242113","draft":false,"prerelease":false,
         "body":"Offline release notes",
         "assets":[{"name":"legado-arm64-v8a_app_3.26.12242113_29968499.apk",
          "state":"uploaded","content_type":"application/vnd.android.package-archive","size":61400000,
          "browser_download_url":"https://github.com/onestao/legado/releases/download/archive-v3-3.26.12242113/legado-arm64-v8a_app_3.26.12242113_29968499.apk"}]}
    """.trimIndent()

    @Test
    fun parsesAppReleaseWithoutTreatingPluginAsApp() {
        val parsed = GSON.fromJsonArray<GithubRelease>("[$pluginOnly,$apk]").getOrThrow()
        val candidate = OfficialUpdatePolicy.candidates(parsed, productionPackage, supportedAbis).single()
        assertEquals("3.26.12242113", candidate.versionName)
        assertEquals(29968499L, candidate.expectation.versionCode)
        assertEquals("Offline release notes", candidate.releaseNotes)
        assertEquals("arm64-v8a", candidate.expectation.abi)
        assertTrue(candidate.downloadUrl.startsWith("https://github.com/onestao/legado/releases/"))
    }

    @Test
    fun pluginOnlyAndTestInstallDoNotProduceAppUpdates() {
        val pluginReleases = GSON.fromJsonArray<GithubRelease>("[$pluginOnly]").getOrThrow()
        assertTrue(OfficialUpdatePolicy.candidates(pluginReleases, productionPackage, supportedAbis).isEmpty())
        val release = GSON.fromJsonArray<GithubRelease>("[$apk]").getOrThrow()
        assertTrue(OfficialUpdatePolicy.candidates(release, "$productionPackage.test", supportedAbis).isEmpty())
    }
}
