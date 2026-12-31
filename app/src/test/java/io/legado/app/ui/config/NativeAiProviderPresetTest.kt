package io.legado.app.ui.config

import android.app.Application
import android.content.Intent
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.fragment.app.DialogFragment
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.help.ai.AiProviderPresets
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.lib.theme.UiDesignSettings
import io.legado.app.ui.main.ai.AiModelConfig
import io.legado.app.ui.main.ai.AiChatException
import io.legado.app.ui.main.ai.AI_API_MODE_CHAT_COMPLETIONS
import io.legado.app.ui.main.ai.AI_API_MODE_RESPONSES
import io.legado.app.ui.main.ai.AiProviderConfig
import io.legado.app.utils.defaultSharedPreferences
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowToast
import splitties.init.injectAsAppCtx
import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit

/** Actual provider Activities and actual modal/search/field actions. Only the
 * third method sends HTTP to a disposable loopback server; no account or user data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE,
    qualifiers = "zh-rCN-w390dp-h820dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeAiProviderPresetTest {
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
    private val existing = AiProviderConfig("fixture-existing", "Existing fixture", "https://existing.invalid/v1",
        apiKey = "fixture-existing-key")
    private val oldModel = AiModelConfig("fixture-old", existing.id, "old-model")

    private fun setup(engine: UiDesignEngine) {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val info = checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if (info.signatures.isNullOrEmpty()) info.signatures = arrayOf(Signature(byteArrayOf(10, 11, 12)))
        app.defaultSharedPreferences.edit().clear().putString(PreferKey.language, "zh").commit()
        AppConfig.isEInkMode = false
        AppConfig.themeMode = if (engine == UiDesignEngine.MIUIX) "2" else "1"
        UiDesignPreferences.write(app, UiDesignSettings(engine = engine, colorMode = UiDesignColorMode.SEED,
            seedArgb = 0xff983b42.toInt(), uiFontScale = 10))
        AppConfig.aiProviderList = listOf(existing)
        AppConfig.aiModelConfigList = listOf(oldModel)
        assertTrue(AppConfig.setDefaultAiProvider(existing.id, oldModel.id))
        AppConfig.aiAskModelId = oldModel.id
    }

    private class Host(private val owner: ActivityController<out AppCompatActivity>,
        private val ownerTrace: NativeAiRealSemantics.OwnerTrace) : AutoCloseable {
        val activity get() = owner.get()
        private val root get() = activity.window.decorView
        private val frame = Bitmap.createBitmap(390, 820, Bitmap.Config.ARGB_8888)
        // Once any modal-producing action is pending, never drain the Looper
        // across a time slice (pre-attach recurring Compose callbacks).
        private var transition = false
        private var count = 0
        private fun nodes(v: View, merged: Boolean = false) = if (v === root)
            NativeAiRealSemantics.root(activity, merged) else NativeAiRealSemantics.window(v, merged)
        fun rootText(id: Int, vararg format: Any) = activity.getString(id, *format)
        fun modalLabel(id: Int, vararg format: Any) =
            checkNotNull(dialog()).context.getString(id, *format)
        private fun belongsToActivity(context: android.content.Context): Boolean =
            generateSequence(context) { current ->
                (current as? android.content.ContextWrapper)?.baseContext?.takeIf { it !== current }
            }.take(16).any { it === activity }
        private fun dialog() = activity.supportFragmentManager.fragments.filterIsInstance<DialogFragment>()
            .mapNotNull { it.dialog }.lastOrNull { it.isShowing }
            ?: ShadowDialog.getLatestDialog()?.takeIf { it.isShowing &&
                it.window?.decorView?.isAttachedToWindow == true &&
                (it.ownerActivity === activity || belongsToActivity(it.context)) }
        fun modalShowing() = dialog() != null
        private fun modalView() = dialog()?.window?.decorView?.takeIf { it.isAttachedToWindow }
        private fun page(modal: Boolean) = if (modal) modalView() else root
        fun modalText(text: String) = modalView()?.let { view ->
            nodes(view).any { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == text } == true }
        } == true
        fun pageText(text: String) = nodes(root).any {
            it.boundsInRoot.width > 0 && it.boundsInRoot.height > 0 &&
                it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == text } == true
        }
        fun awaitListActive() = await("settled interactive provider list") {
            NativeAiRealSemantics.active(activity) == "ai-provider-list-active" &&
                visibleTag("ai-provider-list-active")
        }
        fun awaitEditor() = await("same-host editor active") {
            NativeAiRealSemantics.active(activity) == "ai-provider-editor-active" &&
                visibleTag("ai-provider-editor-active") && configPaneReady()
        }
        private fun selectedModelTab(): Boolean =
            NativeAiRealSemantics.selected(activity, "ai-provider-model-tab")
        fun awaitModelPane() = await("actual selected model tab and measured fetch control") {
            selectedModelTab() && visibleTag("ai-provider-model-pane") &&
                !visibleTag("ai-provider-config-pane") && visibleTag("ai-provider-fetch-action")
        }
        fun configPaneReady() = NativeAiRealSemantics.selected(activity, "ai-provider-config-tab") &&
            visibleTag("ai-provider-config-pane") && !visibleTag("ai-provider-model-pane") &&
            visibleTag("ai-provider-save-action")
        fun configPaneVisible() = visibleTag("ai-provider-config-pane")
        fun modelPaneVisible() = visibleTag("ai-provider-model-pane")

        private fun pump() {
            Snapshot.sendApplyNotifications()
            NativeAiRealSemantics.tick(transition || modalShowing())
            activity.supportFragmentManager.executePendingTransactions()
            fun render(view: View, width: Int, height: Int, exactHeight: Boolean) {
                if (!view.isAttachedToWindow) return
                val relayout = view.isLayoutRequested || view.width != width || view.height <= 0 ||
                    (exactHeight && view.height != height)
                if (relayout) {
                    view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, if (exactHeight) View.MeasureSpec.EXACTLY else View.MeasureSpec.AT_MOST))
                    view.layout(0, 0, view.measuredWidth, view.measuredHeight)
                }
                if (view.width > 0 && view.height > 0 && (relayout || count % 8 == 0)) {
                    frame.eraseColor(Color.TRANSPARENT); view.draw(Canvas(frame))
                }
            }
            render(root, 390, 820, true)
            modalView()?.let { render(it, 360, 780, false) }
            count++
            Snapshot.sendApplyNotifications()
        }
        fun await(label: String, condition: () -> Boolean) {
            repeat(250) { attempt ->
                if (attempt % 50 == 0) {
                    println("PROVIDER-PRESET-NATIVE $label step $attempt")
                    System.out.flush()
                }
                pump()
                if (condition()) {
                    if (label == "actual selected model tab and measured fetch control")
                        ownerTrace.report(activity, "model-settled")
                    return
                }
                Thread.sleep(8)
            }
            // Bounded diagnostic only: never dump editable credential values,
            // arbitrary semantics configs, response data or configured URLs.
            val geometry = runCatching { NativeAiRealSemantics.diagnostics(activity) +
                ";selectedModelTab=${selectedModelTab()};modal=${modalShowing()}" }
                .getOrElse { "diagnostic-unavailable:${it.javaClass.simpleName}" }
            ownerTrace.report(activity, "failure")
            fail("Actual provider fixture did not reach $label ($geometry)")
        }
        private fun anchor(modal: Boolean, tag: String) = page(modal)?.let { view ->
            nodes(view).firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
        }
        fun hasTag(modal: Boolean, tag: String) = anchor(modal, tag) != null
        private fun visibleTag(tag: String) = anchor(false, tag)?.boundsInRoot?.let {
            it.width > 0f && it.height > 0f
        } == true

        /**
         * AppManagementCard places the tag on its outer Surface while its
         * combined-click action may live in the actual inner Column. Resolve
         * the exact visible label inside that tagged area, not an arbitrary
         * largest clickable descendant (which could be an overflow action).
         * Merged nodes and unmerged nodes describe the same real semantics IDs.
         */
        fun clickTaggedText(tag: String, label: String, opensModal: Boolean = false) {
            fun actual() = NativeAiRealSemantics.action(nodes(root, false), nodes(root, true),
                label = label, tagged = tag)
            await("actual exact tagged label action $tag") { actual() != null }
            if (opensModal) transition = true
            val category = if (tag.startsWith("ai-provider-row-")) "provider-row" else "other"
            assertTrue(ownerTrace.invoke(activity, category, checkNotNull(actual())))
        }
        fun clickTag(modal: Boolean, tag: String, opensModal: Boolean = false) {
            fun actual(): (() -> Boolean)? {
                val view = page(modal) ?: return null
                return NativeAiRealSemantics.action(nodes(view, false), nodes(view, true), tagged = tag)
            }
            await("clickable $tag") { actual() != null }
            if (opensModal || modal) transition = true
            val category = when (tag) {
                "ai-provider-model-tab" -> "model-tab"
                "ai-provider-save-action" -> "save"
                else -> "other"
            }
            assertTrue(ownerTrace.invoke(activity, category, checkNotNull(actual())))
        }
        fun clickText(modal: Boolean, label: String, opensModal: Boolean = false, long: Boolean = false) {
            fun actual(): (() -> Boolean)? {
                val view = page(modal) ?: return null
                return NativeAiRealSemantics.action(nodes(view, false), nodes(view, true), label = label, long = long)
            }
            await("actual text action") { actual() != null }
            if (opensModal || modal) transition = true
            assertTrue(checkNotNull(actual())())
        }
        fun setSearch(query: String) {
            fun search() = modalView()?.let { view -> nodes(view).firstOrNull { SemanticsActions.SetText in it.config } }
            await("actual preset search") { search() != null }
            assertTrue(checkNotNull(search()?.config?.getOrNull(SemanticsActions.SetText)?.action)(AnnotatedString(query)))
        }
        private fun fields() = nodes(root).filter {
            SemanticsActions.SetText in it.config && it.boundsInRoot.width > 0 && it.boundsInRoot.height > 0
        }.distinctBy { it.id }.sortedBy { it.boundsInRoot.top }
        fun field(index: Int): String {
            await("actual editable field $index") { fields().size > index }
            return fields()[index].config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
        }
        fun setField(index: Int, value: String) {
            await("actual editable field $index") { fields().size > index }
            assertTrue(checkNotNull(fields()[index].config.getOrNull(SemanticsActions.SetText)?.action)(AnnotatedString(value)))
            pump()
        }
        fun capture(name: String, includeDialog: Boolean = false) {
            val output = System.getProperty("native.qa.preview.dir") ?: return
            pump()
            frame.eraseColor(Color.TRANSPARENT)
            val canvas = Canvas(frame)
            root.draw(canvas)
            if (includeDialog) {
                val window = checkNotNull(dialog()?.window)
                val decor = checkNotNull(modalView())
                assertTrue(decor.width in 1..390 && decor.height in 1..820)
                val attributes = window.attributes
                if ((attributes.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0) {
                    canvas.drawColor(Color.argb((attributes.dimAmount.coerceIn(0f, 1f) * 255f).toInt(), 0, 0, 0))
                }
                canvas.save()
                canvas.translate((390f - decor.width) / 2f, (820f - decor.height) / 2f)
                decor.draw(canvas)
                canvas.restore()
            } else assertFalse(modalShowing())
            File(File(output).apply { mkdirs() }, "$name.png").outputStream().use {
                assertTrue(frame.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        }
        override fun close() {
            ownerTrace.report(activity, "close")
            dialog()?.takeIf { it.isShowing }?.dismiss()
            owner.pause().stop().destroy()
            frame.recycle()
        }
    }

    @Test fun materialActualPresetSearchCancelAndEditableSave() =
        presetSearchCancelAndEditableSave(UiDesignEngine.MATERIAL_EXPRESSIVE, "gemini")

    @Test fun miuixActualPresetSearchCancelAndEditableSave() =
        presetSearchCancelAndEditableSave(UiDesignEngine.MIUIX, "qwen-beijing")

    private fun presetSearchCancelAndEditableSave(engine: UiDesignEngine, presetId: String) {
        setup(engine)
        val preset = checkNotNull(AiProviderPresets.find(presetId))
        // Identity follows the actual validated inference endpoint, not the
        // textual shape of a user-supplied base. Distinct routes stay distinct.
        fun key(base: String, mode: String = AI_API_MODE_CHAT_COMPLETIONS) =
            providerPresetEndpointKey(base, mode)
        val bare = checkNotNull(key("https://api.openai.com"))
        assertEquals(bare, key("https://api.openai.com/v1/"))
        assertEquals(bare, key("https://api.openai.com/v1/chat/completions"))
        assertNotEquals(bare, key("https://api.openai.com", AI_API_MODE_RESPONSES))
        assertNotEquals(key("https://fixture.invalid/v1?tenant=a"), key("https://fixture.invalid/v1?tenant=b"))
        assertNotEquals(key("http://127.0.0.1:11434/v1"), key("http://127.0.0.1:1234/v1"))
        assertNotEquals(key("https://fixture-a.cn-beijing.maas.aliyuncs.com/compatible-mode/v1"),
            key("https://fixture-a.ap-southeast-1.maas.aliyuncs.com/compatible-mode/v1"))
        assertNull(key("http://api.openai.com/v1"))
        assertNull(key("https://user:secret@fixture.invalid/v1"))
        assertNull(key("https://{WorkspaceId}.cn-beijing.maas.aliyuncs.com/compatible-mode/v1"))
        val ownerTrace = NativeAiRealSemantics.OwnerTrace()
        Host(Robolectric.buildActivity(AiProviderManageActivity::class.java).setup(), ownerTrace).use { manage ->
            // The original provider opens inside the same host; search remains
            // the same real NavEntry when the clean editor returns.
            manage.awaitListActive()
            manage.setField(0, existing.name)
            assertEquals(existing.name, manage.field(0))
            manage.clickTaggedText("ai-provider-row-${existing.id}", existing.name)
            manage.awaitEditor()
            assertNull(shadowOf(manage.activity).nextStartedActivity)
            assertEquals(existing.name, manage.field(0))
            assertEquals(existing.baseUrl, manage.field(1))
            manage.activity.onBackPressedDispatcher.onBackPressed()
            manage.awaitListActive()
            manage.await("existing editor returned to searchable list") {
                manage.hasTag(false, "ai-provider-row-${existing.id}")
            }
            assertEquals(existing.name, manage.field(0))
            assertFalse(manage.activity.isFinishing)
            manage.setField(0, "")
            fun open() {
                manage.clickText(false, manage.rootText(R.string.ai_add_provider), opensModal = true)
                manage.await("real grouped selector") { manage.hasTag(true, "ai-provider-preset-picker") }
            }
            open()
            manage.capture("ai-provider-presets-${engine.name}", includeDialog = true)
            manage.clickText(true, manage.modalLabel(R.string.cancel))
            manage.await("picker cancelled") { !manage.modalShowing() }
            assertNull(shadowOf(manage.activity).nextStartedActivity)
            assertEquals(listOf(existing), AppConfig.aiProviderList)
            assertEquals(listOf(oldModel), AppConfig.aiModelConfigList)

            open()
            manage.setSearch(preset.id)
            manage.await("filtered preset") { manage.hasTag(true, "ai-provider-preset:${preset.id}") }
            manage.clickTag(true, "ai-provider-preset:${preset.id}")
            manage.await("preset selected") { !manage.modalShowing() }
            manage.awaitEditor()
            assertNull("Preset must open in the same Nav3 host", shadowOf(manage.activity).nextStartedActivity)
            assertEquals(listOf(existing), AppConfig.aiProviderList)
            assertEquals(preset.name, manage.field(0))
            assertEquals(preset.baseUrl, manage.field(1))
            assertEquals("", manage.field(2))
            manage.capture("ai-provider-preset-edit-${engine.name}")
            // Switching to the models tab must not silently save this draft.
            manage.clickTag(false, "ai-provider-model-tab")
            assertEquals(listOf(existing), AppConfig.aiProviderList)
            // Explicitly prove the unsaved draft did not navigate into models.
            manage.await("unsaved draft stayed in selected config pane") { manage.configPaneReady() }
            assertTrue(manage.configPaneVisible())
            assertFalse(manage.modelPaneVisible())
            if (AiProviderPresets.isWorkspaceTemplate(preset.baseUrl)) {
                manage.clickTag(false, "ai-provider-save-action")
                assertEquals("Unresolved Workspace ID cannot be persisted", listOf(existing), AppConfig.aiProviderList)
            }
            val finalName = "${preset.name} fixture"
            val finalBase = if (AiProviderPresets.isWorkspaceTemplate(preset.baseUrl))
                preset.baseUrl.replace("{WorkspaceId}", "fixture-workspace")
            else "https://editable.invalid/v1"
            manage.setField(0, finalName)
            manage.setField(1, finalBase)
            manage.setField(2, "synthetic-preset-key")
            assertEquals(listOf(existing), AppConfig.aiProviderList)
            manage.clickTag(false, "ai-provider-save-action")
            manage.await("explicit preset save") { AppConfig.aiProviderList.size == 2 }
            val saved = AppConfig.aiProviderList.single { it.id != existing.id }
            assertEquals(finalName, saved.name)
            assertEquals(finalBase, saved.baseUrl)
            assertEquals(preset.apiMode, saved.apiMode)
            assertEquals("synthetic-preset-key", saved.apiKey)
            assertEquals(listOf(oldModel), AppConfig.aiModelConfigList)
            // A second save in the same editor must update this ID, not add another.
            manage.clickTag(false, "ai-provider-save-action")
            assertEquals(listOf(existing, saved), AppConfig.aiProviderList)
            manage.activity.onBackPressedDispatcher.onBackPressed()
            manage.awaitListActive()
            manage.await("saved editor returned to the same provider list") {
                manage.hasTag(false, "ai-provider-row-${existing.id}")
            }
            assertFalse(manage.activity.isFinishing)
            val savedProviders = AppConfig.aiProviderList
            open()
            manage.clickTag(true, "ai-provider-preset-custom")
            manage.await("custom draft selected") { !manage.modalShowing() }
            manage.awaitEditor()
            assertNull("Custom draft must open in the same Nav3 host", shadowOf(manage.activity).nextStartedActivity)
            assertEquals("", manage.field(0)); assertEquals("", manage.field(1)); assertEquals("", manage.field(2))
            // Exact duplicate connection+credentials must not create a new
            // account; then a distinct unsaved custom draft is cancelled.
            manage.setField(0, "Uncommitted custom fixture")
            // A versionless base resolves to the same /v1 inference route.
            // The actual Save must refuse this aliased duplicate too.
            manage.setField(1, existing.baseUrl.removeSuffix("/v1"))
            manage.setField(2, existing.apiKey)
            manage.clickTag(false, "ai-provider-save-action")
            assertEquals(savedProviders, AppConfig.aiProviderList)
            manage.setField(1, "https://custom.invalid/v1")
            manage.setField(2, "synthetic-custom-key")
            manage.activity.onBackPressedDispatcher.onBackPressed()
            manage.await("discard confirmation") { manage.modalShowing() && manage.modalText(manage.modalLabel(R.string.ai_editor_discard_title)) }
            manage.clickText(true, manage.modalLabel(R.string.cancel))
            manage.await("discard cancelled") { !manage.modalShowing() }
            assertEquals("Uncommitted custom fixture", manage.field(0))
            manage.activity.onBackPressedDispatcher.onBackPressed()
            manage.await("discard confirmation again") { manage.modalShowing() && manage.modalText(manage.modalLabel(R.string.ai_editor_discard_title)) }
            manage.clickText(true, manage.modalLabel(R.string.ai_editor_discard))
            manage.awaitListActive()
            manage.await("custom editor returned to same list") { manage.hasTag(false, "ai-provider-row-${existing.id}") }
            assertFalse(manage.activity.isFinishing)
            assertEquals(savedProviders, AppConfig.aiProviderList)
            assertEquals(listOf(oldModel), AppConfig.aiModelConfigList)
            assertEquals(oldModel.id, AppConfig.aiCurrentModelId)
            assertEquals(oldModel.id, AppConfig.aiAskModelId)
        }
    }

    @Test fun actualPresetLocalFetchAndStaleSelectionDoesNotRetarget() {
        setup(UiDesignEngine.MATERIAL_EXPRESSIVE)
        val local = checkNotNull(AiProviderPresets.find("ollama"))
        MockWebServer().use { server ->
            val baseUrl = server.url("/v1").toString()
            val intent = Intent(app, AiProviderEditActivity::class.java).putExtra(AiProviderEditActivity.EXTRA_PRESET_ID, local.id)
            val ownerTrace = NativeAiRealSemantics.OwnerTrace()
            Host(Robolectric.buildActivity(AiProviderEditActivity::class.java, intent).setup(), ownerTrace).use { edit ->
                edit.await("direct editor actual config and Save viewport") {
                    edit.configPaneReady()
                }
                assertEquals(local.name, edit.field(0))
                assertEquals(local.baseUrl, edit.field(1))
                edit.setField(0, "Loopback fixture")
                edit.setField(1, baseUrl)
                edit.setField(2, "fixture-loopback-key")
                assertEquals(0, server.requestCount)
                assertEquals(listOf(existing), AppConfig.aiProviderList)
                edit.clickTag(false, "ai-provider-save-action")
                edit.await("explicit local save") { AppConfig.aiProviderList.size == 2 }
                val scope = AppConfig.aiProviderList.single { it.id != existing.id }
                assertEquals(0, server.requestCount)
                edit.clickTag(false, "ai-provider-model-tab")
                // Separate real tab selection/viewport admission from clicking
                // the bottom action; never treat a consumed semantics click as
                // proof that a guarded navigation actually occurred.
                edit.awaitModelPane()
                fun fetch() {
                    edit.clickTaggedText("ai-provider-fetch-action",
                        edit.rootText(R.string.ai_fetch_models), opensModal = true)
                }
                fun response(vararg ids: String) = MockResponse().setHeader("Content-Type", "application/json")
                    .setBody(ids.joinToString(prefix = "{\"data\":[", postfix = "]}") { "{\"id\":\"$it\"}" })
                server.enqueue(response("fixture-A", "fixture-B", "fixture-unselected"))
                fetch()
                edit.await("live fetched list") { edit.modalText("fixture-A") && edit.modalText("fixture-B") }
                edit.clickText(true, "fixture-A", long = true)
                edit.clickText(true, "fixture-B")
                edit.clickText(true, edit.modalLabel(R.string.ai_fetch_models_add_selected, 2))
                edit.await("actual selected fetched models saved") {
                    AppConfig.aiModelConfigList.count { it.providerId == scope.id } == 2 && !edit.modalShowing()
                }
                val request = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                assertEquals("/v1/models", request.path)
                assertEquals("Bearer fixture-loopback-key", request.getHeader("Authorization"))
                assertEquals(setOf("fixture-A", "fixture-B"),
                    AppConfig.aiModelConfigList.filter { it.providerId == scope.id }.map { it.modelId }.toSet())
                val afterAppend = AppConfig.aiModelConfigList
                assertEquals(oldModel.id, AppConfig.aiCurrentModelId)
                assertEquals(oldModel.id, AppConfig.aiAskModelId)

                // A failed refresh retains actual models. Loopback custom endpoint
                // does not match an official provider, thus no guessed suggestions.
                server.enqueue(MockResponse().setResponseCode(500).setBody("{\"error\":{\"message\":\"fixture-failure\"}}"))
                fetch()
                edit.await("failed live fetch finished") { server.requestCount == 2 && !edit.modalShowing() }
                assertEquals(afterAppend, AppConfig.aiModelConfigList)
                checkNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                // The backend's fixed status message reaches the actual custom
                // toast. Raw server error payload, URL, debug and auth never do.
                @Suppress("DEPRECATION")
                fun latestToastText(): String? = ShadowToast.getLatestToast()?.view
                    ?.findViewById<TextView>(R.id.tv_text)?.text?.toString()
                edit.await("sanitized HTTP status reason") {
                    latestToastText()?.contains("HTTP 500") == true
                }
                val failure = checkNotNull(latestToastText())
                assertFalse(failure.contains("fixture-failure"))
                assertFalse(failure.contains("fixture-loopback-key"))
                assertFalse(failure.contains(baseUrl))
                assertNull(safeProviderCatalogDetail(IllegalStateException("fixture-untrusted-payload")))
                assertNull(safeProviderCatalogDetail(AiChatException("https://fixture.invalid?key=secret", "raw")))
                assertEquals("模型列表请求失败（HTTP 500）。",
                    safeProviderCatalogDetail(AiChatException("模型列表请求失败（HTTP 500）。", "never display debug")))

                server.enqueue(response("fixture-stale"))
                fetch()
                edit.await("actual third fetched list") { edit.modalText("fixture-stale") }
                // Exact provider snapshot changed while selection was open.
                val revised = scope.copy(name = "Changed elsewhere", apiKey = "fixture-revised")
                assertTrue(AppConfig.saveAiProviderExact(scope, revised))
                edit.clickText(true, "fixture-stale")
                edit.await("stale selection dismissed") { !edit.modalShowing() }
                assertEquals(afterAppend, AppConfig.aiModelConfigList)
                assertEquals(revised, AppConfig.aiProviderList.single { it.id == scope.id })
                assertEquals(oldModel.id, AppConfig.aiCurrentModelId)
                assertEquals(oldModel.id, AppConfig.aiAskModelId)
                assertEquals(3, server.requestCount)
            }
        }
    }
}
