package io.legado.app.ui.book.character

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
                val id=dao.insertCharacter(BookCharacter(bookUrl=key,name=name,entityUuid=uuid))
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
                    await("actual loaded card quiet"){tagPresent(card,"role-profile-expand")&&!guarded(card)}
                    back()
                    assertSame(library,page(BookCharacterManageActivity::class.java))
                    await("library quiet reload"){!guarded(library)}

                    // Explicit quick-picker route used by the reader player.
                    // No voice selection or audition is requested. The actual
                    // dialog must receive Back, not the underlying Activity.
                    main("start exact synthetic quick-picker card") {
                        library.startActivity(Intent(library,BookCharacterCardActivity::class.java)
                            .putExtra(BookCharacterManageActivity.EXTRA_BOOK_URL,book.bookUrl)
                            .putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_BOOK_KEY,key)
                            .putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_ID,idA)
                            .putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_UUID,created.getValue(idA))
                            .putExtra(BookCharacterCardActivity.EXTRA_OPEN_VOICE_PICKER,true))
                    }
                    val quick=page(BookCharacterCardActivity::class.java,false)
                    await("actual quick-picker separate dialog and retained owner") {
                        guarded(quick)&&main("dialog focus"){!quick.hasWindowFocus()}&&windowText("角色配音")
                    }
                    back()
                    assertSame(quick,page(BookCharacterCardActivity::class.java))
                    await("quick picker released actual card to platform"){!guarded(quick)}
                    back()
                    assertSame(library,page(BookCharacterManageActivity::class.java))
                    await("library quiet after quick card"){!guarded(library)}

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
}
