package io.legado.app.ui.main.rss

import android.content.Context
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import com.bumptech.glide.request.RequestOptions
import io.legado.app.R
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.data.entities.RssSource
import io.legado.app.databinding.ItemRssBinding
import io.legado.app.help.glide.ImageLoader
import io.legado.app.help.glide.OkHttpModelLoader
import io.legado.app.lib.theme.applyUiBodyTypefaceDeep
import io.legado.app.lib.theme.uiTypeface
import io.legado.app.ui.widget.ModernActionPopup
import io.legado.app.ui.rss.article.RssThemeChromePayload
import splitties.views.onLongClick

class RssAdapter(
    context: Context,
    private val fragment: Fragment,
    private val callBack: CallBack,
    private val lifecycle: Lifecycle
) : RecyclerAdapter<RssSource, ItemRssBinding>(context) {

    private var modernMenuPopup: ModernActionPopup.Handle? = null

    override fun getViewBinding(parent: ViewGroup): ItemRssBinding {
        return ItemRssBinding.inflate(inflater, parent, false).apply {
            root.applyUiBodyTypefaceDeep(context.uiTypeface())
        }
    }

    override fun convert(
        holder: ItemViewHolder,
        binding: ItemRssBinding,
        item: RssSource,
        payloads: MutableList<Any>
    ) {
        binding.apply {
            tvName.setTextColor(context.primaryTextColor)
            tvGroup.setTextColor(context.secondaryTextColor)
            ivMore.setColorFilter(context.secondaryTextColor)
            // Theme-only payload does not restart the icon request.
            if (payloads.isNotEmpty() && payloads.all { it === RssThemeChromePayload }) return
            tvName.text = item.sourceName
            tvGroup.text = item.sourceGroup.orEmpty()
            tvGroup.visibility = if (item.sourceGroup.isNullOrBlank()) View.GONE else View.VISIBLE
            val options = RequestOptions()
                .set(OkHttpModelLoader.sourceOriginOption, item.sourceUrl)
            ImageLoader.load(fragment, lifecycle, item.sourceIcon)
                .apply(options)
                .centerCrop()
                .placeholder(R.drawable.image_rss)
                .error(R.drawable.image_rss)
                .into(ivIcon)
        }
    }

    internal fun refreshThemeChrome() {
        if (getActualItemCount() > 0) notifyItemRangeChanged(getHeaderCount(), getActualItemCount(), RssThemeChromePayload)
    }

    override fun registerListener(holder: ItemViewHolder, binding: ItemRssBinding) {
        binding.apply {
            fun currentSource(): RssSource? {
                val position = holder.bindingAdapterPosition
                return if (position == RecyclerView.NO_POSITION) null else getItemByLayoutPosition(position)
            }
            root.setOnClickListener { currentSource()?.let(callBack::openRss) }
            // A visible management target supplements the existing long-press entrance.
            ivMore.setOnClickListener { currentSource()?.let { showMenu(ivMore, it) } }
            root.onLongClick { currentSource()?.let { showMenu(ivMore, it) } }
        }
    }

    private fun showMenu(view: View, rssSource: RssSource) {
        modernMenuPopup = ModernActionPopup.showFromMenu(
            view,
            R.menu.rss_main_item,
            modernMenuPopup,
            prepare = {
                findItem(R.id.menu_login).isVisible = !rssSource.loginUrl.isNullOrBlank()
            }
        ) {
            when (it.itemId) {
                R.id.menu_edit -> callBack.edit(rssSource)
                R.id.menu_top -> callBack.toTop(rssSource)
                R.id.menu_login -> callBack.login(rssSource)
                R.id.menu_del -> callBack.del(rssSource)
                R.id.menu_disable -> callBack.disable(rssSource)
            }
            true
        }
    }

    interface CallBack {
        fun openRss(rssSource: RssSource)
        fun edit(rssSource: RssSource)
        fun toTop(rssSource: RssSource)
        fun login(rssSource: RssSource)
        fun del(rssSource: RssSource)
        fun disable(rssSource: RssSource)
    }
}
