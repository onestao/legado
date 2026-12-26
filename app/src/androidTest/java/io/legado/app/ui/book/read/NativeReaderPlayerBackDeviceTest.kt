package io.legado.app.ui.book.read

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.Window
import androidx.activity.BackEventCompat
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.constant.Status
import io.legado.app.data.appDb
import io.legado.app.help.book.BookHelp
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.TextReadEnginePolicy
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.model.ReadBook
import io.legado.app.model.localBook.LocalBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.widget.compose.PredictiveBackPreview
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Actual native reader/player and hardware PixelCopy. AndroidX native
 * dispatch callbacks are injected, not a physical OS-edge gesture claim.
 * No real TTS service, AI calls, remote source or user book. */
@RunWith(AndroidJUnit4::class)
class NativeReaderPlayerBackDeviceTest {
    private val inst=InstrumentationRegistry.getInstrumentation()
    private val app=inst.targetContext
    private val out get()=File(app.filesDir,"visual-device-instrumentation/reader-player-back").apply{mkdirs()}
    private fun shell(command:String)=ParcelFileDescriptor.AutoCloseInputStream(
        inst.uiAutomation.executeShellCommand(command)).bufferedReader().use{it.readText().trim()}
    private fun roots(v:View):List<ViewRootForTest> = buildList{
        if(v is ViewRootForTest)add(v)
        if(v is ViewGroup)for(i in 0 until v.childCount)addAll(roots(v.getChildAt(i)))
    }
    private fun snapshot(window:Window,name:String):Bitmap{
        var w=0;var h=0
        inst.runOnMainSync{
            assertTrue(window.decorView.isHardwareAccelerated)
            w=window.decorView.width;h=window.decorView.height
        }
        val bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        try{
            val done=CountDownLatch(1);var result=-1
            PixelCopy.request(window,bitmap,{result=it;done.countDown()},Handler(Looper.getMainLooper()))
            assertTrue(done.await(8,TimeUnit.SECONDS));assertEquals(PixelCopy.SUCCESS,result)
            File(out,"$name.png").outputStream().use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
            return bitmap
        }catch(t:Throwable){bitmap.recycle();throw t}
    }
    private fun distance(a:Bitmap,b:Bitmap):Double{
        assertEquals(a.width,b.width);assertEquals(a.height,b.height)
        var sum=0.0;var n=0
        // Real central reader content, away from status/navigation bars and
        // the collapsed capsule. Underlay comparison is at progress=1 in
        // the same full-player system-bar geometry, not a different layout.
        for(y in a.height/4 until a.height*2/3 step 4)for(x in a.width/5 until a.width*4/5 step 4){
            val p=a.getPixel(x,y);val q=b.getPixel(x,y)
            sum+=abs(Color.red(p)-Color.red(q))+abs(Color.green(p)-Color.green(q))+abs(Color.blue(p)-Color.blue(q))
            n+=3
        }
        return sum/n
    }
    @Test fun actualNativeExpandedPanelBackRevealCancelCommitAndExternalStopLease(){
        require(app.packageName=="io.legado.app.tts.test"&&Build.VERSION.SDK_INT>=34)
        require(InstrumentationRegistry.getArguments().getString("reader_back_fixture")=="disposable-emulator-only")
        require(Build.FINGERPRINT.lowercase().contains("generic")||Build.MODEL.lowercase().contains("sdk"))
        check(ReadBook.book==null&&!BaseReadAloudService.isRun)
        val oldAnimatorScale=shell("settings get global animator_duration_scale")
        require(oldAnimatorScale=="null"||oldAnimatorScale.matches(Regex("[0-9]+(\\.[0-9]+)?")))
        val pref=app.defaultSharedPreferences
        val keys=listOf(PreferKey.syncBookProgress,PreferKey.syncBookProgressPlus)
        val saved=pref.all.filterKeys{it in keys}
        val helpKeys=listOf("readHelpVersion","readMenuHelpVersion")
        val helpSaved=LocalConfig.all.filterKeys{it in helpKeys}
        val oldEngine=AppConfig.textReadEngine;val oldEink=AppConfig.isEInkMode
        val oldDesign=UiDesignPreferences.read(app)
        val running=BaseReadAloudService::class.java.getDeclaredField("isRun").apply{isAccessible=true}
        val pause=BaseReadAloudService::class.java.getDeclaredField("pause").apply{isAccessible=true}
        val oldRun=running.getBoolean(null);val oldPause=pause.getBoolean(null)
        val file=File.createTempFile("reader-back-fixture-",".txt",app.cacheDir)
        file.writeText("Chapter 1\n"+"Synthetic retained reader. 甲乙丙丁戊己庚辛。\n".repeat(120))
        val book=LocalBook.importFile(Uri.fromFile(file))
        val bitmaps=mutableListOf<Bitmap>()
        File(out,"metrics.txt").delete()
        try{
            shell("settings put global animator_duration_scale 1")
            assertEquals(1f,shell("settings get global animator_duration_scale").toFloat(),0f)
            inst.runOnMainSync{
                pref.edit().putBoolean(PreferKey.syncBookProgress,false).putBoolean(PreferKey.syncBookProgressPlus,false).commit()
                LocalConfig.edit().putInt("readHelpVersion",1).putInt("readMenuHelpVersion",1).commit()
                AppConfig.textReadEngine=TextReadEnginePolicy.NATIVE;AppConfig.isEInkMode=false
                // This device fixture proves actual retained pixels and
                // lifecycle, independent of a separate optical hardware gate.
                UiDesignPreferences.write(app,oldDesign.copy(glass=false))
            }
            val intent=Intent(app,ReadBookActivity::class.java).putExtra("bookUrl",book.bookUrl)
                .putExtra("inBookshelf",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ActivityScenario.launch<ReadBookActivity>(intent).use{scenario->
                lateinit var source:ViewGroup;lateinit var panel:ReadAloudPlayerPanel;lateinit var window:Window
                fun main(block:(ReadBookActivity)->Unit)=scenario.onActivity{block(it)}
                fun await(label:String,predicate:()->Boolean){
                    val end=SystemClock.uptimeMillis()+15000L
                    while(SystemClock.uptimeMillis()<end){
                        var ok=false;main{ok=predicate()};if(ok)return
                        SystemClock.sleep(80)
                    }
                    var diagnostics = ""
                    main {
                        val target = panel.fullBackDestination()
                        diagnostics = "expanded=${panel.isExpanded()} overlay=${panel.isAnyOverlayActive()} " +
                            "settled=${panel.fullBackMotionSettled()} owns=${panel.ownsFullBackDestination(target)} " +
                            "openToken=${target.openToken} childCount=${panel.childCount}"
                    }
                    fail("Actual native reader-player $label; $diagnostics")
                }
                fun preview():PredictiveBackPreview?=roots(panel).flatMap{
                    it.semanticsOwner.getAllSemanticsNodes(false)
                }.mapNotNull{it.config.getOrNull(PlayerFullBackPreviewKey)}.singleOrNull()
                main{
                    source=it.findViewById(R.id.read_content_container)
                    panel=it.findViewById(R.id.read_aloud_player_panel);window=it.window
                }
                await("actual native reader text"){
                    ReadBook.book?.bookUrl==book.bookUrl&&ReadBook.curTextChapter?.isCompleted==true&&
                    ReadBook.curTextChapter?.pages?.any{it.text.contains("Synthetic retained reader")}==true&&
                    source.findViewById<View>(R.id.read_view).isShown
                }
                val position=ReadBook.durChapterIndex to ReadBook.durChapterPos
                val producer=source
                fun unchanged(){
                    assertSame(producer,source);assertEquals(position,ReadBook.durChapterIndex to ReadBook.durChapterPos)
                }
                fun expand(){
                    lateinit var previous: PlayerFullBackDestination
                    main{
                        previous=panel.fullBackDestination()
                        running.setBoolean(null,true);pause.setBoolean(null,true)
                        panel.setForegroundActive(true);panel.onAloudState(Status.PAUSE,autoExpand=false)
                        panel.openFromBottom(force=true)
                    }
                    await("actual settled expanded route after token ${previous.openToken}"){
                        val current=panel.fullBackDestination()
                        current.book===previous.book&&current.openToken!=previous.openToken&&
                            panel.isExpanded()&&panel.fullBackMotionSettled()&&
                            panel.ownsFullBackDestination(current)
                    }
                }
                fun start(){
                    main{it.onBackPressedDispatcher.dispatchOnBackStarted(BackEventCompat(0f,400f,0f,BackEventCompat.EDGE_LEFT))}
                }
                fun progress(v:Float){
                    main{it.onBackPressedDispatcher.dispatchOnBackProgressed(BackEventCompat(0f,400f,v,BackEventCompat.EDGE_LEFT))}
                    await("progress $v") { preview()?.let{it.active&&abs(it.progress-v)<.001f}==true }
                    main{unchanged();assertTrue(panel.isExpanded())}
                }
                fun image(name:String):Bitmap{
                    // Positive frame-commit barrier after actual preview was
                    // observed; no fixed animation sleep.
                    val frame=CountDownLatch(1)
                    main{source.viewTreeObserver.registerFrameCommitCallback{frame.countDown()};panel.invalidate()}
                    assertTrue(frame.await(5,TimeUnit.SECONDS))
                    return snapshot(window,name).also{bitmaps+=it}
                }
                try{
                    expand();val full=image("full")
                    start();progress(.6f);val mid=image("progress-60")
                    progress(1f);val under=image("progress-100")
                    val total=distance(full,under);val remaining=distance(mid,under)
                    assertTrue("Full player obscures actual source",total>3.0)
                    assertTrue("Real intermediate reveal is closer to actual retained reader pixels",remaining<total*.8)
                    progress(.25f);val reverse=image("progress-reverse-25")
                    assertTrue("Reversing actual native progress restores outgoing pixels",
                        distance(reverse,under)>remaining)
                    main{it.onBackPressedDispatcher.dispatchOnBackCancelled()}
                    await("cancel restores expanded"){panel.isExpanded()&&preview()==PredictiveBackPreview.Idle}
                    val cancelled=image("cancelled")
                    assertTrue("Cancellation restores player appearance",distance(cancelled,full)<total*.25)
                    main{unchanged()}
                    start();progress(.7f)
                    main{it.onBackPressedDispatcher.onBackPressed()}
                    await("commit existing collapse action"){
                        !panel.isExpanded()&&panel.isAnyOverlayActive()&&!panel.fullBackMotionSettled()&&
                            !panel.ownsFullBackDestination(panel.fullBackDestination())
                    }
                    main{unchanged();assertFalse(it.isFinishing)}
                    expand();start();progress(.5f)
                    // Actual external service STOP handling, with no real
                    // service or pending synthesis. Entire panel unmounts.
                    main{
                        running.setBoolean(null,false)
                        panel.onAloudState(Status.STOP,autoExpand=false)
                    }
                    await("external stop unmounts outgoing panel"){!panel.isAnyOverlayActive()&&panel.childCount==0}
                    main{
                        it.onBackPressedDispatcher.onBackPressed() // old native terminal
                        assertFalse("Stale full-player terminal must never finish reader",it.isFinishing)
                        unchanged()
                    }
                    File(out,"metrics.txt").writeText("total=$total remaining60=$remaining reverse25=${distance(reverse,under)} cancel=${distance(cancelled,full)} staleStopConsumed=true\n")
                }finally{
                    main{running.setBoolean(null,oldRun);pause.setBoolean(null,oldPause);panel.setForegroundActive(false)}
                }
            }
        } finally {
            if(oldAnimatorScale=="null")shell("settings delete global animator_duration_scale")
            else shell("settings put global animator_duration_scale $oldAnimatorScale")
            bitmaps.forEach{it.recycle()}
            inst.runOnMainSync{
                running.setBoolean(null,oldRun);pause.setBoolean(null,oldPause)
                AppConfig.textReadEngine=oldEngine;AppConfig.isEInkMode=oldEink;UiDesignPreferences.write(app,oldDesign)
                pref.edit().also{editor->keys.forEach{editor.remove(it)};saved.forEach{(k,v)->if(v is Boolean)editor.putBoolean(k,v)}}.commit()
                LocalConfig.edit().also{editor->helpKeys.forEach{editor.remove(it)};helpSaved.forEach{(k,v)->if(v is Int)editor.putInt(k,v)}}.commit()
            }
            appDb.bookChapterDao.getChapterList(book.bookUrl).forEach{BookHelp.delContent(book,it)}
            appDb.bookDao.delete(book);file.delete()
        }
    }
}
