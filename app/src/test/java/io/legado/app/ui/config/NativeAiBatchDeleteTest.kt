package io.legado.app.ui.config

import android.app.Application
import android.content.Intent
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import org.robolectric.shadows.ShadowSystemClock
import io.legado.app.constant.PreferKey
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.fragment.app.DialogFragment
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiDesignSettings
import io.legado.app.ui.main.ai.AiModelConfig
import io.legado.app.ui.main.ai.AiProviderConfig
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonArray
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import java.io.File
import splitties.init.injectAsAppCtx

/** Common fail-closed semantics adapter for the three actual Robolectric UI fixtures.
 * Only measured, settled route descendants or the explicitly selected real window.
 * Never log editable values or arbitrary SemanticsConfiguration. */
internal object NativeAiRealSemantics {
    private val routes = setOf("ai-provider-list-active", "ai-provider-editor-active")
    private fun roots(view: View): List<ViewRootForTest> =
        if (view is ViewRootForTest) listOf(view)
        else if (view is ViewGroup) (0 until view.childCount).flatMap { roots(view.getChildAt(it)) }
        else emptyList()
    fun window(view: View, merged: Boolean = false): List<SemanticsNode> =
        if (!view.isAttachedToWindow) emptyList() else roots(view).flatMap { owner ->
            val size = owner as? View ?: view
            owner.semanticsOwner.getAllSemanticsNodes(merged).filter { node ->
                val r = node.boundsInRoot
                r.width > 0f && r.height > 0f && r.right > 0f && r.bottom > 0f &&
                    r.left < size.width && r.top < size.height
            }
        }
    fun hostReady(a: AppCompatActivity): Boolean =
        a.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && !a.isFinishing &&
            !a.isDestroyed && !a.isChangingConfigurations && !a.supportFragmentManager.isStateSaved &&
            a.resources.configuration.locales[0].language ==
                a.defaultSharedPreferences.getString(PreferKey.language, null)
    fun active(a: AppCompatActivity): String? = window(a.window.decorView)
        .mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }
        .filter { it in routes }.singleOrNull()
    fun ready(a: AppCompatActivity): Boolean = hostReady(a) &&
        (a !is AiProviderManageActivity || active(a) != null)
    fun root(a: AppCompatActivity, merged: Boolean = false): List<SemanticsNode> {
        if (!ready(a)) return emptyList()
        val n = window(a.window.decorView, merged)
        if (a !is AiProviderManageActivity) return n
        val tag = active(a) ?: return emptyList()
        return n.filter { node -> generateSequence(node) { it.parent }.any {
            it.config.getOrNull(SemanticsProperties.TestTag) == tag
        } }
    }
    fun tag(n: List<SemanticsNode>, tag: String): SemanticsNode? =
        n.singleOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
    data class ListDragTargets(
        val owner: View,
        val from: androidx.compose.ui.geometry.Rect,
        val to: androidx.compose.ui.geometry.Rect
    )
    /** Both measured drag anchors must belong to the same actual, settled list
     * Compose owner. Use its local coordinates for real MotionEvent delivery,
     * never choose the first arbitrary Compose root or another window. */
    fun listDragTargets(a: AppCompatActivity, fromTag: String, toTag: String): ListDragTargets? {
        if (!ready(a) || active(a) != "ai-provider-list-active" ||
            fromTag == toTag || !fromTag.startsWith("ai-provider-drag-") ||
            !toTag.startsWith("ai-provider-drag-")) return null
        return roots(a.window.decorView).mapNotNull { root ->
            val view = root as? View ?: return@mapNotNull null
            val nodes = window(view)
            val route = tag(nodes, "ai-provider-list-active") ?: return@mapNotNull null
            fun anchor(name: String): SemanticsNode? = tag(nodes, name)?.takeIf { node ->
                generateSequence(node) { it.parent }.any { it.id == route.id }
            }
            val from = anchor(fromTag)?.boundsInRoot ?: return@mapNotNull null
            val to = anchor(toTag)?.boundsInRoot ?: return@mapNotNull null
            ListDragTargets(view, from, to)
        }.singleOrNull()
    }
    private fun inside(outer: androidx.compose.ui.geometry.Rect, n: SemanticsNode): Boolean {
        val b = n.boundsInRoot
        return b.width > 0f && b.height > 0f && b.left >= outer.left - 1f &&
            b.right <= outer.right + 1f && b.top >= outer.top - 1f && b.bottom <= outer.bottom + 1f
    }
    fun action(unmerged: List<SemanticsNode>, merged: List<SemanticsNode>,
        label: String? = null, tagged: String? = null, long: Boolean = false,
        description: String? = null): (() -> Boolean)? {
        val anchor = if (tagged == null) null else (tag(unmerged, tagged) ?: return null)
        val bounds = anchor?.boundsInRoot
        val key = if (long) SemanticsActions.OnLongClick else SemanticsActions.OnClick
        val matching = (unmerged + merged).filter { n ->
            (bounds == null || inside(bounds, n)) &&
                (label == null || n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true) &&
                (description == null ||
                    n.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it == description } == true) &&
                (label != null || description != null || n.config.getOrNull(SemanticsProperties.TestTag) == tagged)
        }
        return matching.mapNotNull { node -> generateSequence(node) { it.parent }.firstOrNull {
            (bounds == null || inside(bounds, it)) && it.config.getOrNull(key)?.action != null
        } }.distinctBy { it.id }.singleOrNull()?.config?.getOrNull(key)?.action
    }
    fun selected(a: AppCompatActivity, tag: String): Boolean =
        tag(root(a), tag)?.config?.let {
            it.getOrNull(SemanticsProperties.Selected) == true && SemanticsActions.OnClick in it
        } == true
    fun diagnostics(a: AppCompatActivity): String {
        val nodes = window(a.window.decorView)
        val known = routes + setOf("ai-provider-config-pane", "ai-provider-model-pane",
            "ai-provider-save-action", "ai-provider-model-tab", "ai-provider-config-tab", "ai-provider-fetch-action")
        return "active=${active(a)} hostReady=${hostReady(a)} lifecycle=${a.lifecycle.currentState} " +
            known.joinToString(",") { id ->
                val b = tag(nodes, id)?.boundsInRoot
                "$id=${b?.width ?: 0f}x${b?.height ?: 0f}"
            } + ";nodes=${nodes.size};clicks=${nodes.count { SemanticsActions.OnClick in it.config }};" +
            "editable=${nodes.count { SemanticsActions.SetText in it.config }}"
    }
    /** Diagnostic-only receipt for the existing actual fixture. No arbitrary
     * log/throwable/semantics/property values escape these fixed allowlists. */
    class OwnerTrace {
        private val tagName = "AiProviderOwner"
        private val lifecycle = "(INITIALIZED|CREATED|STARTED|RESUMED|DESTROYED)"
        private val bool = "(true|false)"
        private val sceneMessage = Regex("scene=(list|editor) gate=" +
            "(open|generation|route|host|fallback-gesture|predictive-gesture|scene|host-lifecycle|scene-lifecycle)" +
            " host=$lifecycle entry=$lifecycle saved=$bool finishing=$bool destroyed=$bool changing=$bool")
        private val actionMessage = Regex("action=(tab|save|saved-provider) gate=" +
            "(owner|state-saved|host-lifecycle|host-inactive|scene|fetch|modal|not-config|selected|unsaved-or-dirty|stale)")
        private fun logs() = org.robolectric.shadows.ShadowLog.getLogsForTag(tagName)
        // Construct BEFORE the test launches the actual Activity.
        private val start = runCatching { logs().size }.getOrDefault(-1)
        private var reportedFailure = false
        private val actions = ArrayDeque<String>()
        private fun receipt(from: Int): String {
            val records = logs()
            if (from < 0) return "cursor-unavailable"
            if (records.size < from) return "cursor-reset size=${records.size} from=$from"
            val slice = records.drop(from)
            val safe = slice.mapNotNull { it.msg?.takeIf { m -> sceneMessage.matches(m) || actionMessage.matches(m) } }
            return "cursor=$from..${records.size} total=${slice.size} accepted=${safe.size} " +
                "rejected=${slice.size-safe.size} omitted=${(safe.size-12).coerceAtLeast(0)} " +
                "records=${safe.takeLast(12).joinToString(" | ").ifBlank { "none" }}"
        }
        private fun tagState(a: AppCompatActivity, id: String): String {
            val raw = roots(a.window.decorView).flatMap { it.semanticsOwner.getAllSemanticsNodes(false) }
                .filter { it.config.getOrNull(SemanticsProperties.TestTag) == id }
            val visible = window(a.window.decorView).filter { it.config.getOrNull(SemanticsProperties.TestTag) == id }
            val n = visible.singleOrNull()
            val c = n?.config
            return "$id(raw=${raw.size},visible=${visible.size},selected=${c?.getOrNull(SemanticsProperties.Selected) ?: "missing"}," +
                "click=${c?.let { SemanticsActions.OnClick in it } ?: false}," +
                "disabled=${c?.let { SemanticsProperties.Disabled in it } ?: false}," +
                "tab=${c?.getOrNull(SemanticsProperties.Role) == androidx.compose.ui.semantics.Role.Tab})"
        }
        private fun sessionState(a: AppCompatActivity): String {
            if (a !is AiProviderEditActivity) return "session=not-standalone"
            val n = window(a.window.decorView)
            if (tag(n, "ai-provider-config-pane") == null && tag(n, "ai-provider-model-pane") == null)
                return "session=no-measured-pane"
            // The real direct Activity has already created this exact default
            // ViewModel before rendering the pane. Read booleans only, never
            // attach a lease, reinitialize or print a provider/form value.
            val v = androidx.lifecycle.ViewModelProvider(a)[AiProviderEditorSession::class.java]
            val loaded = v.loadedProvider
            // AppConfig.aiProviderList may migrate/synchronize state even on
            // get(). Read the already-persisted raw synthetic preference only;
            // no normalization, migration, writes, or decoded data in output.
            val persistedRawMatches = if (loaded == null) "unknown" else runCatching {
                val raw = a.defaultSharedPreferences.getString(PreferKey.aiProviderList, null)
                    ?: return@runCatching "unknown"
                val decoded = GSON.fromJsonArray<AiProviderConfig>(raw).getOrNull()
                    ?: return@runCatching "unknown"
                (decoded.singleOrNull { it.id == loaded.id } == loaded).toString()
            }.getOrDefault("unknown")
            val tab = when (v.currentTab) { "config" -> "config"; "model" -> "model"; else -> "other" }
            return "session(tab=$tab,initialized=${v.initialized},loaded=${loaded != null}," +
                "idMatches=${loaded != null && v.providerId == loaded.id}," +
                "draftMatches=${loaded?.let(v::draftMatches) ?: false}," +
                "persistedRawMatches=$persistedRawMatches)"
        }
        private fun snapshot(a: AppCompatActivity): String = runCatching {
            val tags = listOf("ai-provider-list-active", "ai-provider-editor-active",
                "ai-provider-config-tab", "ai-provider-model-tab", "ai-provider-save-action",
                "ai-provider-config-pane", "ai-provider-model-pane", "ai-provider-fetch-action")
            val frame = runCatching {
                "framePaused=${org.robolectric.shadows.ShadowChoreographer.isPaused()} " +
                    "frameDelayMs=${org.robolectric.shadows.ShadowChoreographer.getFrameDelay().toMillis()} " +
                    "nextVsync=${org.robolectric.shadows.ShadowChoreographer.getNextVsyncTime()}"
            }.getOrDefault("frame-clock-unavailable")
            "uptime=${SystemClock.uptimeMillis()} host=${a.lifecycle.currentState} " +
                "saved=${a.supportFragmentManager.isStateSaved} finishing=${a.isFinishing} " +
                "destroyed=${a.isDestroyed} changing=${a.isChangingConfigurations} " +
                "$frame " + tags.joinToString(" ") { tagState(a, it) } + " " + sessionState(a)
        }.getOrElse { "snapshot-unavailable" }
        fun invoke(a: AppCompatActivity, category: String, action: () -> Boolean): Boolean {
            if (category !in setOf("model-tab", "save", "provider-row", "provider-long-click"))
                return action()
            val cursor = runCatching { logs().size }.getOrDefault(-1)
            val before = snapshot(a)
            // No behavioral change: the exact captured real callback runs once.
            val accepted = action()
            runCatching {
                val after = snapshot(a)
                val entry = "$category callback=$accepted before=[$before] immediate=[$after] ${receipt(cursor)}"
                if (actions.size == 4) actions.removeFirst()
                actions.addLast(entry)
            }
            return accepted
        }
        fun report(a: AppCompatActivity, stage: String) {
            // Only fixed stage names; failure keeps the original assertion.
            if (stage !in setOf("failure", "close", "model-settled")) return
            if (stage == "close" && reportedFailure) return
            if (stage == "failure") reportedFailure = true
            runCatching {
                println("AI_OWNER_RECEIPT $stage ${snapshot(a)} ${receipt(start)}")
                actions.forEach { println("AI_OWNER_ACTION $it") }
                System.out.flush()
            }
        }
    }

    /** Preserve the bounded frame pump: advance the real paused clock even if
     * a modal has recurring immediate tasks. Never force an owner or skip a guard. */
    fun tick(modal: Boolean) {
        val looper = shadowOf(Looper.getMainLooper())
        if (modal) {
            val start = SystemClock.uptimeMillis()
            looper.runOneTask()
            val elapsed = (SystemClock.uptimeMillis() - start).coerceAtLeast(0L)
            if (elapsed < 16L) ShadowSystemClock.advanceBy(Duration.ofMillis(16L - elapsed))
        } else looper.idleFor(Duration.ofMillis(16))
    }
}

/** Actual Activities and accessibility long-click/tap/confirmation actions.
 * Synthetic .invalid endpoints only; never fetch, request or use user data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE,
    qualifiers = "w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeAiBatchDeleteTest {
    private var previousFrameClock: Pair<Boolean, Duration>? = null

    // A controlled native-fixture comparison: the PAUSED main Looper alone
    // does not fix Choreographer's vsync cadence. Preserve all real UI actions
    // and the existing bounded frame pump; change only the shadow frame clock.
    @Before fun configureFixtureFrameClock() {
        previousFrameClock = ShadowChoreographer.isPaused() to ShadowChoreographer.getFrameDelay()
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    @After fun restoreFixtureFrameClock() {
        val (paused, delay) = previousFrameClock ?: return
        try {
            ShadowChoreographer.setFrameDelay(delay)
        } finally {
            ShadowChoreographer.setPaused(paused)
            previousFrameClock = null
        }
    }

    private val app get() = RuntimeEnvironment.getApplication()

    private fun setup(engine: UiDesignEngine) {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val info = checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if (info.signatures.isNullOrEmpty()) info.signatures = arrayOf(Signature(byteArrayOf(10, 11, 12)))
        app.defaultSharedPreferences.edit().clear().putString(PreferKey.language, "en").commit()
        AppConfig.isEInkMode = false
        AppConfig.themeMode = if (engine == UiDesignEngine.MIUIX) "2" else "1"
        UiDesignPreferences.write(app, UiDesignSettings(engine = engine, colorMode = UiDesignColorMode.SEED,
            seedArgb = 0xff983b42.toInt(), uiFontScale = 10))
    }

    private class Host(private val owner: ActivityController<out AppCompatActivity>,
        private val ownerTrace: NativeAiRealSemantics.OwnerTrace) : AutoCloseable {
        private val activity get() = owner.get()
        private val root get() = activity.window.decorView
        private val frame = Bitmap.createBitmap(390, 844, Bitmap.Config.ARGB_8888)
        private var transition = false
        private fun nodes(view: View, merged: Boolean = true) = if (view === root)
            NativeAiRealSemantics.root(activity, merged) else NativeAiRealSemantics.window(view, merged)
        fun ready() = NativeAiRealSemantics.ready(activity)
        fun rootText(id: Int, vararg format: Any) = activity.getString(id, *format)
        fun modalText(id: Int, vararg format: Any) = dialogs().lastOrNull()?.dialog?.context?.getString(id, *format)
        private fun dialogs() = activity.supportFragmentManager.fragments.filterIsInstance<DialogFragment>()
            .filter { it.dialog?.isShowing == true }
        private fun dialogView() = dialogs().lastOrNull()?.dialog?.window?.decorView
        fun modalShowing() = dialogs().isNotEmpty()
        fun dialogText(needle: String): Boolean = dialogView()?.let { view ->
            nodes(view, false).flatMap { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty()
            }.joinToString("\n").contains(needle)
        } == true

        private fun pump() {
            Snapshot.sendApplyNotifications()
            NativeAiRealSemantics.tick(transition || modalShowing())
            activity.supportFragmentManager.executePendingTransactions()
            root.measure(View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(844, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 390, 844)
            frame.eraseColor(android.graphics.Color.TRANSPARENT)
            root.draw(Canvas(frame))
            dialogs().forEach { dialog ->
                dialog.dialog?.window?.decorView?.takeIf(View::isAttachedToWindow)?.let { view ->
                    view.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(760, View.MeasureSpec.AT_MOST))
                    view.layout(0, 0, view.measuredWidth, view.measuredHeight)
                    view.draw(Canvas(frame))
                }
            }
            Snapshot.sendApplyNotifications()
        }

        fun await(label: String, condition: () -> Boolean) {
            repeat(240) {
                pump()
                if (condition()) {
                    if (label == "actual selected model tab and row") ownerTrace.report(activity, "model-settled")
                    transition = false
                    return
                }
                Thread.sleep(8)
            }
            ownerTrace.report(activity, "failure")
            fail("Missing actual $label: ${NativeAiRealSemantics.diagnostics(activity)}; modal=${modalShowing()}")
        }

        private fun tag(tag: String): SemanticsNode? = nodes(root, false).firstOrNull {
            it.config.getOrNull(SemanticsProperties.TestTag) == tag
        }

        fun shown(tag: String) = tag(tag) != null

        fun awaitSelected(countLabel: String, selectedTags: List<String>, unselectedTag: String) {
            await("visible selected rows and $countLabel") {
                nodes(root, false).any { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == countLabel } == true
                } && selectedTags.all { name ->
                    tag(name)?.config?.getOrNull(SemanticsProperties.Selected) == true
                } && tag(unselectedTag)?.config?.getOrNull(SemanticsProperties.Selected) == false
            }
        }

        /** Actual native view rendering. For a DialogFragment, reproduce its centered
         * decor and window dim at the same test viewport; not a physical device capture. */
        fun capture(name: String, confirmation: Boolean = false) {
            val output = System.getProperty("native.qa.preview.dir") ?: return
            pump()
            frame.eraseColor(android.graphics.Color.TRANSPARENT)
            val canvas = Canvas(frame)
            root.draw(canvas)
            if (confirmation) {
                val window = checkNotNull(dialogs().single().dialog?.window)
                val decor = window.decorView
                assertTrue(decor.width in 1..390 && decor.height in 1..844)
                val attributes = window.attributes
                if ((attributes.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0) {
                    canvas.drawColor(android.graphics.Color.argb(
                        (attributes.dimAmount.coerceIn(0f, 1f) * 255f).toInt(), 0, 0, 0))
                }
                canvas.save()
                canvas.translate((390f - decor.width) / 2f, (844f - decor.height) / 2f)
                decor.draw(canvas)
                canvas.restore()
            } else assertFalse(modalShowing())
            val dir = File(output).apply { mkdirs() }
            File(dir, "$name.png").outputStream().use {
                assertTrue(frame.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        }
        private fun action(tag: String, long: Boolean): (() -> Boolean)? {
            val label = when {
                tag.startsWith("ai-provider-row-") -> AppConfig.aiProviderList.singleOrNull {
                    it.id == tag.removePrefix("ai-provider-row-")
                }?.name ?: return null
                tag.startsWith("ai-model-row-") -> AppConfig.aiModelConfigList.singleOrNull {
                    it.id == tag.removePrefix("ai-model-row-")
                }?.modelId ?: return null
                else -> null
            }
            return NativeAiRealSemantics.action(nodes(root, false), nodes(root, true),
                label = label, tagged = tag, long = long)
        }

        fun click(tag: String, opensModal: Boolean = false) {
            await("action $tag") { action(tag, false) != null }
            transition = opensModal
            val category = when {
                tag == "ai-provider-model-tab" -> "model-tab"
                tag.startsWith("ai-provider-row-") -> "provider-row"
                else -> "other"
            }
            assertTrue(ownerTrace.invoke(activity, category, checkNotNull(action(tag, false))))
        }
        fun longClick(tag: String) {
            await("real long-click $tag") { action(tag, true) != null }
            val category = if (tag.startsWith("ai-provider-row-")) "provider-long-click" else "other"
            assertTrue(ownerTrace.invoke(activity, category, checkNotNull(action(tag, true))))
            await("selection toolbar") { shown("ai-batch-delete") }
        }
        fun clickText(text: String, modal: Boolean = false) {
            fun action(): (() -> Boolean)? {
                val view = if (modal) dialogView() ?: return null else root
                return NativeAiRealSemantics.action(nodes(view, false), nodes(view, true), label = text)
            }
            await("actual text action") { action() != null }
            transition = modal
            assertTrue(checkNotNull(action())())
        }
        fun confirm(res: Int) {
            await("actual confirmation dialog") { modalText(res) != null }
            clickText(checkNotNull(modalText(res)), modal = true)
            await("confirmation dismissed") { !modalShowing() }
        }
        fun modelReady() = ready() && NativeAiRealSemantics.selected(activity, "ai-provider-model-tab") &&
            shown("ai-provider-model-pane") && !shown("ai-provider-config-pane") && shown("ai-provider-fetch-action")
        fun recreate() {
            transition = true
            owner.recreate()
            await("restored callback-free dialog dismissed") { !modalShowing() }
        }
        override fun close() {
            ownerTrace.report(activity, "close")
            owner.pause().stop().destroy()
            frame.recycle()
        }
    }

    @Test fun materialProviderBatchSelectionAndExactDelete() = providerBatch(UiDesignEngine.MATERIAL_EXPRESSIVE)
    @Test fun miuixProviderBatchSelectionAndExactDelete() = providerBatch(UiDesignEngine.MIUIX)

    private fun providerBatch(engine: UiDesignEngine) {
        setup(engine)
        val a = AiProviderConfig("a", "FixtureA", "https://a.invalid/v1")
        val b = AiProviderConfig("b", "FixtureB", "https://b.invalid/v1")
        val c = AiProviderConfig("c", "FixtureC", "https://c.invalid/v1")
        AppConfig.aiProviderList = listOf(a, b, c)
        AppConfig.aiModelConfigList = listOf(AiModelConfig("a1", "a", "same"),
            AiModelConfig("b1", "b", "same"), AiModelConfig("c1", "c", "other"))
        assertTrue(AppConfig.setDefaultAiProvider("a", "a1"))
        val ownerTrace = NativeAiRealSemantics.OwnerTrace()
        Host(Robolectric.buildActivity(AiProviderManageActivity::class.java).setup(), ownerTrace).use { host ->
            host.await("settled provider list before selection") { host.shown("ai-provider-list-active") }
            fun selectBC() {
                host.longClick("ai-provider-row-b")
                host.click("ai-provider-row-c")
                assertFalse(host.shown("ai-provider-drag-b"))
            }
            selectBC()
            host.awaitSelected(host.rootText(R.string.ai_batch_selected_count, 2),
                listOf("ai-provider-row-b", "ai-provider-row-c"), "ai-provider-row-a")
            host.capture("ai-batch-provider-selection-${engine.name}")
            host.click("ai-batch-delete", opensModal = true)
            host.await("explicit provider confirmation") {
                host.modalText(R.string.ai_batch_provider_title, 2)?.let(host::dialogText) == true &&
                    host.modalText(R.string.ai_batch_provider_message, "FixtureB · FixtureC", 2)?.let(host::dialogText) == true
            }
            host.capture("ai-batch-provider-confirmation-${engine.name}", confirmation = true)
            host.confirm(R.string.cancel)
            assertEquals(listOf("a", "b", "c"), AppConfig.aiProviderList.map { it.id })
            host.click("ai-batch-delete", opensModal = true)
            host.await("same selected scope") { host.modalShowing() }
            AppConfig.aiProviderList = listOf(a, b.copy(name = "FixtureB revised"), c)
            host.confirm(R.string.delete)
            host.await("stale selection released") { host.ready() && !host.shown("ai-batch-delete") }
            assertEquals(listOf("a", "b", "c"), AppConfig.aiProviderList.map { it.id })
            assertEquals(3, AppConfig.aiModelConfigList.size)
            host.longClick("ai-provider-row-a")
            host.click("ai-batch-delete")
            assertFalse(host.modalShowing())
            assertEquals("a1", AppConfig.aiCurrentModelId)
            host.click("ai-batch-cancel")
            host.await("selection cleared") { host.ready() && !host.shown("ai-batch-delete") }
            selectBC()
            host.click("ai-batch-delete", opensModal = true)
            host.await("old dialog") { host.modalShowing() }
            host.recreate()
            host.await("selection not restored") { host.ready() && !host.shown("ai-batch-delete") && host.shown("ai-provider-row-b") }
            assertEquals(3, AppConfig.aiProviderList.size)
            selectBC()
            host.click("ai-batch-delete", opensModal = true)
            host.await("new exact confirmation") { host.modalShowing() }
            host.confirm(R.string.delete)
            host.await("selected providers gone") { host.ready() && !host.shown("ai-provider-row-b") && !host.shown("ai-provider-row-c") }
            assertEquals(listOf(a), AppConfig.aiProviderList)
            assertEquals(listOf(AiModelConfig("a1", "a", "same")), AppConfig.aiModelConfigList)
            assertEquals("a1", AppConfig.aiCurrentModelId)
        }
    }

    @Test fun materialModelBatchSelectionAndScopedDelete() = modelBatch(UiDesignEngine.MATERIAL_EXPRESSIVE)
    @Test fun miuixModelBatchSelectionAndScopedDelete() = modelBatch(UiDesignEngine.MIUIX)

    private fun modelBatch(engine: UiDesignEngine) {
        setup(engine)
        val a = AiProviderConfig("a", "FixtureA", "https://a.invalid/v1")
        val outside = AiProviderConfig("z", "Other provider", "https://z.invalid/v1")
        val m1 = AiModelConfig("m1", "a", "active")
        val m2 = AiModelConfig("m2", "a", "same")
        val m3 = AiModelConfig("m3", "a", "spare")
        val z = AiModelConfig("z1", "z", "same")
        AppConfig.aiProviderList = listOf(a, outside)
        AppConfig.aiModelConfigList = listOf(m1, m2, m3, z)
        assertTrue(AppConfig.setDefaultAiProvider("a", "m1"))
        val intent = Intent(app, AiProviderEditActivity::class.java).putExtra(AiProviderEditActivity.EXTRA_PROVIDER_ID, "a")
        val ownerTrace = NativeAiRealSemantics.OwnerTrace()
        Host(Robolectric.buildActivity(AiProviderEditActivity::class.java, intent).setup(), ownerTrace).use { host ->
            fun enterModels() {
                host.click("ai-provider-model-tab")
                host.await("actual selected model tab and row") { host.modelReady() && host.shown("ai-model-row-m2") }
            }
            fun select23() {
                host.longClick("ai-model-row-m2")
                host.click("ai-model-row-m3")
            }
            enterModels()
            select23()
            host.awaitSelected(host.rootText(R.string.ai_batch_selected_count, 2),
                listOf("ai-model-row-m2", "ai-model-row-m3"), "ai-model-row-m1")
            host.capture("ai-batch-model-selection-${engine.name}")
            host.click("ai-batch-delete", opensModal = true)
            host.await("explicit model confirmation") {
                host.modalText(R.string.ai_batch_model_title, 2)?.let(host::dialogText) == true &&
                    host.modalText(R.string.ai_batch_model_message, "FixtureA", "same · spare")?.let(host::dialogText) == true
            }
            host.capture("ai-batch-model-confirmation-${engine.name}", confirmation = true)
            host.confirm(R.string.cancel)
            assertEquals(4, AppConfig.aiModelConfigList.size)
            host.click("ai-batch-delete", opensModal = true)
            host.await("model scope") { host.modalShowing() }
            AppConfig.aiModelConfigList = listOf(m1, m2.copy(modelId = "revised"), m3, z)
            host.confirm(R.string.delete)
            host.await("stale model selection released") { host.ready() && !host.shown("ai-batch-delete") }
            assertEquals(4, AppConfig.aiModelConfigList.size)
            // The selection was valid when the dialog opened. Assign a selected
            // model to the default route while it is open, then prove no deletion.
            select23()
            host.click("ai-batch-delete", opensModal = true)
            host.await("valid model confirmation before default change") { host.modalShowing() }
            assertTrue(AppConfig.setDefaultAiProvider("a", "m2"))
            val beforeReferenceChangeConfirmation = app.defaultSharedPreferences.all.toMap()
            host.confirm(R.string.delete)
            host.await("newly referenced batch released") { host.ready() && !host.shown("ai-batch-delete") }
            assertEquals(beforeReferenceChangeConfirmation, app.defaultSharedPreferences.all)
            assertEquals(4, AppConfig.aiModelConfigList.size)
            assertEquals("m2", AppConfig.aiCurrentModelId)
            assertTrue(AppConfig.setDefaultAiProvider("a", "m1"))
            host.longClick("ai-model-row-m1")
            host.click("ai-batch-delete")
            assertFalse(host.modalShowing())
            assertEquals("m1", AppConfig.aiCurrentModelId)
            host.click("ai-batch-cancel")
            host.await("selection cleared") { host.ready() && !host.shown("ai-batch-delete") }
            select23()
            host.click("ai-batch-delete", opensModal = true)
            host.await("old model confirmation") { host.modalShowing() }
            host.recreate()
            enterModels()
            assertFalse(host.shown("ai-batch-delete"))
            assertEquals(4, AppConfig.aiModelConfigList.size)
            select23()
            host.click("ai-batch-delete", opensModal = true)
            host.await("new exact model confirmation") { host.modalShowing() }
            host.confirm(R.string.delete)
            host.await("only selected models removed") { host.ready() && !host.shown("ai-model-row-m2") && !host.shown("ai-model-row-m3") }
            assertEquals(listOf(m1, z), AppConfig.aiModelConfigList)
            assertEquals(listOf(a, outside), AppConfig.aiProviderList)
            assertEquals("m1", AppConfig.aiCurrentModelId)
        }
    }
}
