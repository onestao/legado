package io.legado.app.ui.config

import android.app.Application
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.config.AppConfig
import io.legado.app.help.storage.Restore
import io.legado.app.help.storage.ArchiveTransferCipher
import io.legado.app.help.storage.RestorePendingArchives
import io.legado.app.help.storage.RestoreIdentityPlan
import io.legado.app.help.storage.RestoreExecutableRules
import io.legado.app.help.storage.RestoreAiPrivateState
import io.legado.app.help.storage.RestoreAiMemoryReferences
import io.legado.app.help.storage.ExtendedFeatureBackup
import io.legado.app.help.storage.SourceRuntimeBackup
import io.legado.app.help.storage.SourceRuntimeBackupItem
import io.legado.app.help.crypto.BasicBackupProjection
import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiDesignSettings
import io.legado.app.utils.GSON
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.runBlocking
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
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Actual native dialog with production prepared archive, real source rows,
 * callbacks, default-off choice, Back and subsequent approved DB restore. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE,qualifiers="w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeBackupRestorePreviewTest {
    @Test fun materialActualApproval()=verify(UiDesignEngine.MATERIAL_EXPRESSIVE,390,10)
    @Config(qualifiers="w280dp-h720dp-night-mdpi")
    @Test fun miuixActualApprovalAtNarrowWidth()=verify(UiDesignEngine.MIUIX,280,13)

    @Test fun materialMemoryOnlyApproval()=verify(UiDesignEngine.MATERIAL_EXPRESSIVE,390,10,true)
    @Config(qualifiers="w280dp-h720dp-night-mdpi")
    @Test fun miuixMemoryOnlyApproval()=verify(UiDesignEngine.MIUIX,280,13,true)

    @Test fun materialExecutableRuntimeIndependentApproval()=verify(UiDesignEngine.MATERIAL_EXPRESSIVE,390,10,executableOnly=true)
    @Config(qualifiers="w280dp-h720dp-night-mdpi")
    @Test fun miuixExecutableRuntimeIndependentApproval()=verify(UiDesignEngine.MIUIX,280,13,executableOnly=true)

    @Test fun materialDormantCloudAccountApproval()=verify(UiDesignEngine.MATERIAL_EXPRESSIVE,390,10,cloudOnly=true)
    @Config(qualifiers="w280dp-h720dp-night-mdpi")
    @Test fun miuixDormantCloudAccountApproval()=verify(UiDesignEngine.MIUIX,280,13,cloudOnly=true)

    private fun verify(engine:UiDesignEngine,width:Int,font:Int,memoryOnly:Boolean=false,executableOnly:Boolean=false,
                       cloudOnly:Boolean=false) {
        check(System.getProperty("native.qa.resources.enabled")=="true")
        val app=RuntimeEnvironment.getApplication();app.injectAsAppCtx()
        // This case explicitly exercises runtime credentials. Seed the actual
        // device ID before AppConst initializes; synthetic data only.
        if(executableOnly)assertTrue(android.provider.Settings.System.putString(app.contentResolver,
            android.provider.Settings.Secure.ANDROID_ID,"0123456789abcdef"))
        @Suppress("DEPRECATION")
        val info=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if(info.signatures.isNullOrEmpty())info.signatures=arrayOf(Signature(byteArrayOf(1,2,3,4)))
        @Suppress("DEPRECATION")
        assertTrue(!app.packageManager.getPackageInfo(app.packageName,PackageManager.GET_SIGNATURES).signatures.isNullOrEmpty())
        if(executableOnly)assertEquals("0123456789abcdef",io.legado.app.constant.AppConst.androidId)
        app.defaultSharedPreferences.edit().clear().commit()
        AppConfig.isEInkMode=false
        AppConfig.themeMode=if(engine==UiDesignEngine.MIUIX)"2" else "1"
        UiDesignPreferences.write(app,UiDesignSettings(engine=engine,colorMode=UiDesignColorMode.SEED,
            seedArgb=0xff983b42.toInt(),uiFontScale=font))
        val root=File(app.cacheDir,"preview-ui-test").apply{mkdirs()}
        val zip=File(root,"fixtures.zip")
        val inner=File(root,"fixture-inner.zip")
        val content=File(root,"fixture-content").apply{check(mkdir())}
        fun password()="synthetic protected preview fixture password".toCharArray()
        val source=HttpTTS(id=771,name="Synthetic HTTP",url="https://fixture.invalid/tts",
            header="{\"Authorization\":\"do-not-display-secret\"}")
        File(content,RestoreIdentityPlan.HTTP_FILE).writeText(GSON.toJson(listOf(source)))
        val projection=emptyMap<String,Any>()
        // Real current protected format: archive-private evidence and domains
        // are individually encrypted by the production exporter inside the
        // authenticated outer, not legacy raw JSON relabeled as protected.
        val pass=password()
        try{
            ArchiveTransferCipher.fromPassword(pass).use{cipher->
                RestoreIdentityPlan.exportEvidence(content,cipher::encrypt,cipher::decrypt)
                File(content,"config.xml").writeBytes(BasicBackupProjection.encode(projection))
                File(content,BasicBackupProjection.proofName).writeBytes(
                    BasicBackupProjection.proof(BasicBackupProjection.encode(projection)))
                if(cloudOnly){
                    // Explicit synthetic account definitions. S3 leaf secret
                    // follows the real archive encryption shape, while library
                    // credentials are inside the authenticated outer ZIP.
                    val account=io.legado.app.lib.cloud.S3Container(id="fixture-cloud-s3",name="Fixture private",
                        endpoint="http://127.0.0.1:9",bucket="private-bucket",prefix="Private",
                        accessKey="synthetic-access",secretKey=cipher.encrypt("do-not-display-cloud-secret"),
                        enabled=true,pathStyle=true)
                    val library=io.legado.app.help.book.library.LibraryContainerConfig(
                        account.copy(id="fixture-cloud-library",name="Fixture library",bucket="library-bucket",
                            prefix="Library",secretKey="do-not-display-library-secret"),
                        "do-not-display-library-password")
                    val values=mapOf(io.legado.app.constant.PreferKey.s3Containers to GSON.toJson(listOf(account)),
                        io.legado.app.constant.PreferKey.libraryS3Containers to GSON.toJson(listOf(library)))
                    assertEquals(projection,BasicBackupProjection.project(values))
                    io.legado.app.help.storage.BackupPreferenceXml.write(File(content,"config.xml"),values)
                }else if(executableOnly){
                    val rule=io.legado.app.data.entities.ParagraphRule(id=771,name="Fixture rule",script="do-not-display-secret")
                    val snapshot=ExtendedFeatureBackup.ParagraphRuleBackupSnapshot(
                        rules=listOf(rule),vars=listOf(io.legado.app.data.entities.ParagraphRuleVar(rule.id,"private","do-not-display-private-AI")))
                    RestoreExecutableRules.export(content,RestoreExecutableRules.PARAGRAPH_V1,GSON.toJsonTree(snapshot),
                        cipher::encrypt,cipher::decrypt)
                    val runtime=SourceRuntimeBackup(version=2,items=listOf(
                        SourceRuntimeBackupItem(
                            sourceType="httpTts", sourceKey="httpTts:771",
                            loginInfo=mapOf("token" to "do-not-display-secret"),
                            sourceVariable="native-runtime",
                            sourceValues=mapOf("token" to "do-not-display-runtime-value"))))
                    RestoreExecutableRules.export(content,RestoreExecutableRules.RUNTIME_V2,GSON.toJsonTree(runtime),
                        cipher::encrypt,cipher::decrypt)
                }else if(memoryOnly){
                    val row=io.legado.app.data.entities.AiMemoryItem(memoryId="native-preview-memory",content="do-not-display-private-AI").let{v->
                        v.copy(fingerprint=RestoreAiMemoryReferences.fingerprint(v))
                    }
                    RestoreAiMemoryReferences.export(content,RestoreAiMemoryReferences.MEMORY_V1,
                        GSON.toJsonTree(ExtendedFeatureBackup.AiMemoryBackupSnapshot(listOf(row))),cipher::encrypt,cipher::decrypt)
                }else{
                    RestoreAiPrivateState.export(content,mapOf(io.legado.app.constant.PreferKey.aiSystemPrompt to "do-not-display-private-AI"),
                        cipher::encrypt,cipher::decrypt)
                }
            }
            ZipOutputStream(inner.outputStream()).use{out->
                checkNotNull(content.listFiles()).sortedBy{it.name}.forEach{file->
                    assertTrue(file.isFile)
                    out.putNextEntry(ZipEntry(file.name));file.inputStream().use{it.copyTo(out)};out.closeEntry()
                }
            }
            CompatibleProtectedBackupZip.seal(inner,root,pass,projection).use{sealed->
                sealed.file.copyTo(zip)
            }
        }finally{pass.fill('\u0000');inner.delete();content.deleteRecursively()}
        assertEquals(CompatibleProtectedBackupZip.Format.Protected,CompatibleProtectedBackupZip.detect(zip))
        fun digest(file:File)=java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            .joinToString(""){"%02x".format(it)}
        val archiveId=digest(zip)
        val originalBytes=zip.length()
        suspend fun prepareInitial():Restore.PreparedRestore {
            val value=Restore.fetchLocal(app,Uri.fromFile(zip))
            return Restore.prepareFetched(value,password())
        }
        suspend fun prepareContinuation():Restore.PreparedRestore {
            val value=Restore.fetchPending(app,archiveId)
            return Restore.prepareFetched(value,password()).also{
                assertTrue(it.isContinuation);assertEquals(archiveId,it.preview.archiveDigest)
            }
        }
        suspend fun verifyRetained(){
            val retained=Restore.pendingArchives(app).single{it.id==archiveId}
            assertEquals(Restore.PendingArchiveState.READY,retained.state)
            assertEquals(CompatibleProtectedBackupZip.Format.Protected,retained.format)
            assertEquals(originalBytes,retained.bytes)
            val reopened=File(root,"retained-proof.zip")
            try{
                RestorePendingArchives.reopen(app,archiveId,reopened){}
                assertEquals(archiveId,digest(reopened))
                assertEquals(originalBytes,reopened.length())
                assertEquals(archiveId,digest(zip))
            }finally{reopened.delete()}
        }
        fun <T> io(label:String,block:suspend()->T):T {
            val job=FutureTask{runBlocking{block()}};val worker=Thread(job,"native-preview-fixture").apply{isDaemon=true;start()}
            try {repeat(600){if(job.isDone)return job.get(2,TimeUnit.SECONDS)
                if(it%100==0){println("PREVIEW $label $it");System.out.flush()}
                shadowOf(Looper.getMainLooper()).runOneTask();Thread.sleep(20)}
                error("Fixture timeout: $label")
            }finally{if(!job.isDone){job.cancel(true);worker.interrupt()}}
        }
        val owner=Robolectric.buildActivity(AiProviderManageActivity::class.java).setup()
        val manager=owner.get().supportFragmentManager
        val height=if(width==280)720 else 844
        val frame=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);val canvas=Canvas(frame)
        var dialog:BackupRestorePreviewDialog?=null
        fun pump() {
            Snapshot.sendApplyNotifications();shadowOf(Looper.getMainLooper()).runOneTask()
            manager.executePendingTransactions()
            val host=owner.get().window.decorView
            if(host.isAttachedToWindow){host.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));host.layout(0,0,width,height);host.draw(canvas)}
            dialog?.dialog?.window?.decorView?.takeIf{it.isAttachedToWindow}?.let { child ->
                child.measure(View.MeasureSpec.makeMeasureSpec(width-24,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height-80,View.MeasureSpec.AT_MOST))
                child.layout(0,0,child.measuredWidth,child.measuredHeight)
                frame.eraseColor(android.graphics.Color.TRANSPARENT);child.draw(canvas)
            }
            Snapshot.sendApplyNotifications();Thread.sleep(10)
        }
        fun roots(v:View):List<ViewRootForTest> = if(v is ViewRootForTest) listOf(v)
            else if(v is ViewGroup)(0 until v.childCount).flatMap{roots(v.getChildAt(it))} else emptyList()
        fun nodes()=dialog?.dialog?.window?.decorView?.takeIf{it.isAttachedToWindow}?.let{rootView->
            roots(rootView).flatMap{it.semanticsOwner.getAllSemanticsNodes(false)}
        }.orEmpty()
        fun tagged(tag:String)=nodes().singleOrNull{it.config.getOrNull(SemanticsProperties.TestTag)==tag}
        fun all(node:SemanticsNode):List<SemanticsNode> = listOf(node)+node.children.flatMap(::all)
        fun contained(outer:SemanticsNode,node:SemanticsNode):Boolean{
            val a=outer.boundsInRoot;val b=node.boundsInRoot
            return a.width>=40f&&a.height>=40f&&b.width>=40f&&b.height>=40f&&
                b.left>=a.left-1f&&b.right<=a.right+1f&&b.top>=a.top-1f&&b.bottom<=a.bottom+1f
        }
        fun realControl(tag:String):SemanticsNode?{
            val outer=tagged(tag)?:return null
            val controls=all(outer).filter{
                contained(outer,it)&&(it.config.getOrNull(SemanticsActions.OnClick)?.action!=null||
                    (it.config.getOrNull(SemanticsProperties.Selected)!=null&&
                        it.config.getOrNull(SemanticsProperties.Disabled)!=null))
            }
            check(controls.size<=1){"Multiple actual contained preview controls"}
            return controls.singleOrNull()
        }
        fun geometry(n:SemanticsNode):String{
            val horizontal=n.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange)
            return "bounds="+n.boundsInRoot+" size="+n.size+" pos="+n.positionInRoot+
                " horizontal="+horizontal?.let{it.value().toString()+"/"+it.maxValue()}+
                " action="+(n.config.getOrNull(SemanticsActions.OnClick)!=null)+
                " selected="+n.config.getOrNull(SemanticsProperties.Selected)+
                " disabled="+(n.config.getOrNull(SemanticsProperties.Disabled)!=null)
        }
        // Only actual horizontal overflow may be corrected by scrolling the
        // existing footer. A vertically clipped/zero-height frame is a real
        // failure, not permission to invoke an invisible consent action.
        fun revealHorizontalFooter(tag:String):Boolean{
            val target=tagged(tag)?:return false
            val parent=generateSequence(target.parent){it.parent}.firstOrNull{
                it.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange)!=null&&
                    it.config.getOrNull(SemanticsActions.ScrollBy)?.action!=null
            }?:return false
            val viewport=parent.boundsInRoot
            val position=target.positionInRoot
            val size=target.size
            if(viewport.height<40f||viewport.width<40f||size.height<40||size.width<40||
                minOf(position.y+size.height,viewport.bottom)-maxOf(position.y,viewport.top)<40f)return false
            val delta=when{
                position.x<viewport.left->position.x-viewport.left
                position.x+size.width>viewport.right->position.x+size.width-viewport.right
                else->return false
            }
            val range=checkNotNull(parent.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange))
            val logical=if(range.reverseScrolling)-delta else delta
            val amount=logical.coerceIn(-range.value(),(range.maxValue()-range.value()).coerceAtLeast(0f))
            if(!amount.isFinite()||kotlin.math.abs(amount)<1f)return false
            val action=checkNotNull(parent.config.getOrNull(SemanticsActions.ScrollBy)?.action)
            return action(amount,0f)
        }
        var cloudScrollKeys=emptyMap<String,String>()
        fun waitTag(tag:String, predicate:(SemanticsNode)->Boolean={true}):SemanticsNode {
            fun matching()=realControl(tag)?.takeIf(predicate)
            repeat(120){pump();matching()?.let{return it}}
            val key=when(tag){
                "restore-select-all"->"source-controls"
                "restore-ai-private"->"private-ai"
                "restore-executable"->"executable-rules"
                "restore-runtime"->"source-runtime"
                else->cloudScrollKeys[tag]
            }
            if(key!=null){
                val list=tagged("restore-preview-list")?:error("Actual preview list missing")
                val index=checkNotNull(list.config.getOrNull(SemanticsProperties.IndexForKey)).invoke(key)
                assertTrue("Exact lazy item exists",index>=0)
                val scroll=checkNotNull(list.config.getOrNull(SemanticsActions.ScrollToIndex)?.action)
                assertTrue(scroll(index))
                repeat(120){pump();matching()?.let{return it}}
            }else if(tag in setOf("restore-approve","restore-approve-pending","restore-cancel")){
                // Repeatedly exercise the actual horizontal scroll operation
                // only if measured content is horizontally outside the footer.
                repeat(3){
                    if(revealHorizontalFooter(tag)){
                        repeat(40){pump();matching()?.let{return it}}
                    }
                }
            }
            val observed=tagged(tag)?.let{node->
                generateSequence(node as SemanticsNode?){it.parent}.take(8).map(::geometry).toList()
            }
            error("Actual preview control not fully visible: $tag geometry=$observed")
        }
        fun click(tag:String) {
            val row=waitTag(tag);assertTrue(row.boundsInRoot.height>=40f&&row.boundsInRoot.width>=40f)
            assertNull(row.config.getOrNull(SemanticsProperties.Disabled))
            assertTrue(checkNotNull(row.config.getOrNull(SemanticsActions.OnClick)?.action).invoke())
            pump()
        }
        try {
            // Each method is a fresh native worker. An existing row is not
            // silently deleted to make cancellation/no-write assertions pass.
            io("fresh exact database before initial preview"){assertEquals(0,appDb.httpTTSDao.count)}
            val prep=io("prepare"){prepareInitial()}
            var selected:Set<String>?=null;var discarded=0
            dialog=BackupRestorePreviewDialog.create(prep,{selected=it},{discarded++})
            dialog!!.show(manager,"actual-preview")
            waitTag("restore-approve")
            if(executableOnly){waitTag("restore-executable");waitTag("restore-runtime")}
            else if(!cloudOnly)waitTag("restore-ai-private")
            assertFalse(nodes().any{it.config.toString().contains("do-not-display-secret") ||
                it.config.toString().contains("do-not-display-private-AI") ||
                it.config.toString().contains("do-not-display-runtime-value")})
            click("restore-cancel")
            repeat(12){pump()}
            assertEquals(1,discarded);assertNull(selected)
            io("discard"){Restore.discardPrepared(prep);assertEquals(0,appDb.httpTTSDao.count)}
            val backPreview=io("prepare for Back"){prepareInitial()}
            dialog=BackupRestorePreviewDialog.create(backPreview,{selected=it},{discarded++})
            dialog!!.show(manager,"actual-preview-back")
            waitTag("restore-approve")
            @Suppress("DEPRECATION")
            dialog!!.dialog!!.onBackPressed()
            repeat(12){pump()}
            assertEquals(2,discarded);assertNull(selected)
            io("discard Back"){Restore.discardPrepared(backPreview);assertEquals(0,appDb.httpTTSDao.count)}
            val second=io("prepare again"){prepareInitial()}
            dialog=BackupRestorePreviewDialog.create(second,{selected=it},{discarded++})
            dialog!!.show(manager,"actual-preview-confirm")
            val row=second.preview.rows.single()
            click("restore-select-all")
            click("restore-approve")
            repeat(12){pump()}
            assertEquals(setOf(row.token),selected);assertEquals(2,discarded)
            io("committed actual selected"){
                assertFalse(Restore.commitPrepared(second,checkNotNull(selected)))
                assertEquals(1,appDb.httpTTSDao.count)
                verifyRetained()
            }
            assertFalse(second.directory.exists())
            assertFalse(app.defaultSharedPreferences.contains(io.legado.app.constant.PreferKey.aiSystemPrompt))
            if(cloudOnly){
                io("initial restore does not import cloud accounts"){
                    assertTrue(io.legado.app.lib.cloud.S3ContainerManager.containers().isEmpty())
                    assertTrue(io.legado.app.help.book.library.LibraryContainerManager.containers().isEmpty())
                }
                val continued=io("actual retained account choices"){prepareContinuation()}
                val ordinary=continued.pendingSections.single{it.kind==Restore.PendingSectionKind.CLOUD_S3_ACCOUNT}
                val library=continued.pendingSections.single{it.kind==Restore.PendingSectionKind.CLOUD_LIBRARY_ACCOUNT}
                fun tag(section:Restore.PendingSection)="restore-pending-"+section.kind.name+"-"+continued.pendingSections.indexOf(section)
                cloudScrollKeys=mapOf(tag(ordinary) to ordinary.token,tag(library) to library.token)
                assertTrue(ordinary.available&&library.available)
                selected=null
                dialog=BackupRestorePreviewDialog.create(continued,{selected=it},{discarded++})
                dialog!!.show(manager,"actual-preview-cloud")
                fun noSecret()=assertFalse(nodes().any{n->n.config.toString().contains("do-not-display-cloud-secret")||
                    n.config.toString().contains("do-not-display-library-secret")||
                    n.config.toString().contains("do-not-display-library-password")})
                waitTag(tag(ordinary)){it.config.getOrNull(SemanticsProperties.Selected)==false}
                noSecret()
                waitTag(tag(library)){it.config.getOrNull(SemanticsProperties.Selected)==false}
                noSecret()
                click(tag(ordinary))
                waitTag(tag(ordinary)){it.config.getOrNull(SemanticsProperties.Selected)==true}
                waitTag(tag(library)){it.config.getOrNull(SemanticsProperties.Selected)==false}
                click("restore-approve-pending");repeat(12){pump()}
                assertEquals(setOf(ordinary.token),selected)
                io("one actual cloud account approved"){
                    val result=Restore.commitPendingSections(continued,checkNotNull(selected))
                    assertEquals(1,result.cloudAccountsApplied)
                    assertTrue(Restore.PendingSectionKind.CLOUD_S3_ACCOUNT in result.applied)
                    assertFalse(Restore.PendingSectionKind.CLOUD_LIBRARY_ACCOUNT in result.applied)
                    assertFalse(io.legado.app.lib.cloud.S3ContainerManager.containers().single().enabled)
                    assertTrue(io.legado.app.help.book.library.LibraryContainerManager.containers().isEmpty())
                    verifyRetained()
                }
                return
            }
            if(memoryOnly)io("memory not selected"){assertNull(appDb.aiMemoryDao.item("native-preview-memory"))}
            if(executableOnly){
                val mappedSource=io("source select all excludes executable and runtime"){
                    assertTrue(appDb.paragraphRuleDao.all().isEmpty())
                    // Imported HTTP sources are allocated a fresh local ID; the
                    // archive ID is reserved, never a runtime destination.
                    val mapped=appDb.httpTTSDao.all.single()
                    assertTrue(mapped.id>0L&&mapped.id!=source.id)
                    assertEquals(RestoreIdentityPlan.contract(source),RestoreIdentityPlan.contract(mapped))
                    assertNull(appDb.httpTTSDao.get(source.id))
                    assertNull(appDb.cacheDao.get("userInfo_${source.getKey()}"))
                    assertNull(appDb.cacheDao.get("sourceVariable_${source.getKey()}"))
                    assertNull(appDb.cacheDao.get("v_${source.getKey()}_token"))
                    assertNull(appDb.cacheDao.get("userInfo_${mapped.getKey()}"))
                    assertNull(appDb.cacheDao.get("sourceVariable_${mapped.getKey()}"))
                    assertNull(appDb.cacheDao.get("v_${mapped.getKey()}_token"))
                    mapped
                }
                val both=io("actual retained continuation"){prepareContinuation()}
                assertTrue(both.runtimeNeedsExecutableSelection)
                selected=null
                dialog=BackupRestorePreviewDialog.create(both,{selected=it},{discarded++})
                dialog!!.show(manager,"actual-preview-executable-runtime")
                fun runtimeState(enabled:Boolean,chosen:Boolean?=null)=waitTag("restore-runtime"){node->
                    (node.config.getOrNull(SemanticsProperties.Disabled)==null)==enabled &&
                        (chosen==null||node.config.getOrNull(SemanticsProperties.Selected)==chosen)
                }
                fun executableState(chosen:Boolean)=waitTag("restore-executable"){
                    it.config.getOrNull(SemanticsProperties.Selected)==chosen
                }
                runtimeState(false,false)
                click("restore-executable")
                executableState(true)
                runtimeState(true,false)
                click("restore-runtime")
                runtimeState(true,true)
                click("restore-executable")
                executableState(false)
                runtimeState(false,false)
                click("restore-executable")
                executableState(true)
                // Deselecting executable must have cleared runtime; each
                // permission is a distinct real row, never select-all.
                runtimeState(true,false)
                click("restore-runtime");click("restore-approve-pending");repeat(12){pump()}
                assertEquals(setOf(both.executable.executableToken,both.executable.runtimeToken),selected)
                io("both actual pending domains approved"){
                    val result=Restore.commitPendingSections(both,checkNotNull(selected))
                    assertTrue(result.executableComplete)
                    assertTrue(result.runtimeComplete)
                    val rule=appDb.paragraphRuleDao.all().single()
                    assertEquals("do-not-display-private-AI",appDb.paragraphRuleDao.varValue(rule.id,"private"))
                    val target=appDb.httpTTSDao.all.single()
                    assertEquals(mappedSource.id,target.id)
                    assertEquals(RestoreIdentityPlan.contract(source),RestoreIdentityPlan.contract(target))
                    assertNull(appDb.httpTTSDao.get(source.id))
                    assertEquals("native-runtime",appDb.cacheDao.get("sourceVariable_${target.getKey()}")?.value)
                    val storedLogin=checkNotNull(appDb.cacheDao.get("userInfo_${target.getKey()}")?.value)
                    assertFalse(storedLogin.contains("do-not-display-secret"))
                    assertEquals(mapOf("token" to "do-not-display-secret"),target.getLoginInfoMap())
                    assertEquals("do-not-display-runtime-value",appDb.cacheDao.get("v_${target.getKey()}_token")?.value)
                    assertEquals("do-not-display-runtime-value",target.get("token"))
                    assertEquals("native-runtime",target.getVariable())
                    assertNull(appDb.cacheDao.get("userInfo_${source.getKey()}"))
                    assertNull(appDb.cacheDao.get("sourceVariable_${source.getKey()}"))
                    assertNull(appDb.cacheDao.get("v_${source.getKey()}_token"))
                    assertTrue(appDb.paragraphRuleDao.allBookRules().none{it.enabled})
                    verifyRetained()
                }
                return
            }
            val third=io("private explicit retained continuation"){prepareContinuation()}
            selected=null
            dialog=BackupRestorePreviewDialog.create(third,{selected=it},{discarded++})
            dialog!!.show(manager,"actual-preview-private")
            click("restore-ai-private")
            click("restore-approve-pending")
            repeat(12){pump()}
            assertEquals(setOf(third.aiPrivate.token),selected)
            io("private actual pending commit"){
                val result=Restore.commitPendingSections(third,checkNotNull(selected))
                assertTrue(result.privateComplete)
                verifyRetained()
            }
            if(memoryOnly)io("memory selected"){
                assertEquals("do-not-display-private-AI",appDb.aiMemoryDao.item("native-preview-memory")?.content)
                assertFalse(app.defaultSharedPreferences.contains(io.legado.app.constant.PreferKey.aiSystemPrompt))
            }else assertEquals("do-not-display-private-AI",
                app.defaultSharedPreferences.getString(io.legado.app.constant.PreferKey.aiSystemPrompt,null))
        } finally {
            dialog?.dismissAllowingStateLoss()
            try{io("discard only actual fixture pending owner"){
                if(Restore.pendingArchives(app).any{it.id==archiveId}){
                    assertTrue(Restore.discardPending(app,archiveId))
                    assertTrue(Restore.pendingArchives(app).none{it.id==archiveId})
                    assertEquals(archiveId,digest(zip))
                }
            }}finally{owner.pause().stop().destroy();frame.recycle();root.deleteRecursively()}
        }
    }
}
