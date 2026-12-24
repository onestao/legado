package io.legado.app.ui.book.searchContent

import android.content.Context
import android.view.ViewGroup
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.R
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.databinding.ItemSearchListBinding
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.utils.hexString


class SearchContentAdapter(private val resultContext: Context, val callback: Callback) :
    RecyclerAdapter<SearchResult, ItemSearchListBinding>(resultContext) {

    val textColor get() = resultContext.primaryTextColor.hexString.substring(2)
    val accentColor get() = resultContext.accentColor.hexString.substring(2)

    override fun getViewBinding(parent: ViewGroup): ItemSearchListBinding {
        return ItemSearchListBinding.inflate(inflater, parent, false)
    }

    override fun convert(
        holder: ItemViewHolder,
        binding: ItemSearchListBinding,
        item: SearchResult,
        payloads: MutableList<Any>
    ) {
        binding.run {
            val isDur = item.query.isNotBlank() && callback.durChapterIndex() == item.chapterIndex
            tvSearchResultMeta.visibility = if (item.query.isNotBlank()) View.VISIBLE else View.GONE
            tvSearchResultMeta.text = if (isDur) resultContext.getString(R.string.p4_current_chapter_match, item.resultCountWithinChapter + 1)
                else resultContext.getString(R.string.p4_chapter_match, item.resultCountWithinChapter + 1)
            tvSearchResultMeta.setTextColor(if (isDur) resultContext.accentColor else resultContext.secondaryTextColor)
            if (payloads.isEmpty()) {
                tvSearchResult.text = item.getHtmlCompat(textColor, accentColor)
            }
            tvSearchResult.paint.isFakeBoldText = isDur
            holder.itemView.isClickable = item.query.isNotBlank()
            holder.itemView.isFocusable = item.query.isNotBlank()
        }
    }

    override fun registerListener(holder: ItemViewHolder, binding: ItemSearchListBinding) {
        holder.itemView.setOnClickListener {
            val position = holder.bindingAdapterPosition
            if (position == RecyclerView.NO_POSITION) return@setOnClickListener
            getItem(position)?.let {
                if (it.query.isNotBlank()) callback.openSearchResult(it, position)
            }
        }
    }

    interface Callback {
        fun openSearchResult(searchResult: SearchResult, index: Int)
        fun durChapterIndex(): Int
    }
}
