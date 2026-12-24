package io.legado.app.help.update

import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class OfficialUpdatePolicyTest {
    private val tts = "io.legado.app.tts"
    private val releaseId = "io.legado.app.release"
    private val abi = "arm64-v8a"
    private val version = "3.26.12242113"
    private val code = 29968499L
    private val certs = setOf("same-current-signer")
    private val size = 61_400_000L

    private fun asset(
        tag: String, code: Long = this.code, abi: String = this.abi,
        suffix: String = "", owner: String = "onestao", version: String = this.version
    ): GithubAsset {
        val name = "legado-${abi}_app_${version}_${code}${suffix}.apk"
        return GithubAsset("https://github.com/$owner/legado/releases/download/$tag/$name",
            "application/vnd.android.package-archive", name, "uploaded", size, "sha256:" + "a".repeat(64))
    }

    private fun release(tag: String, vararg assets: GithubAsset) =
        GithubRelease(tag, assets.toList(), "notes", false, false)

    @Test fun legacyStrategiesAlwaysNormalizeToOwnRepository() {
        listOf(null, "gitee_then_github", "gitee_only", "github_only", "unknown").forEach {
            assertEquals("github_only", OfficialUpdatePolicy.normalizeSourceStrategy(it))
        }
        assertEquals("https://api.github.com/repos/onestao/legado/releases?per_page=100", OfficialUpdatePolicy.API_RELEASES_URL)
    }

    @Test fun actualReleaseWorkflowNamesSeparateProductionPackageFamiliesAndAbi() {
        val tag = "private-armv8-$version"
        val release = release(tag, asset(tag), asset(tag, suffix = "_release-id"))
        val ttsCandidate = OfficialUpdatePolicy.candidates(listOf(release), tts, listOf(abi)).single()
        val alternate = OfficialUpdatePolicy.candidates(listOf(release), releaseId, listOf(abi)).single()
        assertFalse(ttsCandidate.fileName.contains("release-id"))
        assertTrue(alternate.fileName.contains("release-id"))
        assertEquals(code, ttsCandidate.expectation.versionCode)
        assertTrue(OfficialUpdatePolicy.candidates(listOf(release), "$tts.test", listOf(abi)).isEmpty())
        assertTrue(OfficialUpdatePolicy.candidates(listOf(release), "io.legado.app", listOf(abi)).isEmpty())
        assertTrue(OfficialUpdatePolicy.candidates(listOf(release), tts, listOf("armeabi-v7a")).isEmpty())
    }

    @Test fun officialRepoWithoutApplicationApksDoesNotSelectPluginSdkOrArbitraryApk() {
        val tag = "tts-plugin-api-v2.0.0"
        val sdk = GithubAsset("https://github.com/onestao/legado/releases/download/$tag/tts-plugin-api-2.0.0.jar",
            "application/java-archive", "tts-plugin-api-2.0.0.jar", "uploaded", 1024, null)
        assertTrue(OfficialUpdatePolicy.candidates(listOf(release(tag, sdk, asset(tag))), tts, listOf(abi)).isEmpty())
    }

    @Test fun neverAcceptForeignRepoDraftPrereleaseSpoofedUrlBadTypeOrName() {
        val tag = "archive-v3-$version"
        val good = asset(tag)
        val invalid = listOf(
            asset(tag, owner = "Rimchars"),
            good.copy(downloadUrl = good.downloadUrl!!.replace("https://", "http://")),
            good.copy(downloadUrl = good.downloadUrl + "?proxy=1"),
            good.copy(downloadUrl = good.downloadUrl!!.replace("github.com", "github.com.evil.invalid")),
            good.copy(downloadUrl = good.downloadUrl!!.replace("github.com", "attacker@github.com")),
            good.copy(name = "legado-arm64-v8a_app_3.26.12242113debug_29968499.apk"),
            good.copy(size = 0), good.copy(digest = "md5:bad"), good.copy(state = "new"),
            good.copy(contentType = "text/plain"),
            asset("archive-v3-3.26.12242112")
        )
        assertTrue(OfficialUpdatePolicy.candidates(listOf(release(tag, *invalid.toTypedArray())), tts, listOf(abi)).isEmpty())
        assertTrue(OfficialUpdatePolicy.candidates(listOf(release(tag, good).copy(draft = true),
            release(tag, good).copy(prerelease = true), release(tag, good).copy(draft = null)), tts, listOf(abi)).isEmpty())
    }

    @Test fun githubJsonParsesAndVersionsSortByVersionCodeThenDeviceAbiPreference() {
        val tag = "archive-v3-$version"
        val list = listOf(release(tag, asset(tag, code = code - 1), asset(tag, abi = "armeabi-v7a"), asset(tag)))
        val parsed = Gson().fromJson(Gson().toJson(list), Array<GithubRelease>::class.java).toList()
        val compatible = OfficialUpdatePolicy.candidates(parsed, tts, listOf(abi, "armeabi-v7a"))
        assertEquals(listOf(code, code, code - 1), compatible.map { it.expectation.versionCode })
        assertEquals(abi, compatible.first().expectation.abi)
    }

    @Test fun postDownloadGateVerifiesPackageSignerVersionAndActualAbi() {
        val expected = OfficialUpdateExpectation(code, abi, size)
        fun match(pkg: String? = tts, apkCode: Long = code, signers: Set<String> = certs,
                  abis: Set<String> = setOf(abi), installedCode: Long = code - 1,
                  installed: String = tts, installedCerts: Set<String> = certs) =
            OfficialUpdatePolicy.verifiedApkMatches(installed, installedCode, installedCerts,
                pkg, apkCode, signers, abis, listOf(abi, "armeabi-v7a"), expected)
        assertTrue(match())
        assertFalse(match(pkg = "$tts.test"))
        assertFalse(match(pkg = releaseId))
        assertFalse(match(signers = setOf("other-signer")))
        assertFalse(match(installedCerts = emptySet(), signers = emptySet()))
        assertFalse(match(apkCode = code + 1))
        assertFalse(match(installedCode = code))
        assertFalse(match(abis = setOf("armeabi-v7a")))
        assertFalse(match(abis = setOf(abi, "armeabi-v7a")))
        assertFalse(match(installed = "$tts.test", pkg = "$tts.test"))
        assertFalse(OfficialUpdatePolicy.validExpectation(expected.copy(size = OfficialUpdatePolicy.MAX_APK_BYTES + 1)))
    }
}
