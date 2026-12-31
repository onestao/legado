package io.legado.app.ui.main

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import top.yukonga.miuix.kmp.theme.MiuixTheme
import io.legado.app.ui.widget.compose.safeBackdropTint
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.lib.theme.rememberUiDesignSettings
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.Dispatchers
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Before
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import splitties.init.injectAsAppCtx
import io.legado.app.help.config.AppConfig
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File
import java.time.Duration

/** Real MainNativeChrome composable embedded in an Android ComposeView, no browser or reimplementation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeMainChromeInteractionTest {
    @Before fun requireRealNativeResources() {
        assumeTrue("Native QA requires -PnativeQaResources=true",
            System.getProperty("native.qa.resources.enabled") == "true")
    }
    @Test fun miuixCompactNavigationDispatchesRealMenuIds() = verifyNavigation(UiDesignEngine.MIUIX, false, false)
    @Test fun miuixStandardNavigationDispatchesRealMenuIds() = verifyNavigation(UiDesignEngine.MIUIX, true, false)
    @Test fun materialStandardNavigationDispatchesRealMenuIds() = verifyNavigation(UiDesignEngine.MATERIAL_EXPRESSIVE, true, false)
    @Test fun materialCompactDarkNavigationDispatchesRealMenuIds() = verifyNavigation(UiDesignEngine.MATERIAL_EXPRESSIVE, false, true)
    @Test fun materialNarrowLargeFontNavigationDispatchesRealMenuIds() = verifyNavigation(UiDesignEngine.MATERIAL_EXPRESSIVE, false, true, narrowLargeFont = true)
    @Test fun miuixNarrowLargeFontNavigationDispatchesRealMenuIds() = verifyNavigation(UiDesignEngine.MIUIX, false, false, narrowLargeFont = true)

    @Test fun themeRepeatedUpdatesAndEngineSwitchKeepOneLiveSubtree() {
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val owner=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity=owner.get()
        val prefs=activity.defaultSharedPreferences
        val oldPrefs=prefs.all.filterKeys { it in UiDesignPreferences.keys }
        val originalDesign=UiDesignPreferences.read(activity)
        val root=FrameLayout(activity)
        val host=ComposeView(activity)
        root.addView(host,FrameLayout.LayoutParams(360,160))
        activity.setContentView(root)
        val tick=mutableIntStateOf(0)
        var committedTick=-1
        var committedEngine:UiDesignEngine?=null
        var mounts=0
        var disposals=0
        var live=0
        val frames = NativeFrames(activity, root, host, 360, 160)
        try {
            UiDesignPreferences.write(activity,originalDesign.copy(engine=UiDesignEngine.MIUIX))
            frames.setContent {
                val serial=tick.intValue
                // A nested real root, as occurs when a native surface hosts themed controls.
                LegadoComposeTheme {
                    LegadoComposeTheme {
                        val engine=rememberUiDesignSettings().engine
                        DisposableEffect(Unit) {
                            mounts++
                            live++
                            onDispose { disposals++;live-- }
                        }
                        SideEffect { committedTick=serial;committedEngine=engine }
                        Text("Theme fixture $serial")
                    }
                }
            }
            fun settle(engine: UiDesignEngine) {
                frames.await("theme serial=${tick.intValue}, engine=$engine", minimumFrames = 8,
                    ready = { live == 1 && mounts - disposals == live &&
                        committedTick == tick.intValue && committedEngine == engine },
                    detail = { "latest=${tick.intValue}, committed=$committedTick, engine=$committedEngine, mounts=$mounts, disposals=$disposals, live=$live" })
            }
            fun checkCommitted(engine:UiDesignEngine) {
                assertEquals("One active mounted subtree",1,live)
                assertEquals("Latest input committed",tick.intValue,committedTick)
                assertEquals("Actually supplied engine",engine,committedEngine)
                assertEquals(mounts-disposals,live)
            }
            settle(UiDesignEngine.MIUIX)
            frames.verifyRuntimeClock()
            checkCommitted(UiDesignEngine.MIUIX)
            for(engine in listOf(UiDesignEngine.MIUIX,UiDesignEngine.MATERIAL_EXPRESSIVE,UiDesignEngine.MIUIX)) {
                UiDesignPreferences.write(activity,originalDesign.copy(engine=engine))
                settle(engine)
                checkCommitted(engine)
                val stableMounts=mounts
                repeat(24) {
                    tick.intValue++
                    settle(engine)
                    checkCommitted(engine)
                    assertEquals("Ordinary content changes must not remount theme subtree",stableMounts,mounts)
                }
            }
            println("native theme stress updates=72 mounts=$mounts disposals=$disposals live=$live")
        } finally {
            try { frames.close() } finally { owner.pause().stop().destroy() }
            prefs.edit().also { editor ->
                UiDesignPreferences.keys.forEach { editor.remove(it) }
                oldPrefs.forEach { (key,value) -> when(value) {
                    is String -> editor.putString(key,value)
                    is Int -> editor.putInt(key,value)
                    is Boolean -> editor.putBoolean(key,value)
                    is Float -> editor.putFloat(key,value)
                    is Long -> editor.putLong(key,value)
                    is Set<*> -> editor.putStringSet(key,value.filterIsInstance<String>().toSet())
                    else -> Unit
                } }
            }.commit()
        }
        assertEquals("Host disposal must release its mounted subtree",0,live)
        assertEquals(mounts,disposals)
    }

    @Test fun materialFiveFloatingLabelsAndRoutes() = verifyNavigation(
        UiDesignEngine.MATERIAL_EXPRESSIVE, false, false, fiveTabs = true)
    @Test fun miuixFiveFloatingLabelsAndRoutes() = verifyNavigation(
        UiDesignEngine.MIUIX, false, true, fiveTabs = true)

    private fun verifyNavigation(engine: UiDesignEngine, standard: Boolean, night: Boolean,
        narrowLargeFont: Boolean = false, fiveTabs: Boolean = false) {
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = owner.get()
        val prefs=activity.defaultSharedPreferences
        val keys=UiDesignPreferences.keys+PreferKey.themeMode
        val saved=prefs.all.filterKeys { it in keys }
        val oldConfig = android.content.res.Configuration(activity.resources.configuration)
        val oldThemeMode=AppConfig.themeMode
        val oldEInk=AppConfig.isEInkMode
        try {
        // Activate the real preference/theme path with a controlled fixture, not a fake theme.
        val theme=if(night)"2" else "1"
        prefs.edit().putString(PreferKey.themeMode,theme).commit()
        // Plain Application intentionally omits Legado's production preference listener.
        AppConfig.themeMode=theme
        AppConfig.isEInkMode=false
        assertEquals(night,AppConfig.isNightTheme)
        UiDesignPreferences.write(activity, UiDesignPreferences.read(activity).copy(
            engine = engine, colorMode = UiDesignColorMode.SEED, seedArgb = 0xff6750a4.toInt(), glass = false))
        assertEquals(engine,UiDesignPreferences.read(activity).engine)
        val ids = listOf(R.id.menu_bookshelf, R.id.menu_discovery, R.id.menu_rss) +
            (if (fiveTabs) listOf(R.id.menu_read_record) else emptyList()) + R.id.menu_my_config
        val titles = listOf(R.string.bookshelf, R.string.discovery, R.string.rss) +
            (if (fiveTabs) listOf(R.string.read_record) else emptyList()) + R.string.my
        val icons = listOf(R.drawable.ic_bottom_books, R.drawable.ic_bottom_explore, R.drawable.ic_bottom_rss_feed) +
            (if (fiveTabs) listOf(R.drawable.ic_bottom_read_record) else emptyList()) + R.drawable.ic_bottom_person
        val selected = mutableStateOf(ids.first())
        val clicked = mutableListOf<Int>()
        val longPressed = mutableListOf<Int>()
        val tabs = ids.indices.map { i -> MainChromeTab(ids[i], activity.getString(titles[i]),
            ContextCompat.getDrawable(activity, icons[i]), if (i == ids.lastIndex) null else 0xff0044ee.toInt(), longPress = i == 1, enabled = i != 2,
            shortTitle = if (fiveTabs) listOf("Books","Find","RSS","Stats","Me")[i] else activity.getString(titles[i])) }
        val root = FrameLayout(activity)
        val bar = ComposeView(activity)
        val dp = activity.resources.displayMetrics.density
        if (narrowLargeFont) activity.resources.updateConfiguration(
            android.content.res.Configuration(oldConfig).apply { fontScale = 1.35f }, activity.resources.displayMetrics)
        val widthDp = if (narrowLargeFont) 320 else if (fiveTabs) 390 else 360
        val width = (widthDp * dp).toInt().coerceAtLeast(widthDp)
        val height = ((if (standard && engine == UiDesignEngine.MATERIAL_EXPRESSIVE) 80 else if (standard) 66 else 63) * dp).toInt().coerceAtLeast(48)
        root.addView(bar, FrameLayout.LayoutParams(width, height))
        activity.setContentView(root)
        var actualRoles: List<ComposeColor>? = null
        var committedSelection: Int? = null
        val frames = NativeFrames(activity, root, bar, width, height)
        try {
            frames.setContent {
                // Same real preference-derived theme as MainNativeChrome. This
                // computes a safety policy, not proof of hardware framebuffer pixels.
                LegadoComposeTheme {
                    val miuix = engine == UiDesignEngine.MIUIX
                    val surface = if (miuix) MiuixTheme.colorScheme.surfaceContainer
                        else MaterialTheme.colorScheme.surfaceContainer
                    val ink = if (miuix) MiuixTheme.colorScheme.onSurfaceContainer
                        else MaterialTheme.colorScheme.onSurface
                    val active = mainChromeReadableAccent(if (miuix) MiuixTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.primary, surface)
                    val inactive = if (miuix) ink.copy(alpha = .70f) else MaterialTheme.colorScheme.onSurfaceVariant
                    SideEffect { actualRoles = listOf(surface,active,ink,inactive) }
                }
                val selectedInput = selected.value
                MainNativeChrome(MainChromeSnapshot(tabs, selectedInput, standard, animate = false),
                    onClick = { clicked += it; selected.value = it }, onLongClick = { longPressed += it })
                SideEffect { committedSelection = selectedInput }
            }

            // A route callback is not yet proof the native composition committed
            // the input or updated its selected accessibility semantics.
            fun settle(index: Int, minimumFrames: Int = 1) {
                frames.await("route selectedId=${ids[index]}", minimumFrames = minimumFrames,
                    ready = {
                        val compose = findComposeRoot(bar)
                        actualRoles != null && committedSelection == ids[index] && compose != null &&
                            tabs.withIndex().all { (i, tab) ->
                                val matches = tabNodes(compose, tab.title)
                                matches.size == 1 &&
                                    matches.single().config.getOrNull(SemanticsProperties.Selected) == (i == index)
                            }
                    },
                    detail = {
                        val compose = findComposeRoot(bar)
                        "state=${selected.value}, committed=$committedSelection, clicked=$clicked, " +
                            "actual tabs=" + tabs.associate { tab ->
                                tab.title to compose?.let { tabNodes(it, tab.title).map { node ->
                                    node.config.getOrNull(SemanticsProperties.Selected)
                                } }
                            }
                    })
            }
            settle(0)
            frames.verifyRuntimeClock()
            val (surface,active,ink,inactive)=checkNotNull(actualRoles)
            val tint=checkNotNull(safeBackdropTint(surface,listOf(active,ink),.35f,listOf(active,inactive))) {
                "Actual theme foreground roles must admit a contrast-safe selected material"
            }
            val opaque=surface.copy(alpha=1f)
            val backgrounds=listOf(opaque,tint.compositeOver(ComposeColor.Black),tint.compositeOver(ComposeColor.White))
            fun minimumContrast(fg:ComposeColor):Float = backgrounds.minOf { bg ->
                val b=bg.luminance(); val f=fg.compositeOver(bg).luminance()
                (maxOf(b,f)+.05f)/(minOf(b,f)+.05f)
            }
            assertTrue("Theme text contrast policy",listOf(active,ink).all { minimumContrast(it)>=4.5f })
            assertTrue("Theme icon contrast policy",listOf(active,inactive).all { minimumContrast(it)>=3f })
            println("native policy roles engine=$engine active=${minimumContrast(active)} ink=${minimumContrast(ink)} icon=${minimumContrast(inactive)}; selected tint=${tint.alpha}; actual nonselected shell pixels require device visual review")
            val composeRoot = checkNotNull(findComposeRoot(bar)) { "Compose owner not attached" }
            val frameName = "chrome-${engine.name}-${if (standard) "standard" else "compact"}-${if (night) "dark" else "light"}-${widthDp}dp"
            fun assertSelected(index: Int) {
                tabs.forEachIndexed { i, tab ->
                    val node = findTabNode(composeRoot, tab.title)
                    val bounds = node.boundsInRoot
                    assertTrue("All four tabs must be visible in the wide test host: ${tab.title} $bounds",
                        bounds.width >= 48 * dp - 1f && bounds.height >= 48 * dp - 1f)
                    if (!standard) assertTrue("Every slot has a visible label: ${tab.title}",
                        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == tab.shortTitle } == true ||
                            node.children.any { child -> child.config.getOrNull(SemanticsProperties.Text)?.any { it.text == tab.shortTitle } == true })
                    assertEquals("Actual selected semantics for ${tab.title}", i == index,
                        node.config.getOrNull(SemanticsProperties.Selected))
                }
            }
            fun tapTab(index: Int) {
                val tab = tabs[index]
                val node = findTabNode(composeRoot, tab.title)
                val bounds = node.boundsInRoot
                val point = bounds.center
                val view = composeRoot.view
                assertTrue("Visible tab ${tab.title} must have nonempty real bounds: $bounds",
                    bounds.width > 0f && bounds.height > 0f)
                assertTrue("Tab ${tab.title} lies outside Compose owner ${view.width}x${view.height}: $bounds",
                    point.x >= 0f && point.x < view.width && point.y >= 0f && point.y < view.height)
                println("native chrome $engine standard=$standard tab=${tab.title} id=${tab.menuId} bounds=$bounds owner=${view.width}x${view.height}")
                // Use actual layout coordinates, not a guessed division of the host width.
                // Dispatch real Android touch events to the Compose owner, not semantics performClick.
                tap(view, point.x, point.y)
            }
            val before = render(root, width, height, night)
            try {
                saveFrame(before, "$frameName-before")
                assertSelected(0)
                // Native semantics exposes the exact merged Discovery long-click action
                // without route selection. Real taps below exercise actual touch dispatch.
                // Headless Robolectric doesn't advance the Compose pointer timeout with
                // synthesized DOWN/UP + ShadowLooper delay, so physical hold remains a
                // separate real-device gate rather than a claimed passing synthetic test.
                val longAction = findTabNode(composeRoot, tabs[1].title).config
                    .getOrNull(SemanticsActions.OnLongClick)?.action
                assertNotNull("Discovery must have the native long-click action", longAction)
                assertTrue(longAction!!.invoke())
                settle(0, minimumFrames = 12)
                assertEquals(listOf(ids[1]), longPressed)
                assertTrue(clicked.isEmpty())
                assertSelected(0)
                tapTab(1)
                settle(1)
                assertEquals(listOf(ids[1]), clicked)
                assertEquals(ids[1], selected.value)
                assertSelected(1)
                // Disabled RSS tab must not dispatch. Then choose final My tab.
                assertTrue("RSS must expose disabled semantics", SemanticsProperties.Disabled in findTabNode(composeRoot, tabs[2].title).config)
                tapTab(2)
                settle(1, minimumFrames = 12)
                assertEquals(listOf(ids[1]), clicked)
                tapTab(ids.lastIndex)
                settle(ids.lastIndex)
                assertEquals(listOf(ids[1], ids.last()), clicked)
                assertEquals(ids.last(), selected.value)
                val after = render(root, width, height, night)
                try {
                    // Preserve both original test frames even on a subsequent visual failure.
                    saveFrame(after, frameName)
                    assertSelected(ids.lastIndex)
                    // Actual Android Canvas frame must contain more than its opaque background.
                    assertTrue("Native chrome must render visible pixels", after.hasVisiblePixel(night))
                    assertTrue("Selected route must change the rendered frame", !before.sameAs(after))
                } finally { after.recycle() }
            } finally { before.recycle() }
        } finally {
            frames.close()
        }
        } finally {
            prefs.edit().also { editor ->
                keys.forEach { editor.remove(it) }
                saved.forEach { (key,value) -> when(value) {
                    is String -> editor.putString(key,value)
                    is Int -> editor.putInt(key,value)
                    is Boolean -> editor.putBoolean(key,value)
                    is Float -> editor.putFloat(key,value)
                    is Long -> editor.putLong(key,value)
                    is Set<*> -> editor.putStringSet(key,value.filterIsInstance<String>().toSet())
                    else -> Unit
                } }
            }.commit()
            activity.resources.updateConfiguration(oldConfig,activity.resources.displayMetrics)
            AppConfig.themeMode=oldThemeMode
            AppConfig.isEInkMode=oldEInk
            owner.pause().stop().destroy()
        }
    }

    private fun findComposeRoot(view: View): ViewRootForTest? {
        if (view is ViewRootForTest) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) {
            findComposeRoot(view.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun tabNodes(root: ViewRootForTest, title: String): List<SemanticsNode> =
        root.semanticsOwner.getAllSemanticsNodes(true).filter { node ->
            node.config.getOrNull(SemanticsProperties.Selected) != null &&
                (node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == title } == true ||
                    node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(title) == true)
        }

    private fun findTabNode(root: ViewRootForTest, title: String): SemanticsNode {
        val matches = tabNodes(root, title)
        val nodes = root.semanticsOwner.getAllSemanticsNodes(true)
        assertEquals("Expected exactly one real tab semantics node for $title; all candidates: ${nodes.filter { it.config.getOrNull(SemanticsProperties.Selected) != null }.map { it.config.toString() }}", 1, matches.size)
        return matches.single()
    }

    /** Step actual Robolectric Android/Compose work, not a synthetic state update.
     * The deadline is a finite number of native frames; failing to commit remains
     * a failure with the actual selected/serial/tree and frame-clock diagnostics. */
    private class NativeFrames(
        activity: ComponentActivity, private val root: FrameLayout, private val host: ComposeView,
        private val width: Int, private val height: Int
    ) {
        private val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        private val canvas = Canvas(bitmap)
        private val runtime = NativeChromeRuntimeClock(activity, host)

        fun setContent(content: @Composable () -> Unit) = runtime.setContent(content)
        fun verifyRuntimeClock() = runtime.verifySentinel(::pump)

        private fun pump() {
            runtime.advanceFrame()
            host.forceLayout()
            root.forceLayout()
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, width, height)
            if (root.isAttachedToWindow) {
                bitmap.eraseColor(Color.TRANSPARENT)
                root.draw(canvas)
            }
        }

        fun await(
            what: String, minimumFrames: Int = 1,
            ready: () -> Boolean, detail: () -> String
        ) {
            repeat(120) { frame ->
                pump()
                if (frame + 1 >= minimumFrames && ready()) return
            }
            fail("Native frame deadline exhausted waiting for $what; ${detail()}; " +
                runtime.diagnostic())
        }

        fun close() { try { runtime.close() } finally { bitmap.recycle() } }
    }

    private fun saveFrame(bitmap: Bitmap, name: String) {
        val output = System.getProperty("native.qa.preview.dir")?.let(::File) ?: return
        output.mkdirs()
        File(output, "$name.png").outputStream().use { stream ->
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
        }
    }

    private fun tap(view: View, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        for ((action, offset) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 50L)) {
            val event = MotionEvent.obtain(t, t + offset, action, x, y, 0)
            try { view.dispatchTouchEvent(event) } finally { event.recycle() }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
        }
    }

    private fun render(view: View, w: Int, h: Int, night: Boolean): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bitmap ->
            Canvas(bitmap).apply { drawColor(if (night) Color.BLACK else Color.WHITE); view.draw(this) }
        }

    private fun Bitmap.hasVisiblePixel(night: Boolean): Boolean {
        val bg = if (night) Color.BLACK else Color.WHITE
        for (y in 0 until height step 2) for (x in 0 until width step 2) if (getPixel(x, y) != bg) return true
        return false
    }
}


/**
 * A deterministic parent frame source for actual Android Compose runtime QA.
 * The product still runs in a real ComposeView through the stock lifecycle
 * aware Recomposer. Only its test frame source is explicit, like a Compose UI
 * test clock; native View input, semantics, drawing and actual state stay real.
 *
 * The previous fixture's native shadow vsync reached zero while accepted
 * route input and even a plain mutable theme serial never recomposed.
 * Advancing additional ShadowLooper time alone is not a frame witness.
 */
internal class NativeChromeRuntimeClock(
    private val activity: ComponentActivity,
    private val host: ComposeView
) : AutoCloseable {
    private val clock = BroadcastFrameClock()
    private val recomposer: Recomposer
    private val sentinel = mutableIntStateOf(0)
    private var committedSentinel = -1
    private var frameCount = 0
    private var deliveredFrames = 0
    private var lastFrameNanos = Long.MIN_VALUE

    init {
        check(Looper.myLooper() == Looper.getMainLooper())
        check(activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        // The genuine lifecycle observer starts the recomposer and resumes its
        // pausable frame clock at STARTED. Don't override the Activity lifecycle.
        recomposer = host.createLifecycleAwareWindowRecomposer(
            Dispatchers.Main.immediate + clock, activity.lifecycle)
        host.setParentCompositionContext(recomposer)
    }

    fun setContent(content: @Composable () -> Unit) {
        host.setContent {
            val serial = sentinel.intValue
            content()
            SideEffect { committedSentinel = serial }
        }
    }

    fun advanceFrame() {
        val looper = shadowOf(Looper.getMainLooper())
        Snapshot.sendApplyNotifications()
        looper.idleFor(Duration.ofMillis(16))
        // Drain actual input/timer changes before supplying the next frame.
        Snapshot.sendApplyNotifications()
        looper.idle()
        val time = SystemClock.uptimeMillis() * 1_000_000L
        check(time > lastFrameNanos) { "Non-monotonic QA frame timestamp: $time <= $lastFrameNanos" }
        lastFrameNanos = time
        frameCount++
        if (clock.hasAwaiters) deliveredFrames++
        clock.sendFrame(time)
        looper.idle()
    }

    // Independent runtime witness: cannot succeed merely because the initial
    // composition was synchronously installed or the test pumped a View.
    // The sentinel is outside product actions and never changes product state.
    fun verifySentinel(pump: () -> Unit) {
        assertTrue("Actual lifecycle/recomposer not active: ${diagnostic()}",
            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                (recomposer.currentState.value == Recomposer.State.Idle ||
                    recomposer.currentState.value == Recomposer.State.PendingWork))
        assertTrue("Initial actual composition not committed: ${diagnostic()}",
            committedSentinel == sentinel.intValue)
        val before = deliveredFrames
        val beforeChanges = recomposer.changeCount
        sentinel.intValue++
        repeat(16) {
            pump()
            if (committedSentinel == sentinel.intValue &&
                deliveredFrames > before && recomposer.changeCount > beforeChanges) {
                println("Real Compose runtime clock verified: ${diagnostic()}")
                return
            }
        }
        fail("Actual runtime sentinel did not recompose on supplied clock: ${diagnostic()}")
    }

    fun diagnostic(): String =
        "lifecycle=${activity.lifecycle.currentState}, recomposer=${recomposer.currentState.value}, " +
            "changes=${recomposer.changeCount}, frames=$frameCount, delivered=$deliveredFrames, " +
            "waiters=${clock.hasAwaiters}, sentinel=${sentinel.intValue}/$committedSentinel, " +
            "uptime=${SystemClock.uptimeMillis()}, attached=${host.isAttachedToWindow}, composition=${host.hasComposition}"

    override fun close() {
        try { host.disposeComposition() }
        finally {
            recomposer.cancel()
            clock.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
