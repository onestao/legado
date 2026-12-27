package io.legado.app.ui.book.character

import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import android.view.InputDevice
import android.view.MotionEvent
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.help.book.BookHelp
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.TextReadEnginePolicy
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.model.localBook.LocalBook
import io.legado.app.service.AudioPlayService
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.utils.FileDoc
import io.legado.app.utils.defaultSharedPreferences
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.BookCharacterRelation
import io.legado.app.help.book.BookIdentity
import io.legado.app.help.config.AppConfig
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Actual Activity windows and system Back key on an explicitly disposable
 * offline emulator. This is root-owner/modal/terminal proof, not a physical
 * edge-animation or cast-operation claim. No AI request, speech audition,
 * account, actual book or real user's data. All database operations concern
 * freshly checked, unique fixture identities only.
 */
@RunWith(AndroidJUnit4::class)
class CharacterRoleBackDeviceTest {
    private val inst=InstrumentationRegistry.getInstrumentation()
    private val ctx=inst.targetContext
    private val resumed=AtomicReference<Activity?>()
    private val stopped=AtomicReference<Activity?>()
    private val started=AtomicReference<Activity?>()

    private fun <T> main(label:String, block:()->T):T {
        val task=FutureTask(Callable { block() })
        check(Handler(Looper.getMainLooper()).post(task))
        try { return task.get(6,TimeUnit.SECONDS) }
        catch(t:Throwable) { task.cancel(true); throw AssertionError("Role fixture main: $label",t) }
    }

    private fun await(label:String, condition:()->Boolean) {
        val deadline=SystemClock.uptimeMillis()+15_000L
        while(SystemClock.uptimeMillis()<deadline) {
            if(condition()) return
            SystemClock.sleep(100)
        }
        fail("Actual role fixture did not reach $label")
    }

    private fun offline():Boolean {
        val pipes=inst.uiAutomation.executeShellCommandRw("/system/bin/sh")
        val task=FutureTask<Boolean> {
            val script="set -eu\n" +
                "airplane=\$(settings get global airplane_mode_on)\n" +
                "route4=\$(ip -4 route show default)\n" +
                "route6=\$(ip -6 route show default)\n" +
                "test \"\$airplane\" = 1\n" +
                "test -z \"\$route4\"\n" +
                "test -z \"\$route6\"\n" +
                "printf 'ROLE_OFFLINE_OK\\n'\n"
            ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use {
                it.write(script.toByteArray(Charsets.UTF_8))
            }
            ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use {
                val bytes=ByteArray(32)
                var n=0
                while(n<bytes.size) {
                    val count=it.read(bytes,n,bytes.size-n)
                    if(count<0) break
                    if(count==0) continue
                    n+=count
                }
                n<bytes.size && String(bytes,0,n,Charsets.UTF_8)=="ROLE_OFFLINE_OK\n"
            }
        }
        try {
            Thread(task,"role-offline-proof").apply{isDaemon=true;start()}
            return task.get(10,TimeUnit.SECONDS)
        } finally {
            task.cancel(true)
            pipes.forEach{runCatching{it.close()}}
        }
    }

    private fun roots(view:View):List<ViewRootForTest> = buildList {
        if(view is ViewRootForTest) add(view)
        if(view is ViewGroup) for(i in 0 until view.childCount) addAll(roots(view.getChildAt(i)))
    }
    private fun nodes(activity:Activity, unmerged:Boolean=true)=roots(activity.window.decorView)
        .flatMap{it.semanticsOwner.getAllSemanticsNodes(unmerged)}
    private fun tagPresent(activity:Activity,tag:String)=main("real tag $tag") {
        nodes(activity).any{it.config.getOrNull(SemanticsProperties.TestTag)==tag}
    }
    private fun clickTag(activity:Activity,tag:String) {
        await("actual tag $tag"){tagPresent(activity,tag)}
        main("actual click $tag") {
            val n=nodes(activity).first{it.config.getOrNull(SemanticsProperties.TestTag)==tag}
            assertTrue(checkNotNull(n.config.getOrNull(SemanticsActions.OnClick)?.action).invoke())
        }
    }
    private fun touchVisibleTag(activity:Activity, tag:String) {
        await("actual touch tag $tag"){tagPresent(activity,tag)}
        val point=main("actual independent touch bounds $tag") {
            val node=nodes(activity).single{it.config.getOrNull(SemanticsProperties.TestTag)==tag}
            assertNotNull(node.config.getOrNull(SemanticsActions.OnClick))
            val rect=node.boundsInWindow
            val minimum=48f*activity.resources.displayMetrics.density-1f
            assertTrue("Independent 48dp target width",rect.width>=minimum)
            assertTrue("Independent 48dp target height",rect.height>=minimum)
            val screen=IntArray(2);val window=IntArray(2)
            activity.window.decorView.getLocationOnScreen(screen)
            activity.window.decorView.getLocationInWindow(window)
            (rect.center.x+screen[0]-window[0]) to (rect.center.y+screen[1]-window[1])
        }
        val down=SystemClock.uptimeMillis()
        fun send(action:Int):Boolean {
            val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,point.first,point.second,0)
            event.source=InputDevice.SOURCE_TOUCHSCREEN
            return try { inst.uiAutomation.injectInputEvent(event,true) } finally { event.recycle() }
        }
        assertTrue("Actual role action DOWN rejected",send(MotionEvent.ACTION_DOWN))
        var released=false
        try {
            SystemClock.sleep(40)
            assertTrue("Actual role action UP rejected",send(MotionEvent.ACTION_UP))
            released=true
        } finally { if(!released) send(MotionEvent.ACTION_CANCEL) }
    }

    private fun hasText(activity:Activity,value:String)=main("actual text") {
        nodes(activity).any{n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any{it.text==value}}
    }
    private fun first(node:AccessibilityNodeInfo?,match:(AccessibilityNodeInfo)->Boolean):AccessibilityNodeInfo? {
        if(node==null)return null
        if(node.isVisibleToUser && match(node))return node
        for(i in 0 until node.childCount)first(node.getChild(i),match)?.let{return it}
        return null
    }
    private fun windowText(value:String)=first(inst.uiAutomation.rootInActiveWindow) {
        it.text?.toString()==value || it.contentDescription?.toString()==value
    }!=null
    private fun clickWindowText(value:String) {
        await("visible action $value"){windowText(value)}
        var node=first(inst.uiAutomation.rootInActiveWindow) {
            it.text?.toString()==value || it.contentDescription?.toString()==value
        }
        var clicked=false
        while(node!=null) {
            if(node.isClickable&&node.isEnabled) {
                clicked=node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                if(clicked)break
            }
            node=node.parent
        }
        assertTrue("Actual window action $value",clicked)
    }
    private fun back() {
        val task=FutureTask<Boolean>{
            val down=SystemClock.uptimeMillis()
            for(action in intArrayOf(KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP)) {
                if(!inst.uiAutomation.injectInputEvent(KeyEvent(down,SystemClock.uptimeMillis(),action,
                        KeyEvent.KEYCODE_BACK,0),true))return@FutureTask false
            }
            true
        }
        try {
            Thread(task,"role-system-back").apply{isDaemon=true;start()}
            assertTrue("Actual system Back input",task.get(6,TimeUnit.SECONDS))
        } finally { task.cancel(true) }
    }
    private fun guarded(activity:ComponentActivity)=main("actual Back owner") {
        activity.onBackPressedDispatcher.hasEnabledCallbacks()
    }
    private fun <T:ComponentActivity> page(type:Class<T>,focus:Boolean=true):T {
        var seen:T?=null
        await(type.simpleName) {
            seen=main("actual role window") {
                resumed.get()?.takeIf{type.isInstance(it)&&!it.isFinishing&&!it.isDestroyed&&(!focus||it.hasWindowFocus())}
                    ?.let{type.cast(it)}
            }
            seen!=null
        }
        return checkNotNull(seen)
    }

    @Test fun actualRoleRootsQuickPickerDirtyRelationAndCastingEntry() {
        require(ctx.packageName=="io.legado.app.tts.test"&&ctx.applicationInfo.uid==android.os.Process.myUid())
        require(InstrumentationRegistry.getArguments().getString("role_back_fixture")=="disposable-emulator-only")
        require(Build.VERSION.SDK_INT>=34&&(Build.FINGERPRINT.lowercase().contains("generic")||Build.MODEL.lowercase().contains("sdk")))
        check(offline())
        check(ReadBook.book==null&&!BaseReadAloudService.isRun)
        val token=UUID.randomUUID().toString()
        val book=Book(bookUrl="role-back-fixture:$token",name="角色返航测试 $token",author="fixture-only")
        val key=BookIdentity.key(book)
        val dao=appDb.bookCharacterDao
        check(appDb.bookDao.getBook(book.bookUrl)==null&&dao.characters(key).isEmpty()&&dao.relations(key).isEmpty())
        check(dao.characters(book.bookUrl).isEmpty()&&dao.relations(book.bookUrl).isEmpty())
        val created=linkedMapOf<Long,String>()
        var relationId=0L
        var bookInserted=false
        val oldEink=AppConfig.isEInkMode
        val app=ctx.applicationContext as Application
        val tracker=object:Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a:Activity,b:Bundle?) {}
            override fun onActivityStarted(a:Activity) {started.set(a)}
            override fun onActivityResumed(a:Activity) {resumed.set(a)}
            override fun onActivityPaused(a:Activity) {resumed.compareAndSet(a,null)}
            override fun onActivityStopped(a:Activity) {stopped.set(a)}
            override fun onActivitySaveInstanceState(a:Activity,b:Bundle) {}
            override fun onActivityDestroyed(a:Activity) {resumed.compareAndSet(a,null)}
        }
        main("register lifecycle") {app.registerActivityLifecycleCallbacks(tracker);AppConfig.isEInkMode=false}
        try {
            appDb.bookDao.insert(book);bookInserted=true
            fun seed(name:String):Long {
                val uuid=BookCharacter.newEntityUuid()
                val id=dao.insertCharacter(BookCharacter(bookUrl=key,name=name,entityUuid=uuid,
                    identity="合成角色身份",biography="合成角色生平",roleLevelSource=BookCharacter.ROLE_LEVEL_SOURCE_MANUAL))
                check(id>0);created[id]=uuid
                return id
            }
            val idA=seed("测试角色甲")
            val idB=seed("测试角色乙")
            relationId=dao.insertRelation(BookCharacterRelation(bookUrl=key,fromCharacterId=idA,toCharacterId=idB,relationName="已确认关系"))
            check(relationId>0)
            val expectedCharacters=dao.characters(key)
            val expectedRelations=dao.relations(key)
            assertEquals(2,expectedCharacters.size)
            assertEquals(1,expectedRelations.size)
            val entry=Intent(ctx,BookCharacterManageActivity::class.java)
                .putExtra(BookCharacterManageActivity.EXTRA_BOOK_URL,book.bookUrl)
            ActivityScenario.launch<BookCharacterManageActivity>(entry).use {
                try {
                    val library=page(BookCharacterManageActivity::class.java)
                    await("library migration and quiet dispatcher"){tagPresent(library,"role-library-row:$idA")&&!guarded(library)}
                    clickTag(library,"role-library-row:$idA")
                    val card=page(BookCharacterCardActivity::class.java)
                    await("actual loaded card quiet"){tagPresent(card,"role-profile-expand")&&
                        tagPresent(card,"role-profile-voice")&&!guarded(card)}
                    assertTrue(hasText(card,"普通角色 · 手动"))
                    assertFalse(tagPresent(card,"role-profile-details"))
                    clickTag(card,"role-profile-expand")
                    await("actual progressive profile"){
                        tagPresent(card,"role-profile-details")&&hasText(card,"合成角色生平")}
                    assertFalse(hasText(card,"未填写"))
                    clickTag(card,"role-profile-expand")
                    await("actual profile collapsed"){!tagPresent(card,"role-profile-details")}
                    back()
                    assertSame(library,page(BookCharacterManageActivity::class.java))
                    await("library quiet reload"){!guarded(library)}

                    // Set the real local search and tap the independent
                    // 48dp voice action; no synthetic Intent or audition.
                    main("actual role library query") {
                        val field=nodes(library).single { it.config.getOrNull(SemanticsActions.SetText)?.action!=null }
                        assertTrue(checkNotNull(field.config.getOrNull(SemanticsActions.SetText)?.action)
                            .invoke(AnnotatedString("测试角色甲")))
                    }
                    await("actual query filtered roles"){tagPresent(library,"role-library-row:$idA")&&
                        !tagPresent(library,"role-library-row:$idB")}
                    touchVisibleTag(library,"role-library-voice:$idA")
                    val quick=page(BookCharacterCardActivity::class.java,false)
                    await("actual quick-picker separate dialog and retained owner") {
                        guarded(quick)&&main("dialog focus"){!quick.hasWindowFocus()}&&windowText("角色配音")
                    }
                    assertEquals(book.bookUrl,quick.intent.getStringExtra(BookCharacterManageActivity.EXTRA_BOOK_URL))
                    assertEquals(key,quick.intent.getStringExtra(BookCharacterManageActivity.EXTRA_CHARACTER_BOOK_KEY))
                    assertEquals(idA,quick.intent.getLongExtra(BookCharacterManageActivity.EXTRA_CHARACTER_ID,0L))
                    assertEquals(created.getValue(idA),quick.intent.getStringExtra(BookCharacterManageActivity.EXTRA_CHARACTER_UUID))
                    back()
                    assertSame(quick,page(BookCharacterCardActivity::class.java))
                    await("quick picker released actual card to platform"){!guarded(quick)}
                    back()
                    assertSame(library,page(BookCharacterManageActivity::class.java))
                    await("library quiet after quick card"){!guarded(library)&&
                        tagPresent(library,"role-library-row:$idA")&&!tagPresent(library,"role-library-row:$idB")}
                    assertTrue(main("role query retained"){nodes(library).any{
                        it.config.getOrNull(SemanticsProperties.EditableText)?.text=="测试角色甲"}})

                    clickTag(library,"role-library-relations")
                    val relations=page(BookCharacterRelationActivity::class.java)
                    await("real relation root"){hasText(relations,"添加关系")&&!guarded(relations)}
                    back()
                    assertSame(library,page(BookCharacterManageActivity::class.java))
                    await("library quiet after relation"){!guarded(library)}

                    // Real modern casting entry is the existing guarded
                    // KnowledgeImportActivity, not the private legacy cast
                    // methods. Wait for local source state; never execute cast.
                    clickTag(library,"role-library-batch")
                    val casting=page(KnowledgeImportActivity::class.java)
                    await("real casting source and owner"){hasText(casting,book.name)&&guarded(casting)}
                    back()
                    assertSame(library,page(BookCharacterManageActivity::class.java))
                    await("library quiet after casting entry"){!guarded(library)}
                    assertEquals(expectedCharacters,dao.characters(key))
                    assertEquals(expectedRelations,dao.relations(key))
                    back()
                    await("actual quiet library terminal"){main("library finished"){library.isFinishing||library.isDestroyed}}
                    check(offline())
                } finally {
                    main("finish only fixture child") {
                        resumed.get()?.takeUnless{it is BookCharacterManageActivity}?.takeIf{
                            it is BookCharacterCardActivity || it is BookCharacterRelationActivity || it is KnowledgeImportActivity
                        }?.finish()
                    }
                }
            }
            // Standalone actual relation lifecycle exercise; the earlier
            // library→relation quiet system return used its real predecessor.
            // A direct ActivityScenario lets us prove actual STOP/START without
            // relaunching a replacement task or injecting a fake callback.
            val relationEntry=Intent(ctx,BookCharacterRelationActivity::class.java)
                .putExtra(BookCharacterManageActivity.EXTRA_BOOK_URL,book.bookUrl)
                .putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_BOOK_KEY,key)
            ActivityScenario.launch<BookCharacterRelationActivity>(relationEntry).use { scenario ->
                val relations=page(BookCharacterRelationActivity::class.java)
                await("actual relation root before lifecycle exercise"){hasText(relations,"添加关系")&&!guarded(relations)}
                clickWindowText("添加关系")
                await("actual inline dirty editor owner"){hasText(relations,"关系名称")&&guarded(relations)}
                val draft="未保存关系 $token"
                main("set actual visible relation name") {
                    val fields=nodes(relations).filter{it.config.getOrNull(SemanticsActions.SetText)?.action!=null}
                        .sortedBy{it.boundsInRoot.top}
                    assertTrue(fields.isNotEmpty())
                    assertTrue(checkNotNull(fields.first().config.getOrNull(SemanticsActions.SetText)?.action)
                        .invoke(AnnotatedString(draft)))
                }
                await("real edited text") {main("edited text readback"){
                    nodes(relations).any{it.config.getOrNull(SemanticsProperties.EditableText)?.text==draft}
                }}
                stopped.set(null);started.set(null)
                scenario.moveToState(Lifecycle.State.CREATED)
                assertSame("actual stopped relation instance",relations,stopped.get())
                scenario.moveToState(Lifecycle.State.RESUMED)
                assertSame("actual restarted relation instance",relations,started.get())
                assertSame(relations,page(BookCharacterRelationActivity::class.java))
                await("same dirty draft after real STOP/START"){guarded(relations)&&main("draft after resume"){
                    nodes(relations).any{it.config.getOrNull(SemanticsProperties.EditableText)?.text==draft}
                }}
                // STOP/START must not reorder the root terminal callback above
                // the already-mounted inline editor's CharacterBackHandler.
                // Existing CharacterBackHandler must win over the Activity
                // guard and show its actual dirty discard dialog.
                back()
                await("dirty relation discard confirmation"){windowText("放弃未保存的关系修改？")}
                back() // Cancel the discard dialog; retain exact draft.
                assertSame(relations,page(BookCharacterRelationActivity::class.java))
                await("canceled discard preserves draft"){guarded(relations)&&main("draft retained"){
                    nodes(relations).any{it.config.getOrNull(SemanticsProperties.EditableText)?.text==draft}
                }}
                back()
                await("second discard confirmation"){windowText("放弃未保存的关系修改？")}
                clickWindowText("放弃")
                await("inline editor closed, quiet graph released"){!guarded(relations)&&!hasText(relations,"关系名称")}
                back()
                await("actual relation quiet terminal"){main("relation finished"){relations.isFinishing||relations.isDestroyed}}
            }
            // Same synthetic role list with eInk explicitly enabled retains
            // BaseActivity's legacy terminal owner even when otherwise quiet.
            main("enable eInk role fallback"){AppConfig.isEInkMode=true}
            ActivityScenario.launch<BookCharacterManageActivity>(entry).use {
                val fallback=page(BookCharacterManageActivity::class.java)
                await("eInk loaded role root legacy owner"){tagPresent(fallback,"role-library-row:$idA")&&guarded(fallback)}
                back()
                await("eInk actual terminal"){main("eInk finished"){fallback.isFinishing||fallback.isDestroyed}}
            }
            assertEquals(expectedCharacters,dao.characters(key))
            assertEquals(expectedRelations,dao.relations(key))
            check(offline())
        } finally {
            main("restore role fixture config"){app.unregisterActivityLifecycleCallbacks(tracker);AppConfig.isEInkMode=oldEink}
            if(relationId>0) dao.getRelation(relationId)?.let{
                check(it.bookUrl==key&&it.fromCharacterId in created&&it.toCharacterId in created)
                dao.deleteRelation(it)
            }
            created.forEach{(id,uuid)->dao.getCharacter(id)?.let{
                check(it.bookUrl==key&&it.entityUuid==uuid)
                dao.deleteCharacter(it)
            }}
            if(bookInserted) appDb.bookDao.getBook(book.bookUrl)?.let{
                check(BookIdentity.key(it)==key)
                appDb.bookDao.delete(it)
            }
            check(appDb.bookDao.getBook(book.bookUrl)==null&&dao.characters(key).isEmpty()&&dao.relations(key).isEmpty())
        }
    }

    /**
     * Separate actual Android OS-edge proof for three quiet roots. The library
     * predecessor is an actual native reader of a fresh local TXT fixture;
     * its production entry handler is invoked (not a simulated menu tap).
     * Card/relation entry uses their actual Compose actions. Whole-display
     * held PNG and WM proto require independent review, not PixelCopy.
     */
    @Test fun actualQuietRolePhysicalCrossActivityCancelAndCommit() {
        require(ctx.packageName=="io.legado.app.tts.test"&&ctx.applicationInfo.uid==android.os.Process.myUid())
        require(InstrumentationRegistry.getArguments().getString("role_physical_fixture")=="disposable-emulator-only")
        require(Build.VERSION.SDK_INT>=34&&(Build.FINGERPRINT.lowercase().contains("generic")||Build.MODEL.lowercase().contains("sdk")))
        assertEquals(2,Settings.Secure.getInt(ctx.contentResolver,"navigation_mode",-1))
        assertTrue(android.animation.ValueAnimator.areAnimatorsEnabled())
        check(offline())
        check(ReadBook.book==null&&!BaseReadAloudService.isRun&&!AudioPlayService.isRun)
        val out=File(ctx.filesDir,"visual-device-instrumentation/predictive-role")
        check(!out.exists()&&out.mkdirs())
        val log=File(out,"metrics.txt")
        log.writeText("sdk="+Build.VERSION.SDK_INT+" navigation_mode=2 source=GLOBAL_TOUCHSCREEN\n")
        fun <T> bounded(label:String,block:()->T):T {
            val task=FutureTask(Callable{block()})
            Thread(task,"role-physical-"+label).apply{isDaemon=true;start()}
            try{return task.get(6,TimeUnit.SECONDS)}
            catch(f:ExecutionException){throw(f.cause?:f)}
            catch(_:TimeoutException){task.cancel(true);throw AssertionError("Role physical deadline: "+label)}
        }
        fun snap(name:String):Pair<Int,Int> = bounded("screen") {
            val bitmap=checkNotNull(inst.uiAutomation.takeScreenshot())
            try {
                File(out,name+".png").outputStream().use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
                bitmap.width to bitmap.height
            }finally{bitmap.recycle()}
        }
        fun dump(name:String)=bounded("window-dump") {
            val pipe=inst.uiAutomation.executeShellCommand("dumpsys window --proto")
            ParcelFileDescriptor.AutoCloseInputStream(pipe).use{input->
                File(out,name+"-window.pb").outputStream().use{output->
                    val buffer=ByteArray(8192);var total=0
                    while(true){
                        val n=input.read(buffer);if(n<0)break
                        total+=n;check(total<=16*1024*1024)
                        output.write(buffer,0,n)
                    }
                    check(total>0)
                }
            }
        }
        fun gesture(w:Int,h:Int,terminal:Int,reverseHeld:(()->Unit)?=null,held:()->Unit) {
            val down=SystemClock.uptimeMillis();val y=h/2f;var last=1;var finished=false
            fun send(action:Int,x:Int) {
                assertTrue("Real role OS touch rejected "+action,bounded("touch"){
                    val e=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x.toFloat(),y,0)
                    e.source=InputDevice.SOURCE_TOUCHSCREEN
                    try{inst.uiAutomation.injectInputEvent(e,true)}finally{e.recycle()}
                })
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
        val pref=ctx.defaultSharedPreferences
        val keys=listOf(PreferKey.syncBookProgress,PreferKey.syncBookProgressPlus)
        val saved=pref.all.filterKeys{it in keys}
        val helpKeys=listOf("readHelpVersion","readMenuHelpVersion")
        val helpSaved=LocalConfig.all.filterKeys{it in helpKeys}
        val oldEngine=AppConfig.textReadEngine
        val oldEink=AppConfig.isEInkMode
        val oldDesign=UiDesignPreferences.read(ctx)
        val app=ctx.applicationContext as Application
        val tracker=object:Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a:Activity,b:Bundle?) {}
            override fun onActivityStarted(a:Activity) {started.set(a)}
            override fun onActivityResumed(a:Activity) {resumed.set(a)}
            override fun onActivityPaused(a:Activity) {resumed.compareAndSet(a,null)}
            override fun onActivityStopped(a:Activity) {stopped.set(a)}
            override fun onActivitySaveInstanceState(a:Activity,b:Bundle) {}
            override fun onActivityDestroyed(a:Activity) {resumed.compareAndSet(a,null)}
        }
        val file=File.createTempFile("role-physical-fixture-",".txt",ctx.cacheDir)
        val marker="Synthetic role holder"
        file.writeText("Chapter 1\n"+(marker+" 甲乙丙丁戊己庚辛。\n").repeat(120))
        val uri=Uri.fromFile(file)
        val expectedUrl=FileDoc.fromUri(uri,false).toString()
        val book=try {
            check(appDb.bookDao.getBook(expectedUrl)==null)
            LocalBook.importFile(uri).also{check(it.bookUrl==expectedUrl)}
        }catch(t:Throwable){
            // No authority to delete any unexpected database identity when
            // import itself failed. A failed fixture is never cleanup PASS.
            file.delete();throw t
        }
        val key=BookIdentity.key(book)
        val dao=appDb.bookCharacterDao
        val created=linkedMapOf<Long,String>()
        var relationId=0L
        var registered=false
        try {
            check(dao.characters(key).isEmpty()&&dao.relations(key).isEmpty())
            check(dao.characters(book.bookUrl).isEmpty()&&dao.relations(book.bookUrl).isEmpty())
            main("actual physical reader fixture config") {
                app.registerActivityLifecycleCallbacks(tracker);registered=true
                pref.edit().putBoolean(PreferKey.syncBookProgress,false).putBoolean(PreferKey.syncBookProgressPlus,false).commit()
                LocalConfig.edit().putInt("readHelpVersion",1).putInt("readMenuHelpVersion",1).commit()
                AppConfig.textReadEngine=TextReadEnginePolicy.NATIVE;AppConfig.isEInkMode=false
                UiDesignPreferences.write(ctx,oldDesign.copy(glass=false))
            }
            fun seed(name:String):Long{
                val uuid=BookCharacter.newEntityUuid()
                val id=dao.insertCharacter(BookCharacter(bookUrl=key,name=name,entityUuid=uuid))
                check(id>0);created[id]=uuid;return id
            }
            val idA=seed("角色物理返回甲")
            val idB=seed("角色物理返回乙")
            relationId=dao.insertRelation(BookCharacterRelation(bookUrl=key,fromCharacterId=idA,toCharacterId=idB,relationName="物理验证关系"))
            check(relationId>0)
            val expectedCharacters=dao.characters(key)
            val expectedRelations=dao.relations(key)
            assertEquals(2,expectedCharacters.size);assertEquals(1,expectedRelations.size)
            val entry=Intent(ctx,ReadBookActivity::class.java).putExtra("bookUrl",book.bookUrl)
                .putExtra("inBookshelf",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ActivityScenario.launch<ReadBookActivity>(entry).use {
                val reader=page(ReadBookActivity::class.java)
                await("actual local reader text and focus"){main("reader text"){
                    ReadBook.book?.bookUrl==book.bookUrl&&ReadBook.curTextChapter?.isCompleted==true&&
                        ReadBook.curTextChapter?.pages?.any{p->p.text.contains(marker)}==true&&
                        reader.findViewById<View>(R.id.read_view)?.isShown==true&&reader.hasWindowFocus()
                }}
                val pos=main("reader fixture position"){ReadBook.durChapterIndex to ReadBook.durChapterPos}
                val source=main("native reader producer"){checkNotNull(reader.findViewById<View>(R.id.read_view))}
                fun stillReader(){
                    assertSame(reader,page(ReadBookActivity::class.java))
                    assertTrue(main("reader identity and text position after role"){
                        ReadBook.book?.bookUrl==book.bookUrl&&pos==(ReadBook.durChapterIndex to ReadBook.durChapterPos)&&
                            reader.findViewById<View>(R.id.read_view)===source&&source.isShown&&
                            ReadBook.curTextChapter?.pages?.any{p->p.text.contains(marker)}==true
                    })
                }
                fun quiet(a:ComponentActivity){await("actual quiet "+a.javaClass.simpleName){!guarded(a)}}
                fun proof(prefix:String,child:ComponentActivity,parent:ComponentActivity,parentReady:()->Unit,ready:()->Unit) {
                    quiet(child);ready()
                    val (w,h)=snap(prefix+"-before");check(w>0&&h>w);dump(prefix+"-before")
                    gesture(w,h,MotionEvent.ACTION_CANCEL,
                        reverseHeld={snap(prefix+"-reversed");dump(prefix+"-reversed")}){snap(prefix+"-held");dump(prefix+"-held")}
                    assertSame(child,page(child.javaClass));quiet(child);ready()
                    SystemClock.sleep(320);snap(prefix+"-cancelled");dump(prefix+"-cancelled")
                    gesture(w,h,MotionEvent.ACTION_UP){snap(prefix+"-commit-held");dump(prefix+"-commit-held")}
                    assertSame(parent,page(parent.javaClass))
                    await("child terminal after real commit"){main("actual role finished"){child.isFinishing||child.isDestroyed}}
                    parentReady()
                    SystemClock.sleep(320);snap(prefix+"-return");dump(prefix+"-return")
                    log.appendText("A4_PHYSICAL="+child.javaClass.simpleName+" PREDECESSOR="+parent.javaClass.simpleName+" REVERSE_MOVE=PASS CANCEL_SAME_INSTANCE=PASS TERMINAL_RETURN=PASS\n")
                }
                try {
                    // First two leaves share this same actual populated library.
                    // Library's own physical case follows their completed returns.
                    snap("role-library-parent-before")
                    main("production reader role entry"){reader.openBookCharacters()}
                    val library=page(BookCharacterManageActivity::class.java)
                    fun libraryReady(){await("loaded actual role library"){tagPresent(library,"role-library-row:$idA")&&!guarded(library)}}
                    libraryReady()
                    snap("role-card-parent-before")
                    clickTag(library,"role-library-row:$idA")
                    val card=page(BookCharacterCardActivity::class.java)
                    proof("role-card",card,library,::libraryReady){
                        await("loaded profile actual role"){tagPresent(card,"role-profile-expand")&&!guarded(card)}
                    }
                    libraryReady()
                    snap("role-relation-parent-before")
                    clickTag(library,"role-library-relations")
                    val relations=page(BookCharacterRelationActivity::class.java)
                    proof("role-relation",relations,library,::libraryReady){
                        await("loaded relation graph"){hasText(relations,"添加关系")&&!guarded(relations)}
                    }
                    libraryReady()
                    proof("role-library",library,reader,::stillReader){libraryReady()}
                    stillReader()
                    assertEquals(expectedCharacters,dao.characters(key))
                    assertEquals(expectedRelations,dao.relations(key))
                    check(!BaseReadAloudService.isRun&&!AudioPlayService.isRun&&offline())
                    log.appendText("A4_READER_SAME_INSTANCE_BOOK_POSITION_PRODUCER=PASS A4_SYNTHETIC_ROWS_UNCHANGED=PASS\n")
                }finally{
                    main("finish exact role fixture child only"){
                        resumed.get()?.takeIf{a->a is BookCharacterManageActivity||a is BookCharacterCardActivity||a is BookCharacterRelationActivity}?.finish()
                    }
                }
            }
            log.appendText("A4_PHYSICAL_REPRESENTATIVES=3/3\n")
        }finally{
            main("restore exact role physical config"){
                if(registered)app.unregisterActivityLifecycleCallbacks(tracker)
                AppConfig.textReadEngine=oldEngine;AppConfig.isEInkMode=oldEink;UiDesignPreferences.write(ctx,oldDesign)
                pref.edit().also{ed->keys.forEach{ed.remove(it)};saved.forEach{(k,v)->if(v is Boolean)ed.putBoolean(k,v)}}.commit()
                LocalConfig.edit().also{ed->helpKeys.forEach{ed.remove(it)};helpSaved.forEach{(k,v)->if(v is Int)ed.putInt(k,v)}}.commit()
            }
            if(relationId>0)dao.getRelation(relationId)?.let{
                check(it.bookUrl==key&&it.fromCharacterId in created&&it.toCharacterId in created);dao.deleteRelation(it)
            }
            created.forEach{(id,uuid)->dao.getCharacter(id)?.let{
                check(it.bookUrl==key&&it.entityUuid==uuid);dao.deleteCharacter(it)
            }}
            check(dao.characters(key).isEmpty()&&dao.relations(key).isEmpty())
            appDb.bookChapterDao.getChapterList(book.bookUrl).forEach{BookHelp.delContent(book,it)}
            appDb.bookDao.getBook(book.bookUrl)?.let{
                check(BookIdentity.key(it)==key);appDb.bookDao.delete(it)
            }
            check(appDb.bookDao.getBook(book.bookUrl)==null)
            check(!file.exists()||file.delete())
        }
        log.appendText("A4_OFFLINE_SCOPED_CLEANUP=PASS\n")
    }
}
