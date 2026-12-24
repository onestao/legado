package io.legado.app.ui.rss.article

import android.annotation.SuppressLint
import com.bumptech.glide.Glide
import android.content.Context
import android.graphics.drawable.Drawable
import android.view.ViewGroup
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.RequestOptions
import com.bumptech.glide.request.target.Target
import io.legado.app.R
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.data.entities.RssArticle
import io.legado.app.databinding.ItemRssArticle4Binding
import io.legado.app.help.glide.ImageLoader
import io.legado.app.help.glide.OkHttpModelLoader
import io.legado.app.utils.gone
import io.legado.app.utils.visible


class RssArticlesAdapter4(context: Context, callBack: CallBack) :
    BaseRssArticlesAdapter<ItemRssArticle4Binding>(context, callBack) {

    override fun getViewBinding(parent: ViewGroup): ItemRssArticle4Binding {
        return ItemRssArticle4Binding.inflate(inflater, parent, false)
    }

    @SuppressLint("CheckResult")
    override fun convert(
        holder: ItemViewHolder,
        binding: ItemRssArticle4Binding,
        item: RssArticle,
        payloads: MutableList<Any>
    ) {
        bindRssArticleVisual(binding.root,binding.tvTitle,binding.tvPubDate,binding.imageView,item,card=true)
        if (payloads.isNotEmpty()) {
            payloads.forEach { payload ->
                when (payload) {
                    "read" -> Unit
                    "title" -> {
                        binding.tvTitle.text = item.title
                    }
                }
            }
            return
        }
        binding.run {
            tvTitle.text = item.title

            tvPubDate.text = item.pubDate
            if (item.image.isNullOrBlank() && !callBack.isGridLayout) {
                Glide.with(imageView).clear(imageView)
                imageView.gone()
            } else {
                imageView.visible()
                val options =
                    RequestOptions().set(OkHttpModelLoader.sourceOriginOption, item.origin)
                ImageLoader.load(context, item.image).apply(options).apply {
                    if (callBack.isGridLayout) {
                        placeholder(R.drawable.transparent_placeholder)
                    } else {
                        addListener(object : RequestListener<Drawable> {
                            override fun onLoadFailed(
                                e: GlideException?,
                                model: Any?,
                                target: Target<Drawable>,
                                isFirstResource: Boolean
                            ): Boolean {
                                if(isBoundArticle(holder,item)) imageView.gone()
                                return false
                            }

                            override fun onResourceReady(
                                resource: Drawable,
                                model: Any,
                                target: Target<Drawable>?,
                                dataSource: DataSource,
                                isFirstResource: Boolean
                            ): Boolean {
                                if(isBoundArticle(holder,item)) imageView.visible()
                                return false
                            }

                        })
                    }
                }.into(imageView)
            }
        }
    }

    override fun registerListener(holder: ItemViewHolder, binding: ItemRssArticle4Binding) {
        holder.itemView.setOnClickListener {
            currentArticle(holder)?.let(callBack::readRss)
        }
    }

}
