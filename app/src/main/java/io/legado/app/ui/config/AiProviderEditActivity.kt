package io.legado.app.ui.config

import io.legado.app.ui.widget.compose.setLegadoContent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.viewbinding.ViewBinding
import io.legado.app.base.BaseActivity
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.main.ai.AiChatException

class AiProviderEditActivity : BaseActivity<ViewBinding>() {

    // The editor has no explicit older manifest opt-in; only the target-36
    // default on Android 16 is admitted here, and only for a clean config tab.
    override val usePlatformRootBack: Boolean
        get() = AiProviderEditorBackPolicy.usePlatformRoot(Build.VERSION.SDK_INT, AppConfig.isEInkMode)

    private val session by lazy { androidx.lifecycle.ViewModelProvider(this)[AiProviderEditorSession::class.java] }
    private var controller by mutableStateOf<AiProviderEditorController?>(null)

    // Minimal ViewBinding shim: BaseActivity requires a ViewBinding.
    // We supply a plain LinearLayout that hosts the ComposeView.
    override val binding by lazy {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            addView(
                ComposeView(this@AiProviderEditActivity).apply {
                    setViewCompositionStrategy(
                        ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
                    )
                    setLegadoContent { controller?.Render() }
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            )
        }
        object : ViewBinding {
            override fun getRoot(): View = root
        }
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        val owner = AiProviderEditorController(this, session, usePlatformRootBack,
            onClose = { finish() },
            onSaved = { intent.putExtra(EXTRA_PROVIDER_ID, it) })
        owner.initialize(savedInstanceState?.getString(STATE_PROVIDER_ID) ?: intent.getStringExtra(EXTRA_PROVIDER_ID),
            intent.getStringExtra(EXTRA_PRESET_ID), savedInstanceState?.getString(STATE_PROVISIONAL_ID))
        controller = owner
    }

    override fun onSaveInstanceState(outState: Bundle) {
        // Saved provider identity only. A retained VM preserves an in-memory
        // rotation draft; process death intentionally restores persisted data.
        outState.putString(STATE_PROVIDER_ID, session.providerId)
        outState.putString(STATE_PROVISIONAL_ID, session.provisionalId)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        controller?.detach()
        controller = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PROVIDER_ID = "providerId"
        const val EXTRA_PRESET_ID = "providerPresetId"
        private const val STATE_PROVIDER_ID = "savedProviderId"
        private const val STATE_PROVISIONAL_ID = "provisionalProviderId"
    }
}
/** Display only the catalog's sanitized fixed diagnostics; discard unexpected
 * content even if a future exception source changes. No raw response/cause. */
internal fun safeProviderCatalogDetail(error: Throwable?): String? =
    (error as? AiChatException)?.message?.trim()?.takeIf { message ->
        message.length in 1..240 && message.none { it.isISOControl() } &&
            !message.contains("://") && !message.contains("authorization", ignoreCase = true) &&
            !message.contains("bearer", ignoreCase = true)
    }
