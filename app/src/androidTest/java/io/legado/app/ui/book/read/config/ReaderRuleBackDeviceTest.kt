package io.legado.app.ui.book.read.config

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.ParagraphRule
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.highlight.HighlightRule
import io.legado.app.help.book.highlight.HighlightRules
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.TextReadEnginePolicy
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.model.ReadBook
import io.legado.app.model.localBook.LocalBook
import io.legado.app.service.AudioPlayService
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.widget.compose.ComposeTextInputDialog
import io.legado.app.ui.widget.compose.ComposeConfirmDialog
import io.legado.app.utils.FileDoc
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

/** Dedicated disposable/offline rule-list route proof; no rule script execution,
 * no real book or account, no live rule mutation through editor. */
@RunWith(AndroidJUnit4::class)
class ReaderRuleBackDeviceTest {
    private val inst=InstrumentationRegistry.getInstrumentation()
    private val ctx=inst.targetContext
    private val resumed=AtomicReference<Activity?>()
    private fun <T> bounded(label:String,block:()->T):T {
        val task=FutureTask(Callable{block()})
        Thread(task,"reader-rule-back-"+label).apply{isDaemon=true;start()}
        try{return task.get(6,TimeUnit.SECONDS)}
        catch(f:ExecutionException){throw(f.cause?:f)}
        catch(_:TimeoutException){task.cancel(true);throw AssertionError("Reader rule deadline: "+label)}
    }
    private fun <T> main(label:String,block:()->T):T{
        val task=FutureTask(Callable{block()})
        check(Handler(Looper.getMainLooper()).post(task))
        try{return task.get(6,TimeUnit.SECONDS)}
        catch(t:Throwable){task.cancel(true);throw AssertionError("Reader rule main: "+label,t)}
    }
    private fun shell(command:String)=bounded("shell"){
        ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(command)).bufferedReader().use{it.readText().trim()}
    }
    private fun offline():Boolean {
        val pipes=inst.uiAutomation.executeShellCommandRw("/system/bin/sh")
        val task=FutureTask<Boolean>{
            val script="set -eu\n"+
                "airplane=\$(settings get global airplane_mode_on)\n"+
                "route4=\$(ip -4 route show default)\nroute6=\$(ip -6 route show default)\n"+
                "test \"\$airplane\" = 1\n"+
                "test -z \"\$route4\"\ntest -z \"\$route6\"\n"+
                "printf 'READER_RULE_OFFLINE_OK\\n'\n"
            ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use{it.write(script.toByteArray(Charsets.UTF_8))}
            ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use{
                val bytes=ByteArray(48);var n=0
                while(n<bytes.size){
                    val count=it.read(bytes,n,bytes.size-n)
                    if(count<0)break
                    if(count==0)continue
                    n+=count
                }
                n<bytes.size&&String(bytes,0,n,Charsets.UTF_8)=="READER_RULE_OFFLINE_OK\n"
            }
        }
        try{Thread(task,"reader-rule-offline-proof").apply{isDaemon=true;start()};return task.get(10,TimeUnit.SECONDS)}
        finally{task.cancel(true);pipes.forEach{runCatching{it.close()}}}
    }
    private fun await(label:String,condition:()->Boolean){
        val deadline=SystemClock.uptimeMillis()+15_000L
        while(SystemClock.uptimeMillis()<deadline){if(condition())return;SystemClock.sleep(100)}
        fail("Reader rule actual window did not reach "+label)
    }
    private fun roots(v:View):List<ViewRootForTest> = buildList{
        if(v is ViewRootForTest)add(v)
        if(v is ViewGroup)for(i in 0 until v.childCount)addAll(roots(v.getChildAt(i)))
    }
    private fun nodes(a:Activity)=roots(a.window.decorView).flatMap{it.semanticsOwner.getAllSemanticsNodes(true)}
    private fun hasTag(a:Activity,tag:String)=main("actual tag "+tag){
        nodes(a).any{it.config.getOrNull(SemanticsProperties.TestTag)==tag}
    }
    private fun click(a:Activity,tag:String){
        await("tag "+tag){hasTag(a,tag)}
        main("real click "+tag){
            val n=nodes(a).first{it.config.getOrNull(SemanticsProperties.TestTag)==tag}
            assertTrue(checkNotNull(n.config.getOrNull(SemanticsActions.OnClick)?.action).invoke())
        }
    }
    private fun first(n:AccessibilityNodeInfo?,match:(AccessibilityNodeInfo)->Boolean):AccessibilityNodeInfo?{
        if(n==null)return null
        if(n.isVisibleToUser&&match(n))return n
        for(i in 0 until n.childCount)first(n.getChild(i),match)?.let{return it}
        return null
    }
    private fun windowText(value:String)=first(inst.uiAutomation.rootInActiveWindow){
        it.text?.toString()==value||it.contentDescription?.toString()==value
    }!=null
    private fun clickWindow(value:String){
        await("actual dialog item "+value){windowText(value)}
        var n=first(inst.uiAutomation.rootInActiveWindow){it.text?.toString()==value||it.contentDescription?.toString()==value}
        var clicked=false
        while(n!=null){if(n.isClickable&&n.isEnabled&&n.performAction(AccessibilityNodeInfo.ACTION_CLICK)){clicked=true;break};n=n.parent}
        assertTrue("Actual dialog action "+value,clicked)
    }
    private fun back(){
        bounded("system key"){
            val down=SystemClock.uptimeMillis()
            for(action in intArrayOf(KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP))assertTrue(inst.uiAutomation.injectInputEvent(
                KeyEvent(down,SystemClock.uptimeMillis(),action,KeyEvent.KEYCODE_BACK,0),true))
        }
    }
    private fun guarded(a:ComponentActivity)=main("actual Back callback"){a.onBackPressedDispatcher.hasEnabledCallbacks()}
    private fun ime(a:Activity)=main("actual IME"){
        ViewCompat.getRootWindowInsets(a.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime())==true
    }
    private fun <T:ComponentActivity> page(type:Class<T>,focus:Boolean=true):T{
        var found:T?=null
        await(type.simpleName){found=main("actual resumed window"){
            resumed.get()?.takeIf{type.isInstance(it)&&!it.isFinishing&&!it.isDestroyed&&(!focus||it.hasWindowFocus())}?.let{type.cast(it)}
        };found!=null}
        return checkNotNull(found)
    }
    private fun search(a:HighlightRuleManageActivity,query:String){
        await("actual search input"){first(inst.uiAutomation.rootInActiveWindow){it.isEditable}!=null}
        val input=checkNotNull(first(inst.uiAutomation.rootInActiveWindow){it.isEditable})
        val bounds=Rect().also{input.getBoundsInScreen(it)}
        check(!bounds.isEmpty)
        bounded("actual search tap"){
            val down=SystemClock.uptimeMillis()
            for(action in intArrayOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)){
                val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,bounds.centerX().toFloat(),bounds.centerY().toFloat(),0)
                event.source=InputDevice.SOURCE_TOUCHSCREEN
                try{assertTrue(inst.uiAutomation.injectInputEvent(event,true))}finally{event.recycle()}
            }
        }
        await("actual search focus/IME guard"){ime(a)&&guarded(a)}
        val live=checkNotNull(first(inst.uiAutomation.rootInActiveWindow){it.isEditable})
        assertTrue(live.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,Bundle().apply{
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,query)
        }))
        await("actual search query"){hasQuery(a,query)}
        back()
        assertSame(a,page(HighlightRuleManageActivity::class.java))
        await("actual IME dismissed without leaving search"){!ime(a)&&hasQuery(a,query)}
        val stillFocused=main("exact post-IME search focus"){
            nodes(a).any{it.config.getOrNull(SemanticsProperties.EditableText)?.text==query&&it.config.getOrNull(SemanticsProperties.Focused)==true}
        }
        if(stillFocused)assertTrue("Actual focused search owner remains guarded after IME Back",guarded(a))
    }
    private fun hasQuery(a:Activity,value:String)=main("actual query readback"){
        nodes(a).any{it.config.getOrNull(SemanticsProperties.EditableText)?.text==value}
    }

    @Test fun actualReaderRuleRootsModalSearchAndPhysicalBack(){
        require(ctx.packageName=="io.legado.app.tts.test"&&ctx.applicationInfo.uid==android.os.Process.myUid())
        require(InstrumentationRegistry.getArguments().getString("reader_rule_back_fixture")=="disposable-emulator-only")
        require(Build.VERSION.SDK_INT>=34&&(Build.FINGERPRINT.lowercase().contains("generic")||Build.MODEL.lowercase().contains("sdk")))
        assertEquals(2,Settings.Secure.getInt(ctx.contentResolver,"navigation_mode",-1))
        assertTrue(android.animation.ValueAnimator.areAnimatorsEnabled())
        check(offline()&&ReadBook.book==null&&!BaseReadAloudService.isRun&&!AudioPlayService.isRun)
        val out=File(ctx.filesDir,"visual-device-instrumentation/predictive-reader-rule")
        check(!out.exists()&&out.mkdirs())
        val log=File(out,"metrics.txt")
        log.writeText("sdk="+Build.VERSION.SDK_INT+" navigation_mode=2 source=GLOBAL_TOUCHSCREEN\n")
        fun snap(name:String):Pair<Int,Int> = bounded("screen"){
            val b=checkNotNull(inst.uiAutomation.takeScreenshot())
            try{File(out,name+".png").outputStream().use{assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,it))}; b.width to b.height}
            finally{b.recycle()}
        }
        fun dump(name:String)=bounded("window-dump"){
            ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand("dumpsys window --proto")).use{input->
                File(out,name+"-window.pb").outputStream().use{output->
                    val buffer=ByteArray(8192);var total=0
                    while(true){val n=input.read(buffer);if(n<0)break;total+=n;check(total<=16*1024*1024);output.write(buffer,0,n)}
                    check(total>0)
                }
            }
        }
        fun gesture(w:Int,h:Int,terminal:Int,reverseHeld:(()->Unit)?=null,held:()->Unit){
            val down=SystemClock.uptimeMillis();val y=h/2f;var last=1;var finished=false
            fun send(action:Int,x:Int)=bounded("touch"){
                val e=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x.toFloat(),y,0)
                e.source=InputDevice.SOURCE_TOUCHSCREEN
                try{assertTrue("Real reader rule touch",inst.uiAutomation.injectInputEvent(e,true))}finally{e.recycle()}
            }
            send(MotionEvent.ACTION_DOWN,last)
            try{
                repeat(10){i->SystemClock.sleep(32);last=1+(w*4/5-1)*(i+1)/10;send(MotionEvent.ACTION_MOVE,last)}
                SystemClock.sleep(220);held()
                if(reverseHeld!=null){
                    check(terminal==MotionEvent.ACTION_CANCEL)
                    val outer=last;val inner=w*2/5
                    repeat(8){i->SystemClock.sleep(32);last=outer-(outer-inner)*(i+1)/8;send(MotionEvent.ACTION_MOVE,last)}
                    SystemClock.sleep(220);reverseHeld()
                }
                send(terminal,last);finished=true
            }finally{if(!finished)send(MotionEvent.ACTION_CANCEL,last)}
        }
        val app=ctx.applicationContext as Application
        val tracker=object:Application.ActivityLifecycleCallbacks{
            override fun onActivityCreated(a:Activity,b:Bundle?){}
            override fun onActivityStarted(a:Activity){}
            override fun onActivityResumed(a:Activity){resumed.set(a)}
            override fun onActivityPaused(a:Activity){resumed.compareAndSet(a,null)}
            override fun onActivityStopped(a:Activity){}
            override fun onActivitySaveInstanceState(a:Activity,b:Bundle){}
            override fun onActivityDestroyed(a:Activity){resumed.compareAndSet(a,null)}
        }
        val pref=ctx.defaultSharedPreferences
        val keys=listOf(PreferKey.syncBookProgress,PreferKey.syncBookProgressPlus)
        val saved=pref.all.filterKeys{it in keys}
        val helpKeys=listOf("readHelpVersion","readMenuHelpVersion")
        val helpSaved=LocalConfig.all.filterKeys{it in helpKeys}
        val oldEngine=AppConfig.textReadEngine
        val oldEink=AppConfig.isEInkMode
        val oldDesign=UiDesignPreferences.read(ctx)
        val oldIme=shell("settings get secure show_ime_with_hard_keyboard")
        require(oldIme=="null"||oldIme in setOf("0","1"))
        val file=File.createTempFile("reader-rule-back-fixture-",".txt",ctx.cacheDir)
        val marker="Synthetic rule reader"
        file.writeText("Chapter 1\n"+(marker+" 甲乙丙丁戊己庚辛。\n").repeat(120))
        val uri=Uri.fromFile(file)
        val expectedUrl=FileDoc.fromUri(uri,false).toString()
        val book=try{check(appDb.bookDao.getBook(expectedUrl)==null);LocalBook.importFile(uri).also{check(it.bookUrl==expectedUrl)}}
        catch(t:Throwable){file.delete();throw t}
        val token=UUID.randomUUID().toString()
        val query="Rule fixture "+token.take(8)
        val highlightId=UUID.randomUUID().toString()
        val dao=appDb.paragraphRuleDao
        var paragraphId=0L
        var highlightInserted=false
        var registered=false
        val originalParagraph=dao.all()
        val originalHighlight=HighlightRules.store.all()
        try{
            check(originalParagraph.none{it.name==query}&&originalHighlight.none{it.id==highlightId||it.name==query})
            shell("settings put secure show_ime_with_hard_keyboard 1")
            assertEquals("1",shell("settings get secure show_ime_with_hard_keyboard"))
            main("reader fixture configuration"){
                app.registerActivityLifecycleCallbacks(tracker);registered=true
                pref.edit().putBoolean(PreferKey.syncBookProgress,false).putBoolean(PreferKey.syncBookProgressPlus,false).commit()
                LocalConfig.edit().putInt("readHelpVersion",1).putInt("readMenuHelpVersion",1).commit()
                AppConfig.textReadEngine=TextReadEnginePolicy.NATIVE;AppConfig.isEInkMode=false
                UiDesignPreferences.write(ctx,oldDesign.copy(engine=UiDesignEngine.MATERIAL_EXPRESSIVE,glass=false))
            }
            assertEquals(UiDesignEngine.MATERIAL_EXPRESSIVE,UiDesignPreferences.read(ctx).engine)
            paragraphId=dao.insert(ParagraphRule(name=query,order=(dao.maxOrder()?:0)+1))
            check(paragraphId>0)
            HighlightRules.store.put(HighlightRule(id=highlightId,name=query,keyword="never active "+token,enabled=false,global=false,bookUrl=book.bookUrl))
            highlightInserted=true
            val expectedParagraph=dao.all()
            val expectedHighlight=HighlightRules.store.all()
            assertEquals(originalParagraph.size+1,expectedParagraph.size)
            assertEquals(originalHighlight.size+1,expectedHighlight.size)
            assertTrue(dao.enabledRuleIdsForBook(book.bookUrl).isEmpty())
            val entry=Intent(ctx,ReadBookActivity::class.java).putExtra("bookUrl",book.bookUrl)
                .putExtra("inBookshelf",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ActivityScenario.launch<ReadBookActivity>(entry).use{
                val reader=page(ReadBookActivity::class.java)
                await("actual local reader text"){main("reader text"){
                    ReadBook.book?.bookUrl==book.bookUrl&&ReadBook.curTextChapter?.isCompleted==true&&
                        ReadBook.curTextChapter?.pages?.any{p->p.text.contains(marker)}==true&&
                        reader.findViewById<View>(R.id.read_view)?.isShown==true
                }}
                val pos=main("actual reader position"){ReadBook.durChapterIndex to ReadBook.durChapterPos}
                val source=main("actual native reader producer"){checkNotNull(reader.findViewById<View>(R.id.read_view))}
                fun stillReader(){
                    assertSame(reader,page(ReadBookActivity::class.java))
                    assertTrue(main("reader preserved"){
                        ReadBook.book?.bookUrl==book.bookUrl&&pos==(ReadBook.durChapterIndex to ReadBook.durChapterPos)&&
                            source===reader.findViewById<View>(R.id.read_view)&&source.isShown&&
                            ReadBook.curTextChapter?.pages?.any{p->p.text.contains(marker)}==true
                    })
                }
                fun physical(prefix:String,child:ComponentActivity,ready:()->Unit){
                    ready()
                    val (w,h)=snap(prefix+"-before");check(w>0&&h>w);dump(prefix+"-before")
                    gesture(w,h,MotionEvent.ACTION_CANCEL,reverseHeld={snap(prefix+"-reversed");dump(prefix+"-reversed")}){
                        snap(prefix+"-held");dump(prefix+"-held")
                    }
                    assertSame(child,page(child.javaClass));ready()
                    SystemClock.sleep(320);snap(prefix+"-cancelled");dump(prefix+"-cancelled")
                    gesture(w,h,MotionEvent.ACTION_UP){snap(prefix+"-commit-held");dump(prefix+"-commit-held")}
                    stillReader()
                    await("actual child terminal"){main("child terminal"){child.isFinishing||child.isDestroyed}}
                    SystemClock.sleep(320);snap(prefix+"-return");dump(prefix+"-return")
                    log.appendText("READER_RULE_PHYSICAL="+child.javaClass.simpleName+" PREDECESSOR=ReadBookActivity REVERSE_MOVE=PASS CANCEL_SAME_INSTANCE=PASS TERMINAL_RETURN=PASS\n")
                }
                try{
                    snap("paragraph-parent-before")
                    main("actual reader paragraph route"){reader.showParagraphRuleManage()}
                    val paragraph=page(ParagraphRuleManageActivity::class.java)
                    fun paragraphReady(){await("actual quiet paragraph rules"){hasTag(paragraph,"paragraph-rule:$paragraphId")&&!guarded(paragraph)}}
                    paragraphReady()
                    click(paragraph,"paragraph-rule:$paragraphId")
                    await("actual paragraph action dialog"){guarded(paragraph)&&windowText(ctx.getString(R.string.paragraph_rule_vars))}
                    clickWindow(ctx.getString(R.string.paragraph_rule_vars))
                    await("actual vars dialog"){guarded(paragraph)&&main("actual vars separate window"){
                        paragraph.supportFragmentManager.fragments.filterIsInstance<ComposeTextInputDialog>().any{it.dialog?.isShowing==true}
                    }&&windowText(ctx.getString(R.string.paragraph_rule_vars))}
                    back()
                    assertSame(paragraph,page(ParagraphRuleManageActivity::class.java))
                    paragraphReady()
                    log.appendText("PARAGRAPH_ACTUAL_MODAL_HANDOFF_AND_DISMISS=PASS\n")
                    physical("paragraph",paragraph,::paragraphReady)
                    snap("highlight-parent-before")
                    main("actual reader highlight route"){reader.showHighlightRuleManage()}
                    val highlight=page(HighlightRuleManageActivity::class.java)
                    fun highlightReady(){await("actual quiet filtered highlight rule"){hasTag(highlight,"highlight-rule:$highlightId")&&hasQuery(highlight,query)&&!guarded(highlight)}}
                    await("actual quiet highlight root"){hasTag(highlight,"highlight-rule:$highlightId")&&!guarded(highlight)}
                    clickWindow(ctx.getString(R.string.more_menu))
                    await("actual overflow popup guard"){guarded(highlight)&&windowText(ctx.getString(R.string.help))}
                    clickWindow(ctx.getString(R.string.help))
                    await("actual popup to help modal handoff"){guarded(highlight)&&main("actual help dialog"){
                        highlight.supportFragmentManager.fragments.filterIsInstance<ComposeConfirmDialog>().any{it.dialog?.isShowing==true}
                    }}
                    back()
                    assertSame(highlight,page(HighlightRuleManageActivity::class.java))
                    await("actual quiet highlight after menu/modal"){hasTag(highlight,"highlight-rule:$highlightId")&&!guarded(highlight)}
                    log.appendText("HIGHLIGHT_ACTUAL_POPUP_TO_MODAL_HANDOFF=PASS\n")
                    search(highlight,query)
                    // Existing row action clears focus and opens its real editor.
                    click(highlight,"highlight-rule:$highlightId")
                    page(HighlightRuleEditActivity::class.java)
                    back()
                    assertSame(highlight,page(HighlightRuleManageActivity::class.java))
                    highlightReady()
                    log.appendText("MATERIAL_SEARCH_IME_BACK_QUERY_EDITOR_RETURN=PASS\n")
                    physical("highlight",highlight,::highlightReady)
                    assertEquals(expectedParagraph,dao.all())
                    assertEquals(expectedHighlight,HighlightRules.store.all())
                    assertTrue(dao.enabledRuleIdsForBook(book.bookUrl).isEmpty())
                    check(offline()&&!BaseReadAloudService.isRun&&!AudioPlayService.isRun)
                    log.appendText("READER_SAME_INSTANCE_BOOK_POSITION_PRODUCER=PASS RULE_ROWS_UNCHANGED=PASS\n")
                }finally{
                    main("finish fixture rule child only"){
                        resumed.get()?.takeIf{it is ParagraphRuleManageActivity||it is HighlightRuleManageActivity||it is HighlightRuleEditActivity}?.finish()
                    }
                }
            }
            // Same actual search control on Miuix, not another physical claim.
            main("Miuix search fixture"){UiDesignPreferences.write(ctx,oldDesign.copy(engine=UiDesignEngine.MIUIX,glass=false))}
            assertEquals(UiDesignEngine.MIUIX,UiDesignPreferences.read(ctx).engine)
            val hiEntry=Intent(ctx,HighlightRuleManageActivity::class.java).putExtra("bookUrl",book.bookUrl)
            ActivityScenario.launch<HighlightRuleManageActivity>(hiEntry).use{
                val h=page(HighlightRuleManageActivity::class.java)
                await("actual Miuix quiet root"){hasTag(h,"highlight-rule:$highlightId")&&!guarded(h)}
                search(h,query)
            }
            log.appendText("MIUIX_SEARCH_FOCUS_IME_BACK_QUERY=PASS\n")
            main("eInk fallback fixture"){AppConfig.isEInkMode=true}
            val pEntry=Intent(ctx,ParagraphRuleManageActivity::class.java).putExtra("bookUrl",book.bookUrl)
            ActivityScenario.launch<ParagraphRuleManageActivity>(pEntry).use{
                val p=page(ParagraphRuleManageActivity::class.java)
                await("actual legacy eInk root"){hasTag(p,"paragraph-rule:$paragraphId")&&guarded(p)}
                back()
                await("actual eInk terminal"){main("eInk terminal"){p.isFinishing||p.isDestroyed}}
            }
            log.appendText("EINK_LEGACY_ROOT=PASS\nREADER_RULE_PHYSICAL_REPRESENTATIVES=2/2\n")
            assertEquals(expectedParagraph,dao.all())
            assertEquals(expectedHighlight,HighlightRules.store.all())
            check(offline())
        }finally{
            main("restore exact rule fixture config"){
                if(registered)app.unregisterActivityLifecycleCallbacks(tracker)
                AppConfig.textReadEngine=oldEngine;AppConfig.isEInkMode=oldEink;UiDesignPreferences.write(ctx,oldDesign)
                pref.edit().also{ed->keys.forEach{ed.remove(it)};saved.forEach{(k,v)->if(v is Boolean)ed.putBoolean(k,v)}}.commit()
                LocalConfig.edit().also{ed->helpKeys.forEach{ed.remove(it)};helpSaved.forEach{(k,v)->if(v is Int)ed.putInt(k,v)}}.commit()
            }
            if(oldIme=="null")shell("settings delete secure show_ime_with_hard_keyboard")
            else shell("settings put secure show_ime_with_hard_keyboard "+oldIme)
            assertEquals(oldIme,shell("settings get secure show_ime_with_hard_keyboard"))
            if(paragraphId>0)dao.get(paragraphId)?.let{check(it.name==query);dao.deleteWithRelations(it)}
            if(highlightInserted)HighlightRules.store.all().firstOrNull{it.id==highlightId}?.let{
                check(it.name==query&&!it.enabled&&it.bookUrl==book.bookUrl);HighlightRules.store.delete(highlightId)
            }
            assertEquals(originalParagraph,dao.all());assertEquals(originalHighlight,HighlightRules.store.all())
            appDb.bookChapterDao.getChapterList(book.bookUrl).forEach{BookHelp.delContent(book,it)}
            appDb.bookDao.getBook(book.bookUrl)?.let{check(it.bookUrl==expectedUrl);appDb.bookDao.delete(it)}
            check(appDb.bookDao.getBook(book.bookUrl)==null)
            check(!file.exists()||file.delete())
        }
        log.appendText("READER_RULE_OFFLINE_SCOPED_CLEANUP=PASS\n")
    }
}
