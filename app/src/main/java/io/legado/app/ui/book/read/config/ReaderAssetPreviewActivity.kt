package io.legado.app.ui.book.read.config

import android.os.Bundle
import android.text.format.Formatter
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.lifecycleScope
import androidx.viewbinding.ViewBinding
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.help.reader.ReaderAsset
import io.legado.app.help.reader.ReaderAssetReferences
import io.legado.app.help.reader.ReaderAssets
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Native Compose chrome; the existing local image/font WebView renderer stays native. */
class ReaderAssetPreviewActivity : BaseActivity<ViewBinding>() {
    // Quiet page exits belong to Android; existing modal owners remain unchanged.
    override val usePlatformRootBack get() = !io.legado.app.help.config.AppConfig.isEInkMode

    private lateinit var root: ComposeView
    override val binding: ViewBinding by lazy {
        root = ComposeView(this).apply {
            id = R.id.compose_root
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        }
        object : ViewBinding { override fun getRoot(): View = this@ReaderAssetPreviewActivity.root }
    }
    private var asset by mutableStateOf<ReaderAsset?>(null)
    private var info by mutableStateOf("")

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        root.setContent {
            ReaderAssetPreviewScreen(asset, info, onBack = ::finish)
        }
        lifecycleScope.launch {
            try {
                val selected = withContext(Dispatchers.IO) {
                    val id = intent.getStringExtra("assetId").orEmpty()
                    require(ReaderAssetReferences.validId(id)) { getString(R.string.reader_assets_missing) }
                    // Same real store lookup and exact-byte validation as the old preview.
                    ReaderAssets.store.find(id)?.also { ReaderAssets.store.verifiedBytes(id) }
                        ?: error(getString(R.string.reader_assets_missing))
                }
                if (isFinishing || isDestroyed) return@launch
                info = listOf(selected.extension.uppercase(), Formatter.formatFileSize(this@ReaderAssetPreviewActivity, selected.size),
                    if (selected.kind == "image") "${selected.width} × ${selected.height}"
                    else getString(R.string.reader_assets_fonts)).joinToString(" · ")
                asset = selected
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (!isFinishing && !isDestroyed) {
                    toastOnUi(error.localizedMessage)
                    finish()
                }
            }
        }
    }
}
