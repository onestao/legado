package io.legado.app.ui.book.import.local

import android.annotation.SuppressLint
import android.content.Context
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.ui.book.import.ImportFileRowState
import io.legado.app.ui.book.import.ImportPageUiPolicy
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.accentColor
import io.legado.app.R
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.constant.AppConst
import io.legado.app.databinding.ItemImportBookBinding
import io.legado.app.utils.ConvertUtils
import io.legado.app.utils.FileDoc
import io.legado.app.utils.gone
import io.legado.app.utils.invisible
import io.legado.app.utils.visible


class ImportBookAdapter(context: Context, val callBack: CallBack) :
    RecyclerAdapter<ImportBook, ItemImportBookBinding>(context) {
    val selected = hashSetOf<ImportBook>()
    var checkableCount = 0

    override fun getViewBinding(parent: ViewGroup): ItemImportBookBinding {
        return ItemImportBookBinding.inflate(inflater, parent, false)
    }

    override fun onCurrentListChanged() {
        upCheckableCount()
    }

    override fun convert(
        holder: ItemViewHolder,
        binding: ItemImportBookBinding,
        item: ImportBook,
        payloads: MutableList<Any>
    ) {
        binding.run {
            if (payloads.isEmpty()) {
                if (item.isDir) {
                    ivIcon.setImageResource(R.drawable.ic_folder)
                    ivIcon.visible()
                    cbSelect.invisible()
                    llBrief.gone()
                    cbSelect.isChecked = false
                } else {
                    if (item.isOnBookShelf) {
                        ivIcon.setImageResource(R.drawable.ic_book_has)
                        ivIcon.visible()
                        cbSelect.invisible()
                    } else {
                        ivIcon.invisible()
                        cbSelect.visible()
                    }
                    llBrief.visible()
                    tvTag.text = item.name.substringAfterLast(".")
                    tvSize.text = ConvertUtils.formatFileSize(item.size)
                    tvDate.text = AppConst.dateFormat.format(item.lastModified)
                    cbSelect.isChecked = selected.contains(item)
                }
                tvName.text = item.name
            } else {
                cbSelect.isChecked = selected.contains(item)
            }
            val rowState = ImportPageUiPolicy.rowState(item.isDir, item.isOnBookShelf, selected.contains(item))
            val stateText = context.getString(when (rowState) {
                ImportFileRowState.DIRECTORY -> R.string.p4_import_folder
                ImportFileRowState.IMPORTED -> R.string.p4_import_existing
                ImportFileRowState.SELECTED -> R.string.p4_import_selected
                ImportFileRowState.AVAILABLE -> R.string.p4_import_available
            })
            tvImportState.text = stateText
            tvName.setTextColor(context.primaryTextColor)
            tvImportState.setTextColor(if (rowState == ImportFileRowState.SELECTED) context.accentColor else context.secondaryTextColor)
            tvSize.setTextColor(context.secondaryTextColor)
            tvDate.setTextColor(context.secondaryTextColor)
            root.isSelected = rowState == ImportFileRowState.SELECTED
            ViewCompat.setScreenReaderFocusable(root, true)
            ViewCompat.setStateDescription(root, stateText)
        }
    }

    override fun registerListener(holder: ItemViewHolder, binding: ItemImportBookBinding) {
        holder.itemView.setOnClickListener {
            val position = holder.bindingAdapterPosition
            if (position == RecyclerView.NO_POSITION) return@setOnClickListener
            getItem(position)?.let {
                if (it.isDir) {
                    callBack.nextDoc(it.file)
                } else if (!it.isOnBookShelf) {
                    if (!selected.contains(it)) {
                        selected.add(it)
                    } else {
                        selected.remove(it)
                    }
                    notifyItemChanged(position, true)
                    callBack.upCountView()
                } else {
                    /* 点击开始阅读 */
                    callBack.startRead(it.file)
                }
            }
        }
    }

    private fun upCheckableCount() {
        checkableCount = 0
        getItems().forEach {
            if (!it.isDir && !it.isOnBookShelf) {
                checkableCount++
            }
        }
        callBack.upCountView()
    }

    @SuppressLint("NotifyDataSetChanged")
    fun selectAll(selectAll: Boolean) {
        if (selectAll) {
            getItems().forEach {
                if (!it.isDir && !it.isOnBookShelf) {
                    selected.add(it)
                }
            }
        } else {
            selected.clear()
        }
        notifyDataSetChanged()
        callBack.upCountView()
    }

    fun revertSelection() {
        getItems().forEach {
            if (!it.isDir && !it.isOnBookShelf) {
                if (selected.contains(it)) {
                    selected.remove(it)
                } else {
                    selected.add(it)
                }
            }
        }
        notifyItemRangeChanged(0, itemCount, true)
        callBack.upCountView()
    }

    fun removeSelection() {
        for (i in getItems().lastIndex downTo 0) {
            if (getItem(i) in selected) {
                removeItem(i)
            }
        }
    }

    interface CallBack {
        fun nextDoc(fileDoc: FileDoc)
        fun upCountView()
        fun startRead(fileDoc: FileDoc)
    }

}