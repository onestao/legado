package io.legado.app.ui.book.read

import android.animation.ValueAnimator
import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.BackEventCompat
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.legado.app.help.config.AppConfig
import io.legado.app.constant.PreferKey
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.widget.compose.PredictiveBackPreview
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import splitties.init.injectAsAppCtx
import java.time.Duration

/** Actual mounted player, actual native Activity dispatcher; synthetic native
 * events, no real speech, no GPU/hardware gesture claim. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],qualifiers="zh-rCN-w390dp-h844dp-mdpi",application=Application::class,manifest=Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativePlayerSheetPredictiveBackTest {
    @Test fun actualMaterialTimerSheetReverseCancelCommitAndStaleExpansion() = exercise(UiDesignEngine.MATERIAL_EXPRESSIVE)
    @Test fun actualMiuixTimerSheetReverseCancelCommitAndStaleExpansion() = exercise(UiDesignEngine.MIUIX)

    private fun exercise(engine:UiDesignEngine) {
        assumeTrue(System.getProperty("native.qa.resources.enabled")=="true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val owner=Robolectric.buildActivity(BackHostActivity::class.java).setup()
        val activity=owner.get()
        val root=FrameLayout(activity)
        val panel=ReadAloudPlayerPanel(activity).apply{visibility=View.GONE}
        val previousDesign=UiDesignPreferences.read(activity)
        val oldEink=AppConfig.isEInkMode
        val oldTimer=AppConfig.ttsTimer
        val oldTimerPref=activity.defaultSharedPreferences.all[PreferKey.ttsTimer]
        val running=BaseReadAloudService::class.java.getDeclaredField("isRun").apply{isAccessible=true}
        val paused=BaseReadAloudService::class.java.getDeclaredField("pause").apply{isAccessible=true}
        val oldRun=running.getBoolean(null);val oldPause=paused.getBoolean(null)
        val getter=ReadAloudPlayerPanel::class.java.getDeclaredMethod("getUiState").apply{isAccessible=true}
        val setter=ReadAloudPlayerPanel::class.java.getDeclaredMethod("setUiState",ReadAloudPlayerPanel.PlayerUiState::class.java).apply{isAccessible=true}
        fun state()=getter.invoke(panel) as ReadAloudPlayerPanel.PlayerUiState
        fun bind(value:ReadAloudPlayerPanel.PlayerUiState){setter.invoke(panel,value)}
        val durationSetter=ValueAnimator::class.java.getMethod("setDurationScale",Float::class.javaPrimitiveType)
        val oldDuration=ValueAnimator::class.java.getMethod("getDurationScale").invoke(null) as Float
        val oldFramePaused=ShadowChoreographer.isPaused()
        val oldFrameDelay=ShadowChoreographer.getFrameDelay()
        var behind=0
        activity.onBackPressedDispatcher.addCallback(activity,object:androidx.activity.OnBackPressedCallback(true){
            override fun handleOnBackPressed(){behind++}
        })
        fun host(v:View):ViewRootForTest?{
            if(v is ViewRootForTest)return v
            if(v is ViewGroup)for(i in 0 until v.childCount)host(v.getChildAt(i))?.let{return it}
            return null
        }
        fun nodes(merged:Boolean)=host(panel)?.semanticsOwner?.getAllSemanticsNodes(merged).orEmpty()
        fun node(tag:String)=nodes(false).firstOrNull{it.config.getOrNull(SemanticsProperties.TestTag)==tag}
            ?:nodes(true).firstOrNull{it.config.getOrNull(SemanticsProperties.TestTag)==tag}
        fun action(tag:String)=checkNotNull((nodes(false)+nodes(true)).firstNotNullOfOrNull{
            if(it.config.getOrNull(SemanticsProperties.TestTag)==tag)it.config.getOrNull(SemanticsActions.OnClick)?.action else null
        })
        fun click(tag:String)=assertTrue(action(tag)())
        fun preview()=nodes(false).mapNotNull{it.config.getOrNull(PlayerSheetBackPreviewKey)}.singleOrNull()
        fun backReady()=nodes(false).any{it.config.getOrNull(PlayerSheetBackReadyKey)==true}
        fun timerShown()=node("player-timer-state")!=null
        fun settle(frames:Int=3){
            repeat(frames){
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                // The manually sized headless root otherwise need not lay
                // out the newly mounted native Compose child at each frame.
                host(panel)?.view?.requestLayout()
                panel.forceLayout()
                root.forceLayout()
                root.measure(View.MeasureSpec.makeMeasureSpec(390,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(844,View.MeasureSpec.EXACTLY))
                root.layout(0,0,390,844)
            }
        }
        fun await(label:String,predicate:()->Boolean){
            repeat(60){settle();if(predicate())return}
            fail("$label: attached=${panel.isAttachedToWindow}, visibility=${panel.visibility}, " +
                "expanded=${panel.isExpanded()}, phase=${state().panelPhase}, " +
                "root=${root.width}x${root.height}, panel=${panel.width}x${panel.height}, " +
                "timerFeature=${node("player-feature-timer")!=null}, timerShown=${timerShown()}, " +
                "ready=${backReady()}, preview=${preview()}, behind=$behind")
        }
        fun start(progress:Float=0f)=activity.onBackPressedDispatcher.dispatchOnBackStarted(
            BackEventCompat(0f,400f,progress,BackEventCompat.EDGE_LEFT))
        fun progress(value:Float)=activity.onBackPressedDispatcher.dispatchOnBackProgressed(
            BackEventCompat(0f,400f,value,BackEventCompat.EDGE_LEFT))
        try{
            AppConfig.isEInkMode=false
            // Mount the real player through its existing no-animation route,
            // as the established visual fixture does. The full entrance's
            // postOnAnimation is not the subject of these sheet Back tests.
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            durationSetter.invoke(null,0f)
            assertFalse(readerMotionEnabled(activity,true))
            UiDesignPreferences.write(activity,previousDesign.copy(engine=engine,glass=false,uiFontScale=10))
            root.addView(panel,FrameLayout.LayoutParams(-1,-1))
            activity.setContentView(root)
            await("actual attached player host"){panel.isAttachedToWindow&&root.width>0&&root.height>0}
            running.setBoolean(null,true);paused.setBoolean(null,true)
            panel.setForegroundActive(true);panel.openFromBottom(force=true)
            await("actual expanded player"){panel.isExpanded()&&node("player-feature-timer")!=null}
            // All tested sheet opening, reversal, cancellation and terminal
            // actions run with actual motion enabled and a stepped frame clock.
            durationSetter.invoke(null,1f)
            assertTrue(ValueAnimator.areAnimatorsEnabled())
            assertTrue(readerMotionEnabled(activity,true))
            bind(state().copy(bookName="Fixture",chapterTitle="Fixture Chapter",playing=false,
                serviceRunning=true,timerMinute=26,foregroundActive=true,expanded=true,
                panelPhase=ReadAloudPlayerPanel.PanelPhase.Expanded,mode=ReadAloudPlayerPanel.DisplayMode.Text))
            await("actual retained player underlay"){node("player-control-dock")!=null}
            val actualHost=checkNotNull(host(panel))
            click("player-feature-timer")
            await("actual settled timer sheet"){timerShown()&&backReady()}
            val initialBounds=checkNotNull(node("player-timer-state")).boundsInRoot
            val staleTimerAction=action("player-timer-off")
            start();progress(.65f)
            await("real timer preview .65"){preview()?.let{it.active&&absDiff(it.progress,.65f)<.001f}==true}
            assertEquals(initialBounds,checkNotNull(node("player-timer-state")).boundsInRoot)
            assertSame(actualHost,host(panel))
            staleTimerAction() // stale accessibility closure is shielded too
            assertEquals(oldTimer,AppConfig.ttsTimer)
            assertEquals("The actual timer state must not mutate even if the stored timer was already off",
                26,state().timerMinute)
            progress(.2f)
            await("real native reverse progress"){preview()?.let{it.active&&absDiff(it.progress,.2f)<.001f}==true}
            activity.onBackPressedDispatcher.dispatchOnBackCancelled()
            await("cancel retains exact timer sheet"){preview()==PredictiveBackPreview.Idle&&timerShown()}
            assertEquals(initialBounds,checkNotNull(node("player-timer-state")).boundsInRoot)
            assertEquals(0,behind)
            start();progress(.7f)
            await("second real preview"){preview()?.active==true}
            // Exact expansion identity changes while Android owns old terminal.
            // The mounted sheet stays visible; stale release cannot close it.
            bind(state().copy(openToken=state().openToken+1))
            await("stale preview rolled back"){preview()==PredictiveBackPreview.Idle&&timerShown()&&backReady()}
            activity.onBackPressedDispatcher.onBackPressed()
            settle()
            assertTrue(timerShown())
            assertEquals(0,behind)
            start();progress(.75f)
            await("fresh real preview"){preview()?.active==true}
            activity.onBackPressedDispatcher.onBackPressed()
            await("real terminal commits only timer sheet"){!timerShown()}
            assertTrue(panel.isExpanded())
            assertSame(actualHost,host(panel))
            assertNotNull(node("player-control-dock"))
            assertEquals(0,behind)
            assertEquals(oldTimer,AppConfig.ttsTimer)
            activity.onBackPressedDispatcher.onBackPressed()
            assertEquals("Next ordinary press reaches actual parent (host is not a reader)",1,behind)
        }finally{
            panel.setForegroundActive(false)
            running.setBoolean(null,oldRun);paused.setBoolean(null,oldPause)
            UiDesignPreferences.write(activity,previousDesign)
            AppConfig.isEInkMode=oldEink
            AppConfig.ttsTimer=oldTimer
            activity.defaultSharedPreferences.edit().also {
                if(oldTimerPref is Int)it.putInt(PreferKey.ttsTimer,oldTimerPref) else it.remove(PreferKey.ttsTimer)
            }.commit()
            durationSetter.invoke(null,oldDuration)
            ShadowChoreographer.setPaused(oldFramePaused)
            ShadowChoreographer.setFrameDelay(oldFrameDelay)
            owner.pause().stop().destroy()
        }
    }
    private fun absDiff(a:Float,b:Float)=kotlin.math.abs(a-b)
    class BackHostActivity:AppCompatActivity(){
        override fun onCreate(savedInstanceState:Bundle?){
            setTheme(androidx.appcompat.R.style.Theme_AppCompat_DayNight_NoActionBar)
            super.onCreate(savedInstanceState)
            setContentView(FrameLayout(this))
        }
    }
}
