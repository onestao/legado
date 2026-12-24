package io.legado.app.ui.main.ai

import android.os.Bundle
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import io.legado.app.ui.management.SecondaryListEpoch
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.LegadoMiuixActionButton
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.SimpleItemAnimator
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.data.entities.AiGeneratedImage
import io.legado.app.data.entities.AiImageGroup
import io.legado.app.databinding.ActivityAiImageGalleryBinding
import io.legado.app.databinding.DialogEditTextBinding
import io.legado.app.databinding.ItemAiGeneratedImageBinding
import io.legado.app.help.ai.AiImageGalleryManager
import io.legado.app.help.ai.AiImageGalleryManager.GalleryFilter
import io.legado.app.help.glide.ImageLoader
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.dialogs.selector
import io.legado.app.lib.theme.UiCorner
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.applyUiLabelStyle
import io.legado.app.lib.theme.applyUiSectionTitleStyle
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.themeCardColorOrDefault
import io.legado.app.lib.theme.themeMutedColorOrDefault
import io.legado.app.lib.theme.uiTypeface
import io.legado.app.utils.dpToPx
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AiImageGalleryActivity : BaseActivity<ActivityAiImageGalleryBinding>() {

    override val binding by viewBinding(ActivityAiImageGalleryBinding::inflate)
    private val adapter by lazy { Adapter() }
    private val selectedIds = linkedSetOf<String>()
    private val reloadGeneration = SecondaryListEpoch()
    private var displayedGeneration = 0L
    private var currentFilter: GalleryFilter = GalleryFilter.ALL
    private var fixedBookKey: String = ""
    private var fixedTitle: String = ""

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        fixedBookKey = intent.getStringExtra(EXTRA_BOOK_KEY).orEmpty()
        fixedTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        if (fixedBookKey.isNotBlank()) {
            currentFilter = GalleryFilter.BOOK(fixedBookKey)
        }
        binding.titleBar.title = fixedTitle.ifBlank { getString(R.string.ai_image_gallery) }
        binding.etSearch.background = UiCorner.panelRounded(
            this,
            themeCardColorOrDefault(),
            UiCorner.actionRadius(this)
        )
        binding.etSearch.doAfterTextChanged { reload() }
        binding.recyclerView.layoutManager = GridLayoutManager(this, galleryColumns(resources.displayMetrics.widthPixels))
        binding.recyclerView.addOnLayoutChangeListener { view, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) {
                (binding.recyclerView.layoutManager as? GridLayoutManager)?.let { manager ->
                    val columns = galleryColumns(view.width)
                    if (manager.spanCount != columns) manager.spanCount = columns
                }
            }
        }
        binding.recyclerView.adapter = adapter
        (binding.recyclerView.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        binding.recyclerView.setPadding(10.dpToPx(), 0, 10.dpToPx(), 16.dpToPx())
        val actionBackground = UiCorner.actionSelector(
            themeCardColorOrDefault(),
            themeMutedColorOrDefault(),
            UiCorner.actionRadius(this)
        )
        listOf(
            binding.btnBatchSelectAll,
            binding.btnBatchGroup,
            binding.btnBatchDelete,
            binding.btnBatchCancel
        ).forEach {
            it.background = actionBackground
        }
        binding.btnBatchSelectAll.setOnClickListener { selectAllVisibleImages() }
        binding.btnBatchGroup.setOnClickListener { showBatchGroupDialog() }
        binding.btnBatchDelete.setOnClickListener { confirmBatchDelete() }
        binding.btnBatchCancel.setOnClickListener { clearSelection() }
        reload()
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun galleryColumns(widthPx: Int): Int =
        (widthPx / (156.dpToPx() * resources.configuration.fontScale.coerceAtLeast(1f))).toInt().coerceIn(1, 5)

    private fun reload() {
        val generation = reloadGeneration.begin()
        val query = binding.etSearch.text?.toString().orEmpty().trim()
        val filter = currentFilter
        binding.batchBar.isVisible = false
        lifecycleScope.launch {
            val data = withContext(Dispatchers.IO) {
                AiImageGalleryManager.cleanupExpiredTemporary()
                val groups = AiImageGalleryManager.listGroups()
                val images = when {
                    query.isNotBlank() -> AiImageGalleryManager.listImages(GalleryFilter.SEARCH(query))
                        .let { list -> if (fixedBookKey.isBlank()) list else list.filter { it.bookKey == fixedBookKey } }
                    else -> AiImageGalleryManager.listImages(filter)
                }
                groups to images
            }
            if (!reloadGeneration.accepts(generation)) return@launch
            displayedGeneration = generation
            selectedIds.retainAll(data.second.map { it.id }.toSet())
            renderFilters(data.first)
            adapter.setItems(data.second)
            binding.recyclerView.isVisible = data.second.isNotEmpty()
            binding.tvEmpty.isVisible = data.second.isEmpty()
            updateBatchBar()
        }
    }

    private fun renderFilters(groups: List<AiImageGroup>) {
        binding.filterContainer.removeAllViews()
        addFilterChip(getString(R.string.ai_image_gallery_all), currentFilter == GalleryFilter.ALL) {
            currentFilter = GalleryFilter.ALL
            reload()
        }
        addFilterChip(getString(R.string.ai_image_gallery_temporary), currentFilter == GalleryFilter.TEMPORARY) {
            currentFilter = GalleryFilter.TEMPORARY
            reload()
        }
        addFilterChip(getString(R.string.favorites), currentFilter == GalleryFilter.FAVORITE) {
            currentFilter = GalleryFilter.FAVORITE
            reload()
        }
        if (fixedBookKey.isNotBlank()) {
            addFilterChip("本书", currentFilter == GalleryFilter.BOOK(fixedBookKey)) {
                currentFilter = GalleryFilter.BOOK(fixedBookKey)
                reload()
            }
        }
        addFilterChip("角色图", currentFilter == GalleryFilter.SOURCE_TYPE(AiImageGalleryManager.SOURCE_TYPE_CHARACTER_AVATAR)) {
            currentFilter = GalleryFilter.SOURCE_TYPE(AiImageGalleryManager.SOURCE_TYPE_CHARACTER_AVATAR)
            reload()
        }
        groups.forEach { group ->
            addFilterChip(group.name, currentFilter == GalleryFilter.GROUP(group.id)) {
                currentFilter = GalleryFilter.GROUP(group.id)
                reload()
            }
        }
    }

    private fun addFilterChip(text: String, selected: Boolean, onClick: () -> Unit) {
        val chip = ComposeView(this).apply {
            setContent {
                LegadoComposeTheme {
                    val palette = rememberAppManagementPalette()
                    LegadoMiuixActionButton(
                        text = text, palette = palette.miuix, primary = selected, onClick = onClick,
                        minHeight = 48.dp, minWidth = 64.dp, modifier = Modifier.padding(end = 8.dp)
                    )
                }
            }
        }
        binding.filterContainer.addView(chip, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun toggleSelection(image: AiGeneratedImage) {
        if (!selectedIds.add(image.id)) {
            selectedIds.remove(image.id)
        }
        adapter.notifyDataSetChanged()
        updateBatchBar()
    }

    private fun clearSelection() {
        selectedIds.clear()
        adapter.notifyDataSetChanged()
        updateBatchBar()
    }

    private fun selectAllVisibleImages() {
        if (!reloadGeneration.accepts(displayedGeneration)) return
        val ids = adapter.getItems().map { it.id }
        if (ids.isEmpty()) return
        selectedIds.addAll(ids)
        adapter.notifyDataSetChanged()
        updateBatchBar()
    }

    private fun updateBatchBar() {
        binding.batchBar.isVisible = selectedIds.isNotEmpty() && reloadGeneration.accepts(displayedGeneration)
        binding.tvBatchCount.text = "已选择 ${selectedIds.size} 张"
    }

    private fun showBatchGroupDialog() {
        if (!reloadGeneration.accepts(displayedGeneration)) return
        val ids = selectedIds.toList()
        if (ids.isEmpty()) return
        lifecycleScope.launch {
            val groups = withContext(Dispatchers.IO) { AiImageGalleryManager.listGroups() }
            val labels: List<CharSequence> = groups.map { it.name } + getString(R.string.ai_image_new_group)
            selector(getString(R.string.ai_image_favorite_to), labels) { _, index ->
                val group = groups.getOrNull(index)
                if (group != null) {
                    moveSelectedToGroup(ids, group.id)
                } else {
                    showCreateGroupDialog(ids)
                }
            }
        }
    }

    private fun showCreateGroupDialog(ids: List<String>) {
        val dialogBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
            editView.hint = getString(R.string.ai_image_new_group)
        }
        alert(getString(R.string.ai_image_new_group)) {
            customView { dialogBinding.root }
            okButton {
                val name = dialogBinding.editView.text?.toString()?.trim().orEmpty()
                if (name.isNotBlank()) {
                    val groupId = AiImageGalleryManager.createGroup(name).id
                    moveSelectedToGroup(ids, groupId)
                }
            }
            cancelButton()
        }
    }

    private fun moveSelectedToGroup(ids: List<String>, groupId: String?) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                AiImageGalleryManager.moveImagesToGroup(ids, groupId)
            }
            toastOnUi("已移动分组")
            clearSelection()
            reload()
        }
    }

    private fun confirmBatchDelete() {
        if (!reloadGeneration.accepts(displayedGeneration)) return
        val ids = selectedIds.toList()
        if (ids.isEmpty()) return
        alert(title = getString(R.string.delete), message = "删除选中的 ${ids.size} 张图片？") {
            okButton {
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        AiImageGalleryManager.deleteImages(ids)
                    }
                    clearSelection()
                    reload()
                }
            }
            cancelButton()
        }
    }

    private inner class Adapter :
        RecyclerAdapter<AiGeneratedImage, ItemAiGeneratedImageBinding>(this@AiImageGalleryActivity) {

        override fun getViewBinding(parent: ViewGroup): ItemAiGeneratedImageBinding {
            return ItemAiGeneratedImageBinding.inflate(inflater, parent, false).apply {
                root.radius = UiCorner.scaledDp(14f)
                root.cardElevation = 0f
            }
        }

        override fun convert(
            holder: ItemViewHolder,
            binding: ItemAiGeneratedImageBinding,
            item: AiGeneratedImage,
            payloads: MutableList<Any>
        ) = binding.run {
            val selected = item.id in selectedIds
            root.tag = item.id
            root.setCardBackgroundColor(
                if (selected) root.context.themeMutedColorOrDefault() else root.context.themeCardColorOrDefault()
            )
            ImageLoader.load(this@AiImageGalleryActivity, item.localPath)
                .error(R.drawable.image_loading_error)
                .into(ivImage)
            tvName.text = item.name
            tvPrompt.text = buildImageSubtitle(item)
            tvState.text = if (item.favorite) getString(R.string.in_favorites) else getString(R.string.ai_image_gallery_temporary)
            tvSelected.isVisible = selected
            tvSelected.setTextColor(accentColor)
            tvSelected.background = UiCorner.actionSelector(
                this@AiImageGalleryActivity.themeCardColorOrDefault(),
                this@AiImageGalleryActivity.themeMutedColorOrDefault(),
                UiCorner.actionRadius(this@AiImageGalleryActivity)
            )
            tvName.applyUiSectionTitleStyle(this@AiImageGalleryActivity)
            tvPrompt.applyUiLabelStyle(this@AiImageGalleryActivity)
            tvState.applyUiLabelStyle(this@AiImageGalleryActivity)
            tvPrompt.setTextColor(secondaryTextColor)
            tvState.setTextColor(if (item.favorite) accentColor else primaryTextColor)
            tvState.background = UiCorner.actionSelector(
                this@AiImageGalleryActivity.themeCardColorOrDefault(),
                this@AiImageGalleryActivity.themeMutedColorOrDefault(),
                UiCorner.actionRadius(this@AiImageGalleryActivity)
            )
        }

        override fun registerListener(holder: ItemViewHolder, binding: ItemAiGeneratedImageBinding) {
            holder.itemView.setOnClickListener {
                getItem(holder.bindingAdapterPosition - getHeaderCount())?.takeIf { reloadGeneration.accepts(displayedGeneration) && binding.root.tag == it.id }?.let { image ->
                    if (selectedIds.isNotEmpty()) {
                        toggleSelection(image)
                    } else {
                        val dialog = AiImagePreviewDialog(image.id).apply {
                            setOnDismissListener { reload() }
                        }
                        showDialogFragment(dialog)
                    }
                }
            }
            holder.itemView.setOnLongClickListener {
                getItem(holder.bindingAdapterPosition - getHeaderCount())?.takeIf { reloadGeneration.accepts(displayedGeneration) && binding.root.tag == it.id }?.let { image ->
                    toggleSelection(image)
                }
                true
            }
        }
    }

    private fun buildImageSubtitle(item: AiGeneratedImage): String {
        return buildList {
            if (item.bookName.isNotBlank()) {
                add(item.bookName)
            }
            if (item.chapterTitle.isNotBlank()) {
                add(item.chapterTitle)
            }
            if (item.characterName.isNotBlank()) {
                add(item.characterName)
            }
            add(item.prompt.replace(Regex("\\s+"), " ").take(72))
        }.joinToString(" · ")
    }

    companion object {
        const val EXTRA_BOOK_KEY = "bookKey"
        const val EXTRA_TITLE = "title"
    }
}
