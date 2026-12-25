package io.legado.app.ui.config

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.ConnectivityManager
import android.net.NetworkInfo
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.help.AppCloudStorage
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.crypto.BasicBackupProjection
import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import io.legado.app.help.storage.Backup
import io.legado.app.help.storage.BackupProtection
import io.legado.app.help.storage.BackupProtectionState
import io.legado.app.help.storage.Restore
import io.legado.app.help.storage.ProtectedZipFixture
import io.legado.app.lib.cloud.*
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiDesignSettings
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.externalFiles
import io.legado.app.ui.widget.compose.ComposeConfirmDialog
import io.legado.app.ui.main.ai.AiProviderConfig
import io.legado.app.ui.main.ai.AiModelConfig
import io.legado.app.utils.GSON
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Credentials
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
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
import org.robolectric.shadows.ShadowNetworkInfo
import splitties.init.injectAsAppCtx
import java.io.File
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Real native UI, actual owners/codec and synthetic loopback only.
 * Password field frames are never saved or output. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE,qualifiers="w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@Suppress("DEPRECATION")
class NativeProtectedBackupHostTest {
    private lateinit var app:Application
    private val knownBook="fixture://existing-book"
    private val archivedProvider="pending-archived-provider"
    private val archivedModel="pending-archived-model"
    private val localProvider="pending-local-provider"
    private val localModel="pending-local-model"

    private fun setup(engine:UiDesignEngine){
        check(System.getProperty("native.qa.resources.enabled")=="true")
        app=RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        val info=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        if(info.signatures.isNullOrEmpty())info.signatures=arrayOf(Signature(byteArrayOf(1,2,3,4)))
        app.defaultSharedPreferences.edit().clear().commit()
        AppConfig.isEInkMode=false
        AppConfig.themeMode=if(engine==UiDesignEngine.MIUIX)"2" else "1"
        UiDesignPreferences.write(app,UiDesignSettings(engine=engine,colorMode=UiDesignColorMode.SEED,
            seedArgb=0xff983b42.toInt()))
    }

    private class Ui(val width:Int,val height:Int):AutoCloseable{
        val controller=Robolectric.buildActivity(AiProviderManageActivity::class.java).setup()
        val activity=controller.get()
        val manager=activity.supportFragmentManager
        val frame=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(frame)
        private val jobs=mutableListOf<Job>()
        fun track(job:Job):Job=job.also{jobs.add(it)}
        private fun phase()="owner="+activity.lifecycle.currentState+" saved="+manager.isStateSaved+
            " dialogs="+manager.fragments.filterIsInstance<DialogFragment>().map{
                it.javaClass.simpleName+":"+(it.dialog?.isShowing==true)
            }+" jobs="+jobs.map{if(it.isCompleted)"completed" else if(it.isCancelled)"cancelling" else "active"}
        fun pump(){
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).runOneTask();manager.executePendingTransactions()
            draw(activity.window.decorView,width,height)
            manager.fragments.filterIsInstance<DialogFragment>().forEach{
                it.dialog?.window?.decorView?.let{view->draw(view,width-24,height-80)}
            }
            Snapshot.sendApplyNotifications()
            frame.eraseColor(android.graphics.Color.TRANSPARENT)
            Thread.sleep(10)
        }
        private fun draw(view:View,w:Int,h:Int){
            if(!view.isAttachedToWindow)return
            view.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.AT_MOST))
            view.layout(0,0,view.measuredWidth,view.measuredHeight);view.draw(canvas)
        }
        private fun roots(v:View):List<ViewRootForTest> = if(v is ViewRootForTest) listOf(v)
            else if(v is ViewGroup)(0 until v.childCount).flatMap{roots(v.getChildAt(it))} else emptyList()
        fun nodes(dialog:DialogFragment):List<SemanticsNode> =
            dialog.dialog?.window?.decorView?.let { v-> roots(v).flatMap{it.semanticsOwner.getAllSemanticsNodes(false)} }.orEmpty()
        fun waitFor(label:String,condition:()->Boolean){
            repeat(1200){pump();if(condition())return}
            error("Protected backup fixture timed out: $label "+phase())
        }
        inline fun <reified T:DialogFragment> dialog(previous:T?=null,job:Job?=null):T{
            var found:T?=null
            waitFor(T::class.simpleName.orEmpty()){
                found=manager.fragments.filterIsInstance<T>().lastOrNull{it!==previous&&it.dialog?.isShowing==true}
                if(found==null && job?.isCompleted==true)
                    error("Actual UI operation completed before "+T::class.simpleName)
                found!=null
            }
            return checkNotNull(found)
        }
        private fun all(root:SemanticsNode):List<SemanticsNode> =
            listOf(root)+root.children.flatMap(::all)
        private fun tagged(dialog:DialogFragment,tag:String)=nodes(dialog).singleOrNull{
            it.config.getOrNull(SemanticsProperties.TestTag)==tag
        }
        private fun contained(outer:SemanticsNode,inner:SemanticsNode):Boolean{
            val a=outer.boundsInRoot;val b=inner.boundsInRoot
            return b.left>=a.left-1f&&b.right<=a.right+1f&&b.top>=a.top-1f&&b.bottom<=a.bottom+1f&&
                a.width>=40f&&a.height>=40f&&b.width>=40f&&b.height>=40f
        }
        // Pinned Miuix passive outer card carries tag; the inner native Row
        // owns actual selectable semantics. Resolve only one contained action,
        // never fabricate a callback or click a different row.
        fun actionNode(dialog:DialogFragment,tag:String):SemanticsNode?{
            val outer=tagged(dialog,tag)?:return null
            val candidates=all(outer).filter{
                it.config.getOrNull(SemanticsActions.OnClick)?.action!=null&&
                    it.config.getOrNull(SemanticsProperties.Disabled)==null&&contained(outer,it)
            }
            check(candidates.size<=1){"Multiple actual contained actions for tagged control"}
            return candidates.singleOrNull()
        }
        fun choiceNode(dialog:DialogFragment,tag:String):SemanticsNode?{
            val outer=tagged(dialog,tag)?:return null
            val candidates=all(outer).filter{
                it.config.getOrNull(SemanticsProperties.Selected)!=null&&contained(outer,it)&&
                    (it.config.getOrNull(SemanticsActions.OnClick)?.action!=null||
                        it.config.getOrNull(SemanticsProperties.Disabled)!=null)
            }
            check(candidates.size<=1){"Multiple actual contained selectable nodes"}
            return candidates.singleOrNull()
        }
        private fun describeTag(dialog:DialogFragment,tag:String):String{
            val outer=tagged(dialog,tag)?:return "tag absent"
            return all(outer).map{
                "bounds="+it.boundsInRoot+" action="+(it.config.getOrNull(SemanticsActions.OnClick)!=null)+
                    " selected="+it.config.getOrNull(SemanticsProperties.Selected)+
                    " disabled="+(it.config.getOrNull(SemanticsProperties.Disabled)!=null)
            }.toString()
        }
        fun click(dialog:DialogFragment,tag:String){
            var node:SemanticsNode?=null
            try{waitFor(tag){node=actionNode(dialog,tag);node!=null}}
            catch(e:IllegalStateException){error("Actual action unavailable: $tag "+describeTag(dialog,tag)+" "+phase())}
            assertTrue(checkNotNull(node?.config?.getOrNull(SemanticsActions.OnClick)?.action).invoke())
            pump()
        }
        fun revealChoice(dialog:DialogFragment,listTag:String,tag:String,key:String?=null,indexHint:Int?=null,
                         predicate:(SemanticsNode)->Boolean={true}):SemanticsNode{
            fun matching()=choiceNode(dialog,tag)?.takeIf(predicate)
            matching()?.let{return it}
            waitFor("actual selectable list"){tagged(dialog,listTag)!=null}
            fun scrollIndex(n:Int){
                val list=checkNotNull(tagged(dialog,listTag))
                assertTrue(checkNotNull(list.config.getOrNull(SemanticsActions.ScrollToIndex)?.action).invoke(n))
            }
            val index=key?.let{actualKey->
                val list=checkNotNull(tagged(dialog,listTag))
                checkNotNull(list.config.getOrNull(SemanticsProperties.IndexForKey)).invoke(actualKey).also{
                    assertTrue("Exact lazy item exists",it>=0)
                }
            }
            scrollIndex(index?:indexHint?:0)
            repeat(30){pump();matching()?.let{return it}}
            if(key==null&&indexHint==null){
                // Actual lazy-list input, bounded search from beginning; no
                // guessed target coordinates, false missing rows or API skip.
                repeat(24){
                    val list=checkNotNull(tagged(dialog,listTag))
                    val height=list.boundsInRoot.height
                    check(height>0f)
                    val action=checkNotNull(list.config.getOrNull(SemanticsActions.ScrollBy)?.action)
                    if(!action(0f,height*.75f))return@repeat
                    repeat(24){pump();matching()?.let{return it}}
                }
            }
            error("Actual selectable row missing: $tag "+describeTag(dialog,tag))
        }
        fun assertSelected(dialog:DialogFragment,tag:String,selected:Boolean,key:String?=null){
            // The selected row may reflow after its real font weight and
            // conflict status change. Re-reveal the exact same item once
            // after actual frames, never replay its action.
            repeat(1200){frame->
                pump()
                if(choiceNode(dialog,tag)?.config?.getOrNull(SemanticsProperties.Selected)==selected)return
                if(frame==12&&key!=null){
                    val list=checkNotNull(tagged(dialog,"restore-preview-list"))
                    val index=checkNotNull(list.config.getOrNull(SemanticsProperties.IndexForKey)).invoke(key)
                    assertTrue("Exact selected lazy item still exists",index>=0)
                    assertTrue(checkNotNull(list.config.getOrNull(SemanticsActions.ScrollToIndex)?.action).invoke(index))
                }
            }
            error("Actual selection state did not converge: $tag "+describeTag(dialog,tag)+" "+phase())
        }
        fun clickText(dialog:DialogFragment,label:String){
            var node:SemanticsNode?=null
            waitFor("confirmation action"){
                val candidates=dialog.dialog?.window?.decorView?.let{root->
                    roots(root).flatMap{it.semanticsOwner.getAllSemanticsNodes(true)}
                }.orEmpty().filter{candidate->
                    candidate.config.getOrNull(SemanticsProperties.Text)?.any{it.text==label}==true &&
                        candidate.config.getOrNull(SemanticsActions.OnClick)?.action!=null &&
                        candidate.config.getOrNull(SemanticsProperties.Disabled)==null &&
                        candidate.boundsInRoot.width>=40f&&candidate.boundsInRoot.height>=40f
                }
                check(candidates.size<=1){"Multiple actual visible confirmation actions"}
                node=candidates.singleOrNull()
                node!=null
            }
            assertTrue(checkNotNull(node?.config?.getOrNull(SemanticsActions.OnClick)?.action).invoke())
            pump()
        }
        fun input(dialog:DialogFragment,index:Int,value:String){
            var node:SemanticsNode?=null
            waitFor("editable field $index"){
                node=nodes(dialog).filter{SemanticsActions.SetText in it.config}.getOrNull(index)
                node!=null
            }
            assertTrue(checkNotNull(node?.config?.getOrNull(SemanticsActions.SetText)?.action).invoke(AnnotatedString(value)))
            pump()
        }
        fun finishContinuation(job:Job,expectedUnresolvedReason:String?=null){
            fun currentNotice()=manager.fragments.filterIsInstance<ComposeConfirmDialog>()
                .singleOrNull{it.dialog?.isShowing==true}
            waitFor("real continuation result"){job.isCompleted||currentNotice()!=null}
            val notice=currentNotice()
            if(expectedUnresolvedReason!=null){
                assertNotNull("Actual unresolved conflict must have a review notice",notice)
                waitFor("actual unresolved reason"){
                    nodes(checkNotNull(notice)).any{node->
                        node.config.getOrNull(SemanticsProperties.Text)?.any{
                            it.text.contains(expectedUnresolvedReason)
                        }==true
                    }
                }
            }
            if(notice!=null)clickText(notice,activity.getString(R.string.ok))
            waitFor("continuation finished"){job.isCompleted}
        }
        override fun close(){
            try{
                jobs.filterNot{it.isCompleted}.forEach{it.cancel()}
                manager.fragments.filterIsInstance<DialogFragment>().forEach{it.dismissAllowingStateLoss()}
                // In particular BackupRestoreFlow holds its singleton Mutex
                // through NonCancellable owned archive cleanup; do not destroy
                // the host while the actual operation is still unwinding.
                waitFor("all actual host operations finished cleanup"){jobs.all{it.isCompleted}}
            }finally{
                controller.pause().stop().destroy()
                frame.eraseColor(android.graphics.Color.TRANSPARENT);frame.recycle()
            }
        }
    }

    @Test fun materialOneTimePasswordAndExactCloudEntryIdentity()=verifyChoice(UiDesignEngine.MATERIAL_EXPRESSIVE,390,844)
    @Test @Config(qualifiers="w280dp-h720dp-night-mdpi")
    fun miuixOneTimePasswordAndExactCloudEntryIdentity()=verifyChoice(UiDesignEngine.MIUIX,280,720)

    private fun verifyChoice(engine:UiDesignEngine,w:Int,h:Int){
        setup(engine)
        Ui(w,h).use{ui->
            val originalMode=BackupProtectionState.automaticMode(app)
            var chosen:BackupPasswordDialog.Input?=null
            val owner=ui.activity
            val host=BackupDialogHost(owner,owner,ui.manager)
            val inputJob=owner.lifecycleScope.launch{
                chosen=host.password(BackupPasswordDialog.Mode.MANUAL)
            }
            ui.track(inputJob)
            val first=ui.dialog<BackupPasswordDialog>(job=inputJob)
            assertTrue(first.dialog!!.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE!=0)
            val password="synthetic one time manual password"
            ui.input(first,0,password);ui.input(first,1,password)
            ui.click(first,"backup-password-confirm")
            ui.waitFor("password result"){inputJob.isCompleted}
            checkNotNull(chosen).use{result->
                BackupProtection.Full.authorized(result.password).use{full->
                    val chars=full.takePassword()
                    try{assertArrayEquals(password.toCharArray(),chars)}finally{chars.fill('\u0000')}
                }
            }
            assertTrue(chosen!!.password.all{it=='\u0000'})
            assertEquals(originalMode,BackupProtectionState.automaticMode(app))
            // Duplicate names must select exact original entry, not reconstruct by name.
            var fetched=0
            val a=CloudBackupEntry(CloudStorageType.S3,"a","backup.zip","backup.zip",100,1,null,null,"same"){fetched++}
            val b=CloudBackupEntry(CloudStorageType.S3,"b","backup.zip","backup.zip",100,1,null,null,"same"){fetched++}
            val basic=CloudBackupEntry(CloudStorageType.S3,"a","basic-backup-2026-12-25-12345678-1234-1234-1234-123456789abc.zip",
                "basic-backup-2026-12-25-12345678-1234-1234-1234-123456789abc.zip",50,2,null,null,"same",CloudBackupPurpose.BASIC){fetched++}
            val list=CloudBackupListing(CloudStorageType.S3,listOf(CloudBackupTargetOutcome.Listed("same",listOf(a,b,basic)),
                CloudBackupTargetOutcome.Protected("protected")))
            var selected:CloudBackupEntry?=null
            val selectJob=owner.lifecycleScope.launch{
                selected=host.await{done->BackupRestoreChooserDialog.create(list,done)}
            }
            ui.track(selectJob)
            val chooser=ui.dialog<BackupRestoreChooserDialog>(job=selectJob)
            ui.waitFor("actual cloud choice list"){ui.nodes(chooser).any{
                it.config.getOrNull(SemanticsProperties.TestTag)=="cloud-entry-list"}}
            val ordered=list.knownFullEntries.sortedByDescending{it.lastModify}+
                list.knownBasicEntries.sortedByDescending{it.lastModify}
            val entryIndex=ordered.indexOf(b)
            assertEquals(1,entryIndex)
            // Count the actual displayed status rows and purpose headings before
            // this exact entry; LazyColumn may not have composed it on narrow Miuix.
            val partialRows=if(list.complete)0 else 1+list.outcomes.count{it !is CloudBackupTargetOutcome.Listed}
            val headings=ordered.take(entryIndex+1).map{it.purpose}.distinct().size
            val rowIndex=partialRows+headings+entryIndex
            val rowTag="cloud-entry-"+entryIndex
            fun visibleChoice()=ui.nodes(chooser).firstOrNull{
                it.config.getOrNull(SemanticsProperties.TestTag)==rowTag &&
                    it.boundsInRoot.height>=40f&&it.boundsInRoot.width>0f
            }
            if(visibleChoice()==null){
                val listNode=ui.nodes(chooser).single{
                    it.config.getOrNull(SemanticsProperties.TestTag)=="cloud-entry-list"}
                assertTrue(checkNotNull(listNode.config.getOrNull(SemanticsActions.ScrollToIndex)?.action).invoke(rowIndex))
            }
            ui.waitFor("actual fully visible duplicate entry"){visibleChoice()!=null}
            ui.revealChoice(chooser,"cloud-entry-list",rowTag,indexHint=rowIndex)
            ui.click(chooser,rowTag);ui.assertSelected(chooser,rowTag,true)
            ui.click(chooser,"cloud-entry-confirm")
            ui.waitFor("exact selected entry"){selectJob.isCompleted}
            assertSame(b,selected);assertEquals(0,fetched)
            assertFalse(list.complete)
        }
    }

    @Test fun actualCloudProtectedHostWrongPasswordRetriesSingleFetchAndCancelsWithoutWrites(){
        setup(UiDesignEngine.MATERIAL_EXPRESSIVE)
        if(!NetworkUtils.isAvailable()){
            val cm=app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            shadowOf(cm).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(
                NetworkInfo.DetailedState.CONNECTED,ConnectivityManager.TYPE_WIFI,0,true,true))
        }
        assertTrue(NetworkUtils.isAvailable())
        val oldTime=LocalConfig.lastBackup
        val oldTheme=AppConfig.themeMode
        val dir=java.nio.file.Files.createTempDirectory(app.cacheDir.toPath(),"protected-host-").toFile()
        val passphrase="synthetic full archive password".toCharArray()
        val projection=mapOf("themeMode" to "2")
        val inner=File(dir,"inner.zip")
        try{
            ZipOutputStream(inner.outputStream()).use{zip->
                zip.putNextEntry(ZipEntry("config.xml"));zip.write(BasicBackupProjection.encode(projection));zip.closeEntry()
                zip.putNextEntry(ZipEntry(BasicBackupProjection.proofName))
                zip.write(BasicBackupProjection.proof(BasicBackupProjection.encode(projection)));zip.closeEntry()
            }
            CompatibleProtectedBackupZip.seal(inner,dir,passphrase,projection).use{stage->
                MockWebServer().use{server->
                    server.start()
                    val path="/dav/backup-protected.zip"
                    val auth=Credentials.basic("fixture-user","fixture-password")
                    app.defaultSharedPreferences.edit().putString(PreferKey.cloudStorageType,"webdav")
                        .putString(PreferKey.webDavUrl,server.url("/dav/").toString()).putString(PreferKey.webDavDir,"")
                        .putString(PreferKey.webDavAccount,"fixture-user").putString(PreferKey.webDavPassword,"fixture-password").commit()
                    val gets=AtomicInteger()
                    server.dispatcher=object:Dispatcher(){
                        override fun dispatch(request:RecordedRequest):MockResponse{
                            if(request.getHeader("Authorization")!=auth)return MockResponse().setResponseCode(401)
                            return when{
                                request.method=="PROPFIND"&&request.path=="/dav/" -> MockResponse().setResponseCode(207)
                                    .setBody("<multistatus xmlns=\"DAV:\"><response><href>$path</href><propstat><prop>"+
                                        "<getcontentlength>${stage.file.length()}</getcontentlength><getlastmodified>Fri, 25 Dec 2026 13:00:00 GMT</getlastmodified>"+
                                        "<resourcetype/></prop><status>HTTP/1.1 200 OK</status></propstat></response></multistatus>")
                                request.method=="GET"&&request.path==path -> {
                                    gets.incrementAndGet()
                                    MockResponse().setResponseCode(200).setHeader("Last-Modified","Fri, 25 Dec 2026 13:00:00 GMT")
                                        .setBody(okio.Buffer().write(stage.file.readBytes()))
                                }
                                else->MockResponse().setResponseCode(403)
                            }
                        }
                    }
                    Ui(390,844).use{ui->
                        val entry=io("startup latest exact entry"){checkNotNull(AppCloudStorage.lastBackup().getOrThrow()?.backupEntry)}
                        assertEquals("backup-protected.zip",entry.displayName)
                        val job=BackupRestoreFlow.launch(ui.activity,ui.manager,ui.activity){AppCloudStorage.fetchRestore(entry)}
                        ui.track(job)
                        val password=ui.dialog<BackupPasswordDialog>(job=job)
                        assertEquals(1,gets.get());assertEquals(oldTime,LocalConfig.lastBackup)
                        ui.input(password,0,"synthetic wrong password")
                        ui.click(password,"backup-password-confirm")
                        val retry=ui.dialog<BackupPasswordDialog>(password,job=job)
                        assertEquals(1,gets.get());assertEquals(oldTime,LocalConfig.lastBackup)
                        ui.input(retry,0,String(passphrase))
                        ui.click(retry,"backup-password-confirm")
                        val preview=ui.dialog<BackupRestorePreviewDialog>(job=job)
                        assertEquals(1,gets.get())
                        ui.click(preview,"restore-cancel")
                        ui.waitFor("cancelled full preview"){job.isCompleted}
                        assertEquals(1,gets.get());assertEquals(oldTime,LocalConfig.lastBackup)
                        assertEquals(oldTheme,AppConfig.themeMode)
                    }
                }
            }
        }finally{passphrase.fill('\u0000');dir.deleteRecursively()}
    }

    @Test fun actualBasicPreviewOnlyAppliesWhitelistAndPreservesExistingBookAndFullClock(){
        setup(UiDesignEngine.MIUIX)
        val clock=LocalConfig.lastBackup
        app.defaultSharedPreferences.edit().putString(PreferKey.aiSystemPrompt,"synthetic preserved private prompt").commit()
        io("seed"){appDb.bookDao.insert(Book(bookUrl=knownBook,name="Keep book"))}
        CompatibleProtectedBackupZip.sealBasic(app.cacheDir,mapOf("hideStatusBar" to true)).use{stage->
            Ui(390,844).use{ui->
                val job=BackupRestoreFlow.launch(ui.activity,ui.manager,ui.activity){
                    Restore.fetchLocal(app,Uri.fromFile(stage.file))
                }
                ui.track(job)
                val preview=ui.dialog<BackupRestorePreviewDialog>(job=job)
                ui.click(preview,"restore-approve-basic")
                ui.waitFor("Basic exact apply"){job.isCompleted}
                assertTrue(app.defaultSharedPreferences.getBoolean("hideStatusBar",false))
                assertEquals(clock,LocalConfig.lastBackup)
                assertEquals("synthetic preserved private prompt",app.defaultSharedPreferences.getString(PreferKey.aiSystemPrompt,null))
                io("actual preserved database"){assertEquals("Keep book",appDb.bookDao.getBook(knownBook)?.name)}
            }
        }
    }

    /** Real protected writer -> actual selected WebDAV fetch -> incomplete initial
     * restore; the registry copy is retained by Restore, not fabricated by UI. */
    private fun withRealPending(engine:UiDesignEngine,block:(Restore.PendingArchiveInfo,File,CharArray,AtomicInteger)->Unit){
        setup(engine)
        if(!NetworkUtils.isAvailable()){
            val cm=app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            shadowOf(cm).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(
                NetworkInfo.DetailedState.CONNECTED,ConnectivityManager.TYPE_WIFI,0,true,true))
        }
        assertTrue(NetworkUtils.isAvailable())
        val passphrase="synthetic pending protected archive password".toCharArray()
        val root=java.nio.file.Files.createTempDirectory(app.cacheDir.toPath(),"pending-host-real-").toFile()
        var ownedId:String?=null
        try{
            assertTrue(io("fresh pending test owner"){Restore.pendingArchives(app)}.isEmpty())
            app.defaultSharedPreferences.edit().putBoolean(PreferKey.onlyLatestBackup,true)
                .putString(PreferKey.aiSystemPrompt,"archived synthetic pending prompt")
                .putString(PreferKey.aiProviderList,GSON.toJson(listOf(AiProviderConfig(id=archivedProvider,
                    name="Archived fixture provider",baseUrl="http://127.0.0.1:1/archived",apiKey="synthetic-archived-key"))))
                .putString(PreferKey.aiModelConfigList,GSON.toJson(listOf(AiModelConfig(id=archivedModel,
                    providerId=archivedProvider,modelId="archived-fixture-model"))))
                .putString(PreferKey.aiCurrentProviderId,archivedProvider).putString(PreferKey.aiCurrentModelId,archivedModel)
                .putString("fixture.pending.safe","archived safe value").commit()
            val outcome=io("actual pending fixture writer"){
                Backup.backupLocked(app,root.absolutePath,BackupProtection.Full.authorized(passphrase),uploadCloud=false)
            }
            val original=File(root,outcome.fileName)
            assertEquals(CompatibleProtectedBackupZip.Format.Protected,CompatibleProtectedBackupZip.detect(original))
            val bytes=original.readBytes()
            MockWebServer().use{server->
                server.start()
                val path="/dav/backup-pending.zip"
                val auth=Credentials.basic("fixture-user","fixture-password")
                val gets=AtomicInteger()
                app.defaultSharedPreferences.edit().putString(PreferKey.cloudStorageType,"webdav")
                    .putString(PreferKey.webDavUrl,server.url("/dav/").toString()).putString(PreferKey.webDavDir,"")
                    .putString(PreferKey.webDavAccount,"fixture-user").putString(PreferKey.webDavPassword,"fixture-password")
                    .putString(PreferKey.aiSystemPrompt,"current synthetic private prompt")
                    .putString(PreferKey.aiProviderList,GSON.toJson(listOf(AiProviderConfig(id=localProvider,
                        name="Local fixture provider",baseUrl="http://127.0.0.1:1/local",apiKey="synthetic-local-key"))))
                    .putString(PreferKey.aiModelConfigList,GSON.toJson(listOf(AiModelConfig(id=localModel,
                        providerId=localProvider,modelId="local-fixture-model"))))
                    .putString(PreferKey.aiCurrentProviderId,localProvider).putString(PreferKey.aiCurrentModelId,localModel).commit()
                server.dispatcher=object:Dispatcher(){
                    override fun dispatch(request:RecordedRequest):MockResponse{
                        if(request.getHeader("Authorization")!=auth)return MockResponse().setResponseCode(401)
                        return when{
                            request.method=="PROPFIND"&&request.path=="/dav/"->MockResponse().setResponseCode(207)
                                .setBody("<multistatus xmlns=\"DAV:\"><response><href>$path</href><propstat><prop>"+
                                    "<getcontentlength>${bytes.size}</getcontentlength><getlastmodified>Fri, 25 Dec 2026 13:00:00 GMT</getlastmodified>"+
                                    "<resourcetype/></prop><status>HTTP/1.1 200 OK</status></propstat></response></multistatus>")
                            request.method=="GET"&&request.path==path->{
                                gets.incrementAndGet()
                                MockResponse().setResponseCode(200).setHeader("Last-Modified","Fri, 25 Dec 2026 13:00:00 GMT")
                                    .setBody(okio.Buffer().write(bytes))
                            }
                            else->MockResponse().setResponseCode(403)
                        }
                    }
                }
                val fullClock=LocalConfig.lastBackup
                val pending=io("actual first selected restore and retain"){
                    val entry=checkNotNull(AppCloudStorage.lastBackup().getOrThrow()?.backupEntry)
                    assertEquals("backup-pending.zip",entry.displayName)
                    val fetched=AppCloudStorage.fetchRestore(entry)
                    val preview=Restore.prepareFetched(fetched,passphrase.copyOf())
                    assertTrue(preview.aiPrivate.present&&preview.aiPrivate.valid)
                    assertFalse(Restore.commitPrepared(preview,emptySet()))
                    Restore.pendingArchives(app).single()
                }
                ownedId=pending.id
                assertEquals(1,gets.get());assertEquals(2,server.requestCount)
                assertEquals(fullClock,LocalConfig.lastBackup)
                assertEquals(Restore.PendingArchiveState.READY,pending.state)
                assertEquals(CompatibleProtectedBackupZip.Format.Protected,pending.format)
                assertEquals("current synthetic private prompt",app.defaultSharedPreferences.getString(PreferKey.aiSystemPrompt,null))
                assertEquals(localModel,app.defaultSharedPreferences.getString(PreferKey.aiCurrentModelId,null))
                assertFalse(app.defaultSharedPreferences.getString(PreferKey.aiProviderList,"").orEmpty().contains(archivedProvider))
                app.defaultSharedPreferences.edit().putString("fixture.pending.safe","edited after initial restore").commit()
                io("seed after initial restore"){appDb.bookDao.insert(Book(bookUrl=knownBook,name="Keep post-initial book"))}
                block(pending,original,passphrase,gets)
                assertEquals(1,gets.get());assertEquals(2,server.requestCount)
                assertArrayEquals(bytes,original.readBytes())
                assertEquals(fullClock,LocalConfig.lastBackup)
                assertEquals("edited after initial restore",app.defaultSharedPreferences.getString("fixture.pending.safe",null))
                io("no full database replay"){assertEquals("Keep post-initial book",appDb.bookDao.getBook(knownBook)?.name)}
            }
        }finally{
            passphrase.fill('\u0000')
            io("discard only any fixture retained owner"){
                ownedId?.let{id->
                    if(Restore.pendingArchives(app).any{it.id==id})Restore.discardPending(app,id)
                }
            }
            root.deleteRecursively()
        }
    }

    @Test fun materialPendingRegistryReauthCancelAndExplicitLocalDiscard(){
        withRealPending(UiDesignEngine.MATERIAL_EXPRESSIVE){pending,original,password,gets->
            Ui(390,844).use{ui->
                val host=BackupDialogHost(ui.activity,ui.activity,ui.manager)
                fun choose(tag:String):BackupPendingArchivesDialog.Choice{
                    var selected:BackupPendingArchivesDialog.Choice?=null
                    val job=ui.activity.lifecycleScope.launch{
                        val entries=Restore.pendingArchives(app)
                        selected=host.await{done->BackupPendingArchivesDialog.create(entries,done)}
                    }
                    ui.track(job)
                    val dialog=ui.dialog<BackupPendingArchivesDialog>(job=job)
                    ui.click(dialog,"pending-archive-0")
                    ui.assertSelected(dialog,"pending-archive-0",true)
                    assertFalse(ui.nodes(dialog).any{it.config.toString().contains(pending.id)})
                    ui.click(dialog,tag)
                    ui.waitFor("exact pending item selection"){job.isCompleted}
                    return checkNotNull(selected).also{assertEquals(pending.id,it.entry.id)}
                }
                val selected=choose("pending-archive-open") as BackupPendingArchivesDialog.Choice.Open
                val job=BackupRestoreFlow.launch(ui.activity,ui.manager,ui.activity,pending=true){
                    Restore.fetchPending(app,selected.entry.id)
                }
                ui.track(job)
                val prompt=ui.dialog<BackupPasswordDialog>(job=job)
                ui.input(prompt,0,"synthetic wrong archive password")
                ui.click(prompt,"backup-password-confirm")
                val retry=ui.dialog<BackupPasswordDialog>(prompt,job=job)
                assertEquals(1,gets.get())
                ui.input(retry,0,String(password));ui.click(retry,"backup-password-confirm")
                val preview=ui.dialog<BackupRestorePreviewDialog>(job=job)
                assertEquals(1,gets.get())
                assertEquals(BackupRestoreFlow.PendingDiscardResult.BUSY,
                    io("active continuation cannot lose retained copy"){BackupRestoreFlow.discardPending(app,pending.id)})
                assertEquals(pending.id,io("active owner remains retained"){Restore.pendingArchives(app)}.single().id)
                ui.click(preview,"restore-cancel")
                ui.waitFor("cancel pending review"){job.isCompleted}
                assertEquals(pending.id,io("retention after cancel"){Restore.pendingArchives(app)}.single().id)
                val target=choose("pending-archive-discard") as BackupPendingArchivesDialog.Choice.Discard
                var result:BackupRestoreFlow.PendingDiscardResult?=null
                val cancelled=ui.activity.lifecycleScope.launch{result=BackupRestoreFlow.confirmDiscardPending(host,target.entry)}
                ui.track(cancelled)
                val cancelDialog=ui.dialog<ComposeConfirmDialog>(job=cancelled)
                ui.clickText(cancelDialog,ui.activity.getString(R.string.cancel))
                ui.waitFor("cancel local copy discard"){cancelled.isCompleted}
                assertNull(result);assertEquals(1,io("still retained"){Restore.pendingArchives(app)}.size)
                val discard=ui.activity.lifecycleScope.launch{result=BackupRestoreFlow.confirmDiscardPending(host,target.entry)}
                ui.track(discard)
                val confirm=ui.dialog<ComposeConfirmDialog>(job=discard)
                ui.clickText(confirm,ui.activity.getString(R.string.backup_pending_discard))
                ui.waitFor("explicit local only discard"){discard.isCompleted}
                assertEquals(BackupRestoreFlow.PendingDiscardResult.REMOVED,result)
                assertTrue(io("registry empty"){Restore.pendingArchives(app)}.isEmpty())
                assertTrue(original.isFile)
                assertEquals("current synthetic private prompt",app.defaultSharedPreferences.getString(PreferKey.aiSystemPrompt,null))
            }
        }
    }

    @Test @Config(qualifiers="w280dp-h720dp-night-mdpi")
    fun miuixPendingSectionApprovalNeverReplaysFullRestore(){
        withRealPending(UiDesignEngine.MIUIX){pending,original,password,gets->
            Ui(280,720).use{ui->
                val job=BackupRestoreFlow.launch(ui.activity,ui.manager,ui.activity,pending=true){
                    Restore.fetchPending(app,pending.id)
                }
                ui.track(job)
                val dialog=ui.dialog<BackupPasswordDialog>(job=job)
                ui.input(dialog,0,String(password));ui.click(dialog,"backup-password-confirm")
                val preview=ui.dialog<BackupRestorePreviewDialog>(job=job)
                ui.revealChoice(preview,"restore-preview-list","restore-ai-private","private-ai")
                ui.click(preview,"restore-ai-private");ui.assertSelected(preview,"restore-ai-private",true)
                ui.revealChoice(preview,"restore-preview-list","restore-pending-AI_CATALOGUE")
                ui.click(preview,"restore-pending-AI_CATALOGUE");ui.assertSelected(preview,"restore-pending-AI_CATALOGUE",true)
                assertFalse(ui.nodes(preview).any{node->
                    node.config.toString().contains("synthetic-archived-key") ||
                        node.config.toString().contains("synthetic-local-key")
                })
                // Only selected catalogue/private, never implicit default-route activation.
                val notChosenRoute=ui.revealChoice(preview,"restore-preview-list","restore-pending-AI_ROUTES")
                assertEquals(false,notChosenRoute.config.getOrNull(SemanticsProperties.Selected))
                ui.click(preview,"restore-approve-pending")
                // A private non-null conflict is deliberately retained rather
                // than overwritten, even when the domain is explicitly selected.
                ui.finishContinuation(job,"私人AI/记忆或章节摘要仍待身份或内容核验")
                assertEquals("current synthetic private prompt",app.defaultSharedPreferences.getString(PreferKey.aiSystemPrompt,null))
                assertTrue(app.defaultSharedPreferences.getString(PreferKey.aiProviderList,"").orEmpty().contains(archivedProvider))
                assertTrue(app.defaultSharedPreferences.getString(PreferKey.aiProviderList,"").orEmpty().contains(localProvider))
                assertEquals(localModel,app.defaultSharedPreferences.getString(PreferKey.aiCurrentModelId,null))
                // Distinct user-equivalent local edit removes only this test's
                // own conflicting value. The original archive and all other
                // current settings remain untouched. Reopen the same owned
                // ciphertext and authorize only the still-pending private domain.
                assertTrue(app.defaultSharedPreferences.edit().remove(PreferKey.aiSystemPrompt).commit())
                assertFalse(app.defaultSharedPreferences.contains(PreferKey.aiSystemPrompt))
                val privateJob=BackupRestoreFlow.launch(ui.activity,ui.manager,ui.activity,pending=true){
                    Restore.fetchPending(app,pending.id)
                }
                ui.track(privateJob)
                val privatePassword=ui.dialog<BackupPasswordDialog>(job=privateJob)
                ui.input(privatePassword,0,String(password));ui.click(privatePassword,"backup-password-confirm")
                val privatePreview=ui.dialog<BackupRestorePreviewDialog>(preview,job=privateJob)
                ui.revealChoice(privatePreview,"restore-preview-list","restore-ai-private","private-ai")
                ui.click(privatePreview,"restore-ai-private");ui.assertSelected(privatePreview,"restore-ai-private",true,"private-ai")
                assertEquals(false,ui.revealChoice(privatePreview,"restore-preview-list","restore-pending-AI_ROUTES")
                    .config.getOrNull(SemanticsProperties.Selected))
                ui.click(privatePreview,"restore-approve-pending")
                ui.finishContinuation(privateJob)
                assertEquals("archived synthetic pending prompt",app.defaultSharedPreferences.getString(PreferKey.aiSystemPrompt,null))
                assertEquals(localModel,app.defaultSharedPreferences.getString(PreferKey.aiCurrentModelId,null))
                assertTrue(app.defaultSharedPreferences.getString(PreferKey.aiProviderList,"").orEmpty().contains(archivedProvider))
                assertTrue(app.defaultSharedPreferences.getString(PreferKey.aiProviderList,"").orEmpty().contains(localProvider))
                assertEquals(1,gets.get());assertTrue(original.isFile)
                // Fresh review of same retained ciphertext, completed domains no replay.
                val second=BackupRestoreFlow.launch(ui.activity,ui.manager,ui.activity,pending=true){
                    Restore.fetchPending(app,pending.id)
                }
                ui.track(second)
                val again=ui.dialog<BackupPasswordDialog>(job=second)
                ui.input(again,0,String(password));ui.click(again,"backup-password-confirm")
                val routes=ui.dialog<BackupRestorePreviewDialog>(privatePreview,job=second)
                ui.revealChoice(routes,"restore-preview-list","restore-pending-AI_ROUTES")
                ui.click(routes,"restore-pending-AI_ROUTES");ui.assertSelected(routes,"restore-pending-AI_ROUTES",true)
                assertFalse(ui.nodes(routes).any{it.config.getOrNull(SemanticsProperties.TestTag)=="restore-pending-AI_CATALOGUE"})
                assertFalse(ui.nodes(routes).any{it.config.getOrNull(SemanticsProperties.TestTag)=="restore-ai-private"})
                ui.click(routes,"restore-approve-pending")
                ui.finishContinuation(second)
                assertEquals(archivedModel,app.defaultSharedPreferences.getString(PreferKey.aiCurrentModelId,null))
                assertEquals(archivedProvider,app.defaultSharedPreferences.getString(PreferKey.aiCurrentProviderId,null))
                assertEquals(1,gets.get());assertTrue(original.isFile)
                // Retained payload remains under the actual A ledger until explicitly discarded.
                assertEquals(pending.id,io("remaining owner"){Restore.pendingArchives(app)}.single().id)
            }
        }
    }

    @Test fun materialActualTypographyConsentSeparatesFontAndConflict()=
        verifyAppearanceConsent(UiDesignEngine.MATERIAL_EXPRESSIVE,390,844)
    @Test @Config(qualifiers="w280dp-h720dp-night-mdpi")
    fun miuixActualTypographyConsentSeparatesFontAndConflict()=
        verifyAppearanceConsent(UiDesignEngine.MIUIX,280,720)

    private fun verifyAppearanceConsent(engine:UiDesignEngine,w:Int,h:Int){
        setup(engine)
        ReadBookConfig.selectLayout(false);val oldNative=ReadBookConfig.shareConfig.copy()
        ReadBookConfig.selectLayout(true);val oldEpub=ReadBookConfig.shareConfig.copy()
        val root=java.nio.file.Files.createTempDirectory(app.cacheDir.toPath(),"appearance-host-").toFile()
        val font=File(app.externalFiles.canonicalFile,"font/fixture-ui-shared-font.ttf")
        check(!font.exists());font.parentFile!!.mkdirs()
        var pendingId:String?=null
        var prepared:Restore.PreparedRestore?=null
        fun verifySharedOwner(expectedPadding:Int,stage:String){
            val nativePath=File(app.filesDir,ReadBookConfig.shareConfigFileName).canonicalFile
            val epubPath=File(app.filesDir,ReadBookConfig.epubShareConfigFileName).canonicalFile
            assertTrue("$stage native shared owner must be current app",
                File(ReadBookConfig.shareConfigFilePath).canonicalFile==nativePath)
            assertTrue("$stage EPUB shared owner must be current app",
                File(ReadBookConfig.epubShareConfigFilePath).canonicalFile==epubPath)
            val live=ReadBookConfig.backupLayoutFiles()
            for((name,file) in mapOf(ReadBookConfig.shareConfigFileName to nativePath,
                ReadBookConfig.epubShareConfigFileName to epubPath)){
                assertTrue("$stage actual disk/live shared layout proof: $name",
                    com.google.gson.JsonParser.parseString(file.readText())==
                        com.google.gson.JsonParser.parseString(checkNotNull(live[name])))
            }
            ReadBookConfig.selectLayout(false)
            assertEquals("$stage actual shared native padding",expectedPadding,ReadBookConfig.shareConfig.paddingLeft)
        }
        try{
            app.defaultSharedPreferences.edit().putBoolean(PreferKey.onlyLatestBackup,true)
                .putBoolean(PreferKey.shareLayout,true).putBoolean(PreferKey.epubShareLayout,true).commit()
            File("src/main/assets/font/number.ttf").copyTo(font)
            ReadBookConfig.selectLayout(false);ReadBookConfig.shareConfig=ReadBookConfig.Config().apply{
                textSize=25;paddingLeft=31;textFont=font.absolutePath
            }
            ReadBookConfig.selectLayout(true);ReadBookConfig.shareConfig=ReadBookConfig.Config()
            ReadBookConfig.selectLayout(false);ReadBookConfig.saveLayoutFiles()
            verifySharedOwner(31,"before protected writer")
            val result=io("protected appearance writer"){ProtectedZipFixture.write(app,root.absolutePath)}
            val zip=File(root,result.fileName)
            assertTrue(font.delete())
            ReadBookConfig.shareConfig=ReadBookConfig.Config().apply{paddingLeft=24}
            ReadBookConfig.saveLayoutFiles()
            verifySharedOwner(24,"before safe restore")
            val start=io("initial appearance restore"){ProtectedZipFixture.prepare(app,zip)}
            assertFalse(io("safe-only restore retains independent appearance"){Restore.commitPrepared(start,emptySet())})
            verifySharedOwner(24,"after safe restore")
            pendingId=io("owned pending appearance archive"){Restore.pendingArchives(app).single().id}
            val preview=io("actual independent appearance options"){ProtectedZipFixture.preparePending(app,zip)}
            prepared=preview
            val entries=preview.pendingSections
            val field=entries.single{it.kind==Restore.PendingSectionKind.TYPOGRAPHY_SHARED_TEXT&&it.fieldName=="paddingLeft"}
            val fontChoice=entries.single{it.kind==Restore.PendingSectionKind.APPEARANCE_SHARED_TEXT}
            assertTrue("Actual typography field remains explicit conflict: available="+field.available+
                " overwrite="+field.requiresOverwrite,field.available&&field.requiresOverwrite);assertEquals("24",field.currentValue);assertEquals("31",field.sourceValue)
            assertTrue(fontChoice.available)
            val fieldTag="restore-pending-"+field.kind.name+"-"+entries.indexOf(field)
            val fontTag="restore-pending-"+fontChoice.kind.name
            Ui(w,h).use{ui->
                var chosen:Set<String>?=null
                val dialog=BackupRestorePreviewDialog.create(preview,{chosen=it},{})
                dialog.show(ui.manager,"actual-appearance-choices")
                ui.waitFor("actual native list"){ui.nodes(dialog).any{it.config.getOrNull(SemanticsProperties.TestTag)=="restore-preview-list"}}
                fun key(tag:String)=if(tag==fontTag)fontChoice.token else field.token
                fun reveal(tag:String):SemanticsNode=
                    ui.revealChoice(dialog,"restore-preview-list",tag,key(tag))
                reveal(fontTag);ui.click(dialog,fontTag);ui.assertSelected(dialog,fontTag,true,key(fontTag))
                assertTrue(reveal(fieldTag).config.getOrNull(SemanticsProperties.Disabled)!=null)
                reveal(fontTag);ui.click(dialog,fontTag);ui.assertSelected(dialog,fontTag,false,key(fontTag))
                val row=reveal(fieldTag)
                assertNull(row.config.getOrNull(SemanticsProperties.Disabled))
                val expectedValues=ui.activity.getString(R.string.backup_pending_field_values,"24","31")
                ui.waitFor("both actual conflict values"){ui.nodes(dialog).any{node->
                    node.config.getOrNull(SemanticsProperties.Text)?.any{it.text==expectedValues}==true
                }}
                ui.click(dialog,fieldTag);ui.assertSelected(dialog,fieldTag,true,key(fieldTag))
                assertTrue(reveal(fontTag).config.getOrNull(SemanticsProperties.Disabled)!=null)
                ui.click(dialog,"restore-approve-pending")
                ui.waitFor("selected exact field callback"){chosen!=null}
                assertEquals(setOf(field.token),chosen)
                val applied=io("actual selected conflicting field only"){Restore.commitPendingSections(preview,checkNotNull(chosen))}
                prepared=null
                assertEquals(1,applied.appearanceFieldsApplied)
                ReadBookConfig.selectLayout(false)
                assertEquals(31,ReadBookConfig.config.paddingLeft)
                assertEquals(ReadBookConfig.Config().textSize,ReadBookConfig.config.textSize)
                assertTrue(ReadBookConfig.config.textFont.isBlank())
                ReadBookConfig.selectLayout(true);assertTrue(ReadBookConfig.config.textFont.isBlank())
                assertTrue(zip.isFile)
            }
        }finally{
            prepared?.let{io("discard prepared appearance"){Restore.discardPrepared(it)}}
            pendingId?.let{io("discard only test pending owner"){Restore.discardPending(app,it)}}
            ReadBookConfig.selectLayout(false);ReadBookConfig.shareConfig=oldNative
            ReadBookConfig.selectLayout(true);ReadBookConfig.shareConfig=oldEpub
            ReadBookConfig.selectLayout(false);ReadBookConfig.saveLayoutFiles()
            font.delete();root.deleteRecursively();app.defaultSharedPreferences.edit().clear().commit()
        }
    }

    private fun <T> io(label:String,block:suspend()->T):T{
        val job=FutureTask{runBlocking{block()}}
        val worker=Thread(job,"protected-host-fixture").apply{isDaemon=true;start()}
        try{repeat(1200){
            if(job.isDone)return job.get(2,TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).runOneTask();Thread.sleep(20)
        };error("Fixture timeout: $label")}finally{if(!job.isDone){job.cancel(true);worker.interrupt()}}
    }
}
