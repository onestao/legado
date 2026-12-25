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
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.config.AppConfig
import io.legado.app.help.storage.Restore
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

    private fun verify(engine:UiDesignEngine,width:Int,font:Int,memoryOnly:Boolean=false,executableOnly:Boolean=false) {
        check(System.getProperty("native.qa.resources.enabled")=="true")
        val app=RuntimeEnvironment.getApplication();app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val info=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if(info.signatures.isNullOrEmpty())info.signatures=arrayOf(Signature(byteArrayOf(1,2,3,4)))
        @Suppress("DEPRECATION")
        assertTrue(!app.packageManager.getPackageInfo(app.packageName,PackageManager.GET_SIGNATURES).signatures.isNullOrEmpty())
        app.defaultSharedPreferences.edit().clear().commit()
        AppConfig.isEInkMode=false
        AppConfig.themeMode=if(engine==UiDesignEngine.MIUIX)"2" else "1"
        UiDesignPreferences.write(app,UiDesignSettings(engine=engine,colorMode=UiDesignColorMode.SEED,
            seedArgb=0xff983b42.toInt(),uiFontScale=font))
        val root=File(app.cacheDir,"preview-ui-test").apply{mkdirs()}
        val zip=File(root,"fixtures.zip")
        val source=HttpTTS(id=771,name="Synthetic HTTP",url="https://fixture.invalid/tts",
            header="{\"Authorization\":\"do-not-display-secret\"}")
        ZipOutputStream(zip.outputStream()).use {
            it.putNextEntry(ZipEntry("httpTTS.json"));it.write(GSON.toJson(listOf(source)).toByteArray());it.closeEntry()
            if(executableOnly){
                val rule=io.legado.app.data.entities.ParagraphRule(id=771,name="Fixture rule",script="do-not-display-secret")
                val snapshot=io.legado.app.help.storage.ExtendedFeatureBackup.ParagraphRuleBackupSnapshot(
                    rules=listOf(rule),vars=listOf(io.legado.app.data.entities.ParagraphRuleVar(rule.id,"private","do-not-display-private-AI")))
                it.putNextEntry(ZipEntry(io.legado.app.help.storage.ExtendedFeatureBackup.PARAGRAPH_RULES_FILE))
                it.write(GSON.toJson(snapshot).toByteArray());it.closeEntry()
                val runtime=io.legado.app.help.storage.SourceRuntimeBackup(items=listOf(
                    io.legado.app.help.storage.SourceRuntimeBackupItem("httpTts","httpTts:771",
                        mapOf("token" to "do-not-display-secret"),"native-runtime")))
                it.putNextEntry(ZipEntry("sourceRuntime.json"));it.write(GSON.toJson(runtime).toByteArray());it.closeEntry()
            }else if(memoryOnly){
                val row=io.legado.app.data.entities.AiMemoryItem(memoryId="native-preview-memory",content="do-not-display-private-AI").let{v->
                    v.copy(fingerprint=io.legado.app.help.storage.RestoreAiMemoryReferences.fingerprint(v))
                }
                it.putNextEntry(ZipEntry(io.legado.app.help.storage.ExtendedFeatureBackup.AI_MEMORY_FILE))
                it.write(GSON.toJson(io.legado.app.help.storage.ExtendedFeatureBackup.AiMemoryBackupSnapshot(listOf(row))).toByteArray())
                it.closeEntry()
            }else{
                it.putNextEntry(ZipEntry("config.xml"))
                it.write("""<map><string name="${io.legado.app.constant.PreferKey.aiSystemPrompt}">do-not-display-private-AI</string></map>""".toByteArray())
                it.closeEntry()
            }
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
            Snapshot.sendApplyNotifications()
        }
        fun roots(v:View):List<ViewRootForTest> = if(v is ViewRootForTest) listOf(v)
            else if(v is ViewGroup)(0 until v.childCount).flatMap{roots(v.getChildAt(it))} else emptyList()
        fun nodes()=dialog?.dialog?.window?.decorView?.takeIf{it.isAttachedToWindow}?.let{rootView->
            roots(rootView).flatMap{it.semanticsOwner.getAllSemanticsNodes(true)}
        }.orEmpty()
        fun waitTag(tag:String):androidx.compose.ui.semantics.SemanticsNode {
            repeat(60){pump();nodes().firstOrNull{it.config.getOrNull(SemanticsProperties.TestTag)==tag}?.let{return it}}
            error("Missing actual preview tag: $tag")
        }
        fun click(tag:String) {
            val row=waitTag(tag);assertTrue(row.boundsInRoot.height>=40f)
            assertTrue(checkNotNull(row.config.getOrNull(SemanticsActions.OnClick)?.action).invoke())
        }
        try {
            val prep=io("prepare"){Restore.prepareLocal(app,Uri.fromFile(zip))}
            var selected:Set<String>?=null;var discarded=0
            dialog=BackupRestorePreviewDialog.create(prep,{selected=it},{discarded++})
            dialog!!.show(manager,"actual-preview")
            waitTag("restore-approve")
            if(executableOnly){waitTag("restore-executable");waitTag("restore-runtime")}
            else waitTag("restore-ai-private")
            assertFalse(nodes().any{it.config.toString().contains("do-not-display-secret") ||
                it.config.toString().contains("do-not-display-private-AI")})
            click("restore-cancel")
            repeat(12){pump()}
            assertEquals(1,discarded);assertNull(selected)
            io("discard"){Restore.discardPrepared(prep);assertEquals(0,appDb.httpTTSDao.count)}
            val backPreview=io("prepare for Back"){Restore.prepareLocal(app,Uri.fromFile(zip))}
            dialog=BackupRestorePreviewDialog.create(backPreview,{selected=it},{discarded++})
            dialog!!.show(manager,"actual-preview-back")
            waitTag("restore-approve")
            @Suppress("DEPRECATION")
            dialog!!.dialog!!.onBackPressed()
            repeat(12){pump()}
            assertEquals(2,discarded);assertNull(selected)
            io("discard Back"){Restore.discardPrepared(backPreview);assertEquals(0,appDb.httpTTSDao.count)}
            val second=io("prepare again"){Restore.prepareLocal(app,Uri.fromFile(zip))}
            dialog=BackupRestorePreviewDialog.create(second,{selected=it},{discarded++})
            dialog!!.show(manager,"actual-preview-confirm")
            val row=second.preview.rows.single()
            click("restore-select-all")
            click("restore-approve")
            repeat(12){pump()}
            assertEquals(setOf(row.token),selected);assertEquals(2,discarded)
            io("committed actual selected"){Restore.commitPrepared(second,checkNotNull(selected));assertEquals(1,appDb.httpTTSDao.count)}
            assertFalse(second.directory.exists())
            assertFalse(app.defaultSharedPreferences.contains(io.legado.app.constant.PreferKey.aiSystemPrompt))
            if(memoryOnly)io("memory not selected"){assertNull(appDb.aiMemoryDao.item("native-preview-memory"))}
            if(executableOnly){
                io("source select all excludes executable and runtime"){
                    assertTrue(appDb.paragraphRuleDao.all().isEmpty())
                    assertNull(appDb.cacheDao.get("sourceVariable_httpTts:771"))
                }
                val runtimeOnly=io("runtime preview"){Restore.prepareLocal(app,Uri.fromFile(zip))}
                dialog=BackupRestorePreviewDialog.create(runtimeOnly,{selected=it},{discarded++})
                dialog!!.show(manager,"actual-preview-runtime-only")
                click("restore-runtime");click("restore-approve");repeat(12){pump()}
                assertEquals(setOf(runtimeOnly.executable.runtimeToken),selected)
                io("runtime approval alone"){
                    Restore.commitPrepared(runtimeOnly,checkNotNull(selected))
                    assertEquals("native-runtime",appDb.cacheDao.get("sourceVariable_httpTts:771")?.value)
                    assertTrue(appDb.paragraphRuleDao.all().isEmpty())
                }
                val both=io("both preview"){Restore.prepareLocal(app,Uri.fromFile(zip))}
                dialog=BackupRestorePreviewDialog.create(both,{selected=it},{discarded++})
                dialog!!.show(manager,"actual-preview-executable-runtime")
                click("restore-executable");click("restore-runtime");click("restore-approve");repeat(12){pump()}
                assertEquals(setOf(both.executable.executableToken,both.executable.runtimeToken),selected)
                io("both approved"){
                    Restore.commitPrepared(both,checkNotNull(selected))
                    val rule=appDb.paragraphRuleDao.all().single()
                    assertEquals("do-not-display-private-AI",appDb.paragraphRuleDao.varValue(rule.id,"private"))
                    assertTrue(appDb.paragraphRuleDao.allBookRules().none{it.enabled})
                }
                return
            }
            val third=io("private explicit approval"){Restore.prepareLocal(app,Uri.fromFile(zip))}
            dialog=BackupRestorePreviewDialog.create(third,{selected=it},{discarded++})
            dialog!!.show(manager,"actual-preview-private")
            click("restore-ai-private")
            click("restore-approve")
            repeat(12){pump()}
            assertEquals(setOf(third.aiPrivate.token),selected)
            io("private commit"){Restore.commitPrepared(third,checkNotNull(selected))}
            if(memoryOnly)io("memory selected"){
                assertEquals("do-not-display-private-AI",appDb.aiMemoryDao.item("native-preview-memory")?.content)
                assertFalse(app.defaultSharedPreferences.contains(io.legado.app.constant.PreferKey.aiSystemPrompt))
            }else assertEquals("do-not-display-private-AI",
                app.defaultSharedPreferences.getString(io.legado.app.constant.PreferKey.aiSystemPrompt,null))
        } finally {dialog?.dismissAllowingStateLoss();owner.pause().stop().destroy();frame.recycle();root.deleteRecursively()}
    }
}
