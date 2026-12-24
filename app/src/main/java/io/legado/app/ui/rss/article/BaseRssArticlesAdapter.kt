package io.legado.app.ui.rss.article

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.R
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.lib.theme.UiCorner
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.secondaryTextColor
import io.legado.app.lib.theme.themeCardColorOrDefault
import io.legado.app.utils.ColorUtils
import androidx.viewbinding.ViewBinding
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.data.entities.RssArticle


/** Partial visual payload shared by classic RSS lists and all article styles. */
internal object RssThemeChromePayload

abstract class BaseRssArticlesAdapter<VB : ViewBinding>(context: Context, val callBack: CallBack) :
    RecyclerAdapter<RssArticle, VB>(context) {
    internal fun refreshThemeChrome() {
        if (getActualItemCount() > 0) notifyItemRangeChanged(getHeaderCount(), getActualItemCount(), RssThemeChromePayload)
    }

    protected fun currentArticle(holder:ItemViewHolder):RssArticle? {
        val pos=holder.bindingAdapterPosition
        return if(pos==RecyclerView.NO_POSITION)null else getItemByLayoutPosition(pos)
    }
    protected fun isBoundArticle(holder:ItemViewHolder,item:RssArticle):Boolean {
        val current=currentArticle(holder) ?: return false
        return rssSameArticle(current.origin,current.link,current.sort,current.image,item.origin,item.link,item.sort,item.image)
    }
    protected fun bindRssArticleVisual(root:View,title:TextView,date:TextView,image:ImageView,item:RssArticle,card:Boolean) {
        val surface=ColorUtils.stripAlpha(context.themeCardColorOrDefault())
        val radius=UiCorner.panelRadius(context)
        if(card)root.background=UiCorner.opaqueRounded(surface,radius)
        root.foreground=RippleDrawable(
            ColorStateList.valueOf(ColorUtils.adjustAlpha(context.accentColor,.17f)),null,
            UiCorner.opaqueRounded(Color.WHITE,radius))
        root.minimumHeight=48.let { (it*context.resources.displayMetrics.density).toInt() }
        title.setTextColor(ColorUtils.readableForeground(if(item.read)context.secondaryTextColor else context.primaryTextColor,surface))
        title.setTypeface(title.typeface,if(item.read)android.graphics.Typeface.NORMAL else android.graphics.Typeface.BOLD)
        date.setTextColor(ColorUtils.readableForeground(context.secondaryTextColor,surface))
        image.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        ViewCompat.setStateDescription(root,context.getString(if(item.read)R.string.p8c_rss_read else R.string.p8c_rss_unread))
    }
    interface CallBack {
        val isGridLayout: Boolean
        fun readRss(rssArticle: RssArticle)
    }
}
internal fun rssSameArticle(origin:String,link:String,sort:String,image:String?,expectedOrigin:String,expectedLink:String,expectedSort:String,expectedImage:String?):Boolean =
    origin==expectedOrigin&&link==expectedLink&&sort==expectedSort&&image==expectedImage
