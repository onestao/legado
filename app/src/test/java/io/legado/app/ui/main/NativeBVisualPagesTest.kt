package io.legado.app.ui.main

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.fragment.app.FragmentActivity
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookGroup
import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ThemeConfig
import io.legado.app.help.readaloud.speech.HttpTtsProbeStatus
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.help.readaloud.plugin.InstalledTtsPluginInfo
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.plugin.TtsPluginStatus
import io.legado.tts.plugin.api.TtsEngineProvider
import io.legado.tts.plugin.api.TtsEngineDescriptor
import io.legado.tts.plugin.api.TtsEngineMode
import io.legado.tts.plugin.api.TtsSynthesisRequest
import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsAudioData
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiGlassBlurStrength
import io.legado.app.ui.book.read.config.AudioResourceManagementActivity
import io.legado.app.ui.book.read.config.VoiceSamplePlayer
import io.legado.app.ui.book.read.config.TtsVoicePackSpeakersDialog
import io.legado.app.ui.config.ConfigActivity
import io.legado.app.ui.config.AppearanceSection
import io.legado.app.ui.config.AppearanceSettingsRoutes
import io.legado.app.ui.widget.compose.ComposeChoiceListDialog
import io.legado.app.ui.config.ConfigTag
import io.legado.app.ui.config.ThemeConfigFragment
import io.legado.app.ui.config.compose.SettingChoiceSpec
import io.legado.app.ui.main.bookshelf.style1.BookshelfFragment1
import io.legado.app.ui.main.my.MyFragment
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.robolectric.shadows.ShadowSystemClock
import splitties.init.injectAsAppCtx
import java.io.File
import java.time.Duration
import java.util.IdentityHashMap

/**
 * Actual production activities/fragments and full speaker composable, with fixture-only books
 * and plugin data entirely in the Robolectric process. No user data, login, provider call, or audition.
 * Native raster evidence is not a physical Android GPU or app-boot result.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "zh-rCN-w390dp-h820dp-mdpi", application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeBVisualPagesTest {
    private val app get() = RuntimeEnvironment.getApplication()
    @Before fun nativeOnly() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val fixture = checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if (fixture.signatures.isNullOrEmpty()) fixture.signatures = arrayOf(Signature(byteArrayOf(11, 12, 13)))
        @Suppress("DEPRECATION")
        assertTrue(app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_SIGNATURES).signatures?.isNotEmpty() == true)
    }

    private fun theme(engine: UiDesignEngine, dark: Boolean) {
        val mode = if (dark) "2" else "1"
        app.defaultSharedPreferences.edit().putString(PreferKey.themeMode, mode).commit()
        AppConfig.themeMode = mode
        AppConfig.isEInkMode = false
        UiDesignPreferences.write(app, UiDesignPreferences.read(app).copy(engine = engine,
            colorMode = UiDesignColorMode.SEED, seedArgb = 0xff983b42.toInt(), uiFontScale = 10, glass = false))
    }

    private fun viewRoots(view: View): List<ViewRootForTest> {
        val roots = mutableListOf<ViewRootForTest>()
        if (view is ViewRootForTest) roots += view
        if (view is ViewGroup) for (i in 0 until view.childCount) roots += viewRoots(view.getChildAt(i))
        return roots
    }
    private fun nodes(root: View) = viewRoots(root).flatMap { it.semanticsOwner.getAllSemanticsNodes(true) }
    private fun texts(root: View) = nodes(root).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    private fun settle(root: View, turns: Int = 24) {
        repeat(turns) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            root.measure(View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(820, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 390, 820)
        }
    }
    private fun await(root: View, name: String, check: () -> Boolean) {
        repeat(60) {
            settle(root, 3)
            if (check()) return
            Thread.sleep(20)
        }
        fail("Actual page missing $name, texts=${texts(root)}")
    }
    private fun screenshot(root: View, name: String) {
        val path = System.getProperty("native.qa.preview.dir") ?: return
        val output = File(path).apply { mkdirs() }
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        try {
            root.draw(Canvas(bitmap))
            File(output, "$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
    }

    /**
     * Native modal fixtures must not drain a whole Looper time slice once an
     * opening action is pending. Compose can schedule recurring layout/position
     * callbacks even before the real window has attached (Stage6 A/C receipts).
     * Create this pump before the search-driven dialog opens or before the first
     * choice click and keep the single-task boundary through every close/reopen.
     * No synthetic attachment, fake semantics, sleep extension or idle queue drain.
     */
    private inner class AppearanceModalPump(
        private val root: View,
        private val executeTransactions: () -> Unit,
        private val dialogs: () -> List<android.app.Dialog>,
        private val naturalChoiceWindow: Boolean = false
    ) : AutoCloseable {
        private val bitmap = Bitmap.createBitmap(390, 820, Bitmap.Config.ARGB_8888)
        private val canvas = Canvas(bitmap)
        private val drawn = IdentityHashMap<View, Pair<Int, Int>>()
        private var frame = 0

        private fun render(view: View, periodic: Boolean) {
            if (!view.isAttachedToWindow) return
            val previous = drawn[view]
            val requested = view.isLayoutRequested || previous == null || view.width != 390 || view.height != 820
            if (requested) {
                // Preserve the original fixture's exact 390x820 capture geometry,
                // but measure the real decor (not an unattached DialogFragment child).
                view.measure(View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(820, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, 390, 820)
            }
            val geometry = view.width to view.height
            if (geometry.first > 0 && geometry.second > 0 && (requested || periodic || geometry != previous)) {
                bitmap.eraseColor(0)
                view.draw(canvas)
                drawn[view] = geometry
            }
        }

        // Only the SDK35 Miuix choice fixture uses natural dialog dimensions.
        // The actual floating Window is WRAP_CONTENT and has a capped width;
        // forcing 390x820 on that decor is not its real layout contract.
        private fun renderChoice(dialog: android.app.Dialog, periodic: Boolean) {
            val window = dialog.window ?: return
            val decor = window.decorView
            if (!dialog.isShowing || !decor.isAttachedToWindow) return
            val configured = window.attributes.width
            val width = if (configured > 0) configured.coerceAtMost(390) else (390 * .88f).toInt()
            val configuredHeight = window.attributes.height
            val height = if (configuredHeight > 0) configuredHeight.coerceAtMost(820) else 780
            val mode = if (configuredHeight > 0) View.MeasureSpec.EXACTLY else View.MeasureSpec.AT_MOST
            val previous = drawn[decor]
            // Native dialog Compose children can request their first measured
            // traversal without propagating isLayoutRequested up to the decor.
            // Force only real ancestors of a requested attached child.
            val descendantsRequested = viewRoots(decor).map { it.view }
                .filter { it.isAttachedToWindow && it.isLayoutRequested }
            descendantsRequested.forEach { child ->
                val ancestors = generateSequence(child) { it.parent as? View }
                    .take(64).takeWhile { it !== decor }.toList()
                if (ancestors.lastOrNull()?.parent === decor) {
                    ancestors.forEach(View::forceLayout)
                    decor.forceLayout()
                }
            }
            val requested = decor.isLayoutRequested || descendantsRequested.isNotEmpty() ||
                previous == null || decor.width != width || decor.height <= 0
            if (requested) {
                decor.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, mode))
                decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
            }
            val geometry = decor.width to decor.height
            if (geometry.first > 0 && geometry.second > 0 && (requested || periodic || geometry != previous)) {
                bitmap.eraseColor(0)
                decor.draw(canvas)
                drawn[decor] = geometry
            }
        }

        private fun dialogState(): String = dialogs().joinToString(" | ") { dialog ->
            val decor = dialog.window?.decorView
            "showing=${dialog.isShowing} attached=${decor?.isAttachedToWindow} " +
                "window=${dialog.window?.attributes?.width}x${dialog.window?.attributes?.height} " +
                "decor=${decor?.width}x${decor?.height} " +
                "merged=${decor?.let { texts(it) }} " +
                "unmerged=${decor?.let { view -> viewRoots(view).flatMap { root ->
                    root.semanticsOwner.getAllSemanticsNodes(false)
                        .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
                } }}"
        }

        fun pump(turns: Int = 24) {
            repeat(turns) {
                Snapshot.sendApplyNotifications()
                // As in the corrected Discovery native fixture: paused Choreographer
                // may need clock advancement without draining additional queued tasks.
                if (naturalChoiceWindow) executeTransactions()
                val frameStart = SystemClock.uptimeMillis()
                shadowOf(Looper.getMainLooper()).runOneTask()
                val elapsed = (SystemClock.uptimeMillis() - frameStart).coerceAtLeast(0L)
                if (elapsed < 16L) ShadowSystemClock.advanceBy(Duration.ofMillis(16L - elapsed))
                executeTransactions()
                val showing = dialogs().filter { it.isShowing }
                val realDecors = showing.mapNotNull { dialog ->
                    dialog.window?.decorView?.takeIf(View::isAttachedToWindow)
                }.distinct()
                val periodic = frame++ % 8 == 0
                if (naturalChoiceWindow) {
                    // Do not repeatedly draw the obscured activity and its
                    // animation callbacks while the newly attached modal
                    // awaits its first layout. Resume it as soon as modal closes.
                    if (realDecors.isEmpty()) render(root, periodic)
                    showing.forEach { renderChoice(it, periodic) }
                } else {
                    render(root, periodic)
                    realDecors.forEach { render(it, periodic) }
                }
                drawn.keys.retainAll((listOf(root) + realDecors).toSet())
                Snapshot.sendApplyNotifications()
            }
        }

        fun await(view: View, label: String, check: () -> Boolean) {
            // Preserve the original 60 attempts / three frame turns / 20ms
            // backoff. The modal pump is bounded even if a task keeps reposting.
            repeat(60) { iteration ->
                if (iteration % 20 == 0) {
                    println("APPEARANCE-MODAL-NATIVE await $label $iteration" +
                        if (naturalChoiceWindow) " dialogs=${dialogState()}" else "")
                    System.out.flush()
                }
                pump(3)
                if (check()) return
                Thread.sleep(20)
            }
            fail("Actual modal page missing $label, texts=${texts(view)}" +
                if (naturalChoiceWindow) ", dialogs=${dialogState()}" else "")
        }

        override fun close() {
            drawn.clear()
            bitmap.recycle()
        }
    }

    @Test fun materialAppearanceSearchRoutesToEffectsWithoutToggling() =
        appearanceSearchEffects(UiDesignEngine.MATERIAL_EXPRESSIVE)
    @Test fun miuixAppearanceSearchRoutesToEffectsWithoutToggling() =
        appearanceSearchEffects(UiDesignEngine.MIUIX)

    private fun appearanceSearchEffects(engine: UiDesignEngine) {
        theme(engine, false)
        val prefs = app.defaultSharedPreferences
        prefs.edit().putBoolean(PreferKey.highBrush, true).commit()
        val intent = Intent(app, ConfigActivity::class.java)
            .putExtra("configTag", ConfigTag.OTHER_CONFIG)
            .putExtra("targetKey", PreferKey.highBrush)
            .putExtra("settingsSearchOrigin", true)
        val owner = Robolectric.buildActivity(ConfigActivity::class.java, intent).setup()
        try {
            val activity = owner.get()
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            await(root, "effects category") {
                texts(root).contains(app.getString(R.string.appearance_group_effects)) &&
                    texts(root).contains(app.getString(R.string.high_brush_title))
            }
            assertEquals(ConfigTag.THEME_CONFIG, activity.intent.getStringExtra("configTag"))
            assertEquals(AppearanceSection.EFFECTS.name, activity.intent.getStringExtra(AppearanceSettingsRoutes.SECTION_EXTRA))
            assertTrue(prefs.getBoolean(PreferKey.highBrush, false))
            assertFalse(texts(root).contains(app.getString(R.string.ui_design_engine)))
            assertTrue(nodes(root).none { it.config.getOrNull(SemanticsProperties.TestTag) == "appearance-palette-preview" })
            screenshot(root, "actual-appearance-effects-$engine")
        } finally { owner.pause().stop().destroy() }
    }

    @Test fun actualReaderOpacityPickerCommitsOnlyConfirmAndResetsDefault() {
        theme(UiDesignEngine.MIUIX, false)
        val prefs = app.defaultSharedPreferences
        UiDesignPreferences.write(app, UiDesignPreferences.read(app).copy(glass = true))
        UiDesignPreferences.writeGlassBlur(app, UiGlassBlurStrength.MEDIUM)
        UiDesignPreferences.resetReaderGlassOpacity(app)
        // Actual public settings-search destination. The safe preference action
        // opens the real NumberPicker; subsequent opens click the real category row.
        val intent = Intent(app, ConfigActivity::class.java)
            .putExtra("configTag", ConfigTag.THEME_CONFIG)
            .putExtra("targetKey", UiDesignPreferences.READER_GLASS_OPACITY)
            .putExtra("settingsSearchOrigin", true)
        // Install the modal pump before the resume-driven search action can post
        // its opening callback. Use the same explicit lifecycle as the API35 host.
        val owner = Robolectric.buildActivity(ConfigActivity::class.java, intent).create()
        val activity = owner.get()
        val root = activity.findViewById<ViewGroup>(android.R.id.content)
        // Search can post the opening action on the first frame. The pump is
        // modal from its first turn, even when no decor exists yet.
        val modal = AppearanceModalPump(root,
            { activity.supportFragmentManager.executePendingTransactions() },
            { listOfNotNull(ShadowDialog.getLatestDialog()) })
        try {
            owner.start().resume().visible()
            val label = app.getString(R.string.appearance_reader_opacity)
            fun textNode(view: View, wanted: String) = checkNotNull(nodes(view).firstOrNull { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == wanted } == true
            }) { "Missing actual text: $wanted; rendered=${texts(view)}" }

            fun clickLabel(view: View, wanted: String) {
                modal.await(view, wanted) { texts(view).contains(wanted) }
                val node = textNode(view, wanted)
                val click = generateSequence(node) { it.parent }
                    .firstNotNullOfOrNull { it.config.getOrNull(SemanticsActions.OnClick)?.action }
                assertTrue("Must click actual accessible action $wanted", checkNotNull(click)())
            }

            fun dialog(): android.app.Dialog {
                modal.await(root, "actual opacity picker") {
                    ShadowDialog.getLatestDialog()?.let { shown ->
                        shown.isShowing && shown.window?.decorView?.isAttachedToWindow == true
                    } == true
                }
                val shown = checkNotNull(ShadowDialog.getLatestDialog())
                val decor = checkNotNull(shown.window).decorView
                modal.await(decor, "actual 0–100% range") {
                    texts(decor).contains(label) && texts(decor).contains("0% - 100%")
                }
                return shown
            }

            fun openFromCategory(): android.app.Dialog {
                assertFalse(ShadowDialog.getLatestDialog()?.isShowing == true)
                clickLabel(root, label)
                return dialog()
            }

            fun dragTo(shown: android.app.Dialog, target: Int) {
                require(target == 0 || target == 100)
                val decor = checkNotNull(shown.window).decorView
                modal.pump()
                // AppThemedStepperSlider is a real pointerInput track, not a stock
                // Slider semantics SetProgress. Find its endpoint glyph bounds from
                // the actual layout and dispatch a horizontal touch drag to its host.
                val compose = viewRoots(decor).single { candidate ->
                    val contents = candidate.semanticsOwner.getAllSemanticsNodes(true)
                        .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                        .map { it.text }
                    "-" in contents && "+" in contents
                }
                val host = compose as View
                val left = textNode(host, "-").boundsInRoot
                val right = textNode(host, "+").boundsInRoot
                assertTrue("Actual slider endpoints must have nonzero bounds", left.width > 0f && right.width > 0f)
                assertTrue("Real horizontally separated slider endpoints", right.center.x - left.center.x > 48f)
                val centerX = (left.center.x + right.center.x) / 2f
                val y = (left.center.y + right.center.y) / 2f
                val density = activity.resources.displayMetrics.density
                val targetX = if (target == 0) left.center.x - 6f * density else right.center.x + 6f * density
                val start = SystemClock.uptimeMillis()
                fun send(action: Int, x: Float, offset: Long) {
                    val eventTime = maxOf(start + offset, SystemClock.uptimeMillis())
                    val motion = MotionEvent.obtain(start, eventTime, action, x, y, 0)
                    try { host.dispatchTouchEvent(motion) } finally { motion.recycle() }
                    modal.pump(1)
                }
                send(MotionEvent.ACTION_DOWN, centerX, 0L)
                send(MotionEvent.ACTION_MOVE, (centerX + targetX) / 2f, 16L)
                send(MotionEvent.ACTION_MOVE, targetX, 32L)
                send(MotionEvent.ACTION_UP, targetX, 48L)
                modal.await(decor, "slider reached $target%") { texts(decor).contains("$target%") }
            }

            fun close(shown: android.app.Dialog, action: String) {
                clickLabel(checkNotNull(shown.window).decorView, action)
                assertFalse("Picker closes after $action", shown.isShowing)
                modal.pump()
            }
            val cancel = app.getString(android.R.string.cancel)
            val confirm = app.getString(android.R.string.ok)
            val reset = app.getString(R.string.appearance_reader_opacity_reset)
            val first = dialog()
            // Allow the Activity's ordinary initial theme projection to settle before
            // recording the unrelated theme/package state that the picker must preserve.
            prefs.edit().putInt(PreferKey.liquidGlassLevel, 37)
                .putInt(PreferKey.frostedGlassLevel, 63)
                .putInt(PreferKey.dialogAlpha, 72).commit()
            modal.pump()
            val originalDesign = UiDesignPreferences.read(app)
            val originalDay = ThemeConfig.getThemeConfig(app, false)
            val originalNight = ThemeConfig.getThemeConfig(app, true)
            val originalPackages = ThemeConfig.configList.map { it.copy() }
            assertEquals(AppearanceSection.EFFECTS.name,
                activity.intent.getStringExtra(AppearanceSettingsRoutes.SECTION_EXTRA))
            assertEquals(ConfigTag.THEME_CONFIG, activity.intent.getStringExtra("configTag"))
            assertNull("Opening legacy Default must not write", UiDesignPreferences.readReaderGlassOpacity(app))
            dragTo(first, 100)
            assertNull("Dragging an unconfirmed picker must not write", UiDesignPreferences.readReaderGlassOpacity(app))
            close(first, cancel)
            assertNull("Cancel preserves absent Default", UiDesignPreferences.readReaderGlassOpacity(app))

            val low = openFromCategory()
            dragTo(low, 0)
            assertNull(UiDesignPreferences.readReaderGlassOpacity(app))
            close(low, confirm)
            assertEquals(0, UiDesignPreferences.readReaderGlassOpacity(app))

            val high = openFromCategory()
            modal.await(checkNotNull(high.window).decorView, "reopened stored 0%") {
                texts(checkNotNull(high.window).decorView).contains("0%")
            }
            dragTo(high, 100)
            assertEquals("Unconfirmed change does not replace saved value", 0, UiDesignPreferences.readReaderGlassOpacity(app))
            screenshot(checkNotNull(high.window).decorView, "actual-reader-opacity-picker-high-MIUIX")
            close(high, confirm)
            assertEquals(100, UiDesignPreferences.readReaderGlassOpacity(app))

            val restored = openFromCategory()
            val restoredDecor = checkNotNull(restored.window).decorView
            modal.await(restoredDecor, "reopened stored 100%") { texts(restoredDecor).contains("100%") }
            close(restored, reset)
            assertNull("Default removes independent reader opacity override", UiDesignPreferences.readReaderGlassOpacity(app))
            assertFalse(prefs.contains(UiDesignPreferences.READER_GLASS_OPACITY))
            modal.await(root, "legacy Default summary") {
                texts(root).any { it.contains(app.getString(R.string.appearance_reader_opacity_default)) }
            }
            screenshot(root, "actual-reader-opacity-default-MIUIX")
            assertEquals(originalDesign, UiDesignPreferences.read(app))
            assertEquals(UiGlassBlurStrength.MEDIUM, UiDesignPreferences.readGlassBlur(app))
            assertEquals(37, prefs.getInt(PreferKey.liquidGlassLevel, -1))
            assertEquals(63, prefs.getInt(PreferKey.frostedGlassLevel, -1))
            assertEquals(72, prefs.getInt(PreferKey.dialogAlpha, -1))
            assertEquals(originalDay, ThemeConfig.getThemeConfig(app, false))
            assertEquals(originalNight, ThemeConfig.getThemeConfig(app, true))
            assertEquals(originalPackages, ThemeConfig.configList)
        } finally {
            ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.dismiss()
            UiDesignPreferences.resetReaderGlassOpacity(app)
            modal.close()
            owner.pause().stop().destroy()
        }
    }

    @Test fun materialActualAppearanceHost() = appearance(UiDesignEngine.MATERIAL_EXPRESSIVE, false)
    @Test fun miuixActualAppearanceHost() = appearance(UiDesignEngine.MIUIX, true)
    @Test fun materialActualAppearanceDark() = appearance(UiDesignEngine.MATERIAL_EXPRESSIVE, true)
    @Test fun miuixActualAppearanceLight() = appearance(UiDesignEngine.MIUIX, false)
    @Test @Config(sdk = [35]) fun materialActualAppearanceFragmentApi35() =
        appearanceApi35(UiDesignEngine.MATERIAL_EXPRESSIVE)
    @Test @Config(sdk = [35]) fun miuixActualAppearanceFragmentApi35() =
        appearanceApi35(UiDesignEngine.MIUIX)
    private fun appearance(engine: UiDesignEngine, dark: Boolean) {
        theme(engine, dark)
        val intent = Intent(app, ConfigActivity::class.java).putExtra("configTag", ConfigTag.THEME_CONFIG)
        val owner = Robolectric.buildActivity(ConfigActivity::class.java, intent).setup()
        try {
            val root = owner.get().findViewById<ViewGroup>(android.R.id.content)
            await(root, "appearance title") { texts(root).any { it == app.getString(R.string.appearance_settings) } }
            awaitAppearanceControls(root, engine)
            screenshot(root, "actual-appearance-$engine-${if (dark) "dark" else "light"}")
        } finally { owner.pause().stop().destroy() }
    }

    private fun awaitAppearanceControls(root: View, engine: UiDesignEngine) {
        val tag = if (engine == UiDesignEngine.MATERIAL_EXPRESSIVE) "appearance-palette-preview"
            else "appearance-head:" + UiDesignPreferences.COLOR_MODE
        await(root, tag) { nodes(root).any { it.config.getOrNull(SemanticsProperties.TestTag) == tag } }
    }

    private fun appearanceApi35(engine: UiDesignEngine) {
        theme(engine, false)
        // The SDK35 Robolectric ConfigActivity fixture is nonvisual after the existing
        // AppContextWrapper; BaseActivity.getDisplay fails before inflating any UI.
        // Test the real ThemeConfigFragment and actual controls in FragmentActivity,
        // preserving SDK28/full-Activity tests and the Android36 physical runtime gate.
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).create()
        val activity = owner.get()
        activity.setTheme(R.style.AppTheme_Light)
        owner.start().resume().visible()
        val root = FrameLayout(activity).apply { id = View.generateViewId() }
        activity.setContentView(root)
        val fragment = ThemeConfigFragment()
        try {
            activity.supportFragmentManager.beginTransaction().add(root.id, fragment).commitNow()
            awaitAppearanceControls(root, engine)
            val choice = fragment.appearancePageSpec().sections.flatMap { it.items }.single {
                it.key == UiDesignPreferences.COLOR_MODE
            } as SettingChoiceSpec
            assertEquals(setOf("SYSTEM", "EXISTING", "SEED"), choice.options.map { it.value }.toSet())
            screenshot(root, "actual-appearance-fragment-$engine-api35")
            if (engine == UiDesignEngine.MATERIAL_EXPRESSIVE) {
                listOf("SYSTEM", "EXISTING", "SEED").forEach { mode ->
                    val selectorTag = "appearance-color:$mode"
                    await(root, selectorTag) { nodes(root).any { it.config.getOrNull(SemanticsProperties.TestTag) == selectorTag } }
                    val selector = nodes(root).single { it.config.getOrNull(SemanticsProperties.TestTag) == selectorTag }
                    assertTrue(checkNotNull(selector.config.getOrNull(SemanticsActions.OnClick)?.action)())
                    assertEquals(UiDesignColorMode.valueOf(mode), UiDesignPreferences.read(app).colorMode)
                    settle(root)
                    screenshot(root, "actual-appearance-fragment-$engine-$mode-api35")
                }
            } else {
                // The old dynamic switch duplicated the same preference. Exercise the
                // one real Miuix choice for all three persisted modes instead.
                // Premark before the first real choice click, not after
                // a DialogFragment or window is visible. Keep it through closes.
                val modal = AppearanceModalPump(root, {
                    activity.supportFragmentManager.executePendingTransactions()
                    fragment.childFragmentManager.executePendingTransactions()
                }, {
                    fragment.childFragmentManager.fragments.filterIsInstance<ComposeChoiceListDialog>()
                        .mapNotNull { it.dialog }
                }, naturalChoiceWindow = true)
                // Use the actual attached child dialog exclusively. Miuix may
                // put label and row action on different semantics nodes.
                fun choiceAction(decor: View, label: String): (() -> Boolean)? =
                    viewRoots(decor).flatMap { owner ->
                        owner.semanticsOwner.getAllSemanticsNodes(true) +
                            owner.semanticsOwner.getAllSemanticsNodes(false)
                    }.filter { node ->
                        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true &&
                            node.boundsInRoot.width > 0f && node.boundsInRoot.height > 0f
                    }.firstNotNullOfOrNull { node ->
                        generateSequence(node) { it.parent }.firstNotNullOfOrNull { row ->
                            if (row.config.getOrNull(SemanticsProperties.Selected) != null &&
                                SemanticsProperties.Disabled !in row.config &&
                                row.boundsInRoot.width > 0f && row.boundsInRoot.height > 0f)
                                row.config.getOrNull(SemanticsActions.OnClick)?.action else null
                        }
                    }
                // ComposeDialogFragment.show catches and logs synchronous
                // manager failures. Its logger is silent when recordLog=false.
                // Enable only this disposable fixture's filtered warning sink,
                // not a saved preference or file logger.
                val logger = io.legado.app.utils.LogUtils.logger
                val savedRecordLog = AppConfig.recordLog
                val savedLoggerLevel = logger.level
                val savedParentHandlers = logger.useParentHandlers
                val warnings = java.util.concurrent.CopyOnWriteArrayList<String>()
                val diagnosticHandler = object : java.util.logging.Handler() {
                    override fun publish(record: java.util.logging.LogRecord) {
                        val message = record.message.orEmpty()
                        if (message.startsWith("ComposeDialogFragment ")) {
                            warnings += message
                            println("APPEARANCE-MODAL-NATIVE swallowed dialog warning: $message")
                            System.out.flush()
                        }
                    }
                    override fun flush() = Unit
                    override fun close() = Unit
                }
                diagnosticHandler.level = java.util.logging.Level.WARNING
                val childManager = fragment.childFragmentManager
                val lifecycleTrace = object : androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
                    override fun onFragmentPreAttached(fm: androidx.fragment.app.FragmentManager,
                        f: androidx.fragment.app.Fragment, context: android.content.Context) {
                        if (f is ComposeChoiceListDialog) println("APPEARANCE-MODAL-NATIVE choice onPreAttached")
                    }
                    override fun onFragmentStarted(fm: androidx.fragment.app.FragmentManager,
                        f: androidx.fragment.app.Fragment) {
                        if (f is ComposeChoiceListDialog) println("APPEARANCE-MODAL-NATIVE choice onStarted")
                    }
                }
                logger.useParentHandlers = false
                logger.level = java.util.logging.Level.WARNING
                logger.addHandler(diagnosticHandler)
                AppConfig.recordLog = true
                childManager.registerFragmentLifecycleCallbacks(lifecycleTrace, false)
                try {
                    for (mode in listOf("SYSTEM", "EXISTING", "SEED")) {
                        val tag = "appearance-head:" + UiDesignPreferences.COLOR_MODE
                        modal.await(root, tag) { nodes(root).any { it.config.getOrNull(SemanticsProperties.TestTag) == tag } }
                        assertEquals(1, nodes(root).count { it.config.getOrNull(SemanticsProperties.TestTag) == tag })
                        assertFalse(nodes(root).any { it.config.getOrNull(SemanticsProperties.TestTag) == "appearance-dynamic-switch" })
                        val (composeOwner, selector) = viewRoots(root).flatMap { owner ->
                            owner.semanticsOwner.getAllSemanticsNodes(true)
                                .filter { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
                                .map { owner to it }
                        }.single()
                        val unmerged = composeOwner.semanticsOwner.getAllSemanticsNodes(false)
                            .filter { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
                        println("APPEARANCE-MODAL-NATIVE click mode=$mode selector=${selector.id} " +
                            "bounds=${selector.boundsInRoot} touch=${selector.touchBoundsInRoot} " +
                            "merged=${selector.config} unmerged=${unmerged.map { it.config }} " +
                            "ownerAttached=${composeOwner.view.isAttachedToWindow} " +
                            "fragmentAdded=${fragment.isAdded} resumed=${fragment.isResumed} " +
                            "managerSaved=${childManager.isStateSaved} destroyed=${childManager.isDestroyed}")
                        val titleMatches = selector.config.getOrNull(SemanticsProperties.Text)?.any {
                            it.text == app.getString(R.string.ui_design_color_mode)
                        } == true || unmerged.any { row ->
                            row.config.getOrNull(SemanticsProperties.Text)?.any {
                                it.text == app.getString(R.string.ui_design_color_mode)
                            } == true
                        } || composeOwner.semanticsOwner.getAllSemanticsNodes(false).any { leaf ->
                            leaf.config.getOrNull(SemanticsProperties.Text)?.any {
                                it.text == app.getString(R.string.ui_design_color_mode)
                            } == true && generateSequence(leaf) { it.parent }.any { it.id == selector.id }
                        }
                        // Record abnormal lifecycle/geometry/title without adding
                        // a premature gate that might hide the actual callback.
                        println("APPEARANCE-MODAL-NATIVE selector titleMatches=$titleMatches " +
                            "disabled=${SemanticsProperties.Disabled in selector.config}")
                        assertTrue(checkNotNull(selector.config.getOrNull(SemanticsActions.OnClick)?.action)())
                        // Execute the real transaction queued by that exact
                        // semantic click before servicing potentially recurring
                        // layout/vsync work. No synthetic Dialog construction.
                        activity.supportFragmentManager.executePendingTransactions()
                        fragment.childFragmentManager.executePendingTransactions()
                        val realPicker = fragment.childFragmentManager.findFragmentByTag("ComposeChoiceListDialog")
                            as? ComposeChoiceListDialog
                        println("APPEARANCE-MODAL-NATIVE pending mode=$mode fragment=${realPicker != null} " +
                            "dialog=${realPicker?.dialog != null} " +
                            "latestSame=${realPicker?.dialog != null && ShadowDialog.getLatestDialog() === realPicker?.dialog}")
                        // A dialog may still attach asynchronously. The original
                        // bounded real-window await remains the acceptance gate.
                        val label = choice.options.single { it.value == mode }.label.toString()
                        // One original await budget covers both actual attachment and
                        // real label readiness, not an extra timeout for each phase.
                        try {
                            modal.await(root, "attached actual color choice: $label") {
                                val dialog = (childManager.findFragmentByTag("ComposeChoiceListDialog")
                                    as? ComposeChoiceListDialog)?.dialog
                                val decor = dialog?.window?.decorView
                                dialog?.isShowing == true && decor?.isAttachedToWindow == true &&
                                    choiceAction(decor, label) != null
                            }
                        } catch (failure: AssertionError) {
                            // Diagnostic only after the original acceptance
                            // budget has failed. Compare a real native touch
                            // against the same current row's semantic action.
                            // Never turn a failed semantic activation into PASS.
                            if (childManager.findFragmentByTag("ComposeChoiceListDialog") == null &&
                                !childManager.isStateSaved && !childManager.isDestroyed && fragment.isResumed) {
                                runCatching {
                                    val current = composeOwner.semanticsOwner.getAllSemanticsNodes(true)
                                        .single { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
                                    val view = composeOwner.view
                                    val hit = current.boundsInRoot
                                    check(view.isAttachedToWindow && hit.width > 0f && hit.height > 0f)
                                    val point = hit.center
                                    check(point.x in 0f..view.width.toFloat() && point.y in 0f..view.height.toFloat())
                                    val at = SystemClock.uptimeMillis()
                                    val down = MotionEvent.obtain(at, at, MotionEvent.ACTION_DOWN, point.x, point.y, 0)
                                    val up = MotionEvent.obtain(at, at + 16L, MotionEvent.ACTION_UP, point.x, point.y, 0)
                                    try {
                                        val handledDown = view.dispatchTouchEvent(down)
                                        val handledUp = view.dispatchTouchEvent(up)
                                        childManager.executePendingTransactions()
                                        modal.pump(24)
                                        val actual = childManager.findFragmentByTag("ComposeChoiceListDialog")
                                            as? ComposeChoiceListDialog
                                        println("APPEARANCE-MODAL-NATIVE diagnostic pointer " +
                                            "down=$handledDown up=$handledUp fragment=${actual != null} " +
                                            "showing=${actual?.dialog?.isShowing} attached=${actual?.dialog?.window?.decorView?.isAttachedToWindow}")
                                    } finally { down.recycle(); up.recycle() }
                                }.onFailure { failure.addSuppressed(it) }
                            }
                            println("APPEARANCE-MODAL-NATIVE failure warning count=${warnings.size} " +
                                "childFragments=${childManager.fragments.map { it.javaClass.simpleName + ':' + it.tag }}")
                            System.out.flush()
                            throw failure
                        }
                        val picker = checkNotNull(fragment.childFragmentManager.findFragmentByTag("ComposeChoiceListDialog") as? ComposeChoiceListDialog)
                        val popup = checkNotNull(picker.requireDialog().window).decorView
                        assertTrue(popup.isAttachedToWindow && picker.requireDialog().isShowing)
                        assertTrue(checkNotNull(choiceAction(popup, label))())
                        modal.pump()
                        assertEquals(UiDesignColorMode.valueOf(mode), UiDesignPreferences.read(app).colorMode)
                        screenshot(root, "actual-appearance-fragment-$engine-$mode-api35")
                        if (mode == "SYSTEM") screenshot(root, "actual-appearance-fragment-dynamic-switch-$engine-api35")
                    }
                } finally {
                    childManager.unregisterFragmentLifecycleCallbacks(lifecycleTrace)
                    AppConfig.recordLog = savedRecordLog
                    logger.removeHandler(diagnosticHandler)
                    logger.level = savedLoggerLevel
                    logger.useParentHandlers = savedParentHandlers
                    modal.close()
                }
            }
        } finally { (fragment.view as? ComposeView)?.disposeComposition(); owner.pause().stop().destroy() }
    }

    @Test fun materialActualMyFragment() = my(UiDesignEngine.MATERIAL_EXPRESSIVE, false)
    @Test fun miuixActualMyFragment() = my(UiDesignEngine.MIUIX, true)
    @Test fun materialActualMyDark() = my(UiDesignEngine.MATERIAL_EXPRESSIVE, true)
    @Test fun miuixActualMyLight() = my(UiDesignEngine.MIUIX, false)
    private fun my(engine: UiDesignEngine, dark: Boolean) {
        theme(engine, dark)
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).create()
        val activity = owner.get()
        activity.setTheme(if (dark) R.style.AppTheme_Dark else R.style.AppTheme_Light)
        owner.start().resume().visible()
        try {
            val root = FrameLayout(activity).apply { id = View.generateViewId() }
            activity.setContentView(root)
            activity.supportFragmentManager.beginTransaction().add(root.id, MyFragment()).commitNow()
            await(root, "actual source row") { nodes(root).any { it.config.getOrNull(SemanticsProperties.TestTag) == "my-row:bookSourceManage" } }
            screenshot(root, "actual-my-fragment-$engine-${if (dark) "dark" else "light"}")
            val query = nodes(root).first { SemanticsActions.SetText in it.config }
            query.config.getOrNull(SemanticsActions.RequestFocus)?.action?.invoke()
            assertTrue(checkNotNull(query.config.getOrNull(SemanticsActions.SetText)?.action)(AnnotatedString("外观")))
            await(root, "live native search result") { nodes(root).any { it.config.getOrNull(SemanticsProperties.TestTag) == "my-row:theme_setting" } }
            screenshot(root, "actual-my-search-$engine")
            val row = nodes(root).first { it.config.getOrNull(SemanticsProperties.TestTag) == "my-row:theme_setting" }
            assertTrue(checkNotNull(row.config.getOrNull(SemanticsActions.OnClick)?.action)())
            val intent = checkNotNull(shadowOf(activity).nextStartedActivity)
            assertEquals(ConfigActivity::class.java.name, intent.component?.className)
            assertEquals(ConfigTag.THEME_CONFIG, intent.getStringExtra("configTag"))
            owner.pause().resume()
            await(root, "search result retained after return") { nodes(root).any { it.config.getOrNull(SemanticsProperties.TestTag) == "my-row:theme_setting" } }
        } finally { owner.pause().stop().destroy() }
    }

    @Suppress("UNCHECKED_CAST")
    private fun pluginFlow(): MutableStateFlow<List<InstalledTtsPluginInfo>> {
        val field = TtsPluginManager::class.java.getDeclaredField("_pluginsFlow").apply { isAccessible = true }
        return field.get(TtsPluginManager) as MutableStateFlow<List<InstalledTtsPluginInfo>>
    }

    @Test fun materialActualAudioHubRoutes() = audioHub(UiDesignEngine.MATERIAL_EXPRESSIVE, false)
    @Test fun miuixActualAudioHubRoutes() = audioHub(UiDesignEngine.MIUIX, true)
    @Test fun materialActualAudioHubDark() = audioHub(UiDesignEngine.MATERIAL_EXPRESSIVE, true)
    @Test fun miuixActualAudioHubLight() = audioHub(UiDesignEngine.MIUIX, false)
    private fun audioHub(engine: UiDesignEngine, dark: Boolean) {
        theme(engine, dark)
        val owner = Robolectric.buildActivity(AudioResourceManagementActivity::class.java).setup()
        val activity = owner.get()
        val fixture = InstalledTtsPluginInfo("test.visual.plugin", "小米 MiMo 语音", "仅本地视觉测试",
            "2.0", 2, 2, "Fixture", "ABCD", true, "ABCD", TtsPluginStatus.LOADED)
        val state = pluginFlow()
        val previous = state.value
        try {
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            await(root, "real audio home") { nodes(root).any { it.config.getOrNull(SemanticsProperties.TestTag) == "audio-destination:ENGINES" } }
            screenshot(root, "actual-audio-home-$engine")
            AudioResourceManagementActivity.start(activity, AudioResourceManagementActivity.Section.ENGINES)
            await(root, "real engine page") { texts(root).any { it.contains("音源与引擎") } }
            screenshot(root, "actual-engine-page-$engine")
            AudioResourceManagementActivity.start(activity, AudioResourceManagementActivity.Section.PLUGINS)
            state.value = listOf(fixture)
            await(root, "real plugin state") { texts(root).any { it == fixture.displayName } }
            screenshot(root, "actual-plugin-page-$engine")
            assertTrue(texts(root).any { it == "基础信息" })
            assertTrue(texts(root).any { it == "插件与引擎设置" })
            fun clickLabel(label: String) {
                val node = nodes(root).first { n ->
                    n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true &&
                        SemanticsActions.OnClick in n.config
                }
                assertTrue(checkNotNull(node.config.getOrNull(SemanticsActions.OnClick)?.action)())
            }
            clickLabel("基础信息")
            await(root,"actual SHA info") { texts(root).contains("签名 SHA-256") }
            screenshot(root,"actual-plugin-basic-information-$engine")
            clickLabel("插件与引擎设置")
            await(root,"actual plugin details") { texts(root).any { it.contains("引擎设置 (") } }
            screenshot(root,"actual-plugin-settings-$engine")
        } finally { state.value = previous; owner.pause().stop().destroy() }
    }

    @Test fun materialActualEngineArchiveNavigationAndRestore() =
        engineArchive(UiDesignEngine.MATERIAL_EXPRESSIVE, false)

    @Test fun miuixActualEngineArchiveNavigationAndRestore() =
        engineArchive(UiDesignEngine.MIUIX, true)

    private fun engineArchive(engine: UiDesignEngine, dark: Boolean) {
        theme(engine, dark)
        val active = HttpTTS(id = 890001L, name = "可用测试音源", url = "https://fixture.invalid/active")
        val archived = HttpTTS(id = 890002L, name = "归档测试音源", url = "https://fixture.invalid/archive")
        val previousDefault = AppConfig.ttsEngine
        TtsEngineMetadataStore.resetForTest(TtsEngineMetadataStore.InMemoryStorage())
        fun <T> io(block: () -> T): T {
            val task = java.util.concurrent.FutureTask<T>(java.util.concurrent.Callable { block() })
            Thread(task).start()
            return task.get(20, java.util.concurrent.TimeUnit.SECONDS)
        }
        io { appDb.httpTTSDao.insert(active, archived) }
        val byId = mapOf(active.id to active, archived.id to archived)
        val group = TtsEngineMetadataStore.createHttpGroup("归档原分组").getOrThrow()
        assertEquals(1, TtsEngineMetadataStore.moveHttpSourcesToGroup(listOf(archived), group.id, byId::get).getOrThrow())
        val route = SpeechRoute.fromTtsEngineValue(archived.id.toString())
        TtsEngineMetadataStore.saveProbeResult(archived, route, HttpTtsProbeStatus.UNAVAILABLE, "本地测试失效")
        assertEquals(1, TtsEngineMetadataStore.archiveHttpSources(listOf(archived), lookup = byId::get).getOrThrow())
        AppConfig.ttsEngine = active.id.toString()
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val canceled = java.util.concurrent.atomic.AtomicInteger()
        val plays = java.util.concurrent.atomic.AtomicInteger()
        // Production preview pipeline, with existing explicit synthetic fetch/playback seams.
        // The first retest stays suspended on IO until navigation cancels it; second succeeds.
        VoiceSamplePlayer.configureForTest(
            httpSourceLookup = byId::get,
            httpFetcher = object : VoiceSamplePlayer.HttpPreviewFetcher {
                override suspend fun fetchToFile(httpTts: HttpTTS, route: SpeechRoute, speakText: String,
                    speakSpeed: Int, targetFile: File, maxBytes: Int) {
                    assertEquals(archived.id, httpTts.id)
                    if (requests.incrementAndGet() == 1) {
                        try { kotlinx.coroutines.awaitCancellation() } finally { canceled.incrementAndGet() }
                    }
                    targetFile.writeBytes(byteArrayOf(1, 2, 3, 4))
                }
            },
            playbackBackend = object : VoiceSamplePlayer.PreviewPlaybackBackend {
                override suspend fun playAudioFile(context: android.content.Context, file: File,
                    playbackSpeed: Float, onPlaying: () -> Unit) {
                    assertTrue(file.isFile)
                    plays.incrementAndGet()
                    onPlaying()
                }
            }
        )
        val owner = Robolectric.buildActivity(AudioResourceManagementActivity::class.java).setup()
        val activity = owner.get()
        val root = activity.findViewById<ViewGroup>(android.R.id.content)
        val bitmap = Bitmap.createBitmap(390, 820, Bitmap.Config.ARGB_8888)
        try {
            AudioResourceManagementActivity.start(activity, AudioResourceManagementActivity.Section.ENGINES)
            fun windows(): List<View> {
                val type = Class.forName("android.view.WindowManagerGlobal")
                val manager = type.getMethod("getInstance").invoke(null)
                val views = type.getDeclaredField("mViews").apply { isAccessible = true }.get(manager) as List<*>
                return views.filterIsInstance<View>().filter { it.isAttachedToWindow }
            }
            fun allNodes() = (listOf(root) + windows()).flatMap(::nodes)
            // Same bounded one-task approach as NativeAppChromeOverflowTest. The
            // actual attached popup uses its natural window dimensions; don't fake it.
            fun pump() {
                Snapshot.sendApplyNotifications()
                val start = SystemClock.uptimeMillis()
                shadowOf(Looper.getMainLooper()).runOneTask()
                val elapsed = (SystemClock.uptimeMillis() - start).coerceAtLeast(0L)
                if (elapsed < 16L) ShadowSystemClock.advanceBy(Duration.ofMillis(16L - elapsed))
                root.measure(View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(820, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, 390, 820)
                bitmap.eraseColor(0)
                root.draw(Canvas(bitmap))
                Snapshot.sendApplyNotifications()
            }
            fun waitFor(label: String, ready: () -> Boolean) {
                repeat(360) { pump(); if (ready()) return; Thread.sleep(8) }
                fail("Engine archive actual screen missing $label: ${texts(root)}")
            }
            fun tagged(tag: String) = nodes(root).firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
            fun action(node: androidx.compose.ui.semantics.SemanticsNode): androidx.compose.ui.semantics.SemanticsNode? =
                generateSequence(node) { it.parent }.firstOrNull { SemanticsActions.OnClick in it.config }
            fun clickable(label: String, description: Boolean = false) = allNodes().firstNotNullOfOrNull { node ->
                val matches = if (description) node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
                else node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true
                if (matches) action(node) else null
            }
            fun click(label: String, description: Boolean = false) {
                waitFor(label) { clickable(label, description) != null }
                val node = checkNotNull(clickable(label, description))
                assertTrue(checkNotNull(node.config.getOrNull(SemanticsActions.OnClick)?.action)())
            }
            fun searchValue() = nodes(root).firstOrNull { SemanticsActions.SetText in it.config }
                ?.config?.getOrNull(SemanticsProperties.EditableText)?.text
            fun search(text: String) {
                val field = nodes(root).first { SemanticsActions.SetText in it.config }
                assertTrue(checkNotNull(field.config.getOrNull(SemanticsActions.SetText)?.action)(AnnotatedString(text)))
                waitFor("actual search value $text") { searchValue() == text }
            }
            fun openArchive() {
                click(activity.getString(R.string.more_menu), true)
                click("失效归档 (1)")
                waitFor("archive list") { tagged("engine-archive-list") != null &&
                    searchValue() == "" && texts(root).contains(archived.name) }
            }
            waitFor("available main list") { tagged("engine-available-list") != null && texts(root).contains(active.name) }
            assertNotNull(tagged("engine-global-default"))
            assertEquals(1, texts(root).count { it == "设置全局默认" })
            assertFalse(texts(root).any { it.startsWith("可用项 (") || it.startsWith("失效归档 (") || it == archived.name })
            screenshot(root, "actual-engine-available-$engine")
            search(active.name)
            waitFor("active search") { texts(root).contains(active.name) }
            openArchive()
            assertNull(tagged("engine-global-default"))
            assertFalse(texts(root).contains(active.name))
            assertNotNull(tagged("engine-archive-return"))
            screenshot(root, "actual-engine-archive-$engine")
            // Do not inherit the available search; archive search is independent.
            search("不可能匹配")
            waitFor("empty archive search") { texts(root).contains("没有匹配的朗读引擎") }
            search(archived.name)
            waitFor("distinct archive search") { texts(root).contains(archived.name) }
            click("复测")
            waitFor("real pending preview") { requests.get() == 1 && texts(root).any { it.startsWith("正在合成") } }
            activity.onBackPressedDispatcher.onBackPressed()
            waitFor("system back canceled preview and retained active query") {
                tagged("engine-available-list") != null && canceled.get() == 1 && searchValue() == active.name
            }
            assertFalse(activity.isFinishing)
            assertEquals(0, plays.get())
            assertTrue(TtsEngineMetadataStore.isHttpArchived(archived.id))
            assertEquals(HttpTtsProbeStatus.UNAVAILABLE, TtsEngineMetadataStore.probeRecordFor(archived)?.status)
            assertTrue(texts(root).contains(active.name))
            openArchive()
            click("复测")
            waitFor("retest proof") { texts(root).contains("复测可用，可恢复使用") && plays.get() == 1 }
            assertTrue("Retest alone must not restore", TtsEngineMetadataStore.isHttpArchived(archived.id))
            assertEquals(HttpTtsProbeStatus.AVAILABLE, TtsEngineMetadataStore.probeRecordFor(archived)?.status)
            click("恢复使用")
            waitFor("real restore") { !TtsEngineMetadataStore.isHttpArchived(archived.id) &&
                texts(root).contains("暂无失效归档音源") }
            assertEquals(group.id, TtsEngineMetadataStore.httpGroupMembership()[archived.id])
            assertEquals(archived, io { appDb.httpTTSDao.get(archived.id) })
            search("归档独立空查询")
            waitFor("distinct archive query after restore") { texts(root).contains("没有匹配的朗读引擎") }
            click("返回可用项")
            waitFor("explicit return retained active query") {
                tagged("engine-available-list") != null && searchValue() == active.name && texts(root).contains(active.name)
            }
            assertEquals(active.id.toString(), AppConfig.ttsEngine)
            // Previous active query survives; after changing it restored source is reachable in its group.
            assertFalse(texts(root).contains(archived.name))
            search(archived.name)
            waitFor("restored source appears exactly once") { texts(root).count { it == archived.name } == 1 }
            assertFalse(texts(root).contains("恢复使用"))
            assertFalse(texts(root).contains("复测"))
            assertEquals(2, requests.get())
            assertEquals(1, plays.get())
            // Batch selection never exposes archive; exiting batch clears the selection.
            click(activity.getString(R.string.more_menu), true)
            click("批量管理")
            waitFor("batch mode") { texts(root).contains("退出批量") }
            click("全选当前")
            waitFor("one restored source selected") { texts(root).contains("已选 1 个 HTTP 音源") }
            assertNull(clickable(activity.getString(R.string.more_menu), true))
            click("退出批量")
            waitFor("batch exit") { !texts(root).contains("退出批量") }
            click(activity.getString(R.string.more_menu), true)
            click("失效归档 (0)")
            waitFor("empty archive reentry") { tagged("engine-archive-list") != null &&
                texts(root).contains("暂无失效归档音源") }
            search("归档独立工具栏查询")
            waitFor("distinct archive toolbar query") { texts(root).contains("没有匹配的朗读引擎") }
            click(activity.getString(R.string.back), true)
            waitFor("archive toolbar back retained active query") {
                tagged("engine-available-list") != null && searchValue() == archived.name &&
                    texts(root).count { it == archived.name } == 1
            }
            assertEquals(active.id.toString(), AppConfig.ttsEngine)
            assertFalse(texts(root).any { it.startsWith("已选 ") || it == "退出批量" })
            // Toolbar from ordinary list returns to the embedded resource hub, not a second activity.
            click(activity.getString(R.string.back), true)
            waitFor("ordinary back to hub") { tagged("audio-destination:ENGINES") != null }
            assertFalse(activity.isFinishing)
        } finally {
            bitmap.recycle()
            owner.pause().stop().destroy()
            VoiceSamplePlayer.resetForTest()
            AppConfig.ttsEngine = previousDefault
            io { appDb.httpTTSDao.delete(active, archived) }
            TtsEngineMetadataStore.resetForTest()
        }
    }

    @Test fun materialActualSpeakers() = speakers(UiDesignEngine.MATERIAL_EXPRESSIVE, false)
    @Test fun miuixActualSpeakers() = speakers(UiDesignEngine.MIUIX, true)
    @Test fun materialActualSpeakersDark() = speakers(UiDesignEngine.MATERIAL_EXPRESSIVE, true)
    @Test fun miuixActualSpeakersLight() = speakers(UiDesignEngine.MIUIX, false)
    private fun speakers(engine: UiDesignEngine, dark: Boolean) {
        theme(engine, dark)
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = owner.get()
        val host = ComposeView(activity)
        val root = FrameLayout(activity).apply { addView(host, ViewGroup.LayoutParams(-1,-1)) }
        activity.setContentView(root)
        val catalog = listOf("MiMo 默认", "冰糖 · 女声", "茉莉 · 女声", "苏打 · 男声").mapIndexed { i,n ->
            TtsVoicePackSpeaker("fixture:$i", "fixture_visual", "voice$i", n, groupName = "内置音色")
        }
        // Fixture-only provider intentionally cannot synthesize. The actual production page
        // can now show its real enabled preview controls without any network/audio action.
        val provider = object : TtsEngineProvider {
            override val descriptor = TtsEngineDescriptor(engineCode = "fixture_visual", displayName = "本地UI测试", mode = TtsEngineMode.ONLINE)
            override fun synthesize(request: TtsSynthesisRequest, cancellation: TtsCancellationSignal): TtsAudioData =
                error("No real synthesis in a visual fixture")
        }
        fun field(name: String) = TtsPluginManager.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(TtsPluginManager)
        @Suppress("UNCHECKED_CAST") val providers = field("providerMap") as MutableMap<String, TtsEngineProvider>
        @Suppress("UNCHECKED_CAST") val owners = field("providerOwnerPackageMap") as MutableMap<String, String>
        val oldProvider = providers.put("fixture_visual", provider)
        val oldOwner = owners.put("fixture_visual", "test.visual.plugin")
        try {
            host.setContent { LegadoComposeTheme {
                TtsVoicePackSpeakersDialog(TtsVoicePackEngine("fixture_visual", name = "小米 MiMo 语音"),
                    catalog, onDismiss = {}, fullPage = true)
            } }
            await(root, "full real speaker page") { texts(root).contains("发言人管理") && texts(root).contains(catalog.first().name) }
            screenshot(root, "actual-speaker-page-$engine")
            assertTrue(texts(root).contains("小米 MiMo 语音"))
        } finally {
            host.disposeComposition()
            if (oldProvider == null) providers.remove("fixture_visual") else providers["fixture_visual"] = oldProvider
            if (oldOwner == null) owners.remove("fixture_visual") else owners["fixture_visual"] = oldOwner
            owner.pause().stop().destroy()
        }
    }

    @Test fun materialActualShelfList() = shelf(UiDesignEngine.MATERIAL_EXPRESSIVE, false, 0)
    @Test fun miuixActualShelfGrid() = shelf(UiDesignEngine.MIUIX, true, 3)
    private fun shelf(engine: UiDesignEngine, dark: Boolean, layout: Int) {
        theme(engine, dark)
        AppConfig.bookshelfLayout = layout
        AppConfig.bookshelfListIntroLines = 2
        AppConfig.showBookname = 0
        // Room I/O runs on a separate thread, only inside the fresh test app sandbox.
        val task = java.util.concurrent.FutureTask {
            appDb.bookGroupDao.insert(BookGroup(BookGroup.IdAll, "全部"))
            val rows = (1..6).map { i ->
                Book(bookUrl = "file:///fixture-book-$i.txt", name = "视觉测试书籍 $i", author = "作者 $i",
                    intro = "这是一个用于验证书架真实布局的示例。这里保留书籍简介的自定义显示行数。",
                    latestChapterTitle = "第432章 后续！", durChapterTitle = "第254章 乾坤境",
                    totalChapterNum = 432, durChapterIndex = 253)
            }.toTypedArray()
            appDb.bookDao.insertRaw(*rows)
        }
        Thread(task).start(); task.get(20, java.util.concurrent.TimeUnit.SECONDS)
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).create()
        val activity = owner.get()
        activity.setTheme(if (dark) R.style.AppTheme_Dark else R.style.AppTheme_Light)
        owner.start().resume().visible()
        try {
            val root = FrameLayout(activity).apply { id = View.generateViewId() }
            activity.setContentView(root)
            activity.supportFragmentManager.beginTransaction().add(root.id, BookshelfFragment1()).commitNow()
            await(root,"actual shelf records") { texts(root).any { it.startsWith("视觉测试书籍") } }
            screenshot(root, "actual-shelf-layout$layout-$engine")
        } finally { owner.pause().stop().destroy() }
    }
    @Test fun shelfDefaultMarginOnlyAndPersistedLayout() {
        val prefs = app.defaultSharedPreferences
        prefs.edit().remove(PreferKey.bookshelfMargin).commit()
        assertEquals(AppConfig.defaultBookshelfMarginPx(app.resources.displayMetrics.density), AppConfig.bookshelfMargin)
        assertEquals(5, AppConfig.defaultBookshelfMarginPx(1f))
        assertEquals(12, AppConfig.defaultBookshelfMarginPx(2.4f))
        assertEquals(5f, AppConfig.defaultBookshelfMarginPx(2.4f) / 2.4f, .001f)
        AppConfig.bookshelfMargin = 12
        assertEquals(12, AppConfig.bookshelfMargin)
        AppConfig.bookshelfMargin = 0
        assertEquals(0, AppConfig.bookshelfMargin)
        listOf(0, 1, 3, 4).forEach { layout ->
            AppConfig.bookshelfLayout = layout
            assertEquals(layout, AppConfig.bookshelfLayout)
        }
    }
    @Test fun materialFullShelfHost() = fullMainShell(UiDesignEngine.MATERIAL_EXPRESSIVE,false,"bookshelf",0)
    @Test fun miuixFullShelfHost() = fullMainShell(UiDesignEngine.MIUIX,true,"bookshelf",3)
    @Test fun materialFullShelfFourColumns() = fullMainShell(UiDesignEngine.MATERIAL_EXPRESSIVE,false,"bookshelf",4)
    @Test fun materialFullMyHost() = fullMainShell(UiDesignEngine.MATERIAL_EXPRESSIVE,false,"my",0)
    @Test fun miuixFullMyHost() = fullMainShell(UiDesignEngine.MIUIX,true,"my",0)
    @Test fun materialFullShelfGrid() = fullMainShell(UiDesignEngine.MATERIAL_EXPRESSIVE,false,"bookshelf",3)
    @Test fun miuixFullShelfList() = fullMainShell(UiDesignEngine.MIUIX,true,"bookshelf",0)
    @Test fun materialFullShelfListDark() = fullMainShell(UiDesignEngine.MATERIAL_EXPRESSIVE,true,"bookshelf",0)
    @Test fun materialFullShelfGridDark() = fullMainShell(UiDesignEngine.MATERIAL_EXPRESSIVE,true,"bookshelf",3)
    @Test fun miuixFullShelfListLight() = fullMainShell(UiDesignEngine.MIUIX,false,"bookshelf",0)
    @Test fun miuixFullShelfGridLight() = fullMainShell(UiDesignEngine.MIUIX,false,"bookshelf",3)
    private fun fullMainShell(engine: UiDesignEngine, dark: Boolean, home: String, layout: Int) {
        // Run the expensive real main-shell test only in an explicit separate process,
        // bounded by the external native runner (not with a shared-JVM fixture suite).
        assumeTrue("Requires an isolated Main shell native runner", System.getProperty("native.qa.mainShell.enabled") == "true")
        theme(engine, dark)
        app.defaultSharedPreferences.edit().putString(PreferKey.defaultHomePage, home).commit()
        AppConfig.bookGroupStyle = 0
        AppConfig.bookshelfLayout = layout
        AppConfig.bookshelfListIntroLines = 2
        AppConfig.showBookname = 0
        // Create only local fixture records under the fresh Robolectric Application sandbox.
        val task = java.util.concurrent.FutureTask {
            appDb.bookGroupDao.insert(BookGroup(BookGroup.IdAll, "全部"))
            appDb.bookDao.insertRaw(*(1..6).map { i -> Book(bookUrl = "file:///fixture-main-$i.txt",
                name = "视觉测试书籍 $i", author = "作者 $i", intro = "仅视觉测试，保留自定义简介行数。",
                latestChapterTitle = "第432章 后续！", durChapterTitle = "第254章 乾坤镜", totalChapterNum = 432,
                durChapterIndex = 253) }.toTypedArray())
        }
        Thread(task).start(); task.get(20, java.util.concurrent.TimeUnit.SECONDS)
        // Deliberately skip postCreate: startup update/backup/network workflows are not part
        // of this page-visual fixture. Actual onCreate, activities/fragments and layout still run.
        val owner = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible()
        try {
            val root = owner.get().findViewById<ViewGroup>(android.R.id.content)
            await(root, "actual Main page: $home") {
                if (home == "my") nodes(root).any { it.config.getOrNull(SemanticsProperties.TestTag) == "my-row:bookSourceManage" }
                else texts(root).any { it.startsWith("视觉测试书籍") }
            }
            screenshot(root,"actual-main-$home-$engine-$layout")
        } finally { owner.pause().stop().destroy() }
    }

}
