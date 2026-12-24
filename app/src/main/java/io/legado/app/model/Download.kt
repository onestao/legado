package io.legado.app.model

import android.content.Context
import io.legado.app.constant.IntentAction
import io.legado.app.help.update.OfficialUpdateExpectation
import io.legado.app.service.DownloadService
import io.legado.app.utils.startService

object Download {


    fun start(
        context: Context, url: String, fileName: String,
        headers: Map<String, String> = emptyMap(),
        officialUpdate: OfficialUpdateExpectation? = null
    ) {
        context.startService<DownloadService> {
            action = IntentAction.start
            putExtra("url", url)
            putExtra("fileName", fileName)
            putExtra("headerNames", headers.keys.toTypedArray())
            putExtra("headerValues", headers.values.toTypedArray())
            officialUpdate?.let {
                putExtra("officialUpdate", true)
                putExtra("officialVersionCode", it.versionCode)
                putExtra("officialAbi", it.abi)
                putExtra("officialSize", it.size)
                putExtra("officialSha256", it.sha256)
            }
        }
    }

}
