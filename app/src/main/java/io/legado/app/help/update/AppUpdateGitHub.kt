package io.legado.app.help.update

import android.os.Build
import androidx.annotation.Keep
import io.legado.app.BuildConfig
import io.legado.app.R
import io.legado.app.constant.AppConst
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.help.http.newCallResponse
import io.legado.app.help.http.okHttpClient
import io.legado.app.help.http.text
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonArray
import kotlinx.coroutines.CoroutineScope
import splitties.init.appCtx

@Keep
object AppUpdateGitHub : AppUpdate.AppUpdateInterface {

    private suspend fun getLatestRelease(): List<GithubRelease> {
        val response = okHttpClient.newCallResponse {
            url(AppUpdateConfig.applyGithubProxy(OfficialUpdatePolicy.API_RELEASES_URL))
        }
        response.use { res ->
            if (!res.isSuccessful) {
                throw NoStackTraceException("获取新版本出错(${res.code})")
            }
            val body = res.body.text()
            if (body.isBlank()) throw NoStackTraceException("获取新版本出错")
            return GSON.fromJsonArray<GithubRelease>(body)
                .getOrElse { throw NoStackTraceException("获取新版本出错" + it.localizedMessage) }
        }
    }

    override fun check(scope: CoroutineScope): Coroutine<AppUpdate.UpdateInfo> =
        Coroutine.async(scope) { checkNow() }.timeout(10000)

    suspend fun checkNow(): AppUpdate.UpdateInfo {
        AppUpdateConfig.normalizeOfficialSource()
        // The debug/test package is a different install identity. It has no public
        // release update path; a separately configured internal beta still works.
        if (!OfficialUpdatePolicy.supportsInstalledPackage(BuildConfig.APPLICATION_ID)) {
            throw NoStackTraceException(appCtx.getString(R.string.official_update_not_production))
        }
        val releases = OfficialUpdatePolicy.candidates(
            getLatestRelease(), BuildConfig.APPLICATION_ID, Build.SUPPORTED_ABIS.toList()
        )
        if (releases.isEmpty()) {
            throw NoStackTraceException(appCtx.getString(R.string.official_update_no_compatible))
        }
        val release = releases.firstOrNull { it.expectation.versionCode > AppConst.appInfo.versionCode }
            ?: throw AppUpdate.latestVersionError()
        return AppUpdate.UpdateInfo(
            tagName = release.versionName,
            updateLog = release.releaseNotes,
            downloadUrl = AppUpdateConfig.applyGithubProxy(release.downloadUrl),
            fileName = release.fileName,
            versionCode = release.expectation.versionCode,
            officialExpectation = release.expectation
        )
    }
}
