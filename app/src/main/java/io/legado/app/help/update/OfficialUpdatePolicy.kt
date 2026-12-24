package io.legado.app.help.update

import androidx.annotation.Keep
import com.google.gson.annotations.SerializedName
import java.net.URI

/**
 * Public updates are not arbitrary APKs on GitHub. These are the exact asset
 * conventions emitted by this fork's two release workflows; the public test
 * build and API artifacts are intentionally not an update channel.
 */
internal object OfficialUpdatePolicy {
    const val REPOSITORY = "onestao/legado"
    const val API_RELEASES_URL = "https://api.github.com/repos/onestao/legado/releases?per_page=100"
    const val STRATEGY = "github_only"
    const val MAX_APK_BYTES = 512L * 1024 * 1024
    private val assetName = Regex("""^legado-(arm64-v8a|armeabi-v7a)_app_(3\.\d{2}\.\d{8})_(\d{1,10})(_release-id)?\.apk$""")
    private val digestPattern = Regex("sha256:([a-fA-F0-9]{64})")
    private const val PACKAGE_TTS = "io.legado.app.tts"
    private const val PACKAGE_RELEASE = "io.legado.app.release"
    private val contentTypes = setOf("application/vnd.android.package-archive", "application/octet-stream")

    fun supportsInstalledPackage(packageName: String): Boolean =
        packageName == PACKAGE_TTS || packageName == PACKAGE_RELEASE

    /** Preserve/normalize even a restored legacy source setting, without enabling any second source. */
    fun normalizeSourceStrategy(@Suppress("UNUSED_PARAMETER") saved: String?): String = STRATEGY

    fun validExpectation(value: OfficialUpdateExpectation): Boolean =
        value.versionCode in 1..Int.MAX_VALUE.toLong() &&
            value.abi in setOf("arm64-v8a", "armeabi-v7a") &&
            value.size in 1..MAX_APK_BYTES &&
            (value.sha256 == null || Regex("[a-fA-F0-9]{64}").matches(value.sha256))

    fun candidates(
        releases: List<GithubRelease>,
        installedPackage: String,
        supportedAbis: List<String>
    ): List<OfficialReleaseCandidate> {
        if (!supportsInstalledPackage(installedPackage)) return emptyList()
        return releases.asSequence()
            .filter { it.prerelease == false && it.draft == false }
            .flatMap { release ->
                release.assets.orEmpty().asSequence().mapNotNull { asset ->
                    releaseCandidate(release, asset, installedPackage, supportedAbis)
                }
            }
            .sortedWith(compareByDescending<OfficialReleaseCandidate> { it.expectation.versionCode }
                .thenBy { supportedAbis.indexOf(it.expectation.abi) })
            .toList()
    }

    private fun releaseCandidate(
        release: GithubRelease,
        asset: GithubAsset,
        installedPackage: String,
        supportedAbis: List<String>
    ): OfficialReleaseCandidate? {
        val name = asset.name ?: return null
        val match = assetName.matchEntire(name) ?: return null
        val abi = match.groupValues[1]
        val versionName = match.groupValues[2]
        val versionCode = match.groupValues[3].toLongOrNull() ?: return null
        val releaseId = match.groupValues[4].isNotBlank()
        val assetPackage = if (releaseId) PACKAGE_RELEASE else PACKAGE_TTS
        if (assetPackage != installedPackage || abi !in supportedAbis) return null
        val tag = release.tagName ?: return null
        // The alternate release identifier is only emitted by the armv8 workflow.
        val allowedTag = if (releaseId) tag == "private-armv8-$versionName" && abi == "arm64-v8a"
            else tag == "archive-v3-$versionName" || tag == "latest-arm64-release" ||
                (tag == "private-armv8-$versionName" && abi == "arm64-v8a")
        if (!allowedTag || asset.state != "uploaded" || asset.contentType !in contentTypes) return null
        val url = asset.downloadUrl ?: return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val path = "/$REPOSITORY/releases/download/$tag/$name"
        if (uri.scheme != "https" || !uri.host.equals("github.com", ignoreCase = true) ||
            uri.userInfo != null || uri.port != -1 || uri.rawQuery != null || uri.rawFragment != null ||
            uri.rawPath != path) return null
        val digest = asset.digest?.let {
            digestPattern.matchEntire(it)?.groupValues?.get(1) ?: return null
        }
        val expectation = OfficialUpdateExpectation(versionCode, abi, asset.size ?: return null, digest)
        if (!validExpectation(expectation)) return null
        return OfficialReleaseCandidate(versionName, release.body.orEmpty(), name, url, expectation)
    }

    /** Independent post-download gate: never offer a different app or signer to Android's installer. */
    fun verifiedApkMatches(
        installedPackage: String,
        installedCode: Long,
        installedSigners: Set<String>,
        apkPackage: String?,
        apkCode: Long,
        apkSigners: Set<String>,
        apkAbis: Set<String>,
        supportedAbis: List<String>,
        expected: OfficialUpdateExpectation
    ): Boolean = supportsInstalledPackage(installedPackage) && validExpectation(expected) &&
        apkPackage == installedPackage && apkCode == expected.versionCode && apkCode > installedCode &&
        installedSigners.isNotEmpty() && apkSigners == installedSigners &&
        apkAbis == setOf(expected.abi) && expected.abi in supportedAbis
}

data class OfficialUpdateExpectation(
    val versionCode: Long,
    val abi: String,
    val size: Long,
    val sha256: String? = null
)

internal data class OfficialReleaseCandidate(
    val versionName: String,
    val releaseNotes: String,
    val fileName: String,
    val downloadUrl: String,
    val expectation: OfficialUpdateExpectation
)

@Keep
internal data class GithubRelease(
    @SerializedName("tag_name") val tagName: String?,
    val assets: List<GithubAsset>?,
    val body: String?,
    val prerelease: Boolean?,
    val draft: Boolean?
)

@Keep
internal data class GithubAsset(
    @SerializedName("browser_download_url") val downloadUrl: String?,
    @SerializedName("content_type") val contentType: String?,
    val name: String?,
    val state: String?,
    val size: Long?,
    val digest: String?
)
