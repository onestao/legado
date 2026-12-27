package io.legado.app.ui.book.character

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.legado.app.BuildConfig
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.entities.ReadAloudSpeakerGroup
import io.legado.app.data.entities.ReadAloudSpeakerGroupItem
import io.legado.app.help.character.BookCharacterIdentityMigrator
import io.legado.app.help.knowledge.KnowledgeStore
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechRouteAvailability
import io.legado.app.help.readaloud.speech.SpeechVoiceGroupRepository
import io.legado.app.model.ReadBook
import io.legado.app.service.AudioPlayService
import io.legado.app.service.BaseReadAloudService
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Real role-library entry, actual CASTING screen and Room writes on a disposable
 * offline guest only. Declared synthetic HTTP metadata, no synthesis/AI call. */
@RunWith(AndroidJUnit4::class)
class KnowledgeCastingUiDeviceTest {
    private val inst=InstrumentationRegistry.getInstrumentation()
    private val context=inst.targetContext
    private val automation=inst.uiAutomation
    private val args=InstrumentationRegistry.getArguments()
    private val owner=args.getString("casting_ui_owner").orEmpty()
    private val ownerRoot=context.dataDir.canonicalFile
    private val filesRoot=context.filesDir.canonicalFile
    private val marker=File(ownerRoot,"knowledge-casting-ui-fixture-owner")
    private val output=File(filesRoot,"knowledge-casting-ui-target")
    // Fixed-enum diagnostic only: no raw exception messages, stacks, role
    // data, credentials, paths, or UI dumps may be written on failure.
    private enum class Phase {
        OFFLINE_PREFLIGHT, OUTPUT_CREATE, FRESH_DATA, LOOPBACK_SETUP, BOOK_SEED, CATALOG_SEED,
        ROLE_SEED, LIBRARY_LAUNCH, LIBRARY_READY, CAST_ENTRY, CAST_OWNER,
        GROUP_INITIAL, GROUP_DESELECT, GROUP_RESELECT, PREVIEW_REQUEST, PREVIEW_READY,
        PREVIEW_SELECTION, PREVIEW_DB, PREVIEW_CAPTURE, APPLY_OPEN, APPLY_CONFIRM, APPLY_RESULT,
        APPLY_DB, APPLY_CAPTURE, UNDO_OPEN, UNDO_PREVIEW_CAPTURE, UNDO_CONFIRM, UNDO_RESULT,
        UNDO_DB, UNDO_CAPTURE, NO_SYNTHESIS, CLEANUP_ACTIVITY, CLEANUP_DATA, CLEANUP_OFFLINE,
        RESULT_WRITE
    }
    private enum class FailureKind { ASSERTION, PRECONDITION, INTERRUPTED, TIMEOUT, EXCEPTION, ERROR }
    private enum class CleanupState { NOT_STARTED, IN_PROGRESS, PASS, FAILED }
    private var phase=Phase.OFFLINE_PREFLIGHT
    private var failure:Pair<Phase,FailureKind>?=null
    private var cleanupState=CleanupState.NOT_STARTED
    private var outputOwned=false

    private fun rememberFailure(t:Throwable) {
        if(failure!=null)return
        val kind=when(t){
            is InterruptedException -> FailureKind.INTERRUPTED
            is TimeoutException -> FailureKind.TIMEOUT
            is AssertionError -> FailureKind.ASSERTION
            is IllegalArgumentException,is IllegalStateException -> FailureKind.PRECONDITION
            is Exception -> FailureKind.EXCEPTION
            else -> FailureKind.ERROR
        }
        failure=phase to kind
    }

    private fun writeOwnedFailureReceipt(){
        requireOwner()
        if(!outputOwned){
            // Never open or replace a pre-existing output directory.
            check(!output.exists()&&output.mkdirs());outputOwned=true
        }
        check(output.isDirectory&&output.canonicalFile==output.absoluteFile)
        val target=File(output,"failure-stage.json")
        check(target.canonicalFile==target.absoluteFile&&target.createNewFile())
        val (failedPhase,kind)=checkNotNull(failure)
        target.writeText(JSONObject().put("phase",failedPhase.name)
            .put("failureKind",kind.name).put("cleanupState",cleanupState.name).toString(2))
        requireOwner()
    }

    private fun requireOwner() {
        check(BuildConfig.DEBUG&&context.packageName=="io.legado.app.tts.test"&&
            context.applicationInfo.uid==android.os.Process.myUid())
        check(args.getString("casting_ui_fixture")=="disposable-emulator-only")
        check(Build.VERSION.SDK_INT==36&&Build.FINGERPRINT==args.getString("casting_ui_fingerprint")&&
            (Build.FINGERPRINT.contains("sdk_gphone",true)||Build.FINGERPRINT.contains("generic",true)))
        check(context.dataDir.canonicalFile==ownerRoot&&context.filesDir.canonicalFile==filesRoot)
        check(owner.matches(Regex("[0-9a-f]{48}"))&&marker.isFile&&marker.canonicalFile==marker.absoluteFile&&marker.readText()==owner)
        check(output.canonicalFile==output.absoluteFile&&output.parentFile==filesRoot)
    }

    private fun offline(){
        requireOwner()
        val pipes=automation.executeShellCommandRw("/system/bin/sh")
        val task=FutureTask(Callable {
            val script="set -eu\n"+
                "airplane=\$(settings get global airplane_mode_on)\n"+
                "route4=\$(ip -4 route show default)\nroute6=\$(ip -6 route show default)\n"+
                "test \"\$airplane\" = 1\ntest -z \"\$route4\"\ntest -z \"\$route6\"\n"+
                "printf 'CAST_OFFLINE_OK\\n'\n"
            ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use{it.write(script.toByteArray(Charsets.UTF_8))}
            ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use{
                val bytes=ByteArray(40);var n=0
                while(n<bytes.size){val count=it.read(bytes,n,bytes.size-n);if(count<0)break;if(count>0)n+=count}
                n<bytes.size&&String(bytes,0,n,Charsets.UTF_8)=="CAST_OFFLINE_OK\n"
            }
        })
        try {
            Thread(task,"casting-fixture-offline").apply{isDaemon=true;start()}
            try{assertTrue("Verified airplane and absent IPv4/IPv6 default routes",task.get(10,TimeUnit.SECONDS))}
            catch(f:ExecutionException){throw(f.cause?:f)}
            catch(_:TimeoutException){throw AssertionError("Casting fixture offline command deadline")}
        }finally{
            if(!task.isDone)task.cancel(true)
            pipes.forEach{runCatching{it.close()}}
        }
        requireOwner()
        assertNull(ReadBook.book)
        assertFalse(BaseReadAloudService.isRun);assertFalse(AudioPlayService.isRun)
    }

    private fun nodes(root:AccessibilityNodeInfo?):List<AccessibilityNodeInfo>{
        if(root==null)return emptyList()
        return buildList{add(root);for(i in 0 until root.childCount)addAll(nodes(root.getChild(i)))}
    }
    private fun visibleNodes()=nodes(automation.rootInActiveWindow).filter{
        it.isVisibleToUser&&it.packageName?.toString()==context.packageName
    }
    private fun exact(n:AccessibilityNodeInfo,label:String)=n.text?.toString()==label||n.contentDescription?.toString()==label
    private fun waitFor(label:String,match:()->AccessibilityNodeInfo?):AccessibilityNodeInfo{
        val end=SystemClock.uptimeMillis()+15000L
        while(SystemClock.uptimeMillis()<end){match()?.let{return it};SystemClock.sleep(100)}
        throw AssertionError("Actual casting UI missing: "+label)
    }
    private fun text(label:String)=waitFor(label){visibleNodes().firstOrNull{exact(it,label)}}
    private fun click(label:String)=clickNode(text(label),label)

    private fun clickNode(n:AccessibilityNodeInfo,label:String){
        var v:AccessibilityNodeInfo?=n
        while(v!=null){
            if(v.isVisibleToUser&&v.isEnabled&&v.isClickable&&v.performAction(AccessibilityNodeInfo.ACTION_CLICK))return
            v=v.parent
        }
        throw AssertionError("Actual casting action not clickable: "+label)
    }

    private fun clickDialog(title:String,action:String){
        // Material3 AlertDialog uses the active dialog window. Require the
        // exact prompt and one matching confirm action in that same fresh
        // window; never click the duplicate underlying preview action.
        val confirm=waitFor("Exact casting confirmation: "+title){
            val visible=visibleNodes()
            val prompt=visible.singleOrNull{exact(it,title)} ?: return@waitFor null
            visible.singleOrNull{exact(it,action)&&it.windowId==prompt.windowId}?.takeIf{node->
                generateSequence(node){it.parent}.any{it.windowId==prompt.windowId&&it.isVisibleToUser&&it.isEnabled&&it.isClickable}
            }
        }
        clickNode(confirm,action)
    }
    // The checkbox and label are sibling Compose semantics nodes. Match
    // this exact labelled row, never a generic checkable element.
    private fun visibleGroupCheck(label:String,vs:List<AccessibilityNodeInfo> = visibleNodes()):AccessibilityNodeInfo? {
        val title=vs.singleOrNull{exact(it,label)} ?: return null
        val r=Rect().also(title::getBoundsInScreen)
        val matches=vs.filter { n->
            if(!n.isCheckable||!n.isEnabled||!n.isClickable)false else {
                val b=Rect().also(n::getBoundsInScreen)
                b.right<=r.left+16&&b.centerY() in (r.top-24)..(r.bottom+24)
            }
        }
        return matches.singleOrNull()
    }

    private fun groupCheck(label:String):AccessibilityNodeInfo {
        repeat(8){
            val vs=visibleNodes()
            visibleGroupCheck(label,vs)?.let{return it}
            val scroll=vs.firstOrNull{it.isScrollable&&
                it.actionList.any{a->a.id==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD}}
            if(scroll!=null)scroll.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            SystemClock.sleep(250)
        }
        throw AssertionError("Exact group checkbox not found: "+label)
    }

    // ACTION_CLICK success is only an accepted input. Compose accessibility
    // semantics may update on a later frame; require actual fresh desired
    // state with the existing bounded 15s wait, without a second click.
    private fun awaitGroupChecked(label:String,checked:Boolean):AccessibilityNodeInfo {
        var consecutive=0
        return waitFor("Exact selected group state: "+label){
            val fresh=visibleGroupCheck(label)?.takeIf{it.refresh()&&it.isVisibleToUser&&it.isCheckable&&
                it.isEnabled&&it.isClickable&&it.isChecked==checked}
            consecutive=if(fresh!=null)consecutive+1 else 0
            fresh?.takeIf{consecutive>=2}
        }
    }

    private fun explicitGroup(label:String){
        phase=Phase.GROUP_INITIAL
        val initial=groupCheck(label)
        assertTrue("Known group is selected initially",initial.isChecked)
        phase=Phase.GROUP_DESELECT
        assertTrue(initial.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        val unselected=awaitGroupChecked(label,false)
        assertFalse("User explicitly deselects group",unselected.isChecked)
        phase=Phase.GROUP_RESELECT
        assertTrue(unselected.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        assertTrue("User explicitly selects only known group",awaitGroupChecked(label,true).isChecked)
    }
    private fun capture(label:String){
        requireOwner();val bitmap=checkNotNull(automation.takeScreenshot())
        try {
            val target=File(output,label+".png")
            check(!target.exists());target.outputStream().use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
        }finally{bitmap.recycle()}
    }
    private fun finishOwnedCasting(url:String){
        inst.runOnMainSync {
            ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<KnowledgeImportActivity>().filter{
                    it.intent.getStringExtra(KnowledgeImportActivity.EXTRA_MODE)=="CASTING"&&
                        it.intent.getStringExtra(BookCharacterManageActivity.EXTRA_BOOK_URL)==url
                }.forEach{it.finish()}
        }
    }
    private fun assertCastingOwner(url:String,key:String){
        inst.runOnMainSync{
            val a=ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<KnowledgeImportActivity>().single()
            assertEquals("CASTING",a.intent.getStringExtra(KnowledgeImportActivity.EXTRA_MODE))
            assertEquals(url,a.intent.getStringExtra(BookCharacterManageActivity.EXTRA_BOOK_URL))
            assertEquals(key,a.intent.getStringExtra(BookCharacterManageActivity.EXTRA_CHARACTER_BOOK_KEY))
        }
    }

    @Test fun actualRoleLibraryCastingPreviewApplyUndoPreservesOwnedBindings(){
        try { runOwnedCasting() }
        catch(t:Throwable){
            rememberFailure(t)
            // Failure evidence is best effort only under an exact valid owner.
            // The original throwable is always rethrown; no assertion is relaxed.
            runCatching { writeOwnedFailureReceipt() }
            throw t
        }
    }

    private fun runOwnedCasting(){
        phase=Phase.OFFLINE_PREFLIGHT
        offline()
        phase=Phase.OUTPUT_CREATE
        check(!output.exists()&&output.mkdirs());outputOwned=true
        phase=Phase.FRESH_DATA
        val tag=UUID.randomUUID().toString()
        val book=Book(bookUrl="casting-ui:$tag",name="合成角色书-"+tag.take(8),author="虚构作者-"+tag)
        val other=Book(bookUrl="casting-ui-canary:$tag",name="不同角色书-"+tag.take(8),author="另一作者-"+tag)
        val groupName="CAST选择-"+tag.take(8)
        val engineName="CAST本地目录-"+tag.take(8)
        val groupDao=appDb.readAloudSpeakerGroupDao
        // Do not mutate existing groups or user data; the target runner owns
        // a fresh disposable guest with no enabled user casting groups.
        check(groupDao.enabledGroups().isEmpty())
        check(appDb.httpTTSDao.all.none{it.id>0L}) // no configured user HTTP provider
        check(appDb.bookDao.getBook(book.bookUrl)==null&&appDb.bookDao.getBook(other.bookUrl)==null)
        phase=Phase.LOOPBACK_SETUP
        val endpoint=ServerSocket(0,8,InetAddress.getByName("127.0.0.1"))
        val engine=HttpTTS(id=HttpTTS.nextId{appDb.httpTTSDao.get(it)!=null},name=engineName,
            url="http://127.0.0.1:${endpoint.localPort}/casting-fixture-no-synthesis",contentType="audio/wav",
            speakersJson="""[{"groupId":"fixture","groupName":"本地声明","items":[{"speakerName":"已占用音色","toneID":"held"},{"speakerName":"空闲音色","toneID":"free"}]}]""")
        var groupId=0L;var bookKey="";var otherKey=""
        var scenario:ActivityScenario<BookCharacterManageActivity>?=null
        var receipt:JSONObject?=null
        val ownedRows=linkedMapOf<Long,String>()
        fun roles(key:String)=appDb.bookCharacterDao.characters(key).sortedBy{it.id}
        fun insert(key:String,name:String,raw:String="",policy:Int=BookCharacter.VOICE_BINDING_LEGACY):BookCharacter{
            val row=BookCharacter(bookUrl=key,name=name,identity="fixture-"+name,speechRouteJson=raw,
                voiceBindingPolicy=policy,entityUuid=BookCharacter.newEntityUuid())
            val id=appDb.bookCharacterDao.insertCharacter(row)
            ownedRows[id]=row.entityUuid
            return checkNotNull(appDb.bookCharacterDao.getCharacter(id))
        }
        try{
            phase=Phase.BOOK_SEED
            requireOwner()
            appDb.bookDao.insert(book);appDb.bookDao.insert(other)
            bookKey=BookCharacterIdentityMigrator.migrate(book);otherKey=BookCharacterIdentityMigrator.migrate(other)
            check(bookKey.isNotBlank()&&otherKey.isNotBlank()&&bookKey!=otherKey&&roles(bookKey).isEmpty()&&roles(otherKey).isEmpty())
            check(appDb.knowledgeDao.all().none{it.scope==bookKey||it.scope==otherKey})
            phase=Phase.CATALOG_SEED
            appDb.httpTTSDao.insertRestoredSource(engine)
            groupId=groupDao.insertRestoredGroup(ReadAloudSpeakerGroup(name=groupName,enabled=true,castingGender="neutral"))
            check(groupId>0L)
            groupDao.insertRestoredGroupItems(listOf("held" to "已占用音色","free" to "空闲音色").mapIndexed{index,p->
                ReadAloudSpeakerGroupItem(groupId=groupId,engineType=SpeechRoute.ENGINE_HTTP,engineValue=engine.id.toString(),
                    engineName=engineName,speakerName=p.second,toneID=p.first,sourceGroupId="fixture",
                    sourceGroupName="本地声明",sortOrder=index)
            })
            val group=SpeechVoiceGroupRepository.managedGroups(appDb.httpTTSDao.all).single{it.group.id==groupId}
            // The synthetic name has no gender marker. Unknown roles require an
            // explicitly neutral group; AUTO would correctly reject this fixture.
            assertEquals("neutral",group.group.castingGender)
            assertEquals(setOf("held","free"),group.routes.map{it.toneID}.toSet())
            val held=group.routes.single{it.toneID=="held"}.copy(source=SpeechRoute.SOURCE_MANUAL)
            val free=group.routes.single{it.toneID=="free"}.copy(source=SpeechRoute.SOURCE_AUTO)
            assertTrue(SpeechRouteAvailability.isPlayable(held)&&SpeechRouteAvailability.isPlayable(free))
            phase=Phase.ROLE_SEED
            val blank=insert(bookKey,"空白角色")
            assertEquals(BookCharacter.GENDER_UNKNOWN,blank.gender)
            insert(bookKey,"已配置角色",held.toJson())
            insert(bookKey,"手动默认角色",policy=BookCharacter.VOICE_BINDING_MANUAL_DEFAULT)
            insert(bookKey,"未知旧绑定","unrecognized-fixture-$tag")
            insert(otherKey,"空白角色")
            val before=roles(bookKey);val otherBefore=roles(otherKey)
            assertEquals(4,before.size);assertEquals(1,otherBefore.size)
            phase=Phase.LIBRARY_LAUNCH
            val entry=Intent(context,BookCharacterManageActivity::class.java)
                .putExtra(BookCharacterManageActivity.EXTRA_BOOK_URL,book.bookUrl)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            scenario=ActivityScenario.launch<BookCharacterManageActivity>(entry)
            phase=Phase.LIBRARY_READY
            text("空白角色")
            phase=Phase.CAST_ENTRY
            click("批量配音");text("适配角色配音");text(book.name)
            phase=Phase.CAST_OWNER
            assertCastingOwner(book.bookUrl,bookKey)
            explicitGroup(groupName)
            phase=Phase.PREVIEW_REQUEST
            click("预览配音方案")
            phase=Phase.PREVIEW_READY
            text("核对与确认")
            phase=Phase.PREVIEW_SELECTION
            text("共选择 1 项")
            phase=Phase.PREVIEW_DB
            assertEquals(before,roles(bookKey));assertEquals(otherBefore,roles(otherKey))
            assertTrue(KnowledgeStore.instance.history(bookKey).isEmpty())
            phase=Phase.PREVIEW_CAPTURE
            capture("01-preview")
            phase=Phase.APPLY_OPEN
            click("确认应用")
            phase=Phase.APPLY_CONFIRM
            clickDialog("应用所选变更？","确认应用")
            phase=Phase.APPLY_RESULT
            text("操作结果");text("已保存 1 项修改。")
            phase=Phase.APPLY_DB
            val after=roles(bookKey);val applied=after.single{it.id==blank.id}
            assertEquals(free,SpeechRoute.fromJson(applied.speechRouteJson))
            assertEquals(blank,applied.copy(speechRouteJson=blank.speechRouteJson,updatedAt=blank.updatedAt))
            assertEquals(before.filter{it.id!=blank.id},after.filter{it.id!=blank.id})
            assertEquals(otherBefore,roles(otherKey))
            val batch=KnowledgeStore.instance.history(bookKey).single()
            assertEquals(0L,batch.undoneAt);assertEquals(1,batch.changes.size)
            assertEquals(bookKey,batch.changes.single().target.scope)
            assertEquals(blank.entityUuid,batch.changes.single().target.entityUuid)
            phase=Phase.APPLY_CAPTURE
            capture("02-applied")
            phase=Phase.UNDO_OPEN
            click("撤销本次操作");text("撤销预览")
            phase=Phase.UNDO_PREVIEW_CAPTURE
            capture("03-undo-preview")
            phase=Phase.UNDO_CONFIRM
            click("确认撤销整批");clickDialog("撤销整批变更？","确认撤销")
            phase=Phase.UNDO_RESULT
            text("操作结果");text("已撤销 1 项。后续修改未被覆盖。")
            phase=Phase.UNDO_DB
            assertEquals(before,roles(bookKey));assertEquals(otherBefore,roles(otherKey))
            val undone=KnowledgeStore.instance.history(bookKey).single()
            assertEquals(batch.id,undone.id);assertTrue(undone.undoneAt>0L)
            phase=Phase.UNDO_CAPTURE
            capture("04-restored")
            phase=Phase.NO_SYNTHESIS
            offline()
            endpoint.soTimeout=200
            try{endpoint.accept().use{fail("Unexpected synthesis request to synthetic loopback endpoint")}}
            catch(_:SocketTimeoutException){}
            receipt=JSONObject().put("entry","ROLE_LIBRARY_BATCH_CASTING").put("selectedGroupExplicitly",true)
                .put("previewNoWrites",true).put("roles",4).put("applied",1).put("restored",1)
                .put("otherBookUnchanged",true).put("boundAndManualAndUnknownPreserved",true)
                .put("existingSeatReserved",true).put("autoSource",true).put("loopbackConnections",0)
        } catch(t:Throwable){
            rememberFailure(t)
            throw t
        } finally {
            cleanupState=CleanupState.IN_PROGRESS
            try {
            phase=Phase.CLEANUP_ACTIVITY
            finishOwnedCasting(book.bookUrl);scenario?.close();endpoint.close()
            phase=Phase.CLEANUP_DATA
            requireOwner()
            // Only the exact fixture-owned rows, never global deletes.
            for(key in listOf(bookKey,otherKey).filter{it.isNotBlank()}){
                val rows=roles(key)
                check(rows.all{ownedRows[it.id]==it.entityUuid})
                rows.forEach{appDb.bookCharacterDao.deleteCharacterById(it.id)}
            }
            if(bookKey.isNotBlank()){
                val records=appDb.knowledgeDao.all().filter{it.scope==bookKey}
                check(records.all{it.kind==KnowledgeStore.BATCH}&&records.size<=1)
                records.forEach{appDb.knowledgeDao.delete(it.id)}
            }
            if(groupId>0){check(groupDao.groups().singleOrNull{it.id==groupId}?.name==groupName)
                check(groupDao.itemsByGroup(groupId).all{it.engineValue==engine.id.toString()&&it.toneID in setOf("held","free")})
                groupDao.deleteItemsByGroup(groupId);groupDao.deleteGroup(groupId)}
            appDb.httpTTSDao.get(engine.id)?.let{check(it==engine);appDb.httpTTSDao.delete(it)}
            appDb.bookDao.getBook(book.bookUrl)?.let{check(it.name==book.name&&it.author==book.author);appDb.bookDao.delete(it)}
            appDb.bookDao.getBook(other.bookUrl)?.let{check(it.name==other.name&&it.author==other.author);appDb.bookDao.delete(it)}
            check(bookKey.isBlank()||roles(bookKey).isEmpty())
            check(otherKey.isBlank()||roles(otherKey).isEmpty())
            check(appDb.knowledgeDao.all().none{it.scope==bookKey||it.scope==otherKey})
            check(groupId==0L||groupDao.groups().none{it.id==groupId})
            check(appDb.httpTTSDao.get(engine.id)==null&&appDb.bookDao.getBook(book.bookUrl)==null&&appDb.bookDao.getBook(other.bookUrl)==null)
            phase=Phase.CLEANUP_OFFLINE
            offline()
            cleanupState=CleanupState.PASS
            }catch(t:Throwable){
                cleanupState=CleanupState.FAILED
                rememberFailure(t)
                throw t
            }
        }
        phase=Phase.RESULT_WRITE
        requireOwner()
        File(output,"result.json").writeText(checkNotNull(receipt).put("cleanup",true).toString(2))
    }
}
