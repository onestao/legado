package io.legado.app.ui.widget.compose

import android.animation.ValueAnimator
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import androidx.activity.BackEventCompat
import androidx.activity.ComponentDialog
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.config.ConfigActivity
import io.legado.app.ui.config.ConfigTag
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Actual production choice modal over actual settings content; injected
 * AndroidX dispatch callbacks, not physical system edge gesture evidence. */
@RunWith(AndroidJUnit4::class)
class ChoiceDialogPredictiveBackDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val out get() = File(app.filesDir, "visual-device-instrumentation/choice-dialog-back").apply { mkdirs() }
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
        inst.uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText().trim() }

    private fun distance(a: Bitmap,b: Bitmap): Double {
        assertEquals(a.width,b.width); assertEquals(a.height,b.height)
        var sum=0.0; var n=0
        for(y in a.height/4 until a.height*3/4 step 4) for(x in a.width/5 until a.width*4/5 step 4){
            val p=a.getPixel(x,y); val q=b.getPixel(x,y)
            sum+=abs(Color.red(p)-Color.red(q))+abs(Color.green(p)-Color.green(q))+abs(Color.blue(p)-Color.blue(q))
            n+=3
        }
        return sum/n
    }

    @Test fun actualChoiceDialogRevealReverseCancelAndCommitOnRetainedSettings() {
        require(app.packageName=="io.legado.app.tts.test" && Build.VERSION.SDK_INT>=34)
        require(InstrumentationRegistry.getArguments().getString("reader_back_fixture")=="disposable-emulator-only")
        require(Build.FINGERPRINT.lowercase().contains("generic")||Build.MODEL.lowercase().contains("sdk"))
        val oldScale=shell("settings get global animator_duration_scale")
        require(oldScale=="null"||oldScale.matches(Regex("[0-9]+(\\.[0-9]+)?")))
        val oldEink=AppConfig.isEInkMode
        val bitmaps=mutableListOf<Bitmap>()
        try {
            shell("settings put global animator_duration_scale 1")
            assertEquals(1f,shell("settings get global animator_duration_scale").toFloat(),0f)
            // Settings provider readback alone does not prove this process
            // received the ValueAnimator update. Never fake a motion-enabled run.
            val animatorDeadline=SystemClock.uptimeMillis()+15000L
            var motionEnabled=false
            while(SystemClock.uptimeMillis()<animatorDeadline) {
                inst.runOnMainSync { motionEnabled=ValueAnimator.areAnimatorsEnabled() }
                if(motionEnabled) break
                SystemClock.sleep(80)
            }
            assertTrue("Process ValueAnimator did not observe enabled animation scale",motionEnabled)
            inst.runOnMainSync { AppConfig.isEInkMode=false }
            val intent=Intent(app,ConfigActivity::class.java).putExtra("configTag",ConfigTag.OTHER_CONFIG)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ActivityScenario.launch<ConfigActivity>(intent).use { scenario ->
                lateinit var host: View
                lateinit var choice: ComposeChoiceListDialog
                lateinit var owner: ComponentDialog
                lateinit var content: View
                var selections=0
                fun main(block:(ConfigActivity)->Unit)=scenario.onActivity{block(it)}
                fun await(label:String, predicate:()->Boolean) {
                    val deadline=SystemClock.uptimeMillis()+15000L
                    while(SystemClock.uptimeMillis()<deadline) {
                        var ok=false; main { ok=predicate() }; if(ok)return
                        SystemClock.sleep(80)
                    }
                    fail("Choice dialog: $label")
                }
                fun frame(view:View) {
                    repeat(2) {
                        val latch=CountDownLatch(1)
                        main {
                            assertTrue(view.isAttachedToWindow && view.isHardwareAccelerated)
                            view.viewTreeObserver.registerFrameCommitCallback{ latch.countDown() }
                            view.invalidate()
                        }
                        assertTrue("Actual frame commit",latch.await(5,TimeUnit.SECONDS))
                    }
                }
                fun image(name:String,view:View):Bitmap {
                    frame(view)
                    var previous=requireNotNull(inst.uiAutomation.takeScreenshot())
                    repeat(12) {
                        frame(view)
                        val current=requireNotNull(inst.uiAutomation.takeScreenshot())
                        if(distance(previous,current)<.15) {
                            previous.recycle()
                            bitmaps+=current
                            File(out,"$name.png").outputStream().use {
                                assertTrue(current.compress(Bitmap.CompressFormat.PNG,100,it))
                            }
                            return current
                        }
                        previous.recycle()
                        previous=current
                    }
                    previous.recycle()
                    fail("Actual display never settled for $name")
                    error("Unreachable")
                }
                main { host=it.window.decorView }
                await("host ready"){ host.isShown && host.width>0 && host.height>0 &&
                    host.findViewById<View>(R.id.configFrameLayout)?.isShown==true }
                val underlying=image("retained-settings",host)
                main {
                    choice=ComposeChoiceListDialog.create(
                        title="Synthetic dialog", labels=listOf("Alpha","Beta","Gamma"),
                        message="Retained settings below", negativeText="Cancel"
                    ){selections++}
                    choice.showNow(it.supportFragmentManager,"choice-predictive-fixture")
                    owner=choice.requireDialog() as ComponentDialog
                    content=choice.requireView()
                }
                await("dialog shown"){ owner.isShowing && content.isShown && content.width>0 }
                val modalDecor=owner.window!!.decorView
                val full=image("dialog-full",modalDecor)
                val total=distance(full,underlying)
                assertTrue("Dialog visibly covers actual settings",total>2.0)
                var baselineAlpha=0f
                var baselineX=0f; var baselineY=0f; var baselineTranslation=0f; var baselineDim=0f
                main{
                    baselineAlpha=content.alpha; baselineX=content.scaleX; baselineY=content.scaleY
                    baselineTranslation=content.translationX
                    baselineDim=owner.window!!.attributes.dimAmount
                }
                fun start(edge:Int=BackEventCompat.EDGE_LEFT)=main{
                    owner.onBackPressedDispatcher.dispatchOnBackStarted(BackEventCompat(0f,400f,0f,edge))
                }
                fun progress(value:Float,edge:Int=BackEventCompat.EDGE_LEFT){
                    main{owner.onBackPressedDispatcher.dispatchOnBackProgressed(BackEventCompat(0f,400f,value,edge))}
                    await("actual preview $value"){
                        owner.isShowing &&
                        abs(content.alpha-baselineAlpha*((1f-value)/.35f).coerceIn(0f,1f))<.001f &&
                        abs(content.scaleX-baselineX*(1f-.25f*value))<.001f &&
                        abs(content.scaleY-baselineY*(1f-.25f*value))<.001f
                    }
                    main{
                        assertSame(host,it.window.decorView);assertEquals(0,selections);assertFalse(it.isFinishing)
                        if(value>0f) {
                            assertTrue("Panel moves into the gesture and reveals its real host",
                                if(edge==BackEventCompat.EDGE_LEFT) content.translationX>baselineTranslation
                                else content.translationX<baselineTranslation)
                        }
                    }
                }
                start();progress(.6f)
                main {
                    assertEquals("Intermediate card stays opaque; no overlaid host glyphs",
                        baselineAlpha,content.alpha,.001f)
                    assertTrue("Geometry reveals the retained host before late fade",
                        content.scaleX<baselineX*.9f)
                    assertTrue("Platform dim already released",owner.window!!.attributes.dimAmount<baselineDim*.1f)
                }
                val mid=image("dialog-progress60",modalDecor)
                progress(1f)
                val reveal=image("dialog-progress100",modalDecor)
                assertTrue("Intermediate reveals actual retained host",distance(mid,underlying)<total*.9)
                assertTrue("Full gesture reveals retained host",distance(reveal,underlying)<total*.55)
                progress(.25f)
                val reverse=image("dialog-reverse25",modalDecor)
                assertTrue("Reverse restores outgoing dialog",distance(reverse,underlying)>distance(mid,underlying))
                main{owner.onBackPressedDispatcher.dispatchOnBackCancelled()}
                await("cancel restored"){owner.isShowing && abs(content.alpha-baselineAlpha)<.001f &&
                    abs(content.scaleX-baselineX)<.001f && abs(content.scaleY-baselineY)<.001f &&
                    abs(content.translationX-baselineTranslation)<.001f &&
                    abs(owner.window!!.attributes.dimAmount-baselineDim)<.001f }
                val cancelled=image("dialog-cancelled",modalDecor)
                assertTrue("Cancel restores actual dialog pixels",distance(cancelled,full)<total*.3)
                start(BackEventCompat.EDGE_RIGHT);progress(.6f,BackEventCompat.EDGE_RIGHT)
                main{owner.onBackPressedDispatcher.dispatchOnBackCancelled()}
                // Restart directly while the return animation is still held;
                // no stale animator may overwrite the new native preview.
                start();progress(.7f)
                main {
                    val heldAlpha=content.alpha
                    val heldX=content.scaleX; val heldY=content.scaleY
                    val heldTranslation=content.translationX
                    assertTrue("Commit starts at a held non-full preview",heldAlpha<baselineAlpha)
                    owner.onBackPressedDispatcher.onBackPressed()
                    assertFalse("Accepted dismissal removes its exact dialog",owner.isShowing)
                    // View property proof only: this does not measure the
                    // final compositor frame or system exit animation.
                    assertEquals("Accepted commit must not republish full alpha",heldAlpha,content.alpha,.001f)
                    assertEquals(heldX,content.scaleX,.001f)
                    assertEquals(heldY,content.scaleY,.001f)
                    assertEquals(heldTranslation,content.translationX,.001f)
                }
                await("committed dismiss"){!owner.isShowing && !choice.isAdded}
                main{assertSame(host,it.window.decorView);assertEquals(0,selections);assertFalse(it.isFinishing)}
                val after=image("dialog-committed",host)
                assertTrue("Commit leaves original host visible",distance(after,underlying)<total*.3)
                File(out,"metrics.txt").writeText("total=$total mid=${distance(mid,underlying)} reveal=${distance(reveal,underlying)} reverse=${distance(reverse,underlying)} cancel=${distance(cancelled,full)} commit=${distance(after,underlying)} commitHeldTransform=true\n")
            }
        } finally {
            bitmaps.forEach{it.recycle()}
            inst.runOnMainSync{AppConfig.isEInkMode=oldEink}
            if(oldScale=="null") shell("settings delete global animator_duration_scale")
            else shell("settings put global animator_duration_scale $oldScale")
        }
    }
}
