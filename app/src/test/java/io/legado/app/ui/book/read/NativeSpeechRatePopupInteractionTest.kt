package io.legado.app.ui.book.read

import android.app.Application
import android.animation.ValueAnimator
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.BackEventCompat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechSpeedManager
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.ui.book.read.config.GlobalSpeechRateDialog
import io.legado.app.ui.book.read.config.InlineRateBackPreviewKey
import io.legado.app.ui.book.read.config.RatePopupRetainedActionKey
import io.legado.app.ui.widget.compose.PredictiveBackPreview
import io.legado.app.ui.widget.compose.PredictiveBackEdge
import io.legado.app.ui.book.read.config.ReaderSheetStyle
import io.legado.app.ui.book.read.config.VoiceSpeedCorrectionDialog
import io.legado.app.ui.book.read.config.VoiceSpeedTarget
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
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
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h540dp-mdpi", application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeSpeechRatePopupInteractionTest {
    @Before fun resources() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
    }
    @Test fun materialTwoRealChipsAndIndependentNativePopups() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE,false,360,540)
    @Test fun miuixTwoRealChipsAndIndependentNativePopupsDark() = verify(UiDesignEngine.MIUIX,true,360,540)
    @Test
    @Config(sdk = [28], qualifiers = "w320dp-h360dp-mdpi", application = Application::class, manifest = Config.NONE)
    fun smallScreenLargeFontPopupScrollAndDismiss() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE,true,320,360,true)
    @Test fun inlinePlayerPopupsShareRootAndDismissWithoutClickThrough() =
        verify(UiDesignEngine.MATERIAL_EXPRESSIVE,false,360,540,inline = true)
    @Test fun inlineMiuixPlayerPopupsShareRootAndDismissWithoutClickThrough() =
        verify(UiDesignEngine.MIUIX,true,360,540,inline = true)

    @Test @Config(sdk = [35], qualifiers = "w360dp-h540dp-mdpi", application = Application::class, manifest = Config.NONE)
    fun materialGlobalRateNativeProgressCancelAndCommit() =
        verify(UiDesignEngine.MATERIAL_EXPRESSIVE,false,360,540,inline = true,predictive = true)
    @Test @Config(sdk = [35], qualifiers = "w360dp-h540dp-mdpi", application = Application::class, manifest = Config.NONE)
    fun miuixGlobalRateNativeProgressCancelAndCommit() =
        verify(UiDesignEngine.MIUIX,true,360,540,inline = true,predictive = true)
    @Test @Config(sdk = [35], qualifiers = "w360dp-h540dp-mdpi", application = Application::class, manifest = Config.NONE)
    fun einkGlobalRateNativeProgressDoesNotAnimate() =
        verify(UiDesignEngine.MIUIX,false,360,540,inline = true,predictive = true,predictiveEInk = true)

    private fun verify(engine: UiDesignEngine, night: Boolean, width: Int, height: Int, large: Boolean = false,
        inline: Boolean = false, predictive: Boolean = false, predictiveEInk: Boolean = false) {
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = owner.get()
        val prefs = activity.defaultSharedPreferences
        val keys = UiDesignPreferences.keys + PreferKey.themeMode
        val saved = prefs.all.filterKeys { it in keys }
        val oldMode = AppConfig.themeMode
        val oldInk = AppConfig.isEInkMode
        val oldConfig = android.content.res.Configuration(activity.resources.configuration)
        val oldDefault = AppConfig.ttsSpeechRatePercent
        val oldFollow = AppConfig.ttsFlowSys
        val route = SpeechRoute(engineType = SpeechRoute.ENGINE_HTTP,
            engineValue = "9223372036854775800", toneID = "fixture-voice")
        val oldRoute = SpeechSpeedManager.resolve(route).voiceOverride
        val oldEngine = SpeechSpeedManager.resolve(route).engineOverride
        val root = FrameLayout(activity)
        val host = ComposeView(activity)
        root.addView(host, FrameLayout.LayoutParams(width,height))
        activity.setContentView(root)
        val popup = mutableStateOf(0)
        val global = mutableStateOf(160)
        val correction = mutableStateOf(1.00f)
        val globalCalls = mutableListOf<Pair<Int,Boolean>>()
        var correctionCalls = 0
        var dismissCalls = 0
        var active: Dialog? = null
        val durationSetter = if (predictive) ValueAnimator::class.java.getMethod("setDurationScale",Float::class.javaPrimitiveType) else null
        val oldDuration = if (predictive) ValueAnimator::class.java.getMethod("getDurationScale").invoke(null) as Float else null
        try {
            durationSetter?.invoke(null,1f)
            if (large) {
                @Suppress("DEPRECATION")
                activity.resources.updateConfiguration(android.content.res.Configuration(oldConfig).apply { fontScale = 1.35f },
                    activity.resources.displayMetrics)
            }
            val mode = if (night) "2" else "1"
            prefs.edit().putString(PreferKey.themeMode,mode).commit()
            AppConfig.themeMode = mode
            AppConfig.isEInkMode = predictiveEInk
            UiDesignPreferences.write(activity,UiDesignPreferences.read(activity).copy(engine = engine,
                colorMode = UiDesignColorMode.SEED, glass = true))
            SpeechSpeedManager.clearVoiceCorrection(route)
            SpeechSpeedManager.clearEngineCorrection(route)
            host.setContent {
                LegadoComposeTheme {
                    val colors = rememberPlayerColors(ReaderSheetStyle.resolve(activity))
                    Box(Modifier.fillMaxSize().then(if (predictive) Modifier.background(Color(0xffb8c8d8)) else Modifier)) {
                        QuickSpeedStrip(ReadAloudPlayerPanel.PlayerUiState(speechRate = global.value,
                            followSystemSpeechRate = false, actualRoute = route, voiceSpeedCorrection = correction.value),
                            colors, onOpenGlobalSpeed = { popup.value = 1 }, onOpenVoiceSpeed = { popup.value = 2 },
                            globalEditing = popup.value == 1, correctionEditing = popup.value == 2)
                        if (popup.value == 1) GlobalSpeechRateDialog(global.value, false,
                            onApply = { value, follow -> globalCalls += value to follow; global.value = value },
                            onDismiss = { dismissCalls++; popup.value = 0 }, route = SpeechRoute(engineType = SpeechRoute.ENGINE_SYSTEM),
                            inlineHost = inline)
                        if (popup.value == 2) VoiceSpeedCorrectionDialog(
                            VoiceSpeedTarget(route, "Fixture engine", "Fixture voice"),
                            onDismiss = { popup.value = 0 }, onChanged = {
                                correctionCalls++; correction.value = SpeechSpeedManager.resolve(route).effectiveMultiplier
                            }, inlineHost = inline)
                    }
                }
            }
            fun settle() {
                repeat(24) {
                    Snapshot.sendApplyNotifications()
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                    if (inline) {
                        // The manually-sized Robolectric View is outside normal Activity
                        // traversal. Force its actual Compose child placement after modal tree
                        // switches, as the real window traversal would do.
                        (findRoot(host) as? View)?.requestLayout()
                        host.forceLayout()
                        root.forceLayout()
                    }
                    root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
                    root.layout(0,0,width,height)
                    val dialog = active
                    if (dialog != null && dialog.isShowing) {
                        val window = checkNotNull(dialog.window)
                        val decor = window.decorView
                        val actualWidth = window.attributes.width
                        assertEquals(0, window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                        assertEquals(.38f, window.attributes.dimAmount, .001f)
                        assertTrue("Popup native window must be bounded, actual width=$actualWidth", actualWidth in 1 until width)
                        decor.measure(View.MeasureSpec.makeMeasureSpec(actualWidth,View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.AT_MOST))
                        decor.layout(0,0,actualWidth,decor.measuredHeight.coerceAtLeast(1))
                    }
                }
            }
            fun nodes(view: View) = checkNotNull(findRoot(view)).semanticsOwner.getAllSemanticsNodes(true)
            fun tag(view: View, label: String) = checkNotNull(nodes(view).firstOrNull {
                it.config.getOrNull(SemanticsProperties.TestTag) == label
            }) { "Missing real node $label" }
            fun click(view: View, label: String) {
                val node = tag(view,label)
                val minTouch = 48f * activity.resources.displayMetrics.density
                assertTrue("Real visible clickable bounds for $label must be >=48dp, actual=${node.boundsInRoot}",
                    node.boundsInRoot.width >= minTouch && node.boundsInRoot.height >= minTouch)
                assertTrue(checkNotNull(node.config.getOrNull(SemanticsActions.OnClick)?.action)())
                settle()
            }
            fun realPopupScroll(view: View, label: String, forward: Boolean = true) {
                val scroller = tag(view,"speed-popup-scroll")
                val range = checkNotNull(scroller.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange))
                val before = range.value()
                val max = range.maxValue()
                val targetBefore = nodes(view).firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == label }?.boundsInRoot
                val viewport = scroller.boundsInRoot
                println("popup scroll before $label: value=$before max=$max reverse=${range.reverseScrolling} viewport=$viewport target=$targetBefore decor=${view.width}x${view.height}")
                assertTrue("Actual bounded scroll can move: value=$before max=$max target=$targetBefore viewport=$viewport forward=$forward", if (forward) max > before else before > 0f)
                // Semantics ScrollBy launches an animated coroutine in a separate dialog recomposer.
                // Exercise the actual Android touch path instead; drag inside the production scroller.
                val compose = checkNotNull(findRoot(view)) as View
                val composeLocation = IntArray(2)
                val decorLocation = IntArray(2)
                compose.getLocationOnScreen(composeLocation)
                view.getLocationOnScreen(decorLocation)
                val offsetX = (composeLocation[0] - decorLocation[0]).toFloat()
                val offsetY = (composeLocation[1] - decorLocation[1]).toFloat()
                assertTrue("Real scroll viewport is deep enough for a finger gesture", viewport.height >= 72f)
                val x = viewport.right - 4f + offsetX
                val startY = viewport.bottom - viewport.height * .20f + offsetY
                val endY = viewport.top + viewport.height * .20f + offsetY
                val y0 = if (forward) startY else endY
                val y1 = if (forward) endY else startY
                val downTime = SystemClock.uptimeMillis()
                fun dispatch(action: Int, fraction: Float, step: Int): Boolean {
                    val event = MotionEvent.obtain(downTime, downTime + (step * 25L), action,
                        x, y0 + (y1 - y0) * fraction, 0)
                    return try { view.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                assertTrue("Actual dialog receives ACTION_DOWN", dispatch(MotionEvent.ACTION_DOWN,0f,0))
                for (i in 1..8) {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25))
                    dispatch(MotionEvent.ACTION_MOVE,i / 8f,i)
                }
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25))
                dispatch(MotionEvent.ACTION_UP,1f,9)
                settle()
                val afterRange = checkNotNull(tag(view,"speed-popup-scroll").config.getOrNull(SemanticsProperties.VerticalScrollAxisRange))
                val after = afterRange.value()
                val targetAfter = nodes(view).firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == label }?.boundsInRoot
                println("popup scroll after $label: value=$after max=${afterRange.maxValue()} target=$targetAfter viewport=${tag(view,"speed-popup-scroll").boundsInRoot}")
                val moved = if (forward) after > before else after < before
                if (!moved) frame(view,"speed-popup-scroll-failed-" + label)
                assertTrue("Actual dialog finger scroll must move toward $label: $before -> $after max=$max target=$targetBefore -> $targetAfter", moved)
            }
            fun revealPopupButton(view: View, label: String) {
                val minTouch = 48f * activity.resources.displayMetrics.density
                repeat(10) {
                    val viewport = tag(view,"speed-popup-scroll").boundsInRoot
                    val target = nodes(view).firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == label }
                    val bounds = target?.boundsInRoot
                    if (bounds != null && bounds.width >= minTouch && bounds.height >= minTouch &&
                        bounds.top >= viewport.top - .5f && bounds.bottom <= viewport.bottom + .5f) return
                    val range = checkNotNull(tag(view,"speed-popup-scroll").config.getOrNull(SemanticsProperties.VerticalScrollAxisRange))
                    val atEnd = range.value() >= range.maxValue() - .5f
                    val above = bounds != null && bounds.height > 0f && bounds.top < viewport.top - .5f
                    realPopupScroll(view,label,forward = !above && !atEnd)
                }
                error("Could not reveal full 48dp control: $label")
            }
            fun open(label: String, selection: Int): View {
                val chip = tag(host,label)
                assertTrue("Real chip target must be >=48dp", chip.boundsInRoot.height >= 48 * activity.resources.displayMetrics.density)
                click(host,label)
                assertEquals(selection,popup.value)
                val decor = if (inline) {
                    assertFalse("Inline modal must not create a separate system window", ShadowDialog.getLatestDialog()?.isShowing == true)
                    val overlay = tag(host,"speed-popup-inline-host")
                    assertTrue(SemanticsProperties.IsDialog in overlay.config)
                    // Native Compose draw can apply pending placement in this headless host.
                    // Require a real nonempty frame after it, never a semantic placeholder.
                    Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888).also { bitmap ->
                        host.draw(Canvas(bitmap)); bitmap.recycle()
                    }
                    settle()
                    host
                } else {
                    active = ShadowDialog.getLatestDialog()
                    assertTrue("Actual system dialog should be showing", active?.isShowing == true)
                    settle()
                    checkNotNull(active?.window).decorView
                }
                val frame = tag(decor,"speed-popup-frame")
                assertTrue("Popup width ${frame.boundsInRoot.width}, frame=${frame.boundsInRoot}, host=$width", frame.boundsInRoot.width in 1f..(width-16).toFloat())
                assertTrue("Dialog cannot fill host height",frame.boundsInRoot.height < height)
                return decor
            }
            fun close(decor: View) {
                val previous = active
                click(decor,"speed-popup-close")
                assertEquals(0,popup.value)
                if (inline) assertFalse(nodes(host).any { it.config.getOrNull(SemanticsProperties.TestTag) == "speed-popup-inline-host" })
                else assertFalse(checkNotNull(previous).isShowing)
                active = null
                settle()
            }
            if (predictive) {
                // Mount and lay out the same actual QuickSpeedStrip before its
                // first semantic action, as in the existing non-predictive route.
                settle()
                assertEquals(false, tag(host,"player-speed-global").config.getOrNull(SemanticsProperties.Selected))
                // AndroidX's programmatic native callback dispatch exercises the
                // actual attached UI route; this is not a physical swipe test.
                // The synthetic opaque backing makes a fixed corner a real pixel
                // observation of the scrim, not an inferred animation status.
                val dispatcher = activity.onBackPressedDispatcher
                fun event(p: Float, edge: Int = BackEventCompat.EDGE_LEFT) =
                    BackEventCompat(1f, height / 2f, p, edge)
                fun visual() = checkNotNull(tag(host,"speed-popup-inline-host").config.getOrNull(InlineRateBackPreviewKey))
                fun scrimPixel(): Int {
                    val bitmap = Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
                    return try {
                        host.draw(Canvas(bitmap))
                        bitmap.getPixel(2,height - 3)
                    } finally { bitmap.recycle() }
                }
                fun red(pixel: Int) = android.graphics.Color.red(pixel)
                open("player-speed-global",1)
                val oldBounds = tag(host,"speed-popup-frame").boundsInRoot
                val guardedControls = listOf("speed-global-plus", "speed-global-reset", "speed-global-advanced", "speed-popup-close")
                val retainedActions = guardedControls.map { label ->
                    val config = tag(host,label).config
                    assertFalse("Actual initial native action is enabled: $label", SemanticsProperties.Disabled in config)
                    assertNotNull("Actual initial native action exists: $label", config.getOrNull(SemanticsActions.OnClick)?.action)
                    // Retain the application callback wired to the actual widget,
                    // not Compose's framework wrapper around a possibly detached
                    // clickable node. The latter can throw before reaching app code.
                    checkNotNull(config.getOrNull(RatePopupRetainedActionKey)) { "Missing real app action: $label" }
                }
                fun advancedCollapsed() = nodes(host).any {
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("展开高级档位") == true
                }
                assertTrue("Advanced section begins collapsed", advancedCollapsed())
                val start = scrimPixel()
                assertEquals(PredictiveBackPreview.Idle,visual())
                dispatcher.dispatchOnBackStarted(event(0f))
                dispatcher.dispatchOnBackProgressed(event(.60f))
                settle()
                assertEquals(1,popup.value)
                assertEquals(0,dismissCalls)
                assertTrue(globalCalls.isEmpty())
                assertEquals(160,global.value)
                assertEquals(oldBounds,tag(host,"speed-popup-frame").boundsInRoot)
                val progressPixel = scrimPixel()
                if (predictiveEInk) {
                    assertEquals(PredictiveBackPreview.Idle,visual())
                    assertEquals(start,progressPixel)
                } else {
                    assertEquals(PredictiveBackPreview(true,.60f,PredictiveBackEdge.LEFT),visual())
                    assertTrue("Real retained background must brighten as the scrim clears",
                        red(progressPixel) > red(start))
                    // Actual current native semantics are inactive; the exact
                    // application action retained before the gesture must also
                    // see its current preview guard, even if the widget reattached.
                    guardedControls.forEach { label ->
                        val config = tag(host,label).config
                        assertTrue("Predictive preview disables $label",
                            SemanticsProperties.Disabled in config || config.getOrNull(SemanticsActions.OnClick)?.action == null)
                        config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
                    }
                    retainedActions.forEach { it() }
                    settle()
                    assertEquals(1,popup.value)
                    assertEquals(0,dismissCalls)
                    assertTrue(globalCalls.isEmpty())
                    assertEquals(160,global.value)
                    assertTrue("Retained app callback cannot expand advanced section", advancedCollapsed())
                    // An outside tap in the live preview must not dismiss the
                    // modal or click its actual retained underlay.
                    val t = SystemClock.uptimeMillis()
                    listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 40L).forEach { (action,dt) ->
                        MotionEvent.obtain(t,t+dt,action,2f,height-3f,0).let { ev ->
                            try { host.dispatchTouchEvent(ev) } finally { ev.recycle() }
                        }
                    }
                    settle()
                    assertEquals(1,popup.value)
                    assertEquals(0,dismissCalls)
                    assertTrue(globalCalls.isEmpty())
                }
                dispatcher.dispatchOnBackProgressed(event(.25f))
                settle()
                if (!predictiveEInk) {
                    assertEquals(PredictiveBackPreview(true,.25f,PredictiveBackEdge.LEFT),visual())
                    val reversed = red(scrimPixel())
                    assertTrue(reversed in (red(start)+1) until red(progressPixel))
                }
                dispatcher.dispatchOnBackCancelled()
                settle()
                assertEquals(PredictiveBackPreview.Idle,visual())
                assertEquals(start,scrimPixel())
                guardedControls.forEach { label ->
                    assertFalse("Cancel restores $label", SemanticsProperties.Disabled in tag(host,label).config)
                    assertNotNull(tag(host,label).config.getOrNull(SemanticsActions.OnClick)?.action)
                }
                assertEquals(oldBounds,tag(host,"speed-popup-frame").boundsInRoot)
                assertEquals(1,popup.value)
                assertEquals(0,dismissCalls)
                assertTrue(globalCalls.isEmpty())
                assertEquals(160,global.value)
                assertTrue("Cancel restores unchanged collapsed section", advancedCollapsed())
                dispatcher.dispatchOnBackStarted(event(0f,BackEventCompat.EDGE_RIGHT))
                dispatcher.dispatchOnBackProgressed(event(.75f,BackEventCompat.EDGE_RIGHT))
                settle()
                assertEquals(1,popup.value)
                dispatcher.onBackPressed()
                settle()
                assertEquals(0,popup.value)
                assertEquals(1,dismissCalls)
                assertFalse(nodes(host).any { it.config.getOrNull(SemanticsProperties.TestTag) == "speed-popup-inline-host" })
                assertTrue(globalCalls.isEmpty())
                open("player-speed-global",1)
                dispatcher.onBackPressed() // ordinary Back, no predictive start
                settle()
                assertEquals(0,popup.value)
                assertEquals(2,dismissCalls)
                assertTrue(globalCalls.isEmpty())
                assertEquals(160,global.value)
                return
            }
            settle()
            assertEquals(false, tag(host, "player-speed-global").config.getOrNull(SemanticsProperties.Selected))
            assertEquals(false, tag(host, "player-speed-correction").config.getOrNull(SemanticsProperties.Selected))
            val globalDecor = open("player-speed-global",1)
            assertEquals(true, tag(host, "player-speed-global").config.getOrNull(SemanticsProperties.Selected))
            assertEquals(false, tag(host, "player-speed-correction").config.getOrNull(SemanticsProperties.Selected))
            assertTrue(tag(globalDecor, "speed-popup-value").boundsInRoot.width > 0f)
            frame(globalDecor,"speed-global-" + engine.name + (if (large) "-small" else "") + if (inline) "-inline" else "")
            assertTrue("Opening a global popup must never migrate saved rate",globalCalls.isEmpty())
            assertTrue(nodes(globalDecor).any {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("加一档") == true
            })
            revealPopupButton(globalDecor, "speed-global-plus")
            click(globalDecor,"speed-global-plus")
            assertEquals(listOf(180 to false),globalCalls)
            assertEquals(0,correctionCalls)
            assertEquals(1.0f,SpeechSpeedManager.resolve(route).effectiveMultiplier,0.001f)
            close(globalDecor)
            assertEquals(false, tag(host, "player-speed-global").config.getOrNull(SemanticsProperties.Selected))
            val voiceDecor = open("player-speed-correction",2)
            assertEquals(true, tag(host, "player-speed-correction").config.getOrNull(SemanticsProperties.Selected))
            assertTrue(tag(voiceDecor, "speed-correction-target").boundsInRoot.width > 0f)
            frame(voiceDecor,"speed-correction-" + engine.name + (if (large) "-small" else "") + if (inline) "-inline" else "")
            // Compact dialogs may already fit at large font size. Exercise physical scrolling
            // when necessary, not a forced drag on a fully visible non-scrolling dialog.
            revealPopupButton(voiceDecor,"speed-correction-plus")
            click(voiceDecor,"speed-correction-plus")
            assertEquals(1,correctionCalls)
            assertEquals(1.05f,SpeechSpeedManager.resolve(route).effectiveMultiplier,0.001f)
            assertNull(SpeechSpeedManager.resolve(route).engineOverride)
            assertEquals(listOf(180 to false),globalCalls)
            close(voiceDecor)
            if (inline) {
                open("player-speed-global",1)
                // Outside click physically overlaps the underlying quick strip; it must
                // dismiss rather than click the underlying chip or change playback/rate.
                val t = SystemClock.uptimeMillis()
                for ((action, dt) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 60L)) {
                    MotionEvent.obtain(t, t + dt, action, width / 2f, 10f, 0).let { ev ->
                        try { host.dispatchTouchEvent(ev) } finally { ev.recycle() }
                    }
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
                }
                settle()
                assertEquals(0,popup.value)
                assertEquals(listOf(180 to false),globalCalls)
                open("player-speed-correction",2)
                activity.onBackPressedDispatcher.onBackPressed()
                settle()
                assertEquals(0,popup.value)
                assertEquals(1,correctionCalls)
            }
            if(!large && engine==UiDesignEngine.MATERIAL_EXPRESSIVE) {
                val advancedDecor=open("player-speed-global",1)
                revealPopupButton(advancedDecor,"speed-global-advanced")
                click(advancedDecor,"speed-global-advanced")
                revealPopupButton(advancedDecor,"speed-global-advanced-25")
                click(advancedDecor,"speed-global-advanced-25")
                assertEquals(25 to false,globalCalls.last())
                assertEquals(25,global.value)
                close(advancedDecor)
                val retained=open("player-speed-global",1)
                assertEquals(2,globalCalls.size)
                assertEquals(25,global.value)
                close(retained)
            }
            assertEquals(oldDefault,AppConfig.ttsSpeechRatePercent)
            assertEquals(oldFollow,AppConfig.ttsFlowSys)
        } finally {
            if (oldDuration != null) durationSetter?.invoke(null,oldDuration)
            host.disposeComposition()
            active?.dismiss()
            owner.pause().stop().destroy()
            if (oldRoute == null) SpeechSpeedManager.clearVoiceCorrection(route) else SpeechSpeedManager.setVoiceCorrection(route,oldRoute)
            if (oldEngine == null) SpeechSpeedManager.clearEngineCorrection(route) else SpeechSpeedManager.setEngineCorrection(route,oldEngine)
            @Suppress("DEPRECATION")
            activity.resources.updateConfiguration(oldConfig,activity.resources.displayMetrics)
            AppConfig.themeMode = oldMode; AppConfig.isEInkMode = oldInk
            prefs.edit().also { e -> keys.forEach { e.remove(it) }; saved.forEach { (k,v) -> when(v) {
                is String -> e.putString(k,v); is Int -> e.putInt(k,v); is Boolean -> e.putBoolean(k,v)
                is Long -> e.putLong(k,v); is Float -> e.putFloat(k,v)
                is Set<*> -> e.putStringSet(k,v.filterIsInstance<String>().toSet()); else -> Unit
            } } }.commit()
        }
    }
    private fun findRoot(v: View): ViewRootForTest? {
        if (v is ViewRootForTest) return v
        if (v is ViewGroup) for(i in 0 until v.childCount) findRoot(v.getChildAt(i))?.let { return it }
        return null
    }
    private fun frame(v: View, name: String) {
        val dir = System.getProperty("native.qa.preview.dir")?.let(::File) ?: return
        dir.mkdirs()
        val bmp = Bitmap.createBitmap(v.width,v.height,Bitmap.Config.ARGB_8888)
        try {
            v.draw(Canvas(bmp))
            File(dir,name + ".png").outputStream().use { assertTrue(bmp.compress(Bitmap.CompressFormat.PNG,100,it)) }
        } finally { bmp.recycle() }
    }
}
