package io.legado.app.ui.book.audio

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.legado.app.constant.Status
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.model.AudioPlay
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.book.read.PlayerCoverIdentity
import io.legado.app.ui.book.read.PlayerBackdropOwnerKey
import io.legado.app.ui.book.read.PlayerBackdropOwner
import io.legado.app.ui.widget.compose.AppManagementMenuAction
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
import splitties.init.injectAsAppCtx
import java.time.Duration

/** Actual renderer and callbacks with synthetic media projection; NOT a service/media playback test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE,qualifiers="w360dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeAudioPlayerScreenTest {
    @Test fun materialLightActualControlsAndCallbackScopes()=exercise(UiDesignEngine.MATERIAL_EXPRESSIVE,false)
    @Test fun miuixDarkActualControlsAndCallbackScopes()=exercise(UiDesignEngine.MIUIX,true)

    private fun exercise(engine:UiDesignEngine,dark:Boolean) {
        assumeTrue(System.getProperty("native.qa.resources.enabled")=="true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val owner=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity=owner.get()
        val old=UiDesignPreferences.read(activity)
        val oldTheme=AppConfig.themeMode
        val oldInk=AppConfig.isEInkMode
        val host=ComposeView(activity)
        val bitmap=Bitmap.createBitmap(360,720,Bitmap.Config.ARGB_8888)
        val state=mutableStateOf(AudioPlayerUiState(bookUrl="fixture://one",title="Fixture audiobook",
            chapterTitle="Fixture chapter",chapterIndex=2,chapterUrl="fixture://chapter/2",
            realChapterCount=26,simulatedCount=26,cover=PlayerCoverIdentity("Fixture audiobook","Fixture author",null,null,false,null),
            status=Status.PLAY,ready=true,mode=AudioPlay.PlayMode.LIST_END_STOP,serviceRunning=true,cacheTotal=26))
        val clock=mutableStateOf(AudioPlayerClock(15000,60000,30000))
        val calls=mutableListOf<String>()
        val seeks=mutableListOf<Pair<Triple<String,Int,String>,Int>>()
        try {
            AppConfig.themeMode=if(dark)"2" else "1";AppConfig.isEInkMode=false
            UiDesignPreferences.write(activity,old.copy(engine=engine,colorMode=UiDesignColorMode.SEED,seedArgb=0xffa92525.toInt(),glass=false))
            activity.setContentView(host)
            host.setContent {LegadoComposeTheme {
                AudioPlayerScreen(state.value,clock,{calls+="back"},{calls+="play"},{calls+="stop"},
                    {calls+="prev"},{calls+="next"},{key,ms->seeks+=key to ms},{calls+="mode"},"Fixture mode",
                    {listOf(AppManagementMenuAction("Fixture menu"){calls+="menu"})},
                    {calls+="timer:$it"},{calls+="speed:$it"},{book,range->calls+="cache:$book:$range"},
                    {calls+="full"},{calls+="chapter:${it.index}"}, {_,_->})
            }}
            fun root(v:View):ViewRootForTest? {
                if(v is ViewRootForTest)return v
                if(v is ViewGroup)for(i in 0 until v.childCount)root(v.getChildAt(i))?.let{return it}
                return null
            }
            fun settle(){ repeat(16) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                host.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(720,View.MeasureSpec.EXACTLY))
                host.layout(0,0,360,720);host.draw(Canvas(bitmap))
            }}
            fun node(tag:String)=checkNotNull(checkNotNull(root(host)).semanticsOwner.getAllSemanticsNodes(true)
                .firstOrNull{it.config.getOrNull(SemanticsProperties.TestTag)==tag}){"Missing $tag"}
            fun assertOwner(expected: PlayerBackdropOwner) {
                // Requested owner, not hardware evidence: SDK28 + Glass OFF
                // deliberately exercise the actual paired ordinary fallback.
                val owners = checkNotNull(root(host)).semanticsOwner.getAllSemanticsNodes(true)
                    .mapNotNull { it.config.getOrNull(PlayerBackdropOwnerKey) }
                assertEquals(listOf(expected.name), owners)
            }
            fun click(tag:String) {
                val n=node(tag)
                assertTrue(n.boundsInRoot.width>=47 && n.boundsInRoot.height>=47)
                assertTrue(checkNotNull(n.config.getOrNull(SemanticsActions.OnClick)?.action)())
                settle()
            }
            settle()
            assertOwner(PlayerBackdropOwner.DOCK)
            for(tag in listOf("audio-feature-timer","audio-feature-speed","audio-feature-cache","audio-feature-catalog","audio-player-mode","audio-transport-play")) {
                val n=node(tag);assertTrue(n.boundsInRoot.width>=47 && n.boundsInRoot.height>=47)
            }
            // The same real slider refuses seek while duration is unknown,
            // rather than converting a media position to a TTS cue index.
            clock.value=AudioPlayerClock(15000,0,0)
            settle()
            val unknown=node("audio-progress").config
            assertEquals("–:–",unknown.getOrNull(SemanticsProperties.StateDescription))
            val unknownAction=unknown.getOrNull(SemanticsActions.SetProgress)?.action
            assertTrue(unknownAction==null || !unknownAction(.5f))
            assertTrue(seeks.isEmpty())
            clock.value=AudioPlayerClock(15000,60000,30000)
            settle()
            val originalIdentity=state.value.identity
            val staleSeek=checkNotNull(node("audio-progress").config.getOrNull(SemanticsActions.SetProgress)?.action)
            assertTrue(staleSeek(.5f))
            assertEquals(listOf(originalIdentity to 30000),seeks)
            // Project the actual media clock observation after its one scoped commit.
            clock.value=AudioPlayerClock(30000,60000,35000)
            settle()
            fun assertMediaPosition(expected:Float,label:String) {
                val config=node("audio-progress").config
                assertEquals(label,config.getOrNull(SemanticsProperties.StateDescription))
                // Both native libraries expose this when supported; the actual
                // shared clock's stateDescription remains authoritative.
                config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)?.let {
                    assertEquals(expected,it.current,0.001f)
                }
            }
            assertMediaPosition(.5f,"00:30")
            assertOwner(PlayerBackdropOwner.DOCK)
            click("audio-transport-play");assertEquals(listOf("play"),calls)
            click("audio-feature-timer")
            assertOwner(PlayerBackdropOwner.MODAL)
            clock.value=AudioPlayerClock(30000,60000,40000)
            settle()
            assertOwner(PlayerBackdropOwner.MODAL)
            assertTrue(node("audio-rate-slider").boundsInRoot.height>0)
            click("speed-popup-close")
            assertOwner(PlayerBackdropOwner.DOCK)
            assertMediaPosition(.5f,"00:30")
            click("audio-feature-speed")
            assertTrue(node("audio-rate-slider").boundsInRoot.height>0)
            click("speed-popup-close")
            assertMediaPosition(.5f,"00:30")
            click("audio-feature-speed")
            click("speed-popup-close")
            assertMediaPosition(.5f,"00:30")
            assertFalse(checkNotNull(node("audio-progress").config.getOrNull(SemanticsActions.SetProgress)?.action)(.5f))
            click("audio-feature-cache")
            assertOwner(PlayerBackdropOwner.MODAL)
            assertTrue(node("audio-cache-start").boundsInRoot.height>0)
            click("audio-cache-confirm")
            assertOwner(PlayerBackdropOwner.DOCK)
            assertEquals("cache:fixture://one:2..25",calls.last())
            assertEquals(1,seeks.size)
            // Same renderer, new real media identity/clock. A saved callback from the
            // previous item must not seek the newly selected item or reset its position.
            state.value=state.value.copy(bookUrl="fixture://two",chapterIndex=7,chapterUrl="fixture://chapter/7")
            clock.value=AudioPlayerClock(23000,80000,35000)
            settle()
            assertMediaPosition(23000f/80000f,"00:23")
            assertFalse(staleSeek(.9f))
            assertEquals(1,seeks.size)
            val newIdentity=state.value.identity
            val newSeek=checkNotNull(node("audio-progress").config.getOrNull(SemanticsActions.SetProgress)?.action)
            assertTrue(newSeek(.75f))
            assertEquals(listOf(originalIdentity to 30000,newIdentity to 60000),seeks)
            clock.value=AudioPlayerClock(60000,80000,70000)
            settle()
            click("audio-feature-speed");click("speed-popup-close")
            assertMediaPosition(.75f,"01:00")
            assertEquals(2,seeks.size)
            // Actual native controls, synthetic media projection only. No
            // playback implementation is simulated or replaced by this test:
            // assert each mode's terminal command reaches the real callback once.
            fun transportNode(label:String) = checkNotNull(checkNotNull(root(host)).semanticsOwner.getAllSemanticsNodes(true)
                .firstOrNull { candidate ->
                    candidate.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label)==true
                        && (SemanticsActions.OnClick in candidate.config || SemanticsProperties.Disabled in candidate.config)
                }) { "Missing actual transport $label" }
            fun command(label:String, expected:String) {
                val n=transportNode(label)
                assertFalse("Valid transport must not be disabled: $label",SemanticsProperties.Disabled in n.config)
                assertTrue("Actual target $label must be at least48dp",n.boundsInRoot.width>=47 && n.boundsInRoot.height>=47)
                val before=calls.size
                assertTrue(checkNotNull(n.config.getOrNull(SemanticsActions.OnClick)?.action)())
                settle()
                assertEquals(listOf(expected),calls.drop(before))
            }
            for(mode in AudioPlay.PlayMode.entries) {
                // Last episode and a single-episode list: do not suppress the
                // original repeat, random, wrap, or list-end stop command.
                state.value=state.value.copy(mode=mode,chapterIndex=25,chapterUrl="fixture://chapter/25",
                    realChapterCount=26,simulatedCount=26)
                settle();command("下一章","next")
                state.value=state.value.copy(chapterIndex=0,chapterUrl="fixture://only",
                    realChapterCount=1,simulatedCount=1)
                settle();command("下一章","next");command("上一章","prev")
            }
            val staleNext=checkNotNull(transportNode("下一章").config.getOrNull(SemanticsActions.OnClick)?.action)
            val beforeInvalid=calls.size
            state.value=state.value.copy(bookUrl="",chapterUrl="",chapterIndex=0,realChapterCount=0,simulatedCount=0)
            settle()
            for(label in listOf("下一章","上一章")) {
                val n=transportNode(label)
                assertTrue("Empty book must disable $label",SemanticsProperties.Disabled in n.config)
                n.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
            }
            assertTrue(SemanticsProperties.Disabled in node("audio-transport-play").config)
            staleNext()
            assertEquals(beforeInvalid,calls.size)
            assertEquals(2,seeks.size)
            // Preserve the existing actual nonempty media screenshot capture.
            state.value=state.value.copy(bookUrl="fixture://two",chapterUrl="fixture://chapter/7",
                chapterIndex=7,realChapterCount=26,simulatedCount=26)
            settle()
            val output=System.getProperty("native.qa.preview.dir")?.let { java.io.File(it) }
            output?.mkdirs()
            output?.let { java.io.File(it,"audio-player-${engine.name}-$dark.png").outputStream().use { stream->bitmap.compress(Bitmap.CompressFormat.PNG,100,stream) } }
        } finally {
            host.disposeComposition();bitmap.recycle()
            UiDesignPreferences.write(activity,old);AppConfig.themeMode=oldTheme;AppConfig.isEInkMode=oldInk
            owner.pause().stop().destroy()
        }
    }
}
