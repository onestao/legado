package io.legado.app.ui.rss.favorites

import android.app.Application
import android.content.Intent
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager.widget.ViewPager
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.RssStar
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.ui.rss.read.ReadRssActivity
import io.legado.app.ui.video.VideoPlayerActivity
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx
import java.io.File
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Real Activity / FragmentStatePagerAdapter / native Recycler rows / Room.
 * The web/video Intents are observed but not launched; all fixture images
 * absent, no real user data, remote URLs, media playback or network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],qualifiers="zh-rCN-w390dp-h820dp-mdpi",application=Application::class,manifest=Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeRssFavoritesComposeTest {
    private val app get()=RuntimeEnvironment.getApplication()
    private val sharedLink="https://fixture.invalid/same-link"
    private fun star(id:String,group:String,time:Long,type:Int=0,link:String=sharedLink)=RssStar(
        origin="https://fixture.invalid/$id",link=link,group=group,starTime=time,
        title="同名收藏",pubDate="fixture $id",sort="fixture sort",type=type)

    @Before fun setup(){
        initializeNative(app)
        rssIo{
            assertTrue(appDb.rssStarDao.all.isEmpty())
            assertTrue(appDb.rssReadRecordDao.getRecords().isEmpty())
        }
    }

    @Test fun materialGroupAndExactFavoriteOpenDelete()=
        exactOpenDelete(UiDesignEngine.MATERIAL_EXPRESSIVE,false,390,820)

    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-mdpi")
    fun miuixDarkGroupAndExactFavoriteOpenDelete()=
        exactOpenDelete(UiDesignEngine.MIUIX,true,320,640)

    private fun exactOpenDelete(engine:UiDesignEngine,dark:Boolean,width:Int,height:Int){
        val first=star("web","A",300)
        val second=star("video","A",200,2)
        val third=star("independent","B",100)
        rssIo{appDb.rssStarDao.insert(first,second,third)}
        RssHost(app,engine,dark,width,height).use{host->
            host.awaitGroup("A",listOf(first,second))
            host.capture("actual-rss-favorites-$engine")
            assertTrue(host.groupSelected("A"))
            host.tapRow(first).performClick()
            val web=host.awaitIntent()
            assertEquals(ReadRssActivity::class.java.name,web.component?.className)
            assertEquals(first.origin,web.getStringExtra("origin"))
            assertEquals(first.link,web.getStringExtra("link"))
            assertEquals(first.sort,web.getStringExtra("sort"))
            host.await("web history exact key"){
                rssIo{appDb.rssReadRecordDao.getRecord(first.link,first.origin)!=null}
            }
            host.tapRow(second).performClick()
            val video=host.awaitIntent()
            assertEquals(VideoPlayerActivity::class.java.name,video.component?.className)
            assertEquals(second.origin,video.getStringExtra("sourceKey"))
            assertEquals(second.link,video.getStringExtra("record"))
            host.await("second origin distinct history"){
                rssIo{appDb.rssReadRecordDao.getRecord(second.link,second.origin)?.type==2&&
                    appDb.rssReadRecordDao.getRecords().size==2}
            }
            // Actual native row long press -> real Compose confirmation cancel.
            host.modalTransition=true;assertTrue(host.tapRow(first).performLongClick())
            host.dialogAction(host.activity.getString(R.string.cancel))
            host.await("cancel leaves exact two rows"){
                host.dialogs().isEmpty()&&rssIo{appDb.rssStarDao.all.toSet()==setOf(first,second,third)}
            }
            // Actual remove affordance; same link/title from another origin
            // must remain. No network/image route is needed to prove this.
            host.modalTransition=true
            val remove=host.tapRow(first).findViewById<View>(R.id.iv_favorite_remove)
            assertTrue(remove.isShown);assertTrue(remove.width>=47&&remove.height>=47);assertTrue(remove.performClick())
            host.dialogAction(host.activity.getString(R.string.delete))
            host.awaitGroup("A",listOf(second))
            assertEquals(setOf(second,third),rssIo{appDb.rssStarDao.all.toSet()})
            assertNotNull(rssIo{appDb.rssReadRecordDao.getRecord(first.link,first.origin)})
            host.clickGroup("B")
            host.awaitGroup("B",listOf(third))
            assertTrue(host.groupSelected("B"))
            host.capture("actual-rss-favorites-after-group-$engine")
        }
    }

    @Test fun groupReorderRemovalRecreationAndRealSwipePreserveIdentity(){
        val b=star("b","B",200);val a=star("a","A",300)
        val dRows=List(20){index->star("d$index","D",1000L-index)}
        rssIo{appDb.rssStarDao.insert(b,*dRows.toTypedArray())}
        RssHost(app,UiDesignEngine.MATERIAL_EXPRESSIVE,false,390,820).use{host->
            host.awaitGroup("B",listOf(b),expectedGroups=listOf("B","D"))
            host.clickGroup("D");host.awaitGroup("D",dRows,expectedGroups=listOf("B","D"))
            val anchor=host.scrollToAnchor(8)
            rssIo{appDb.rssStarDao.insert(a)}
            // D/its rows and scroll anchor are already valid on the OLD [B,D]
            // adapter. Wait for the real Room groups publication [A,B,D] as
            // part of the same bounded assertion before inspecting its index.
            host.awaitGroup("D",dRows,expectedGroups=listOf("A","B","D"))
            host.await("stable selected anchor after reorder"){host.anchorKey()==anchor}
            assertEquals(2,host.pager().currentItem)
            host.recreate()
            host.awaitGroup("D",dRows,expectedGroups=listOf("A","B","D"))
            host.await("stable selected anchor after recreation"){host.anchorKey()==anchor}
            assertTrue(host.groupSelected("D"))
            assertEquals(2,host.pager().currentItem)
            rssIo{dRows.forEach{appDb.rssStarDao.delete(it.origin,it.link)}}
            host.awaitGroup("B",listOf(b),expectedGroups=listOf("A","B"))
            assertEquals(1,host.pager().currentItem)
            assertTrue(host.groupSelected("B"))
            host.swipeToPrevious()
            host.awaitGroup("A",listOf(a),expectedGroups=listOf("A","B"))
            assertTrue(host.groupSelected("A"))
            assertEquals(0,host.pager().currentItem)
            assertEquals(setOf(a,b),rssIo{appDb.rssStarDao.all.toSet()})
        }
    }

    @Test fun actualLocalImageRebindToBlankCannotLeakAcrossRows(){
        val image=File(app.cacheDir,"rss-favorite-synthetic-fixture.png")
        val bitmap=Bitmap.createBitmap(40,40,Bitmap.Config.ARGB_8888)
        try{
            bitmap.eraseColor(android.graphics.Color.MAGENTA)
            image.outputStream().use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
        }finally{bitmap.recycle()}
        val first=star("image-fixture","A",300).copy(image=image.absolutePath)
        val second=star("blank-fixture","A",200)
        rssIo{appDb.rssStarDao.insert(first,second)}
        try{
            RssHost(app,UiDesignEngine.MATERIAL_EXPRESSIVE,false,390,820).use{host->
                host.awaitGroup("A",listOf(first,second))
                host.await("actual local image decoded"){
                    host.imageView(first)?.let{it.visibility==View.VISIBLE&&it.drawable!=null}==true
                }
                assertEquals(View.GONE,host.imageView(second)?.visibility)
                val edited=first.copy(image=null)
                rssIo{appDb.rssStarDao.update(edited)}
                host.awaitGroup("A",listOf(edited,second))
                host.await("same exact identity updated, old image cleared"){
                    host.imageView(edited)?.let{it.visibility==View.GONE&&it.drawable==null}==true
                }
                host.await("unrelated blank image retained"){
                    host.imageView(second)?.let{it.visibility==View.GONE&&it.drawable==null}==true
                }
            }
        }finally{image.delete()}
    }

    @Test fun confirmGroupAndAllCapturedScopeRejectsNewMembership(){
        val a=star("a","A",300);val b=star("b","B",100);val new=star("new","A",400)
        rssIo{appDb.rssStarDao.insert(a,b)}
        RssHost(app,UiDesignEngine.MIUIX,false,390,820).use{host->
            host.awaitGroup("A",listOf(a))
            host.moreAction(host.activity.getString(R.string.delete_select_group))
            host.await("actual group confirm"){host.dialogs().isNotEmpty()}
            rssIo{appDb.rssStarDao.insert(new)}
            host.dialogAction(host.activity.getString(R.string.delete))
            host.await("stale group confirmation released"){host.dialogs().isEmpty()&&host.moreEnabled()}
            assertEquals(setOf(a,b,new),rssIo{appDb.rssStarDao.all.toSet()})
            host.moreAction(host.activity.getString(R.string.delete_select_group))
            host.dialogAction(host.activity.getString(R.string.cancel))
            host.await("group cancel released"){host.dialogs().isEmpty()&&host.moreEnabled()}
            assertEquals(setOf(a,b,new),rssIo{appDb.rssStarDao.all.toSet()})
            host.moreAction(host.activity.getString(R.string.delete_select_group))
            host.dialogAction(host.activity.getString(R.string.delete))
            host.awaitGroup("B",listOf(b))
            assertEquals(listOf(b),rssIo{appDb.rssStarDao.all})
            assertNull(host.tag("rss-favorites-groups"))
            host.moreAction(host.activity.getString(R.string.delete_all))
            host.dialogAction(host.activity.getString(R.string.cancel))
            host.await("all cancel released"){host.dialogs().isEmpty()&&host.moreEnabled()}
            assertEquals(listOf(b),rssIo{appDb.rssStarDao.all})
            host.moreAction(host.activity.getString(R.string.delete_all))
            host.dialogAction(host.activity.getString(R.string.delete))
            host.await("real empty favorites"){
                host.tag("rss-favorites-state:Empty")!=null && rssIo{appDb.rssStarDao.all.isEmpty()}
            }
            assertFalse(host.pager().isShown)
            assertNull(host.tag("rss-favorites-groups"))
        }
    }
}

/** Separate real Room failure test; must be executed in its own fresh test
 * worker, not after or before other tests sharing the process appDb singleton.
 * No fake presenter/DAO results. Closed database cannot be retried into empty. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],qualifiers="zh-rCN-w390dp-h820dp-mdpi",application=Application::class,manifest=Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeRssFavoritesLoadFailureTest {
    @Test fun actualClosedRoomLoadFailureAndRetryStayExplicit(){
        val app=RuntimeEnvironment.getApplication()
        initializeNative(app)
        rssIo{appDb.rssStarDao.all;appDb.close();assertFalse(appDb.isOpen)}
        RssHost(app,UiDesignEngine.MATERIAL_EXPRESSIVE,true,390,820).use{host->
            host.await("actual failed load",maxAttempts=500){host.tag("rss-favorites-state:Failed")!=null}
            assertFalse(host.pager().isShown)
            val job=host.activity.javaClass.getDeclaredField("groupJob").apply{isAccessible=true}
            val previous=job.get(host.activity)
            host.clickTag("rss-favorites-state:retry")
            assertNotSame(previous,job.get(host.activity))
            host.await("actual retry fails, not empty",maxAttempts=500){host.tag("rss-favorites-state:Failed")!=null}
            assertNull(host.tag("rss-favorites-state:Empty"))
            assertFalse(host.pager().isShown)
        }
    }
}

private fun initializeNative(app:Application){
    assumeTrue(System.getProperty("native.qa.resources.enabled")=="true")
    app.injectAsAppCtx()
    @Suppress("DEPRECATION")
    val fixture=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
    @Suppress("DEPRECATION")
    if(fixture.signatures.isNullOrEmpty())fixture.signatures=arrayOf(Signature(byteArrayOf(11,12,13)))
}
private fun <T> rssIo(block:()->T):T{
    val task=FutureTask(Callable{block()});Thread(task).start()
    return task.get(20,TimeUnit.SECONDS)
}

private class RssHost(private val app:Application,engine:UiDesignEngine,dark:Boolean,
    private val width:Int,private val height:Int):AutoCloseable{
    init{
        val mode=if(dark)"2" else "1"
        app.defaultSharedPreferences.edit().putString(PreferKey.themeMode,mode).commit()
        AppConfig.themeMode=mode
        AppConfig.isEInkMode=false
        UiDesignPreferences.write(app,UiDesignPreferences.read(app).copy(engine=engine,
            colorMode=UiDesignColorMode.SEED,seedArgb=0xff983b42.toInt(),uiFontScale=if(width<360)12 else 10,glass=false))
        assertEquals(engine,UiDesignPreferences.read(app).engine)
        assertEquals(dark,AppConfig.isNightTheme)
    }
    private val controller=Robolectric.buildActivity(RssFavoritesActivity::class.java).setup()
    val activity get()=controller.get()
    private val root get()=activity.findViewById<ViewGroup>(android.R.id.content)
    private val frame=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
    var modalTransition=false

    private fun viewRoots(view:View):List<ViewRootForTest> = buildList{
        if(view is ViewRootForTest)add(view)
        if(view is ViewGroup)for(i in 0 until view.childCount)addAll(viewRoots(view.getChildAt(i)))
    }
    private fun nodes(view:View,merged:Boolean=false)=viewRoots(view).flatMap{
        it.semanticsOwner.getAllSemanticsNodes(merged)
    }
    fun tag(value:String)=nodes(root).firstOrNull{it.config.getOrNull(SemanticsProperties.TestTag)==value&&
        it.boundsInRoot.width>0f&&it.boundsInRoot.height>0f}
    private fun windows():List<View>{
        val type=Class.forName("android.view.WindowManagerGlobal")
        val manager=type.getMethod("getInstance").invoke(null)
        return (type.getDeclaredField("mViews").apply{isAccessible=true}.get(manager) as List<*>).filterIsInstance<View>()
    }
    private fun popups()=windows().filter{it.javaClass.name=="androidx.compose.ui.window.PopupLayout"}
    private fun dialogsIn(manager:FragmentManager):List<DialogFragment> = buildList{
        manager.fragments.forEach{fragment->
            if(fragment is DialogFragment&&fragment.dialog?.isShowing==true)add(fragment)
            if(fragment.isAdded)addAll(dialogsIn(fragment.childFragmentManager))
        }
    }
    fun dialogs()=dialogsIn(activity.supportFragmentManager)
    private fun draw(view:View){
        if(view.width<=0||view.height<=0)return
        frame.eraseColor(android.graphics.Color.TRANSPARENT);view.draw(Canvas(frame))
    }
    private fun pump(){
        Snapshot.sendApplyNotifications()
        val modal=modalTransition||dialogs().isNotEmpty()||popups().isNotEmpty()
        val looper=shadowOf(Looper.getMainLooper())
        if(modal)looper.runOneTask()else looper.idleFor(Duration.ofMillis(16))
        activity.supportFragmentManager.executePendingTransactions()
        activity.supportFragmentManager.fragments.filter{it.isAdded}.forEach{it.childFragmentManager.executePendingTransactions()}
        root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
        root.layout(0,0,width,height);draw(root)
        dialogs().forEach{dialog->dialog.dialog?.window?.decorView?.takeIf(View::isAttachedToWindow)?.let{view->
            view.measure(View.MeasureSpec.makeMeasureSpec(width-24,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height-48,View.MeasureSpec.AT_MOST))
            view.layout(0,0,view.measuredWidth,view.measuredHeight);draw(view)
        }}
        popups().forEach(::draw)
        Snapshot.sendApplyNotifications()
    }
    fun await(label:String,maxAttempts:Int=300,condition:()->Boolean){
        repeat(maxAttempts){
            pump()
            if(condition()){modalTransition=false;return}
            Thread.sleep(10)
        }
        capture("failure-rss-"+label.replace(Regex("[^A-Za-z0-9]+"),"-"))
        fail("Missing actual $label; tags="+nodes(root).mapNotNull{it.config.getOrNull(SemanticsProperties.TestTag)})
    }
    fun pager():ViewPager=activity.findViewById(R.id.view_pager)
    private fun visibleGroup()=activity.supportFragmentManager.fragments.filterIsInstance<RssFavoritesFragment>()
        .singleOrNull{it.isAdded&&it.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)}
    private fun recycler()=visibleGroup()?.view?.findViewById<RecyclerView>(R.id.recycler_view)
    fun awaitGroup(group:String,expected:List<RssStar>,expectedGroups:List<String>?=null){
        await("native pager $group / real Recycler rows / expected groups $expectedGroups"){
            val pager=pager()
            val adapter=pager.adapter
            // Observe the actual native adapter's complete authoritative title
            // order, not a DAO read or the index that is asserted by the test.
            pager.isShown&&adapter!=null&&pager.currentItem in 0 until adapter.count&&
            (expectedGroups==null||List(adapter.count){adapter.getPageTitle(it)?.toString()}==expectedGroups)&&
            adapter.getPageTitle(pager.currentItem)==group&&
            visibleGroup()?.arguments?.getString("group")==group&&
            (recycler()?.adapter as? RssFavoritesAdapter)?.getItems()==expected&&
            (expectedGroups==null||expectedGroups.size<=1||groupSelected(group))
        }
    }
    fun groupSelected(group:String)=tag("rss-group:$group")?.config?.getOrNull(SemanticsProperties.Selected)==true
    private fun click(node:SemanticsNode){
        assertTrue(node.boundsInRoot.width>0f&&node.boundsInRoot.height>0f)
        assertTrue(checkNotNull(node.config.getOrNull(SemanticsActions.OnClick)?.action)())
    }
    fun clickTag(value:String){
        await("tag $value"){tag(value)?.config?.getOrNull(SemanticsActions.OnClick)!=null}
        val node=checkNotNull(tag(value))
        if(value.startsWith("rss-group:"))assertTrue(node.touchBoundsInRoot.height>=47f)
        click(node)
    }
    fun clickGroup(group:String)=clickTag("rss-group:$group")
    fun anchorKey():Pair<String,String>?=visibleGroup()?.captureAnchor()?.let{it.origin to it.link}
    fun scrollToAnchor(index:Int):Pair<String,String>{
        val list=checkNotNull(recycler())
        val expected=(list.adapter as RssFavoritesAdapter).getItems()[index].let{it.origin to it.link}
        (list.layoutManager as androidx.recyclerview.widget.LinearLayoutManager).scrollToPositionWithOffset(index,0)
        await("actual native scroll anchor"){anchorKey()==expected}
        return expected
    }
    fun imageView(star:RssStar):android.widget.ImageView?{
        val list=recycler()?:return null
        val pos=(list.adapter as? RssFavoritesAdapter)?.getItems()?.indexOfFirst{it.origin==star.origin&&it.link==star.link}?:return null
        return list.findViewHolderForAdapterPosition(pos)?.itemView?.findViewById(R.id.image_view)
    }
    fun tapRow(star:RssStar):View{
        val list=checkNotNull(recycler())
        val adapter=list.adapter as RssFavoritesAdapter
        val pos=adapter.getItems().indexOfFirst{it.origin==star.origin&&it.link==star.link}
        assertTrue(pos>=0)
        list.scrollToPosition(pos)
        await("actual row ${star.origin}"){list.findViewHolderForAdapterPosition(pos)?.itemView?.isShown==true}
        return checkNotNull(list.findViewHolderForAdapterPosition(pos)).itemView
    }
    fun awaitIntent():Intent {
        var intent:Intent?=null
        await("actual history reader/media Intent"){
            intent=shadowOf(activity).nextStartedActivity
            intent!=null
        }
        return checkNotNull(intent)
    }
    private fun action(view:View,label:String):SemanticsNode?=nodes(view,true).firstOrNull{node->
        node.config.getOrNull(SemanticsProperties.Text)?.any{it.text==label}==true&&
            SemanticsActions.OnClick in node.config&&node.boundsInRoot.width>0f
    }?:nodes(view,false).firstOrNull{node->
        node.config.getOrNull(SemanticsProperties.Text)?.any{it.text==label}==true&&SemanticsActions.OnClick in node.config
    }
    private fun moreNode()=nodes(root,true).firstOrNull{node->
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(activity.getString(R.string.more_menu))==true&&
            SemanticsActions.OnClick in node.config
    }
    fun moreEnabled()=moreNode()?.let{SemanticsProperties.Disabled !in it.config}==true
    fun moreAction(label:String){
        await("actual overflow available"){moreEnabled()}
        modalTransition=true;click(checkNotNull(moreNode()))
        await("actual popup $label"){popups().any{action(it,label)!=null}}
        modalTransition=true;click(checkNotNull(popups().firstNotNullOfOrNull{action(it,label)}))
    }
    fun dialogAction(label:String){
        await("actual confirm $label"){dialogs().any{it.dialog?.window?.decorView?.let{view->action(view,label)}!=null}}
        val node=dialogs().firstNotNullOfOrNull{it.dialog?.window?.decorView?.let{view->action(view,label)}}
        modalTransition=true;click(checkNotNull(node))
    }
    fun swipeToPrevious(){
        val view=pager()
        assertTrue(view.width>0&&view.height>0)
        val down=SystemClock.uptimeMillis()
        val y=view.height*.4f
        listOf(MotionEvent.ACTION_DOWN to .15f,MotionEvent.ACTION_MOVE to .35f,
            MotionEvent.ACTION_MOVE to .65f,MotionEvent.ACTION_MOVE to .85f,MotionEvent.ACTION_UP to .91f)
            .forEachIndexed{index,(action,fraction)->
                val event=MotionEvent.obtain(down,down+index*60L,action,view.width*fraction,y,0)
                try{view.dispatchTouchEvent(event)}finally{event.recycle()}
            }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
    }
    fun recreate(){controller.recreate()}
    fun capture(name:String){
        System.getProperty("native.qa.preview.dir")?.let{dir->
            draw(root)
            File(dir).mkdirs()
            File(dir,"$name-$width.png").outputStream().use{
                assertTrue(frame.compress(Bitmap.CompressFormat.PNG,100,it))
            }
        }
    }
    override fun close(){
        controller.pause().stop().destroy()
        frame.recycle()
    }
}
