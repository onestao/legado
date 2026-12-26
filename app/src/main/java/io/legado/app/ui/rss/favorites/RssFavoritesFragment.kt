package io.legado.app.ui.rss.favorites

import android.os.Bundle
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.isVisible
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.room.withTransaction
import io.legado.app.R
import io.legado.app.base.VMBaseFragment
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.RssStar
import io.legado.app.databinding.FragmentRssFavoritesBinding
import io.legado.app.lib.theme.primaryColor
import io.legado.app.ui.rss.read.ReadRss
import io.legado.app.ui.widget.compose.setLegadoContent
import io.legado.app.ui.widget.compose.showComposeConfirmDialog
import io.legado.app.ui.widget.recycler.VerticalDivider
import io.legado.app.utils.applyNavigationBarPadding
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class RssFavoriteAnchor(val origin:String,val link:String,val offset:Int)

/** The favorite-specific Compose state wrapper keeps actual article rows,
 * Recycler gestures and ReadRss/history/media dispatch intact. */
class RssFavoritesFragment() : VMBaseFragment<RssFavoritesViewModel>(R.layout.fragment_rss_favorites),
    RssFavoritesAdapter.CallBack {

    internal constructor(group:String,anchor:RssFavoriteAnchor?=null):this(){
        arguments=Bundle().apply{
            putString("group",group)
            anchor?.let{
                putString("anchor-origin",it.origin)
                putString("anchor-link",it.link)
                putInt("anchor-offset",it.offset)
            }
        }
    }

    private val binding by viewBinding(FragmentRssFavoritesBinding::bind)
    override val viewModel by viewModels<RssFavoritesViewModel>()
    private var adapter:RssFavoritesAdapter?=null
    private var articlesJob:Job?=null
    private var loadState by mutableStateOf(RssFavoriteLoad.Loading)
    private var rows=emptyList<RssStar>()
    private var pendingAnchor:RssFavoriteAnchor?=null
    private var busy=false
    private val group get()=arguments?.getString("group")?:"默认分组"

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        val current=RssFavoritesAdapter(requireContext(),this).also{adapter=it}
        // Native fragment state continues to restore normal within-pager
        // scroll position. Only a newly created selected page can consume
        // the Activity's explicit group/composite-key recreation anchor.
        pendingAnchor=if(savedInstanceState==null)arguments?.let{args->
            val origin=args.getString("anchor-origin")
            val link=args.getString("anchor-link")
            if(origin!=null&&link!=null)RssFavoriteAnchor(origin,link,args.getInt("anchor-offset"))else null
        }else null
        binding.recyclerView.apply{
            setEdgeEffectColor(primaryColor)
            layoutManager=LinearLayoutManager(requireContext())
            addItemDecoration(VerticalDivider(requireContext()))
            adapter=current
            applyNavigationBarPadding()
        }
        binding.rssFavoriteRowsState.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.rssFavoriteRowsState.setLegadoContent {
            RssFavoriteState(loadState,::loadArticles,"rss-favorite-rows-state")
        }
        loadArticles()
    }

    private fun showState(state:RssFavoriteLoad){
        loadState=state
        binding.recyclerView.isVisible=state==RssFavoriteLoad.Ready
        binding.rssFavoriteRowsState.isVisible=state!=RssFavoriteLoad.Ready
    }

    private fun loadArticles(){
        articlesJob?.cancel()
        rows=emptyList()
        adapter?.setItems(rows)
        showState(RssFavoriteLoad.Loading)
        articlesJob=viewLifecycleOwner.lifecycleScope.launch{
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED){
                try{
                    appDb.rssStarDao.flowByGroup(group).flowOn(IO)
                        .collectFavoritesWithInitialResult(onValue={loaded->
                            rows=loaded.map{it.copy()}
                            adapter?.setItems(rows)
                            showState(if(rows.isEmpty())RssFavoriteLoad.Empty else RssFavoriteLoad.Ready)
                            pendingAnchor?.let{anchor->
                                pendingAnchor=null
                                val index=rows.indexOfFirst{it.origin==anchor.origin&&it.link==anchor.link}
                                if(index>=0)(binding.recyclerView.layoutManager as? LinearLayoutManager)
                                    ?.scrollToPositionWithOffset(index,anchor.offset)
                            }
                            true
                        },onFailure={error->
                            rows=emptyList()
                            adapter?.setItems(rows)
                            AppLog.put("订阅文章界面获取数据失败",error)
                            showState(RssFavoriteLoad.Failed)
                        })
                }catch(error:CancellationException){throw error}
                catch(error:Exception){
                    rows=emptyList()
                    adapter?.setItems(rows)
                    AppLog.put("订阅文章界面获取数据失败",error)
                    showState(RssFavoriteLoad.Failed)
                }
            }
        }
    }

    internal fun captureAnchor():RssFavoriteAnchor?{
        val list=view?.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.recycler_view)?:return null
        val layout=list.layoutManager as? LinearLayoutManager?:return null
        val index=layout.findFirstVisibleItemPosition()
        val child=layout.findViewByPosition(index)?:return null
        val row=adapter?.boundRow(list.getChildViewHolder(child))?:return null
        if(rows.none{it.origin==row.origin&&it.link==row.link}||row.origin.length>8192||row.link.length>8192)return null
        return RssFavoriteAnchor(row.origin,row.link,(layout.getDecoratedTop(child)-list.paddingTop).coerceIn(-100_000,100_000))
    }

    private fun canUse(star:RssStar):Boolean =
        view!=null&&loadState==RssFavoriteLoad.Ready&&star.group==group&&
            viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)&&rows.any{it==star}

    override fun readRss(rssStar:RssStar) {
        if(busy||!canUse(rssStar))return
        val expected=rssStar.copy()
        busy=true
        viewLifecycleOwner.lifecycleScope.launch{
            try{
                val actual=withContext(IO){appDb.rssStarDao.get(expected.origin,expected.link)}
                if(actual==null||actual!=expected||!canUse(expected)){
                    if(view!=null)toastOnUi(R.string.rss_favorites_changed)
                }else{
                    // Original history insert + HTML/image/media dispatch;
                    // never bypass origin and link or reconstruct an article.
                    ReadRss.readRss(this@RssFavoritesFragment,actual.toRssArticle())
                }
            }catch(error:CancellationException){throw error}
            catch(error:Exception){
                AppLog.put("RSS favorite open failed",error)
                if(view!=null)toastOnUi(R.string.rss_favorites_open_failed)
            }finally{busy=false}
        }
    }

    override fun delStar(rssStar:RssStar) {
        if(busy||!canUse(rssStar)||parentFragmentManager.isStateSaved||childFragmentManager.isStateSaved)return
        val expected=rssStar.copy()
        busy=true
        try{
            showComposeConfirmDialog(
                title=getString(R.string.draw),
                message=getString(R.string.sure_del)+"\n<"+expected.title+">",
                positiveText=getString(R.string.delete),
                negativeText=getString(R.string.cancel),
                dangerPositive=true,
                onPositive={commitDelete(expected)},
                onNegative={busy=false},
                onDismissAction={busy=false})
        }catch(error:Exception){
            busy=false
            AppLog.put("RSS favorite confirmation failed",error)
            if(view!=null)toastOnUi(R.string.rss_favorites_delete_failed)
        }
    }

    private fun commitDelete(expected:RssStar) {
        if(view==null){busy=false;return}
        viewLifecycleOwner.lifecycleScope.launch{
            try{
                val removed=withContext(IO){
                    appDb.withTransaction{
                        if(appDb.rssStarDao.get(expected.origin,expected.link)!=expected)false else{
                            appDb.rssStarDao.delete(expected.origin,expected.link)
                            true
                        }
                    }
                }
                if(!removed&&view!=null)toastOnUi(R.string.rss_favorites_changed)
            }catch(error:CancellationException){throw error}
            catch(error:Exception){
                AppLog.put("RSS favorite deletion failed",error)
                if(view!=null)toastOnUi(R.string.rss_favorites_delete_failed)
            }finally{busy=false}
        }
    }

    override fun onDestroyView() {
        articlesJob?.cancel()
        rows=emptyList()
        pendingAnchor=null
        busy=false
        adapter?.setItems(rows)
        view?.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.recycler_view)?.adapter=null
        adapter=null
        super.onDestroyView()
    }
}
