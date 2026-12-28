package io.legado.app.ui.config

import io.legado.app.ui.widget.compose.setLegadoContent
import android.os.Bundle
import androidx.activity.OnBackPressedCallback
import androidx.activity.addCallback
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.lifecycleScope
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import io.legado.app.base.BaseActivity
import io.legado.app.databinding.ActivityAiWorldBookManageBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.help.http.newCallResponseBody
import io.legado.app.help.http.importHttpClient as okHttpClient
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.ui.main.ai.AiWorldBookConfig
import io.legado.app.ui.main.ai.compose.AiWorldBookImportPayload
import io.legado.app.ui.main.ai.compose.AiWorldBookManageRoute
import io.legado.app.ui.widget.compose.showComposeTextInputDialog
import io.legado.app.utils.readText
import io.legado.app.utils.hideSoftInput
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AiWorldBookManageActivity : BaseActivity<ActivityAiWorldBookManageBinding>(
    fullScreen = false,
    imageBg = false
) {

    override val binding by viewBinding(ActivityAiWorldBookManageBinding::inflate)
    override val usePlatformRootBack get() = !AppConfig.isEInkMode

    private val importOwner=WorldBookImportOwnership()
    private var pendingImportId by mutableStateOf<Long?>(null)
    private var importPayload by mutableStateOf<AiWorldBookImportPayload?>(null)
    private var importExpected: List<AiWorldBookConfig>?=null
    private var importJob: Job?=null
    private var chooserNonce: String?=null
    private var importBackGuard: OnBackPressedCallback?=null
    private var pendingBackRequestId by mutableStateOf<Long?>(null)

    private val importWorldBook = registerForActivityResult(HandleFileContract()) { result ->
        val launched=importOwner.outstandingChooser
        val nonce=chooserNonce
        val echoMatches=nonce!=null && result.value==nonce
        val id=importOwner.chooserReturned(result.requestCode,result.uri!=null,echoMatches,result.value!=null)
        if(importOwner.outstandingChooser==null)chooserNonce=null
        if(id==null) {
            if(launched!=null && pendingImportId==launched.toLong() && importOwner.pendingId==null)
                clearPendingImport()
            if(launched!=null && result.uri!=null && aliveForImport())
                toastOnUi(if(echoMatches) "上次文件选择已失效，请重新导入"
                    else "文件选择结果与本次导入不匹配，未导入；可取消后返回重试")
        } else {
            val uri=checkNotNull(result.uri)
            if(aliveForImport()) startImportRead(id,"世界书文件读取失败") { uri.readText(this@AiWorldBookManageActivity) }
            else if(importOwner.cancel(id)) clearPendingImport()
        }
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        // A recreated HandleFileContract cannot prove the previous request.
        // Keep only the outstanding chooser tombstone and drain its callback,
        // never restore an active import or publish the old result.
        val restoredId=savedInstanceState?.getInt(STATE_OUTSTANDING_CHOOSER) ?: 0
        val restoredNonce=savedInstanceState?.getString(STATE_CHOOSER_NONCE)
        if(restoredId>0 && restoredNonce!=null) {
            importOwner.restoreOutstandingChooser(restoredId)
            chooserNonce=restoredNonce
        }
        // Synchronous pending owner fence, even before Compose applies the
        // newly pending state. Quiet root leaves this callback disabled.
        importBackGuard=onBackPressedDispatcher.addCallback(this,false) {
            requestPendingBack()
        }
        binding.composeRoot.setViewCompositionStrategy(
            ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
        )
        binding.composeRoot.setLegadoContent {
            AiWorldBookManageRoute(
                initialTargetType = intent.getStringExtra(EXTRA_TARGET_TYPE).orEmpty(),
                initialTargetKey = intent.getStringExtra(EXTRA_TARGET_KEY).orEmpty(),
                importPayload = importPayload,
                pendingImportId = pendingImportId,
                currentPendingImportId = ::currentPendingImportId,
                pendingBackRequestId = pendingBackRequestId,
                currentPendingBackRequestId = { pendingBackRequestId },
                onPendingBackRequestHandled = { id ->
                    if(pendingBackRequestId==id)pendingBackRequestId=null
                },
                isCurrentImport = ::isCurrentImport,
                onImportConsumed = ::consumeImport,
                onCancelPendingImport = ::cancelImport,
                onRequestImportLocal = ::launchImportFile,
                onRequestImportNetwork = ::showImportUrlDialog,
                onBack = ::finish
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        importOwner.outstandingChooser?.let { id ->
            chooserNonce?.let { nonce ->
                outState.putInt(STATE_OUTSTANDING_CHOOSER,id)
                outState.putString(STATE_CHOOSER_NONCE,nonce)
            }
        }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        importOwner.destroy()
        importJob?.cancel()
        clearPendingImport()
        importBackGuard=null
        chooserNonce=null
        super.onDestroy()
    }

    private fun requestPendingBack(): Boolean {
        val id=currentPendingImportId() ?: return false
        if(ViewCompat.getRootWindowInsets(binding.composeRoot)?.isVisible(WindowInsetsCompat.Type.ime())==true) {
            currentFocus?.hideSoftInput()
            return true
        }
        pendingBackRequestId=id
        return true
    }

    override fun finish() {
        if(!requestPendingBack())super.finish()
    }

    override fun finishAfterTransition() {
        if(!requestPendingBack())super.finishAfterTransition()
    }

    private fun aliveForImport()=!isFinishing && !isDestroyed

    private fun currentPendingImportId(): Long? =
        importOwner.pendingId?.toLong()?.takeIf { aliveForImport() }

    private fun isCurrentImport(id: Long): Boolean =
        id in 1L..Int.MAX_VALUE.toLong() && aliveForImport() &&
            pendingImportId==id && importOwner.isReady(id.toInt())

    private fun clearPendingImport() {
        importExpected=null
        importPayload=null
        pendingImportId=null
        pendingBackRequestId=null
        importBackGuard?.isEnabled=false
        importJob=null
    }

    private fun cancelImport(id: Long) {
        if(id !in 1L..Int.MAX_VALUE.toLong() || !importOwner.cancel(id.toInt())) return
        importJob?.cancel()
        clearPendingImport()
    }

    private fun consumeImport(id: Long) {
        if(id in 1L..Int.MAX_VALUE.toLong() && importOwner.consume(id.toInt())) clearPendingImport()
    }

    private fun launchImportFile(expected: List<AiWorldBookConfig>) {
        if(!aliveForImport())return
        val id=importOwner.beginChooser() ?: run {
            toastOnUi("上次导入或文件选择尚未结束，请稍候")
            return
        }
        val nonce=java.util.UUID.randomUUID().toString()
        chooserNonce=nonce
        importExpected=expected
        pendingImportId=id.toLong()
        importBackGuard?.isEnabled=true
        try {
            importWorldBook.launch {
                mode = HandleFileContract.FILE
                title = "导入世界书"
                allowExtensions = arrayOf("json")
                requestCode = id
                // HandleFileActivity copies this launch value into every
                // successful FILE result; mutable contract requestCode alone
                // is not an independent proof of the returned chooser.
                value = nonce
            }
        } catch (e: Exception) {
            if(importOwner.chooserLaunchFailed(id)) {
                chooserNonce=null
                clearPendingImport()
            }
            toastOnUi(e.localizedMessage ?: "无法打开文件选择")
        }
    }

    private fun showImportUrlDialog(expected: List<AiWorldBookConfig>) {
        showComposeTextInputDialog(
            title = "网络导入世界书",
            hint = "https://...",
            onPositive = { value ->
                val url = value.trim()
                if (url.isNotEmpty()) importWorldBookFromUrl(url,expected)
            }
        )
    }

    private fun importWorldBookFromUrl(url: String,expected: List<AiWorldBookConfig>) {
        if(!aliveForImport())return
        val id=importOwner.beginRead() ?: run {
            toastOnUi("上次导入或文件选择尚未结束，请稍候")
            return
        }
        importExpected=expected
        pendingImportId=id.toLong()
        importBackGuard?.isEnabled=true
        // Same original user-selected URL and one request; no retry.
        startImportRead(id,"世界书下载失败") {
            okHttpClient.newCallResponseBody { url(url) }.use { it.string() }
        }
    }

    private fun startImportRead(id: Int,errorMessage: String,read: suspend ()->String) {
        if(!importOwner.isReading(id) || !aliveForImport())return
        importJob=lifecycleScope.launch {
            try {
                val raw=withContext(Dispatchers.IO) { read() }
                if(!aliveForImport() || !importOwner.isReading(id))return@launch
                val expected=importExpected
                if(raw.isBlank() || expected==null) {
                    if(importOwner.cancel(id))clearPendingImport()
                    toastOnUi(if(raw.isBlank()) "世界书内容为空" else "导入状态已失效，请重试")
                    return@launch
                }
                if(importOwner.ready(id))importPayload=AiWorldBookImportPayload(id.toLong(),raw,expected)
            } catch(cancelled: CancellationException) {
                if(aliveForImport() && importOwner.isReading(id) && importOwner.cancel(id))clearPendingImport()
                throw cancelled
            } catch(e: Exception) {
                if(aliveForImport() && importOwner.isReading(id) && importOwner.cancel(id)) {
                    clearPendingImport()
                    toastOnUi(e.localizedMessage ?: errorMessage)
                }
            }
        }
    }

    companion object {
        const val EXTRA_TARGET_TYPE = "targetType"
        const val EXTRA_TARGET_KEY = "targetKey"
        private const val STATE_OUTSTANDING_CHOOSER = "worldBookOutstandingChooser"
        private const val STATE_CHOOSER_NONCE = "worldBookChooserNonce"
    }
}
