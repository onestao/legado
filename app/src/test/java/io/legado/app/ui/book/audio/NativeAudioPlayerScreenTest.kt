package io.legado.app.ui.book.audio

import android.animation.ValueAnimator
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.platform.testTag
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
import io.legado.app.ui.book.read.readerMotionEnabled
import io.legado.app.ui.book.read.PlayerBackdropOwnerKey
import io.legado.app.ui.book.read.PlayerBackdropOwner
import io.legado.app.ui.widget.compose.AppManagementMenuAction
import io.legado.app.testing.captureVerifiedNativeView
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowChoreographer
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

    // Diagnostic identity only, from the actual JVM executing this exact
    // method in its fresh CI result directory. Never inspect other processes.
    private fun registerNativeWorker(engine:UiDesignEngine) {
        if(System.getenv("GITHUB_ACTIONS")!="true")return
        try {
            val method=if(engine==UiDesignEngine.MATERIAL_EXPRESSIVE)
                "materialLightActualControlsAndCallbackScopes" else "miuixDarkActualControlsAndCallbackScopes"
            val fullName="${NativeAudioPlayerScreenTest::class.java.name}.$method"
            val head=checkNotNull(System.getenv("GITHUB_SHA"))
            check(head.matches(Regex("[0-9a-f]{40}")))
            val workspace=java.io.File(checkNotNull(System.getenv("GITHUB_WORKSPACE"))).canonicalFile
            val previews=java.io.File(checkNotNull(System.getProperty("native.qa.preview.dir"))).canonicalFile
            val result=checkNotNull(previews.parentFile)
            check(result==java.io.File(workspace,"compose-native-stage4-b-results/$fullName").canonicalFile)
            // Android's unit-test compilation classpath does not expose ProcessHandle.
            // PID and start ticks come from the same real kernel self-stat snapshot.
            val selfStat=java.io.File("/proc/self/stat").readText()
            val pid=selfStat.substringBefore(' ').toLong();check(pid>1)
            val stat=selfStat.substringAfterLast(')').trim().split(Regex("\\s+"))
            val ticks=stat[19];check(ticks.all(Char::isDigit) && ticks.isNotEmpty())
            val marker=java.io.File(result,"native-known-worker.tsv")
            check(!marker.exists())
            val temp=java.io.File.createTempFile("known-worker-",".tmp",result)
            try {
                temp.writeText("$head\t$fullName\t$pid\t$ticks\n")
                java.nio.file.Files.move(temp.toPath(),marker.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            } finally { temp.delete() }
            println("AUDIO-SCREEN-NATIVE exact worker diagnostic identity registered")
        } catch (failure:Exception) {
            // This is diagnostic-only, not a change to actual test assertions or
            // acceptance. If unavailable, the watchdog explicitly reports it.
            println("AUDIO-SCREEN-NATIVE worker diagnostic unavailable: ${failure.javaClass.simpleName}")
        }
        System.out.flush()
    }

    private fun exercise(engine:UiDesignEngine,dark:Boolean) {
        registerNativeWorker(engine)
        assumeTrue(System.getProperty("native.qa.resources.enabled")=="true")
        val start=System.nanoTime()
        fun checkpoint(label:String) {
            println("AUDIO-SCREEN-NATIVE " + engine.name + " dark=" + dark +
                " elapsedMs=" + ((System.nanoTime()-start)/1_000_000L) + " " + label)
            System.out.flush()
        }
        checkpoint("fixture-start")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        checkpoint("activity-setup-start")
        val owner=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        checkpoint("activity-setup-complete")
        val activity=owner.get()
        val old=UiDesignPreferences.read(activity)
        val oldTheme=AppConfig.themeMode
        val oldInk=AppConfig.isEInkMode
        val host=ComposeView(activity)
        val bitmap=Bitmap.createBitmap(360,720,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(bitmap)
        val oldFramePaused=ShadowChoreographer.isPaused()
        val oldFrameDelay=ShadowChoreographer.getFrameDelay()
        val durationSetter=ValueAnimator::class.java.getMethod("setDurationScale",Float::class.javaPrimitiveType)
        val durationGetter=ValueAnimator::class.java.getMethod("getDurationScale")
        val oldDuration=durationGetter.invoke(null) as Float
        val state=mutableStateOf(AudioPlayerUiState(bookUrl="fixture://one",title="Fixture audiobook",
            chapterTitle="Fixture chapter",chapterIndex=2,chapterUrl="fixture://chapter/2",
            realChapterCount=26,simulatedCount=26,cover=PlayerCoverIdentity("Fixture audiobook","Fixture author",null,null,false,null),
            status=Status.PLAY,ready=true,mode=AudioPlay.PlayMode.LIST_END_STOP,serviceRunning=true,cacheTotal=26))
        val clock=mutableStateOf(AudioPlayerClock(15000,60000,30000))
        val calls=mutableListOf<String>()
        val seeks=mutableListOf<Pair<Triple<String,Int,String>,Int>>()
        try {
            // Real PLAY drives a legitimate infinite fluid animation. As in
            // NativeReadAloudVisualReviewTest.materialActiveFluidDrawProbe,
            // disable automatic Robolectric vsync, not production animation.
            // Advance exactly 16ms per existing fixture frame.
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            durationSetter.invoke(null,1f)
            AppConfig.themeMode=if(dark)"2" else "1";AppConfig.isEInkMode=false
            assertTrue(readerMotionEnabled(activity,true))
            UiDesignPreferences.write(activity,old.copy(engine=engine,colorMode=UiDesignColorMode.SEED,seedArgb=0xffa92525.toInt(),glass=false))
            checkpoint("attach-production-screen")
            activity.setContentView(host)
            host.setContent {LegadoComposeTheme {
                AudioPlayerScreen(state.value,clock,{calls+="back"},{calls+="play"},{calls+="stop"},
                    {calls+="prev"},{calls+="next"},{key,ms->seeks+=key to ms},{calls+="mode"},"Fixture mode",
                    {listOf(AppManagementMenuAction("Fixture menu"){calls+="menu"})},
                    {calls+="timer:$it"},{calls+="speed:$it"},{book,range->calls+="cache:$book:$range"},
                    {calls+="full"},{calls+="chapter:${it.index}"}, {modifier,_ ->
                        Box(modifier.background(androidx.compose.ui.graphics.Color(0xff8239c8)).testTag("audio-lyric-fixture"))
                    })
            }}
            fun root(v:View):ViewRootForTest? {
                if(v is ViewRootForTest)return v
                if(v is ViewGroup)for(i in 0 until v.childCount)root(v.getChildAt(i))?.let{return it}
                return null
            }
            var settleCount=0
            var drawCount=0
            fun settle(label:String) {
                val step=++settleCount
                checkpoint("settle-start " + step + " " + label)
                repeat(16) { frame ->
                    Snapshot.sendApplyNotifications()
                    if(step==1 && frame==0) checkpoint("first-frame-before-idle")
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                    if(step==1 && frame==0) checkpoint("first-frame-after-idle")
                    host.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(720,View.MeasureSpec.EXACTLY))
                    host.layout(0,0,360,720)
                    // Keep real rendered placement during the transition and
                    // at its end; avoid 16 full software bitmap draws per click.
                    if(frame==0 || frame==7 || frame==15) {
                        bitmap.eraseColor(Color.TRANSPARENT)
                        host.draw(canvas)
                        drawCount++
                    }
                    if(step==1 && frame==0) checkpoint("first-frame-laid-out-and-drawn")
                    Snapshot.sendApplyNotifications()
                }
                checkpoint("settle-complete " + step + " " + label + " actualDraws=" + drawCount)
            }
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
                settle("click:" + tag)
            }
            settle("initial-real-playing")
            assertEquals(Status.PLAY,state.value.status)
            val fluid=node("player-fluid-backdrop:animated")
            assertTrue("Actual playing fluid remains animated and placed",fluid.boundsInRoot.width>0 && fluid.boundsInRoot.height>0)
            assertOwner(PlayerBackdropOwner.DOCK)
            for(tag in listOf("audio-feature-timer","audio-feature-speed","audio-feature-cache","audio-feature-catalog","audio-player-mode","audio-transport-play")) {
                val n=node(tag);assertTrue(n.boundsInRoot.width>=47 && n.boundsInRoot.height>=47)
            }
            captureVerifiedNativeView(host,"audio-player-" + engine.name + "-" + dark + "-initial")
            checkpoint("initial-real-dock-captured")
            // Actual lyric-route layout, one synthetic body supplied through the real callback.
            val originalDock = node("audio-control-dock").boundsInRoot
            val originalPlay = node("audio-transport-play").boundsInRoot
            state.value=state.value.copy(lyric="synthetic lyric")
            settle("actual-lyric-underlap")
            val strip = node("player-dock-transition-strip")
            assertEquals(originalDock,node("audio-control-dock").boundsInRoot)
            assertEquals(originalPlay,node("audio-transport-play").boundsInRoot)
            assertEquals("Real lyric transition meets actual dock",originalDock.top,strip.boundsInRoot.bottom,1.1f)
            assertTrue(node("audio-lyric-fixture").boundsInRoot.bottom >= strip.boundsInRoot.top)
            assertNull(strip.config.getOrNull(SemanticsActions.OnClick))
            state.value=state.value.copy(lyric=null)
            settle("ordinary-audio-no-underlap")
            assertFalse(checkNotNull(root(host)).semanticsOwner.getAllSemanticsNodes(true).any {
                it.config.getOrNull(SemanticsProperties.TestTag)=="player-dock-transition-strip"
            })
            // The same real slider refuses seek while duration is unknown,
            // rather than converting a media position to a TTS cue index.
            clock.value=AudioPlayerClock(15000,0,0)
            settle("unknown-duration")
            val unknown=node("audio-progress").config
            assertEquals("–:–",unknown.getOrNull(SemanticsProperties.StateDescription))
            val unknownAction=unknown.getOrNull(SemanticsActions.SetProgress)?.action
            assertTrue(unknownAction==null || !unknownAction(.5f))
            assertTrue(seeks.isEmpty())
            clock.value=AudioPlayerClock(15000,60000,30000)
            settle("valid-duration")
            val originalIdentity=state.value.identity
            val staleSeek=checkNotNull(node("audio-progress").config.getOrNull(SemanticsActions.SetProgress)?.action)
            assertTrue(staleSeek(.5f))
            assertEquals(listOf(originalIdentity to 30000),seeks)
            // Project the actual media clock observation after its one scoped commit.
            clock.value=AudioPlayerClock(30000,60000,35000)
            settle("project-first-actual-seek")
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
            // Project a real positive timer before opening its controls.
            state.value=state.value.copy(timerMinute=25)
            settle("active-timer")
            click("audio-feature-timer")
            assertOwner(PlayerBackdropOwner.MODAL)
            clock.value=AudioPlayerClock(30000,60000,40000)
            settle("timer-sheet-clock-update")
            assertOwner(PlayerBackdropOwner.MODAL)
            assertTrue(node("audio-rate-slider").boundsInRoot.height>0)
            val clear=node("audio-timer-off")
            assertTrue(clear.config.getOrNull(SemanticsProperties.Text)?.any {
                it.text==activity.getString(io.legado.app.R.string.timer_turn_off)
            }==true)
            val beforeClear=calls.size
            click("audio-timer-off")
            assertEquals(listOf("timer:0"),calls.drop(beforeClear))
            // Mirror the real service event, not fake a zero-minute countdown.
            state.value=state.value.copy(timerMinute=0)
            settle("timer-off-receipt")
            assertTrue(node("speed-popup-value").config.getOrNull(SemanticsProperties.Text)?.any {
                it.text==activity.getString(io.legado.app.R.string.timer_off_state)
            }==true)
            assertOwner(PlayerBackdropOwner.MODAL)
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
            settle("new-media-identity")
            assertMediaPosition(23000f/80000f,"00:23")
            assertFalse(staleSeek(.9f))
            assertEquals(1,seeks.size)
            val newIdentity=state.value.identity
            val newSeek=checkNotNull(node("audio-progress").config.getOrNull(SemanticsActions.SetProgress)?.action)
            assertTrue(newSeek(.75f))
            assertEquals(listOf(originalIdentity to 30000,newIdentity to 60000),seeks)
            clock.value=AudioPlayerClock(60000,80000,70000)
            settle("project-new-identity-seek")
            click("audio-feature-speed");click("speed-popup-close")
            assertMediaPosition(.75f,"01:00")
            assertEquals(2,seeks.size)
            // Actual native controls, synthetic media projection only. No
            // playback implementation is simulated or replaced by this test:
            // assert each mode's terminal command reaches the real callback once.
            fun transportTree(merged:Boolean)=checkNotNull(root(host)).semanticsOwner.getAllSemanticsNodes(merged)
            fun transportNode(label:String):androidx.compose.ui.semantics.SemanticsNode {
                val tag=when(label) {
                    "下一章" -> "audio-transport-next"
                    "上一章" -> "audio-transport-previous"
                    else -> error("Unexpected transport label $label")
                }
                val tree=transportTree(false)
                val dock=tree.single{it.config.getOrNull(SemanticsProperties.TestTag)=="audio-control-dock"}
                val tagged=tree.single{it.config.getOrNull(SemanticsProperties.TestTag)==tag}
                fun inside(node:androidx.compose.ui.semantics.SemanticsNode,owner:androidx.compose.ui.semantics.SemanticsNode)=
                    generateSequence(node){it.parent}.any{it.id==owner.id}
                check(inside(tagged,dock) && tagged.id!=dock.id)
                val labels=tree.filter{inside(it,tagged) &&
                    it.config.getOrNull(SemanticsProperties.ContentDescription)==listOf(label)}
                check(labels.size==1){"Expected exactly one real labeled transport inside $tag"}
                val current=transportTree(true).singleOrNull{it.id==tagged.id} ?: tagged
                check(current.boundsInRoot.width>=47f && current.boundsInRoot.height>=47f &&
                    current.touchBoundsInRoot.width>=47f && current.touchBoundsInRoot.height>=47f)
                return current
            }
            fun command(label:String, expected:String) {
                val n=transportNode(label)
                assertFalse("Valid transport must not be disabled: $label",SemanticsProperties.Disabled in n.config)
                assertTrue("Actual target $label must be at least48dp",n.boundsInRoot.width>=47 && n.boundsInRoot.height>=47)
                val before=calls.size
                assertTrue(checkNotNull(n.config.getOrNull(SemanticsActions.OnClick)?.action)())
                settle("transport:" + label)
                assertEquals(listOf(expected),calls.drop(before))
            }
            for(mode in AudioPlay.PlayMode.entries) {
                // Last episode and a single-episode list: do not suppress the
                // original repeat, random, wrap, or list-end stop command.
                state.value=state.value.copy(mode=mode,chapterIndex=25,chapterUrl="fixture://chapter/25",
                    realChapterCount=26,simulatedCount=26)
                settle("terminal-mode:" + mode.name);command("下一章","next")
                state.value=state.value.copy(chapterIndex=0,chapterUrl="fixture://only",
                    realChapterCount=1,simulatedCount=1)
                settle("single-mode:" + mode.name);command("下一章","next");command("上一章","prev")
            }
            val oldNext=transportNode("下一章")
            val staleNext=checkNotNull(oldNext.config.getOrNull(SemanticsActions.OnClick)?.action)
            val beforeInvalid=calls.size
            state.value=state.value.copy(bookUrl="",chapterUrl="",chapterIndex=0,realChapterCount=0,simulatedCount=0)
            settle("invalid-empty-identity")
            try {
                captureVerifiedNativeView(host,"audio-player-" + engine.name + "-" + dark + "-invalid")
                for(label in listOf("下一章","上一章")) {
                    val n=transportNode(label)
                    assertTrue("Empty book must disable $label",SemanticsProperties.Disabled in n.config)
                    // The real disabled owner may expose an accessibility callback;
                    // if so, invoking the *current* one must not dispatch.
                    n.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
                }
                val play=node("audio-transport-play")
                assertTrue(SemanticsProperties.Disabled in play.config)
                play.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
                val liveOwners=(transportTree(true)+transportTree(false))
                    .filter{it.config.getOrNull(SemanticsActions.OnClick)?.action===staleNext}
                    .distinctBy{it.id}
                if(liveOwners.isNotEmpty()) {
                    val current=transportNode("下一章")
                    assertEquals(oldNext.id,current.id)
                    assertTrue("Old action reachable only through the same disabled current owner",
                        liveOwners.all{it.id==current.id} &&
                            SemanticsProperties.Disabled in current.config &&
                            current.config.getOrNull(SemanticsActions.OnClick)?.action===staleNext)
                    staleNext()
                } else {
                    // No current merged or unmerged node exposes the old action:
                    // do not call a detached framework Modifier's raw callback.
                    assertTrue("Retired action must not remain on the exact owner",
                        transportNode("下一章").config.getOrNull(SemanticsActions.OnClick)?.action!==staleNext)
                }
                assertEquals(beforeInvalid,calls.size)
                assertEquals(2,seeks.size)
            } catch(failure:Throwable) {
                if(failure !is AssertionError && failure !is IllegalStateException &&
                    failure !is NoSuchElementException && failure !is IllegalArgumentException)throw failure
                try {
                    for(merged in listOf(true,false)) {
                        val summary=transportTree(merged).take(80).joinToString("\n") { n ->
                            "id=${n.id} parent=${n.parent?.id} tag=${n.config.getOrNull(SemanticsProperties.TestTag)} " +
                                "label=${n.config.getOrNull(SemanticsProperties.ContentDescription)} " +
                                "click=${SemanticsActions.OnClick in n.config} disabled=${SemanticsProperties.Disabled in n.config} " +
                                "bounds=${n.boundsInRoot} touch=${n.touchBoundsInRoot}"
                        }
                        println("AUDIO-SCREEN-INVALID merged=$merged oldNextId=${oldNext.id}\n$summary")
                    }
                    System.out.flush()
                } catch(diagnosticFailure:Exception){failure.addSuppressed(diagnosticFailure)}
                throw failure
            }
            // Preserve the existing actual nonempty media screenshot capture.
            state.value=state.value.copy(bookUrl="fixture://two",chapterUrl="fixture://chapter/7",
                chapterIndex=7,realChapterCount=26,simulatedCount=26)
            settle("restored-valid-identity")
            captureVerifiedNativeView(host,"audio-player-" + engine.name + "-" + dark)
            checkpoint("all-real-callback-assertions-and-final-dock-captured")
        } finally {
            checkpoint("cleanup-start")
            try {
                host.disposeComposition()
                bitmap.recycle()
                UiDesignPreferences.write(activity,old);AppConfig.themeMode=oldTheme;AppConfig.isEInkMode=oldInk
                owner.pause().stop().destroy()
            } finally {
                durationSetter.invoke(null,oldDuration)
                ShadowChoreographer.setFrameDelay(oldFrameDelay)
                ShadowChoreographer.setPaused(oldFramePaused)
                checkpoint("cleanup-complete")
            }
        }
    }
}
