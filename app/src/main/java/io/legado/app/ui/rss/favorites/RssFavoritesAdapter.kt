package io.legado.app.ui.rss.favorites

import android.content.Context
import android.graphics.drawable.Drawable
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.accentColor
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.RequestOptions
import com.bumptech.glide.request.target.Target
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.data.entities.RssStar
import io.legado.app.databinding.ItemRssArticleBinding
import io.legado.app.help.glide.ImageLoader
import io.legado.app.help.glide.OkHttpModelLoader
import io.legado.app.utils.gone
import io.legado.app.utils.visible


class RssFavoritesAdapter(context: Context, val callBack: CallBack) :
    RecyclerAdapter<RssStar, ItemRssArticleBinding>(context) {

    private val imageOwners=java.util.WeakHashMap<ItemViewHolder,Any>()
    private val boundRows=java.util.WeakHashMap<ItemViewHolder,RssStar>()

    /** Used only to save a composite-key native scroll anchor. A position
     * can change before RecyclerView has drawn the newly inserted row. */
    internal fun boundRow(holder:RecyclerView.ViewHolder):RssStar?=
        (holder as? ItemViewHolder)?.let{boundRows[it]?.copy()}

    override fun getViewBinding(parent: ViewGroup): ItemRssArticleBinding {
        return ItemRssArticleBinding.inflate(inflater, parent, false)
    }

    override fun convert(
        holder: ItemViewHolder,
        binding: ItemRssArticleBinding,
        item: RssStar,
        payloads: MutableList<Any>
    ) {
        boundRows[holder]=item.copy()
        binding.run {
            tvTitle.text = item.title
            tvTitle.setTextColor(context.primaryTextColor)
            tvPubDate.text = item.pubDate
            tvPubDate.setTextColor(context.secondaryTextColor)
            ivFavoriteRemove.visible()
            ivFavoriteRemove.setColorFilter(context.accentColor)
            // Cancel the old Glide target even when the new row has no image.
            // A late callback from an earlier bind of the SAME composite key
            // must also not replace the current image.
            val ownership=Any()
            if(imageOwners.remove(holder)!=null)Glide.with(context).clear(imageView)
            imageView.setImageDrawable(null)
            imageView.gone()
            fun current():Boolean{
                val row=getItem(holder.bindingAdapterPosition)
                return imageOwners[holder]===ownership && row!=null &&
                    row.origin==item.origin&&row.link==item.link&&row.image==item.image
            }
            if (item.image.isNullOrBlank()) {
                imageView.gone()
            } else {
                imageOwners[holder]=ownership
                val options =
                    RequestOptions().set(OkHttpModelLoader.sourceOriginOption, item.origin)
                ImageLoader.load(context, item.image)
                    .apply(options)
                    .addListener(object : RequestListener<Drawable> {
                        override fun onLoadFailed(
                            e: GlideException?,
                            model: Any?,
                            target: Target<Drawable>,
                            isFirstResource: Boolean
                        ): Boolean {
                            if(!current())return true
                            imageView.gone()
                            return false
                        }

                        override fun onResourceReady(
                            resource: Drawable,
                            model: Any,
                            target: Target<Drawable>?,
                            dataSource: DataSource,
                            isFirstResource: Boolean
                        ): Boolean {
                            if(!current())return true
                            imageView.visible()
                            return false
                        }

                    })
                    .into(imageView)
            }
        }
    }

    override fun onViewRecycled(holder:ItemViewHolder){
        boundRows.remove(holder)
        val hadOwner=imageOwners.remove(holder)!=null
        (holder.binding as? ItemRssArticleBinding)?.imageView?.let{image->
            if(hadOwner)runCatching{Glide.with(context).clear(image)}
            image.setImageDrawable(null)
            image.gone()
        }
        super.onViewRecycled(holder)
    }

    override fun registerListener(holder: ItemViewHolder, binding: ItemRssArticleBinding) {
        fun current():RssStar? {
            val bound=boundRows[holder]?:return null
            // Do not use a replacement row at the same transient position
            // before the holder is actually rebound and drawn.
            val current=holder.bindingAdapterPosition.takeIf{it!=RecyclerView.NO_POSITION}?.let(::getItem)
            return current?.takeIf{it==bound}?.copy()
        }
        holder.itemView.setOnClickListener { current()?.let(callBack::readRss) }
        holder.itemView.setOnLongClickListener { current()?.let(callBack::delStar); true }
        binding.ivFavoriteRemove.setOnClickListener { current()?.let(callBack::delStar) }
    }

    interface CallBack {
        fun readRss(rssStar: RssStar)

        fun delStar(rssStar: RssStar)
    }
}