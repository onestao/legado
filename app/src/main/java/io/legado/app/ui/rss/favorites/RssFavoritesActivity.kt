@file:Suppress("DEPRECATION")

package io.legado.app.ui.rss.favorites

import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentStatePagerAdapter
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.room.withTransaction
import androidx.viewpager.widget.ViewPager
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.RssStar
import io.legado.app.databinding.ActivityRssFavoritesBinding
import io.legado.app.ui.management.RemainingToolsUiPolicy
import io.legado.app.ui.widget.compose.setLegadoContent
import io.legado.app.ui.widget.compose.showComposeConfirmDialog
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Native Compose chrome, existing real pager and per-group RSS Fragments. */
class RssFavoritesActivity : BaseActivity<ActivityRssFavoritesBinding>() {
    // Quiet page exits belong to Android; existing modal owners remain unchanged.
    override val usePlatformRootBack get() = !io.legado.app.help.config.AppConfig.isEInkMode


    override val binding by viewBinding(ActivityRssFavoritesBinding::inflate)
    private var groups by mutableStateOf<List<String>>(emptyList())
    private var selectedGroup by mutableStateOf<String?>(null)
    private var loadState by mutableStateOf(RssFavoriteLoad.Loading)
    private var busy by mutableStateOf(false)
    private var position=0
    private var savedAnchor:RssFavoriteAnchor?=null
    private var replacingPager=false
    private var groupJob:Job?=null
    private val ready get()=loadState==RssFavoriteLoad.Ready

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        selectedGroup=savedInstanceState?.getString(SELECTED)
        position=savedInstanceState?.getInt(POSITION)?:0
        savedAnchor=savedInstanceState?.let{saved->
            val origin=saved.getString(ANCHOR_ORIGIN)
            val link=saved.getString(ANCHOR_LINK)
            if(origin!=null&&link!=null)RssFavoriteAnchor(origin,link,saved.getInt(ANCHOR_OFFSET))else null
        }
        // Native ViewPager state is position keyed, whereas favorites are
        // keyed by group string. Re-create only our owned restored pages and
        // restore selected group by identity after Room emits fresh groups.
        binding.viewPager.isSaveFromParentEnabled=false
        val restored=supportFragmentManager.fragments.filter{
            it is RssFavoritesFragment && it.id==R.id.view_pager
        }
        if(restored.isNotEmpty())supportFragmentManager.beginTransaction().apply{
            restored.forEach{remove(it)}
        }.commitNow()
        binding.viewPager.addOnPageChangeListener(object:ViewPager.SimpleOnPageChangeListener(){
            override fun onPageSelected(index:Int) {
                if(!replacingPager && ready){
                    groups.getOrNull(index)?.let{selectedGroup=it;position=index}
                }
            }
        })
        binding.rssFavoritesHeader.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.rssFavoritesHeader.setLegadoContent {
            RssFavoritesHeader(groups,selectedGroup,ready&&!busy,::finish,::selectGroup,
                onDeleteGroup={group->if(group==selectedGroup)confirmDelete(group)},onDeleteAll={confirmDelete(null)})
        }
        binding.rssFavoritesState.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.rssFavoritesState.setLegadoContent {
            RssFavoriteState(loadState,::loadGroups,"rss-favorites-state")
        }
        loadGroups()
    }

    override fun onSaveInstanceState(outState:Bundle) {
        outState.putString(SELECTED,selectedGroup)
        outState.putInt(POSITION,position)
        (captureSelectedAnchor()?:savedAnchor)?.let{anchor->
            outState.putString(ANCHOR_ORIGIN,anchor.origin)
            outState.putString(ANCHOR_LINK,anchor.link)
            outState.putInt(ANCHOR_OFFSET,anchor.offset)
        }
        super.onSaveInstanceState(outState)
    }

    private fun showState(value:RssFavoriteLoad) {
        loadState=value
        binding.viewPager.isVisible=value==RssFavoriteLoad.Ready
        binding.rssFavoritesState.isVisible=value!=RssFavoriteLoad.Ready
    }

    private fun loadGroups() {
        groupJob?.cancel()
        showState(RssFavoriteLoad.Loading)
        groupJob=lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    appDb.rssStarDao.flowGroups().distinctUntilChanged().flowOn(IO)
                        .collectFavoritesWithInitialResult(onValue={fresh->
                            if(supportFragmentManager.isStateSaved)false else {
                                acceptGroups(fresh)
                                true
                            }
                        },onFailure={error->
                            AppLog.put("订阅分组数据获取失败",error)
                            showState(RssFavoriteLoad.Failed)
                        })
                }catch(error:CancellationException){throw error}
                catch(error:Exception){
                    AppLog.put("订阅分组数据获取失败",error)
                    showState(RssFavoriteLoad.Failed)
                }
            }
        }
    }

    private fun captureSelectedAnchor()=supportFragmentManager.fragments.filterIsInstance<RssFavoritesFragment>()
        .firstOrNull{it.arguments?.getString("group")==selectedGroup&&it.isAdded}
        ?.captureAnchor()

    private fun acceptGroups(fresh:List<String>) {
        val newGroups=fresh.distinct()
        val desired=RemainingToolsUiPolicy.favoriteGroupPosition(newGroups,selectedGroup,position)
        if(newGroups!=groups||binding.viewPager.adapter==null){
            val anchoredGroup=selectedGroup?.takeIf{desired!=null&&newGroups[desired]==it}
            val anchor=if(anchoredGroup!=null)captureSelectedAnchor()?:savedAnchor else null
            savedAnchor=null
            replacingPager=true
            try{
                // Dispose old position-keyed pages before publishing the new
                // order. Never transfer a saved Fragment to another group.
                binding.viewPager.adapter=null
                groups=newGroups
                binding.viewPager.adapter=TabFragmentPageAdapter(newGroups,anchoredGroup,anchor)
                if(desired!=null)binding.viewPager.setCurrentItem(desired,false)
            }finally{replacingPager=false}
        }else if(desired!=null&&binding.viewPager.currentItem!=desired){
            replacingPager=true
            try{binding.viewPager.setCurrentItem(desired,false)}finally{replacingPager=false}
        }
        position=desired?:0
        selectedGroup=desired?.let(newGroups::get)
        showState(if(newGroups.isEmpty())RssFavoriteLoad.Empty else RssFavoriteLoad.Ready)
    }

    private fun selectGroup(group:String) {
        if(!ready||busy)return
        val index=groups.indexOf(group)
        if(index<0)return
        selectedGroup=group
        position=index
        binding.viewPager.setCurrentItem(index)
    }

    /** A dialog confirms the actual captured scope plus exact row versions.
     * A newly added/moved/replaced favorite must not be swept up by an old
     * group/all confirmation. No change on cancellation or stale selection. */
    private fun confirmDelete(group:String?) {
        if(!ready||busy||supportFragmentManager.isStateSaved||group!=null&&group!=selectedGroup)return
        busy=true
        lifecycleScope.launch {
            try {
                val rows=withContext(IO){scopeRows(group)}
                if(rows.isEmpty()||!ready||supportFragmentManager.isStateSaved||
                    group!=null&&group!=selectedGroup){
                    busy=false;return@launch
                }
                val label=if(group==null)getString(R.string.all)else group.ifBlank{
                    getString(R.string.rss_favorites_unnamed_group)
                }
                showComposeConfirmDialog(
                    title=getString(R.string.draw),
                    message=getString(R.string.sure_del)+"\n<"+label+">\n"+
                        getString(R.string.rss_favorites_delete_count,rows.size),
                    positiveText=getString(R.string.delete),
                    negativeText=getString(R.string.cancel),
                    dangerPositive=true,
                    onPositive={commitDelete(group,rows)},
                    onNegative={busy=false},
                    onDismissAction={busy=false})
            }catch(error:CancellationException){throw error}
            catch(error:Exception){
                busy=false
                AppLog.put("RSS favorites confirmation failed",error)
                toastOnUi(R.string.rss_favorites_delete_failed)
            }
        }
    }

    private fun scopeRows(group:String?):Set<RssStar> =
        appDb.rssStarDao.all.asSequence().filter{group==null||it.group==group}.map{it.copy()}.toSet()

    private fun commitDelete(group:String?,expected:Set<RssStar>) {
        lifecycleScope.launch {
            try{
                val current=withContext(IO){
                    appDb.withTransaction{
                        if(scopeRows(group)!=expected)false else{
                            // Exact original composite keys only; never a newly
                            // added row in the same named group.
                            expected.forEach{appDb.rssStarDao.delete(it.origin,it.link)}
                            true
                        }
                    }
                }
                if(!current)toastOnUi(R.string.rss_favorites_changed)
            }catch(error:CancellationException){throw error}
            catch(error:Exception){
                AppLog.put("RSS favorites deletion failed",error)
                toastOnUi(R.string.rss_favorites_delete_failed)
            }finally{busy=false}
        }
    }

    private inner class TabFragmentPageAdapter(private val pageGroups:List<String>,
        private val anchoredGroup:String?,private val anchor:RssFavoriteAnchor?) :
        FragmentStatePagerAdapter(supportFragmentManager,BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT) {
        override fun getItem(position:Int):Fragment=RssFavoritesFragment(pageGroups[position],
            anchor.takeIf{pageGroups[position]==anchoredGroup})
        override fun getCount():Int=pageGroups.size
        override fun getPageTitle(position:Int):CharSequence=pageGroups[position]
    }

    private companion object {
        const val SELECTED="rss-favorites:selected-group"
        const val POSITION="rss-favorites:position"
        const val ANCHOR_ORIGIN="rss-favorites:anchor-origin"
        const val ANCHOR_LINK="rss-favorites:anchor-link"
        const val ANCHOR_OFFSET="rss-favorites:anchor-offset"
    }
}
