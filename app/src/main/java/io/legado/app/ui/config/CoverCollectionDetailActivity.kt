package io.legado.app.ui.config

import android.os.Bundle
import io.legado.app.ui.widget.compose.coverDetailHeaderActions
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import io.legado.app.ui.widget.compose.OverflowOwnerHeader
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.foundation.layout.consumeWindowInsets
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.bumptech.glide.Glide
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.databinding.ActivityCoverCollectionDetailBinding
import io.legado.app.databinding.ItemCoverCollectionImageBinding
import io.legado.app.help.config.CoverCollectionManager
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.UiCorner
import io.legado.app.lib.theme.applyUiBodyTypefaceDeep
import io.legado.app.lib.theme.themeCardColorOrDefault
import io.legado.app.lib.theme.uiTypeface
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.launch

class CoverCollectionDetailActivity : BaseActivity<ActivityCoverCollectionDetailBinding>() {

    override val usePlatformRootBack get() = !io.legado.app.help.config.AppConfig.isEInkMode

    override val binding by viewBinding(ActivityCoverCollectionDetailBinding::inflate)

    private var adapter: Adapter? = null
    private var isNight = false
    private var collectionId: String? = null
    private var collection: CoverCollectionManager.Collection? = null
    private var headerTitle by mutableStateOf<String?>(null)
    private val importImages = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        val current = collection ?: return@registerForActivityResult
        lifecycleScope.launch {
            kotlin.runCatching {
                collection = CoverCollectionManager.addImages(this@CoverCollectionDetailActivity, current, uris)
            }.onFailure {
                toastOnUi(it.localizedMessage)
            }
            bindCollection()
        }
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        isNight = intent.getBooleanExtra("isNight", false)
        collectionId = intent.getStringExtra("id")
        binding.root.applyUiBodyTypefaceDeep(uiTypeface())
        adapter = Adapter()
        adapter?.setOnItemLongClickListener { _, item ->
            confirmDeleteImage(item)
            true
        }
        binding.recyclerView.layoutManager = GridLayoutManager(this, 3)
        binding.recyclerView.adapter = adapter
        binding.composeHeader.consumeWindowInsets = false
        binding.composeHeader.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.composeHeader.setContent {
            LegadoComposeTheme {
                OverflowOwnerHeader(
                    title = headerTitle ?: getString(R.string.cover_collection_manage),
                    actions = coverDetailHeaderActions(),
                    onBack = { supportFinishAfterTransition() },
                    onAction = { importImages.launch("image/*") },
                )
            }
        }
        loadCollection()
    }

    private fun loadCollection() {
        lifecycleScope.launch {
            collection = CoverCollectionManager.get(isNight, collectionId)
            bindCollection()
        }
    }

    private fun bindCollection() {
        val current = collection ?: return
        title = current.name
        headerTitle = current.name
        adapter?.setItems(current.images)
    }

    private fun confirmDeleteImage(imagePath: String) {
        alert(getString(R.string.delete), getString(R.string.cover_collection_delete_image_confirm)) {
            yesButton {
                deleteImage(imagePath)
            }
            noButton()
        }
    }

    private fun deleteImage(imagePath: String) {
        val current = collection ?: return
        lifecycleScope.launch {
            kotlin.runCatching {
                collection = CoverCollectionManager.deleteImage(current, imagePath)
            }.onFailure {
                toastOnUi(it.localizedMessage)
            }
            bindCollection()
        }
    }

    private inner class Adapter :
        RecyclerAdapter<String, ItemCoverCollectionImageBinding>(this@CoverCollectionDetailActivity) {

        override fun getViewBinding(parent: ViewGroup): ItemCoverCollectionImageBinding {
            return ItemCoverCollectionImageBinding.inflate(inflater, parent, false).apply {
                root.background = UiCorner.panelRounded(
                    root.context,
                    root.context.themeCardColorOrDefault(),
                    UiCorner.panelRadius(root.context)
                )
            }
        }

        override fun convert(
            holder: ItemViewHolder,
            binding: ItemCoverCollectionImageBinding,
            item: String,
            payloads: MutableList<Any>
        ) {
            Glide.with(binding.ivImage).load(item).centerCrop().into(binding.ivImage)
        }

        override fun registerListener(holder: ItemViewHolder, binding: ItemCoverCollectionImageBinding) {
        }
    }
}
