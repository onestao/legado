package io.legado.app.ui.config

import android.app.Application
import android.content.Intent
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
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
import org.junit.Assert.*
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
import java.time.Duration
import java.io.File
import splitties.init.injectAsAppCtx

/** Actual Activities and accessibility long-click/tap/confirmation actions.
 * Synthetic .invalid endpoints only; never fetch, request or use user data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE,
    qualifiers = "w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeAiBatchDeleteTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun setup(engine: UiDesignEngine) {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val info = checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if (info.signatures.isNullOrEmpty()) info.signatures = arrayOf(Signature(byteArrayOf(10, 11, 12)))
        app.defaultSharedPreferences.edit().clear().commit()
        AppConfig.isEInkMode = false
        AppConfig.themeMode = if (engine == UiDesignEngine.MIUIX) "2" else "1"
        UiDesignPreferences.write(app, UiDesignSettings(engine = engine, colorMode = UiDesignColorMode.SEED,
            seedArgb = 0xff983b42.toInt(), uiFontScale = 10))
    }

    private class Host(private val owner: ActivityController<out AppCompatActivity>) : AutoCloseable {
        private val activity get() = owner.get()
        private val root get() = activity.window.decorView
        private val frame = Bitmap.createBitmap(390, 844, Bitmap.Config.ARGB_8888)
        private var transition = false
        private fun roots(v: View): List<ViewRootForTest> =
            if (v is ViewRootForTest) listOf(v)
            else if (v is ViewGroup) (0 until v.childCount).flatMap { roots(v.getChildAt(it)) }
            else emptyList()
        private fun nodes(view: View, merged: Boolean = true) =
            roots(view).flatMap { it.semanticsOwner.getAllSemanticsNodes(merged) }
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
            val looper = shadowOf(Looper.getMainLooper())
            if (transition || modalShowing()) looper.runOneTask() else looper.idleFor(Duration.ofMillis(16))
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
                if (condition()) { transition = false; return }
                Thread.sleep(8)
            }
            fail("Missing actual $label: root=${nodes(root,false).map { it.config }}; " +
                "dialog=${dialogView()?.let { nodes(it).map { n -> n.config } }}")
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
            val anchor = tag(tag) ?: return null
            val outer = anchor.boundsInRoot
            val key = if (long) SemanticsActions.OnLongClick else SemanticsActions.OnClick
            anchor.config.getOrNull(key)?.action?.let { return it }
            // Material card may expose its click on the actual content child.
            // Require its bounds to lie within the exact tagged row, never
            // invoke an unrelated row, overflow or synthetic callback.
            val candidates = nodes(root, false).filter {
                val r = it.boundsInRoot
                it.config.getOrNull(key)?.action != null && r.width > 0f && r.height > 0f &&
                    r.left >= outer.left - 1f && r.right <= outer.right + 1f &&
                    r.top >= outer.top - 1f && r.bottom <= outer.bottom + 1f
            }
            return candidates.maxByOrNull { it.boundsInRoot.width * it.boundsInRoot.height }
                ?.config?.getOrNull(key)?.action
        }

        fun click(tag: String, opensModal: Boolean = false) {
            await("action $tag") { action(tag, false) != null }
            transition = opensModal
            assertTrue(checkNotNull(action(tag, false))())
        }
        fun longClick(tag: String) {
            await("real long-click $tag") { action(tag, true) != null }
            assertTrue(checkNotNull(action(tag, true))())
            await("selection toolbar") { shown("ai-batch-delete") }
        }
        fun clickText(text: String, modal: Boolean = false) {
            fun action(): (() -> Boolean)? {
                val view = if (modal) dialogView() ?: return null else root
                return nodes(view, true).firstOrNull { n ->
                    n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true &&
                        n.config.getOrNull(SemanticsActions.OnClick)?.action != null &&
                        n.boundsInRoot.width > 0f && n.boundsInRoot.height > 0f
                }?.config?.getOrNull(SemanticsActions.OnClick)?.action
            }
            await("actual action $text") { action() != null }
            transition = modal
            assertTrue(checkNotNull(action())())
        }
        fun confirm(text: String) {
            clickText(text, modal = true)
            await("confirmation dismissed") { !modalShowing() }
        }
        fun recreate() {
            transition = true
            owner.recreate()
            await("restored callback-free dialog dismissed") { !modalShowing() }
        }
        override fun close() {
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
        Host(Robolectric.buildActivity(AiProviderManageActivity::class.java).setup()).use { host ->
            fun selectBC() {
                host.longClick("ai-provider-row-b")
                host.click("ai-provider-row-c")
                assertFalse(host.shown("ai-provider-drag-b"))
            }
            selectBC()
            host.awaitSelected(app.getString(R.string.ai_batch_selected_count, 2),
                listOf("ai-provider-row-b", "ai-provider-row-c"), "ai-provider-row-a")
            host.capture("ai-batch-provider-selection-${engine.name}")
            host.click("ai-batch-delete", opensModal = true)
            host.await("explicit provider confirmation") {
                host.dialogText(app.getString(R.string.ai_batch_provider_title, 2)) &&
                    host.dialogText(app.getString(R.string.ai_batch_provider_message, "FixtureB · FixtureC", 2))
            }
            host.capture("ai-batch-provider-confirmation-${engine.name}", confirmation = true)
            host.confirm(app.getString(R.string.cancel))
            assertEquals(listOf("a", "b", "c"), AppConfig.aiProviderList.map { it.id })
            host.click("ai-batch-delete", opensModal = true)
            host.await("same selected scope") { host.modalShowing() }
            AppConfig.aiProviderList = listOf(a, b.copy(name = "FixtureB revised"), c)
            host.confirm(app.getString(R.string.delete))
            host.await("stale selection released") { !host.shown("ai-batch-delete") }
            assertEquals(listOf("a", "b", "c"), AppConfig.aiProviderList.map { it.id })
            assertEquals(3, AppConfig.aiModelConfigList.size)
            host.longClick("ai-provider-row-a")
            host.click("ai-batch-delete")
            assertFalse(host.modalShowing())
            assertEquals("a1", AppConfig.aiCurrentModelId)
            host.click("ai-batch-cancel")
            host.await("selection cleared") { !host.shown("ai-batch-delete") }
            selectBC()
            host.click("ai-batch-delete", opensModal = true)
            host.await("old dialog") { host.modalShowing() }
            host.recreate()
            host.await("selection not restored") { !host.shown("ai-batch-delete") && host.shown("ai-provider-row-b") }
            assertEquals(3, AppConfig.aiProviderList.size)
            selectBC()
            host.click("ai-batch-delete", opensModal = true)
            host.await("new exact confirmation") { host.modalShowing() }
            host.confirm(app.getString(R.string.delete))
            host.await("selected providers gone") { !host.shown("ai-provider-row-b") && !host.shown("ai-provider-row-c") }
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
        Host(Robolectric.buildActivity(AiProviderEditActivity::class.java, intent).setup()).use { host ->
            fun enterModels() {
                host.clickText(app.getString(R.string.ai_model_manage))
                host.await("actual model tab") { host.shown("ai-model-row-m2") }
            }
            fun select23() {
                host.longClick("ai-model-row-m2")
                host.click("ai-model-row-m3")
            }
            enterModels()
            select23()
            host.awaitSelected(app.getString(R.string.ai_batch_selected_count, 2),
                listOf("ai-model-row-m2", "ai-model-row-m3"), "ai-model-row-m1")
            host.capture("ai-batch-model-selection-${engine.name}")
            host.click("ai-batch-delete", opensModal = true)
            host.await("explicit model confirmation") {
                host.dialogText(app.getString(R.string.ai_batch_model_title, 2)) &&
                    host.dialogText(app.getString(R.string.ai_batch_model_message, "FixtureA", "same · spare"))
            }
            host.capture("ai-batch-model-confirmation-${engine.name}", confirmation = true)
            host.confirm(app.getString(R.string.cancel))
            assertEquals(4, AppConfig.aiModelConfigList.size)
            host.click("ai-batch-delete", opensModal = true)
            host.await("model scope") { host.modalShowing() }
            AppConfig.aiModelConfigList = listOf(m1, m2.copy(modelId = "revised"), m3, z)
            host.confirm(app.getString(R.string.delete))
            host.await("stale model selection released") { !host.shown("ai-batch-delete") }
            assertEquals(4, AppConfig.aiModelConfigList.size)
            // The selection was valid when the dialog opened. Assign a selected
            // model to the default route while it is open, then prove no deletion.
            select23()
            host.click("ai-batch-delete", opensModal = true)
            host.await("valid model confirmation before default change") { host.modalShowing() }
            assertTrue(AppConfig.setDefaultAiProvider("a", "m2"))
            val beforeReferenceChangeConfirmation = app.defaultSharedPreferences.all.toMap()
            host.confirm(app.getString(R.string.delete))
            host.await("newly referenced batch released") { !host.shown("ai-batch-delete") }
            assertEquals(beforeReferenceChangeConfirmation, app.defaultSharedPreferences.all)
            assertEquals(4, AppConfig.aiModelConfigList.size)
            assertEquals("m2", AppConfig.aiCurrentModelId)
            assertTrue(AppConfig.setDefaultAiProvider("a", "m1"))
            host.longClick("ai-model-row-m1")
            host.click("ai-batch-delete")
            assertFalse(host.modalShowing())
            assertEquals("m1", AppConfig.aiCurrentModelId)
            host.click("ai-batch-cancel")
            host.await("selection cleared") { !host.shown("ai-batch-delete") }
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
            host.confirm(app.getString(R.string.delete))
            host.await("only selected models removed") { !host.shown("ai-model-row-m2") && !host.shown("ai-model-row-m3") }
            assertEquals(listOf(m1, z), AppConfig.aiModelConfigList)
            assertEquals(listOf(a, outside), AppConfig.aiProviderList)
            assertEquals("m1", AppConfig.aiCurrentModelId)
        }
    }
}
