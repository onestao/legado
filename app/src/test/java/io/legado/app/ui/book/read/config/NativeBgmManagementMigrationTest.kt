package io.legado.app.ui.book.read.config

import android.app.Application
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.fragment.app.DialogFragment
import io.legado.app.R
import io.legado.app.data.appDb
import io.legado.app.data.entities.ReadAloudBgmGroup
import io.legado.app.data.entities.ReadAloudBgmTrack
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiDesignSettings
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx
import java.io.File
import java.time.Duration
import java.util.IdentityHashMap
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Actual Activity + original Room DAO. All records/files belong to the
 * isolated Robolectric app; no user data, live network or audio playback.
 * Dedicated native resource gate, not a silently skipped test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE,
    qualifiers="zh-rCN-w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeBgmManagementMigrationTest {
    @Test fun materialActualBgmRoomAndScope() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE)
    @Config(qualifiers="zh-rCN-w390dp-h844dp-night-mdpi")
    @Test fun miuixActualBgmRoomAndScope() = verify(UiDesignEngine.MIUIX)

    private fun verify(engine: UiDesignEngine) {
        assertEquals("Run dedicated native resource gate with -PnativeQaResources=true",
            "true", System.getProperty("native.qa.resources.enabled"))
        val app = RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        // Match existing manifest-free NativeAudioResourceHostRoutingTest.
        @Suppress("DEPRECATION")
        val info = checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if (info.signatures.isNullOrEmpty()) info.signatures = arrayOf(Signature(byteArrayOf(1,2,3,4)))
        @Suppress("DEPRECATION")
        assertTrue(!app.packageManager.getPackageInfo(app.packageName,PackageManager.GET_SIGNATURES).signatures.isNullOrEmpty())
        assertEquals("应用", app.getString(R.string.theme_apply))
        val old = UiDesignPreferences.read(app)
        val oldMode=AppConfig.themeMode; val oldInk=AppConfig.isEInkMode
        AppConfig.isEInkMode=false
        AppConfig.themeMode=if(engine==UiDesignEngine.MIUIX)"2" else "1"
        UiDesignPreferences.write(app,UiDesignSettings(engine=engine,colorMode=UiDesignColorMode.SEED,
            seedArgb=0xff983b42.toInt(),uiFontScale=10))
        // The actual manager imports under filesDir/readAloudAudio/<assetType>.
        // Deletion must remove an owned file even if its bytes are corrupt,
        // but it must never follow an archived/foreign path into cacheDir.
        fun ownedFixture(assetType:String,name:String,contents:String):File {
            val directory=File(app.filesDir.canonicalFile,"readAloudAudio/$assetType")
            check(directory.isDirectory||directory.mkdirs())
            check(directory.absoluteFile==directory.canonicalFile)
            assertTrue(android.system.OsConstants.S_ISDIR(android.system.Os.lstat(directory.absolutePath).st_mode))
            return File(directory,name).apply{
                writeText(contents)
                check(absoluteFile==canonicalFile)
                assertTrue(android.system.OsConstants.S_ISREG(android.system.Os.lstat(absolutePath).st_mode))
            }
        }
        val synthetic=ownedFixture(ReadAloudBgmTrack.TYPE_BGM,"bgm-migration-fixture.wav","synthetic disposable file, not audio")
        val sfxFile=ownedFixture(ReadAloudBgmTrack.TYPE_SFX,"sfx-migration-fixture.wav","synthetic unrelated scope file")
        val foreign=File(app.cacheDir,"bgm-foreign-migration-fixture.txt").apply{writeText("synthetic unowned cache sentinel")}
        val foreignBytes=foreign.readBytes()
        io.legado.app.help.storage.ProtectedBgmAssets.deleteManaged(app.filesDir,
            ReadAloudBgmTrack(assetType=ReadAloudBgmTrack.TYPE_BGM,filePath=foreign.absolutePath),emptyList())
        assertTrue("Foreign cache files are not authorized audio assets",foreign.exists())
        assertArrayEquals(foreignBytes,foreign.readBytes())
        val seed=FutureTask {
            val dao=appDb.readAloudBgmDao
            val group=dao.insertGroup(ReadAloudBgmGroup(name="自然配乐",sortOrder=1))
            val target=dao.insertGroup(ReadAloudBgmGroup(name="备用分组",sortOrder=2))
            val sfx=dao.insertGroup(ReadAloudBgmGroup(name="环境音效",assetType=ReadAloudBgmTrack.TYPE_SFX,sortOrder=1))
            val first=dao.insertTrack(ReadAloudBgmTrack(groupId=group,name="晨间配乐",tags="旧标签",durationMs=60000))
            val second=dao.insertTrack(ReadAloudBgmTrack(groupId=group,name="微风配乐",fileName=synthetic.name,filePath=synthetic.absolutePath))
            val third=dao.insertTrack(ReadAloudBgmTrack(groupId=sfx,name="开门音效",
                assetType=ReadAloudBgmTrack.TYPE_SFX,fileName=sfxFile.name,filePath=sfxFile.absolutePath))
            listOf(group,target,sfx,first,second,third)
        }
        Thread(seed).start()
        val ids=seed.get(20,TimeUnit.SECONDS)
        val dao=appDb.readAloudBgmDao
        val controller=Robolectric.buildActivity(ReadAloudBgmManageActivity::class.java).setup()
        val activity=controller.get()
        assertEquals(app.filesDir.canonicalFile,activity.filesDir.canonicalFile)
        val root=activity.window.decorView
        val manager=activity.supportFragmentManager
        val previews=File(System.getProperty("native.qa.preview.dir") ?: "build/reports/native-bgm-previews").apply{mkdirs()}
        fun nodes(view:View=root, merged:Boolean=true) =
            findRoot(view)?.semanticsOwner?.getAllSemanticsNodes(merged).orEmpty()
        fun screenshot(name:String) {
            val image=Bitmap.createBitmap(root.width,root.height,Bitmap.Config.ARGB_8888)
            root.draw(Canvas(image));File(previews,"$name.png").outputStream().use{
                assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it))}
            image.recycle()
        }
        fun checkpoint(stage:String) {
            // All labels are fixed test fixture actions, never user data.
            println("BGM-NATIVE ${engine.name} $stage")
            System.out.flush()
        }
        // The Activity's first real screen already renders with the existing
        // normal-frame path. A DialogFragment may post immediate layout tasks
        // before an attached window exists, so mark the transition at the action
        // that opens/closes it, not only after detecting a PopupLayout.
        var windowTransitionPending=false
        val frameBitmap=Bitmap.createBitmap(390,844,Bitmap.Config.ARGB_8888)
        val frameCanvas=Canvas(frameBitmap)
        val drawnGeometry=IdentityHashMap<View,Pair<Int,Int>>()
        fun drawFrame(view:View, force:Boolean, layoutRequested:Boolean=false) {
            if(view.isAttachedToWindow && view.width>0 && view.height>0) {
                val geometry=view.width to view.height
                if(force || layoutRequested || drawnGeometry[view]!=geometry) {
                    frameBitmap.eraseColor(android.graphics.Color.TRANSPARENT)
                    view.draw(frameCanvas)
                    drawnGeometry[view]=geometry
                }
            }
        }
        fun pump(trace:Boolean=false, refresh:Boolean=true) {
            fun step(name:String, block:()->Unit) {
                if(trace) checkpoint("pump $name begin")
                block()
                if(trace) checkpoint("pump $name end")
            }
            step("snapshot"){Snapshot.sendApplyNotifications()}
            val looper=shadowOf(Looper.getMainLooper())
            val modal=windowTransitionPending ||
                manager.fragments.any { it is DialogFragment && it.dialog?.isShowing==true } ||
                windowViews().any { it.javaClass.name=="androidx.compose.ui.window.PopupLayout" }
            // Advance one queued task during modal transitions (including the
            // period before attachment); do not drain an endless set of tasks.
            step(if(modal) "modal single task" else "normal frame"){
                if(modal) looper.runOneTask() else looper.idleFor(Duration.ofMillis(16))
            }
            step("fragment transactions"){manager.executePendingTransactions()}
            val rootLayoutRequested=root.isLayoutRequested
            step("root measure/layout"){
                root.measure(View.MeasureSpec.makeMeasureSpec(390,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(844,View.MeasureSpec.EXACTLY))
                root.layout(0,0,390,844)
            }
            step("root draw"){drawFrame(root,!modal || refresh,rootLayoutRequested)}
            step("dialog attach/measure/layout/draw"){
                manager.fragments.filterIsInstance<DialogFragment>().filter { it.dialog?.isShowing==true }.forEach{
                    it.dialog?.window?.decorView?.takeIf(View::isAttachedToWindow)?.let{ view ->
                        val requested=view.isLayoutRequested
                        view.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(760,View.MeasureSpec.AT_MOST))
                        view.layout(0,0,view.measuredWidth,view.measuredHeight)
                        drawFrame(view,refresh,requested)
                    }
                }
            }
            // Keep the actual measured popup; never substitute anchor/geometry.
            // Render new/changed views immediately and periodically render unchanged
            // windows to commit frame-driven Compose placements.
            step("popup draw"){
                val popups=windowViews().filter { it.javaClass.name=="androidx.compose.ui.window.PopupLayout" }
                popups.forEach { drawFrame(it,refresh,it.isLayoutRequested) }
                val dialogs=manager.fragments.filterIsInstance<DialogFragment>()
                    .mapNotNull { it.dialog?.window?.decorView }
                drawnGeometry.keys.retainAll((listOf(root)+dialogs+popups).toSet())
            }
            step("final snapshot"){Snapshot.sendApplyNotifications()}
        }
        fun await(label:String,condition:()->Boolean) {
            checkpoint("await $label begin")
            repeat(650){ iteration ->
                val trace=iteration==0 || iteration%50==0
                // Keep the original exact condition and 650-iteration budget.
                // An actual full draw on first/periodic frames prevents a stale
                // semantics snapshot from turning into a false pass.
                pump(trace=trace,refresh=iteration%8==0)
                if(trace) checkpoint("await $label condition begin ($iteration)")
                val reached=condition()
                if(trace) checkpoint("await $label condition end ($iteration)")
                if(reached) {
                    windowTransitionPending=false
                    checkpoint("await $label passed")
                    return
                }
                Thread.sleep(4)
            }
            val text=nodes(root,false).flatMap{it.config.getOrNull(SemanticsProperties.Text).orEmpty().map{v->v.text}}
            val tags=nodes(root,false).mapNotNull{it.config.getOrNull(SemanticsProperties.TestTag)}
            val scope=activity.javaClass.getDeclaredField("currentAssetType").apply{isAccessible=true}.get(activity)
            val listBefore=nodes(root,false).firstOrNull{
                it.config.getOrNull(SemanticsProperties.TestTag)=="bgm-list-$scope"
            }?.let { "${it.boundsInRoot}, children=${it.children.size}" }
            screenshot("failure-${engine.name}")
            val afterDraw=nodes(root,false).flatMap{it.config.getOrNull(SemanticsProperties.Text).orEmpty().map{v->v.text}}
            val listAfter=nodes(root,false).firstOrNull{
                it.config.getOrNull(SemanticsProperties.TestTag)=="bgm-list-$scope"
            }?.let { "${it.boundsInRoot}, children=${it.children.size}" }
            fail("Timed out $label; actual scope=$scope; tags=$tags; text=$text; textAfterDraw=$afterDraw; " +
                "listBefore=$listBefore; listAfter=$listAfter; DAO scope sizes=" +
                "${dao.enabledTracksByType(ReadAloudBgmTrack.TYPE_BGM).size}/${dao.enabledTracksByType(ReadAloudBgmTrack.TYPE_SFX).size}")
        }
        fun contains(view:View,label:String)=nodes(view,false).any{
            it.config.getOrNull(SemanticsProperties.Text)?.any{t->t.text==label}==true
        }
        fun action(view:View,label:String,long:Boolean=false)=nodes(view).firstOrNull{
            it.config.getOrNull(SemanticsProperties.Text)?.any{t->t.text==label}==true &&
                (if(long) SemanticsActions.OnLongClick in it.config else SemanticsActions.OnClick in it.config)
        }
        fun click(view:View,label:String,long:Boolean=false,opensWindow:Boolean=false){
            if(opensWindow || view!==root) windowTransitionPending=true
            checkpoint("click $label begin")
            val n=checkNotNull(action(view,label,long)){"Missing action $label"}
            assertTrue(n.touchBoundsInRoot.height>=47f)
            assertTrue(checkNotNull(if(long)n.config.getOrNull(SemanticsActions.OnLongClick)?.action
                else n.config.getOrNull(SemanticsActions.OnClick)?.action)())
            checkpoint("click $label end")
        }
        fun pointerTab(label:String, targetScope:String) {
            await("visible $label tab"){action(root,label)!=null}
            val node=checkNotNull(action(root,label))
            val composeRoot=checkNotNull(findRoot(root)) as View
            assertTrue(composeRoot.isAttachedToWindow)
            val bound=node.boundsInRoot
            assertTrue(bound.width>=47f&&node.touchBoundsInRoot.height>=47f)
            val now=SystemClock.uptimeMillis()
            val down=MotionEvent.obtain(now,now,MotionEvent.ACTION_DOWN,bound.center.x,bound.center.y,0)
            val up=MotionEvent.obtain(now,now+80,MotionEvent.ACTION_UP,bound.center.x,bound.center.y,0)
            try{
                assertTrue(composeRoot.dispatchTouchEvent(down))
                assertTrue(composeRoot.dispatchTouchEvent(up))
            }finally{down.recycle();up.recycle()}
            await("physical tab $label => $targetScope") {
                val all=nodes(root,false)
                all.any{it.config.getOrNull(SemanticsProperties.TestTag)=="bgm-list-$targetScope"} &&
                    (engine!=UiDesignEngine.MATERIAL_EXPRESSIVE || all.any {
                        it.config.getOrNull(SemanticsProperties.TestTag)=="bgm-tab-$targetScope" &&
                            it.config.getOrNull(SemanticsProperties.Selected)==true
                    })
            }
        }
        fun dialogRoot():View?=manager.fragments.filterIsInstance<DialogFragment>().lastOrNull{
            it.dialog?.isShowing==true
        }?.dialog?.window?.decorView?.takeIf(View::isAttachedToWindow)
        fun dialogAction(label:String):View {
            await("dialog $label"){dialogRoot()?.let{action(it,label)!=null}==true}
            return checkNotNull(dialogRoot())
        }
        fun type(dialog:View,text:String) {
            await("text input"){nodes(dialog).any{SemanticsActions.SetText in it.config}}
            val field=nodes(dialog).first{SemanticsActions.SetText in it.config}
            checkpoint("dialog input begin")
            assertTrue(checkNotNull(field.config.getOrNull(SemanticsActions.SetText)?.action)(AnnotatedString(text)))
            checkpoint("dialog input end")
            pump(trace=true)
        }
        fun menuItem(label:String):SemanticsNode?=windowViews().mapNotNull(::findRoot).flatMap{
            it.semanticsOwner.getAllSemanticsNodes(true)
        }.firstOrNull{
            it.config.getOrNull(SemanticsProperties.Text)?.any{t->t.text==label}==true &&
                SemanticsActions.OnClick in it.config
        }
        fun menu(label:String){
            windowTransitionPending=true
            checkpoint("menu $label anchor begin")
            val anchor=checkNotNull(nodes(root).firstOrNull{
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("智能音频菜单")==true &&
                    SemanticsActions.OnClick in it.config
            })
            assertTrue(checkNotNull(anchor.config.getOrNull(SemanticsActions.OnClick)?.action)())
            checkpoint("menu $label anchor end")
            await("menu $label"){menuItem(label)!=null}
            windowTransitionPending=true
            checkpoint("menu $label item begin")
            assertTrue(checkNotNull(menuItem(label)!!.config.getOrNull(SemanticsActions.OnClick)?.action)())
            checkpoint("menu $label item end")
        }
        try {
            await("loaded actual Room BGM"){contains(root,"晨间配乐")&&contains(root,"微风配乐")}
            assertEquals(1,countComposeViews(root))
            val stableHost=checkNotNull(root.findViewById<ComposeView>(R.id.compose_root))
            assertTrue(stableHost.isAttachedToWindow)
            assertFalse(contains(root,"开门音效"))
            screenshot("actual-bgm-${engine.name}")
            // Prove physical SFX tab first, before any dialog changes focus.
            pointerTab("音效",ReadAloudBgmTrack.TYPE_SFX)
            await("initial SFX scope"){contains(root,"开门音效")&&!contains(root,"晨间配乐")}
            // Actually interact with the newly laid-out SFX row, not just its
            // screenshot or a presentation-state reflection.
            click(root,"环境音效");await("collapse SFX"){
                action(root,"环境音效")!=null&&!contains(root,"开门音效")
            }
            click(root,"环境音效");await("expand SFX"){contains(root,"开门音效")}
            screenshot("actual-sfx-${engine.name}")
            pointerTab("配乐",ReadAloudBgmTrack.TYPE_BGM)
            await("return BGM"){contains(root,"晨间配乐")&&!contains(root,"开门音效")}
            assertSame(stableHost, root.findViewById<ComposeView>(R.id.compose_root))
            assertTrue(stableHost.isAttachedToWindow)
            click(root,"自然配乐");await("collapse"){!contains(root,"晨间配乐")}
            click(root,"自然配乐");await("expand"){contains(root,"晨间配乐")}
            click(root,"自然配乐",long=true)
            await("group selection"){action(root,"批量分组")!=null&&contains(root,"2 个配乐 · 2 个分组 · 已选 2")}
            screenshot("actual-selected-${engine.name}")
            checkpoint("selected screenshot saved")
            click(root,"批量分组",opensWindow=true)
            click(dialogAction("备用分组"),"备用分组")
            await("actual persisted batch move"){dao.track(ids[3])?.groupId==ids[1]&&
                dao.track(ids[4])?.groupId==ids[1]&&action(root,"批量分组")==null}
            await("moved rows"){contains(root,"晨间配乐")}
            click(root,"晨间配乐",opensWindow=true)
            click(dialogAction("编辑标签"),"编辑标签")
            val tags=dialogAction(app.getString(android.R.string.ok))
            type(tags,"日常， 风,日常")
            click(tags,app.getString(android.R.string.ok))
            await("actual persisted tags"){dao.track(ids[3])?.tags=="日常,风"&&dialogRoot()==null}
            pointerTab("音效",ReadAloudBgmTrack.TYPE_SFX)
            await("asset scope after dialog"){contains(root,"开门音效")&&!contains(root,"晨间配乐")}
            pointerTab("配乐",ReadAloudBgmTrack.TYPE_BGM)
            await("return asset scope after dialog"){contains(root,"晨间配乐")&&!contains(root,"开门音效")}
            menu("导入")
            val importDialog=dialogAction("批量导入配乐")
            assertTrue(contains(importDialog,"导入配乐 ZIP"));assertTrue(contains(importDialog,"导入音效 ZIP"))
            click(importDialog,app.getString(R.string.cancel));await("cancel import"){dialogRoot()==null}
            menu("新增分组")
            val addGroup=dialogAction(app.getString(android.R.string.ok))
            type(addGroup,"新增验证分组")
            click(addGroup,app.getString(android.R.string.ok))
            await("persisted new group"){dao.groupsByType(ReadAloudBgmTrack.TYPE_BGM).any{it.name=="新增验证分组"}&&dialogRoot()==null}
            click(root,"微风配乐",long=true)
            await("selected single track"){action(root,"取消选择")!=null}
            click(root,"取消选择");await("cancel selection"){action(root,"取消选择")==null}
            click(root,"微风配乐",long=true)
            await("selected single again"){action(root,"删除")!=null}
            click(root,"删除",opensWindow=true)
            val cancelDelete=dialogAction(app.getString(android.R.string.cancel))
            click(cancelDelete,app.getString(android.R.string.cancel))
            await("delete cancellation"){dialogRoot()==null}
            assertNotNull(dao.track(ids[4]));assertTrue(synthetic.exists())
            click(root,"删除",opensWindow=true)
            click(dialogAction(app.getString(android.R.string.ok)),app.getString(android.R.string.ok))
            await("actual synthetic file/DAO delete"){dao.track(ids[4])==null&&!synthetic.exists()&&!contains(root,"微风配乐")}
            assertNotNull(dao.track(ids[3]));assertNotNull(dao.track(ids[5]));assertTrue(sfxFile.exists())
            assertTrue(foreign.exists());assertArrayEquals(foreignBytes,foreign.readBytes())
            if(engine==UiDesignEngine.MATERIAL_EXPRESSIVE){
                val manyTask=FutureTask {
                    val firstSame=dao.insertGroup(ReadAloudBgmGroup(name="同名目标",sortOrder=10))
                    repeat(67){i->dao.insertGroup(ReadAloudBgmGroup(name="测试分组 ${i+1}",sortOrder=11+i))}
                    val lastSame=dao.insertGroup(ReadAloudBgmGroup(name="同名目标",sortOrder=90))
                    firstSame to lastSame
                }
                Thread(manyTask).start();val same=manyTask.get(20,TimeUnit.SECONDS)
                pointerTab("音效",ReadAloudBgmTrack.TYPE_SFX)
                await("new scope before group reload"){contains(root,"开门音效")}
                pointerTab("配乐",ReadAloudBgmTrack.TYPE_BGM)
                await("reloaded original BGM"){contains(root,"晨间配乐")}
                click(root,"晨间配乐",long=true);await("select remaining BGM"){action(root,"批量分组")!=null}
                click(root,"批量分组",opensWindow=true)
                val list=dialogAction("默认分组")
                val ordered=dao.groupsByType(ReadAloudBgmTrack.TYPE_BGM).filter{it.name!="默认分组"}
                val targetIndex=1+ordered.indexOfFirst{it.id==same.second}
                assertTrue(targetIndex>64)
                val scroll=checkNotNull(nodes(list).firstOrNull{SemanticsActions.ScrollToIndex in it.config})
                checkpoint("actual >64 list scroll begin")
                assertTrue(checkNotNull(scroll.config.getOrNull(SemanticsActions.ScrollToIndex)?.action)(targetIndex))
                checkpoint("actual >64 list scroll end")
                fun duplicateSecond()=nodes(list).firstOrNull{
                    val texts=it.config.getOrNull(SemanticsProperties.Text).orEmpty().map{part->part.text}
                    texts.contains("同名目标")&&texts.any{it.contains("同名分组 2/2")}&&SemanticsActions.OnClick in it.config
                }
                await("same-name last real option"){duplicateSecond()!=null}
                windowTransitionPending=true
                checkpoint("actual duplicate second choice begin")
                assertTrue(checkNotNull(duplicateSecond()!!.config.getOrNull(SemanticsActions.OnClick)?.action)())
                checkpoint("actual duplicate second choice end")
                await("exact original >64 group ID"){dao.track(ids[3])?.groupId==same.second}
                assertNotEquals(same.first,dao.track(ids[3])?.groupId)
                assertEquals(ids[2],dao.track(ids[5])?.groupId)
                assertTrue(sfxFile.exists())
            }
        } finally {
            frameBitmap.recycle()
            controller.pause().stop().destroy()
            synthetic.delete();sfxFile.delete();foreign.delete()
            AppConfig.themeMode=oldMode;AppConfig.isEInkMode=oldInk;UiDesignPreferences.write(app,old)
        }
    }

    private fun countComposeViews(view:View):Int =
        (if(view is ComposeView)1 else 0)+(if(view is ViewGroup)(0 until view.childCount).sumOf{countComposeViews(view.getChildAt(it))}else 0)
    private fun findRoot(view:View):ViewRootForTest? {
        if(view is ViewRootForTest)return view
        if(view is ViewGroup)for(i in 0 until view.childCount)findRoot(view.getChildAt(i))?.let{return it}
        return null
    }
    private fun windowViews():List<View>{
        val type=Class.forName("android.view.WindowManagerGlobal")
        val global=type.getMethod("getInstance").invoke(null)
        return (type.getDeclaredField("mViews").apply{isAccessible=true}.get(global) as List<*>).filterIsInstance<View>()
    }
}
