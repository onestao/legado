package io.legado.app.help.source

import io.legado.app.constant.AppLog
import io.legado.app.data.entities.BaseSource
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.CacheManager
import io.legado.app.help.IntentData
import io.legado.app.help.dispatchSourceUi
import io.legado.app.help.requireSourceUiDispatch
import io.legado.app.ui.association.VerificationCodeActivity
import io.legado.app.ui.browser.WebViewActivity
import io.legado.app.utils.isMainThread
import io.legado.app.utils.startActivity
import splitties.init.appCtx
import java.util.concurrent.locks.LockSupport
import kotlin.time.Duration.Companion.minutes

/**
 * 源验证
 */
object SourceVerificationHelp {

    private val waitTime = 1.minutes.inWholeNanoseconds

    private fun getVerificationResultKey(source: BaseSource) =
        getVerificationResultKey(source.getKey())

    private fun getVerificationResultKey(sourceKey: String) = "${sourceKey}_verificationResult"

    /**
     * 获取书源验证结果
     * 图片验证码 防爬 滑动验证码 点击字符 等等
     */
    fun getVerificationResult(
        source: BaseSource?,
        url: String,
        title: String,
        useBrowser: Boolean,
        refetchAfterSuccess: Boolean = true,
        html: String? = null,
        uiAdmission: (() -> Boolean)? = null,
    ): Pair<String, String> {
        source
            ?: throw NoStackTraceException("getVerificationResult parameter source cannot be null")
        require(url.length < 64 * 1024) { "getVerificationResult parameter url too long" }
        check(!isMainThread) { "getVerificationResult must be called on a background thread" }

        // Validate the caller before taking the existing serialization
        // monitor. A mistaken Main caller cannot block behind a worker now
        // awaiting an admitted Main dispatch.
        return synchronized(this) {
            val waitingThread = Thread.currentThread()
            // Admission is synchronous only on this existing background worker.
            // A denied/revoked request never clears another result, records a
            // waiter or parks for a verification Activity that was not launched.
            requireSourceUiDispatch(uiAdmission) {
                clearResult(source.getKey())
                if (!useBrowser) {
                    appCtx.startActivity<VerificationCodeActivity> {
                        putExtra("imageUrl", url)
                        putExtra("sourceOrigin", source.getKey())
                        putExtra("sourceName", source.getTag())
                        putExtra("sourceType", source.getSourceType())
                        IntentData.put(getVerificationResultKey(source), waitingThread)
                    }
                } else {
                    launchBrowser(source, url, title, true, refetchAfterSuccess, html, waitingThread)
                }
            }

            var waitUserInput = false
            while (getResult(source.getKey()) == null) {
                if (!waitUserInput && html == null) {
                    AppLog.putDebug("等待返回验证结果...")
                    waitUserInput = true
                }
                LockSupport.parkNanos(this, waitTime)
            }
            val result = getResult(source.getKey()) ?: throw NoStackTraceException("验证结果为空")
            clearResult(source.getKey())
            if (result.second.isEmpty()) throw NoStackTraceException("验证结果为空")
            result
        }
    }

    /**
     * 启动内置浏览器
     * @param saveResult 保存网页源代码到数据库
     */
    fun startBrowser(
        source: BaseSource?,
        url: String,
        title: String,
        saveResult: Boolean? = false,
        refetchAfterSuccess: Boolean? = true,
        html: String? = null,
        uiAdmission: (() -> Boolean)? = null,
    ) {
        source ?: throw NoStackTraceException("startBrowser parameter source cannot be null")
        require(url.length < 64 * 1024) { "startBrowser parameter url too long" }
        val caller = Thread.currentThread()
        dispatchSourceUi(uiAdmission) {
            launchBrowser(source, url, title, saveResult, refetchAfterSuccess, html, caller)
        }
    }

    private fun launchBrowser(
        source: BaseSource, url: String, title: String, saveResult: Boolean?,
        refetchAfterSuccess: Boolean?, html: String?, waitingThread: Thread,
    ) {
        appCtx.startActivity<WebViewActivity> {
            putExtra("title", title)
            putExtra("url", url)
            putExtra("sourceOrigin", source.getKey())
            putExtra("sourceName", source.getTag())
            putExtra("sourceType", source.getSourceType())
            putExtra("sourceVerificationEnable", saveResult)
            putExtra("refetchAfterSuccess", refetchAfterSuccess)
            putExtra("html", html)
            IntentData.put(getVerificationResultKey(source), waitingThread)
        }
    }


    fun checkResult(sourceKey: String) {
        getResult(sourceKey) ?: setResult(sourceKey, "")
        val thread = IntentData.get<Thread>(getVerificationResultKey(sourceKey))
        LockSupport.unpark(thread)
    }

    fun setResult(sourceKey: String, result: String, url: String = "") {
        CacheManager.putMemory(getVerificationResultKey(sourceKey), (url to result))
    }

    fun getResult(sourceKey: String): Pair<String, String>? {
        val pair = CacheManager.getFromMemory(getVerificationResultKey(sourceKey)) as? Pair<*, *>
            ?: return null
        if (pair.first is String && pair.second is  String) {
            return pair.first as String to pair.second as String
        }
        return null
    }

    fun clearResult(sourceKey: String) {
        CacheManager.delete(getVerificationResultKey(sourceKey))
    }
}
