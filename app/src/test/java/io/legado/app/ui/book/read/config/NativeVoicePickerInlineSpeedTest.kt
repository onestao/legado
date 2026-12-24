package io.legado.app.ui.book.read.config

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechSpeedManager
import io.legado.app.help.readaloud.speech.SpeechVoiceEngineGroup
import io.legado.app.help.readaloud.speech.SpeechVoiceOption
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.ui.widget.compose.LegadoComposeTheme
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
import org.robolectric.shadows.ShadowDialog
import splitties.init.injectAsAppCtx
import java.time.Duration

/** Actual voice directory dialog, no provider request/sample playback. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28], qualifiers="w360dp-h540dp-mdpi", application=Application::class, manifest=Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeVoicePickerInlineSpeedTest {
    @Test fun materialPickerKeepsParentWhenCorrectionCloses() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE)
    @Test fun miuixPickerKeepsParentWhenCorrectionCloses() = verify(UiDesignEngine.MIUIX)
    private fun verify(engine:UiDesignEngine) {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val owner=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity=owner.get()
        val oldDesign=UiDesignPreferences.read(activity)
        val option=SpeechVoiceOption("fixture-key",SpeechRoute.ENGINE_HTTP,"9223372036854775798","Fixture","Fixture voice",toneID="inline-test",explicitSpeaker=true)
        val route=option.toRoute()
        val old=SpeechSpeedManager.resolve(route).voiceOverride
        val group=SpeechVoiceEngineGroup("fixture-group","Fixture engine","Fixture",SpeechRoute.ENGINE_HTTP,option.engineValue,listOf(option))
        val show=mutableStateOf(true); var selections=0
        val host=ComposeView(activity); val root=FrameLayout(activity)
        root.addView(host,FrameLayout.LayoutParams(360,540)); activity.setContentView(root)
        fun find(view:View):ViewRootForTest? = if(view is ViewRootForTest) view else if(view is ViewGroup) (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it)) } else null
        fun settle(){ repeat(24){Snapshot.sendApplyNotifications();shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));root.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(540,View.MeasureSpec.EXACTLY));root.layout(0,0,360,540);ShadowDialog.getLatestDialog()?.takeIf{it.isShowing}?.window?.decorView?.let{ d -> d.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(540,View.MeasureSpec.EXACTLY));d.layout(0,0,360,540) } } }
        try {
            UiDesignPreferences.write(activity,oldDesign.copy(engine=engine,glass=true))
            SpeechSpeedManager.clearVoiceCorrection(route)
            host.setContent { LegadoComposeTheme { if(show.value) SpeechVoiceRoutePickerDialog("Fixture",listOf(group),route,initialGroupKey=group.key,onDismiss={show.value=false},onRouteSelected={selections++}) } }
            settle(); val parent=checkNotNull(ShadowDialog.getLatestDialog()); assertTrue(parent.isShowing)
            val decor=checkNotNull(parent.window).decorView
            fun nodes()=checkNotNull(find(decor)).semanticsOwner.getAllSemanticsNodes(true)
            fun clickTag(tag:String){val node=checkNotNull(nodes().firstOrNull{it.config.getOrNull(SemanticsProperties.TestTag)==tag});assertTrue(checkNotNull(node.config.getOrNull(SemanticsActions.OnClick)?.action)());settle()}
            fun open(){val speed=checkNotNull(nodes().firstOrNull{n->n.config.getOrNull(SemanticsProperties.Text)?.any{it.text=="语速" || it.text=="1.05×"}==true && n.config.getOrNull(SemanticsActions.OnClick)!=null}); assertTrue(checkNotNull(speed.config.getOrNull(SemanticsActions.OnClick)?.action)());settle();assertSame(parent,ShadowDialog.getLatestDialog());assertTrue(nodes().any{it.config.getOrNull(SemanticsProperties.TestTag)=="speed-popup-inline-host"})}
            open(); clickTag("speed-correction-plus"); assertEquals(1.05f,SpeechSpeedManager.resolve(route).effectiveMultiplier,.001f)
            clickTag("speed-popup-close"); assertTrue(parent.isShowing); assertTrue(show.value);assertEquals(0,selections)
            assertFalse(nodes().any{it.config.getOrNull(SemanticsProperties.TestTag)=="speed-popup-inline-host"})
            open(); parent.onBackPressed(); settle(); assertTrue(parent.isShowing); assertTrue(show.value)
            assertFalse(nodes().any{it.config.getOrNull(SemanticsProperties.TestTag)=="speed-popup-inline-host"})
            assertEquals(1.05f,SpeechSpeedManager.resolve(route).effectiveMultiplier,.001f)
            assertEquals(0,selections)
        } finally { host.disposeComposition(); owner.pause().stop().destroy(); if(old==null)SpeechSpeedManager.clearVoiceCorrection(route)else SpeechSpeedManager.setVoiceCorrection(route,old);UiDesignPreferences.write(activity,oldDesign) }
    }
}
