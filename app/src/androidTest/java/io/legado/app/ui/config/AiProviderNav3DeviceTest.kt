package io.legado.app.ui.config

import android.animation.ValueAnimator
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.content.SharedPreferences
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.MotionEvent
import android.view.InputDevice
import android.view.ViewGroup
import androidx.activity.BackEventCompat
import androidx.activity.ComponentDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import java.io.ByteArrayOutputStream
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.BuildConfig
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.help.ai.AiProviderPresets
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.service.AudioPlayService
import io.legado.app.ui.main.ai.AiModelConfig
import io.legado.app.ui.main.ai.AiProviderConfig
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.defaultSharedPreferences
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real text-provider list/editor, real Nav3, real dialogs and actual AndroidX
 * Back dispatcher callbacks. Run only on a separately attested, fresh disposable
 * offline emulator with the exact test APK and host-owned marker. No model
 * fetch, network, backup restore, clearing user data or broad preference reset.
 *
 * Default phase injects AndroidX dispatcher callbacks only. An independently
 * gated optional phase sends real global touchscreen edge gestures and captures
 * synthetic model/list frames. ActivityScenario.recreate is Activity recreation,
 * not process death; process-death recovery requires an independent host run.
 */
@RunWith(AndroidJUnit4::class)
class AiProviderNav3DeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val prefs get() = app.defaultSharedPreferences
    private val owner = "AI-NAV3-043"
    private fun physicalRequested(): Boolean {
        val value = args.getString("ai_provider_nav3_physical")
        check(value == null || value == "true") { "Physical test requires exact opt-in" }
        return value == "true"
    }
    private val providerPrefix = "ai-nav3-043-provider-"
    private val fixtures = (0 until 24).map { index ->
        val number = index.toString().padStart(2, '0')
        AiProviderConfig(id = providerPrefix + number, name = "Nav3 fixture $number",
            baseUrl = "https://fixture.invalid/nav3/$number/v1", apiKey = "synthetic-only-$number")
    }
    private val fixtureModels = fixtures.take(2).mapIndexed { index, provider ->
        AiModelConfig(id = "ai-nav3-043-model-$index", providerId = provider.id, modelId = "synthetic-model-$index")
    }

    /** Read-only shell; fail closed if shell/tool status is unavailable. */
    private fun shell(command: String): String {
        val result = ParcelFileDescriptor.AutoCloseInputStream(
            inst.uiAutomation.executeShellCommand("$command; printf '\\n__AI_NAV3_STATUS__:%s\\n' \$?")
        ).bufferedReader().use { it.readText() }
        val marker = "__AI_NAV3_STATUS__:"
        val index = result.lastIndexOf(marker)
        check(index >= 0 && result.substring(index + marker.length).trim() == "0") {
            "Read-only emulator gate command failed"
        }
        return result.substring(0, index).trim()
    }

    private fun requireOffline() {
        check(Settings.Global.getInt(app.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1 &&
            !NetworkUtils.isAvailable()) { "Offline fixture required" }
        check(shell("ip -4 route show table all").lineSequence().none { it.trimStart().startsWith("default ") } &&
            shell("ip -6 route show table all").lineSequence().none { it.trimStart().startsWith("default ") }) {
            "Default network routes must be absent"
        }
        check(!BaseReadAloudService.isRun && !AudioPlayService.isRun && ReadBook.book == null && ReadBook.curTextChapter == null) {
            "No reading or playback may be active"
        }
    }

    private fun requireFreshFixture() {
        check(BuildConfig.DEBUG && app.packageName == "io.legado.app.tts.test" &&
            inst.context.packageName == app.packageName + ".test" &&
            app.applicationInfo.uid == Process.myUid()) { "Exact debug instrumentation package/UID required" }
        check(Build.VERSION.SDK_INT == 36 &&
            (Build.FINGERPRINT.lowercase().contains("generic") || Build.MODEL.lowercase().contains("sdk")) &&
            shell("getprop ro.kernel.qemu") == "1" && shell("am get-current-user") == "0") {
            "Fresh Android 16 user-0 emulator required"
        }
        check(args.getString("ai_provider_nav3_fixture") == "disposable-emulator-only" &&
            args.getString("ai_provider_nav3_owner") == owner)
        val run = checkNotNull(args.getString("ai_provider_nav3_run"))
        check(run.matches(Regex("[0-9a-f]{48}")))
        val files = app.filesDir.canonicalFile
        val marker = File(files, "ai-provider-nav3-host-owner")
        val markerText = "$run:$owner"
        check(marker.isFile && marker.absoluteFile == marker.canonicalFile &&
            marker.canonicalFile.parentFile == files &&
            marker.length() == markerText.toByteArray(Charsets.US_ASCII).size.toLong() &&
            marker.readText(Charsets.US_ASCII) == markerText) { "Exact host ownership marker required" }
        val owned = File(files, "ai-provider-nav3-owned")
        check(owned.isDirectory && owned.absoluteFile == owned.canonicalFile &&
            owned.canonicalFile.parentFile == files && owned.listFiles()?.isEmpty() == true) {
            "Unused host-owned fixture directory required"
        }
        // No AppConfig getter before all of these gates. Getters can migrate legacy state.
        requireOffline()
        if (physicalRequested()) {
            check(shell("settings get secure navigation_mode") == "2" &&
                Settings.Global.getFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f) > 0f) {
                "Physical mode requires actual gestural navigation and enabled animation scale"
            }
        }
        val lists = setOf(PreferKey.aiProviderList, PreferKey.aiModelConfigList, PreferKey.aiModelList,
            PreferKey.aiImageProviderList, PreferKey.aiMcpServerList, PreferKey.aiChatSessionList,
            PreferKey.aiReadHistoryList, PreferKey.aiChatCompanionList, PreferKey.aiSkillList,
            PreferKey.aiWorldBookList, PreferKey.aiPersonaList)
        val scalars = setOf(PreferKey.aiCurrentProviderId, PreferKey.aiCurrentModelId, PreferKey.aiAskModelId,
            PreferKey.aiSummaryModelId, PreferKey.aiReadAloudRoleModelId, PreferKey.aiReadAloudRoleBackupModelId,
            PreferKey.aiReadAloudAudioModelId, PreferKey.aiReadAloudAudioBackupModelId,
            PreferKey.aiCurrentImageProviderId, PreferKey.aiCurrentChatSessionId, PreferKey.aiCurrentChatCompanionId,
            PreferKey.aiCurrentPersonaId, PreferKey.aiBaseUrl, PreferKey.aiApiKey, PreferKey.aiCurrentModel,
            PreferKey.aiTavilyApiKey, PreferKey.aiTavilyBaseUrl)
        val raw = prefs.all
        check(lists.all { key -> raw[key].let { it == null || it is String && (it.isBlank() || it.trim() == "[]") } } &&
            scalars.all { key -> raw[key].let { it == null || it is String && it.isBlank() } }) {
            "Fresh raw AI preferences required"
        }
        check(LocalConfig.all["password"].let { it == null || it is String && it.isBlank() }) {
            "Fresh local backup password state required"
        }
        check(appDb.bookDao.allBookCount == 0 && appDb.bookSourceDao.allCount() == 0 &&
            appDb.bookCharacterDao.allCharacters().isEmpty() && appDb.bookCharacterDao.allRelations().isEmpty() &&
            appDb.aiReadAloudRoleCacheDao.all().isEmpty()) { "Fresh book and role data required" }
        // Explicit fixture marker only after all independent gates (Room's
        // earlier lazy opening on a fresh install can itself create its schema).
        check(File(owned, "started").createNewFile()) { "Fixture already used" }
    }

    private fun checkpoint(label: String) {
        // Fixed step names only, never provider objects, editable values or raw semantics.
        inst.sendStatus(2, android.os.Bundle().apply { putString("ai_nav3_step", label) })
    }

    private fun <T : AppCompatActivity, V> main(scenario: ActivityScenario<T>, read: (T) -> V): V {
        var value: V? = null
        var called = false
        scenario.onActivity { value = read(it); called = true }
        check(called)
        @Suppress("UNCHECKED_CAST")
        return value as V
    }

    private inner class Ui<T : AppCompatActivity>(val scenario: ActivityScenario<T>) {
        fun <V> main(read: (T) -> V): V = this@AiProviderNav3DeviceTest.main(scenario, read)
        fun await(label: String, predicate: (T) -> Boolean) {
            val deadline = SystemClock.uptimeMillis() + 12_000L
            while (SystemClock.uptimeMillis() < deadline) {
                if (main(predicate)) return
                SystemClock.sleep(80)
            }
            val detail = main { activity ->
                val raw = rawNodes(activity, false)
                val tags = routeTags + setOf("ai-provider-config-pane", "ai-provider-model-pane",
                    "ai-provider-fetch-action")
                "activeRoute=${activeRoute(activity)} " + tags.joinToString(",") { tag ->
                    val b = raw.firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }?.boundsInRoot
                    "$tag=${b?.width ?: 0f}x${b?.height ?: 0f}"
                } + ";nodes=${raw.size};selectedModel=${selectedModelTab(activity)};modal=${dialog(activity) != null}"
            }
            fail("Actual provider Nav3 fixture did not reach $label ($detail)")
        }
        private fun roots(view: View): List<ViewRootForTest> =
            if (view is ViewRootForTest) listOf(view)
            else if (view is ViewGroup) (0 until view.childCount).flatMap { roots(view.getChildAt(it)) }
            else emptyList()
        fun dialog(activity: T): DialogFragment? = activity.supportFragmentManager.fragments
            .filterIsInstance<DialogFragment>().lastOrNull { it.dialog?.isShowing == true }
        private val routeTags = setOf("ai-provider-list-active", "ai-provider-editor-active")
        private fun rawNodes(activity: T, modal: Boolean, merged: Boolean = false): List<SemanticsNode> {
            val view = if (modal) dialog(activity)?.dialog?.window?.decorView else activity.window.decorView
            return view?.takeIf { it.isAttachedToWindow }?.let {
                roots(it).flatMap { root ->
                    val ownerView = root as? View ?: it
                    root.semanticsOwner.getAllSemanticsNodes(merged).filter { node ->
                        val b = node.boundsInRoot
                        b.width > 0 && b.height > 0 && b.right > 0 && b.bottom > 0 &&
                            b.left < ownerView.width && b.top < ownerView.height
                    }
                }
            }.orEmpty()
        }
        private fun activeRoute(activity: T): String? = rawNodes(activity, false)
            .mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }
            .filter { it in routeTags }.singleOrNull()
        private fun hostReady(activity: T): Boolean =
            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                !activity.isFinishing && !activity.isDestroyed && !activity.isChangingConfigurations &&
                !activity.supportFragmentManager.isStateSaved &&
                activity.resources.configuration.locales[0].language == "en"
        private fun routeReady(activity: T, tag: String): Boolean =
            activity is AiProviderManageActivity && hostReady(activity) && activeRoute(activity) == tag
        private fun nodes(activity: T, modal: Boolean, merged: Boolean = false): List<SemanticsNode> {
            val raw = rawNodes(activity, modal, merged)
            // Retained Nav3 entries may still have unmerged descendants. Only
            // the settled route's tagged ancestor grants interaction authority.
            // Standalone editor and actual modal are separate window owners.
            if (modal) return raw
            if (!hostReady(activity)) return emptyList()
            if (activity !is AiProviderManageActivity) return raw
            val route = activeRoute(activity) ?: return emptyList()
            return raw.filter { node ->
                generateSequence(node) { it.parent }.any {
                    it.config.getOrNull(SemanticsProperties.TestTag) == route
                }
            }
        }
        private fun clickableOwner(node: SemanticsNode?): SemanticsNode? =
            generateSequence(node) { it.parent }.firstOrNull {
                it.config.getOrNull(SemanticsActions.OnClick)?.action != null
            }
        private fun clickAction(node: SemanticsNode?): (() -> Boolean)? =
            clickableOwner(node)?.config?.getOrNull(SemanticsActions.OnClick)?.action
        private fun tagNode(activity: T, tag: String, modal: Boolean) = nodes(activity, modal)
            .firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
        private fun textNode(activity: T, label: String, modal: Boolean) = nodes(activity, modal)
            .firstOrNull { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true }
        fun hasTag(activity: T, tag: String, modal: Boolean = false) = tagNode(activity, tag, modal) != null
        fun hasText(activity: T, label: String, modal: Boolean = false) = textNode(activity, label, modal) != null
        // A physical screenshot must exclude any visible configuration form,
        // including retained/inactive scenes while a gesture has no owner.
        fun visibleConfigForm(activity: T): Boolean = rawNodes(activity, false).any {
            it.config.getOrNull(SemanticsProperties.TestTag) == "ai-provider-config-pane"
        }
        private fun inside(outer: androidx.compose.ui.geometry.Rect, node: SemanticsNode): Boolean {
            val b = node.boundsInRoot
            return b.width > 0f && b.height > 0f && b.left >= outer.left - 1f &&
                b.right <= outer.right + 1f && b.top >= outer.top - 1f && b.bottom <= outer.bottom + 1f
        }
        private fun textAction(activity: T, label: String, modal: Boolean,
            withinTag: String? = null): (() -> Boolean)? {
            val outer = if (withinTag == null) null else
                (tagNode(activity, withinTag, modal)?.boundsInRoot ?: return null)
            // An AppManagementCard tag can belong to the outer Surface with
            // combinedClickable on its inner Column. Locate the exact label
            // within the tagged geometry; never select arbitrary child/menu.
            val owners = (nodes(activity, modal, false) + nodes(activity, modal, true))
                .filter { n -> (outer == null || inside(outer, n)) &&
                    n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true }
                .mapNotNull { n -> generateSequence(n) { it.parent }.firstOrNull {
                    (outer == null || inside(outer, it)) &&
                        it.config.getOrNull(SemanticsActions.OnClick)?.action != null
                } }.distinctBy { it.id }
            return owners.singleOrNull()?.config?.getOrNull(SemanticsActions.OnClick)?.action
        }
        private fun tagAction(activity: T, tag: String, modal: Boolean): (() -> Boolean)? {
            val outer = tagNode(activity, tag, modal)?.boundsInRoot ?: return null
            return (nodes(activity, modal, false) + nodes(activity, modal, true))
                .filter { inside(outer, it) && it.config.getOrNull(SemanticsProperties.TestTag) == tag }
                .mapNotNull { n -> generateSequence(n) { it.parent }.firstOrNull {
                    inside(outer, it) && it.config.getOrNull(SemanticsActions.OnClick)?.action != null
                } }.distinctBy { it.id }.singleOrNull()?.config?.getOrNull(SemanticsActions.OnClick)?.action
        }
        fun captureTag(tag: String, modal: Boolean = false): () -> Boolean {
            await("clickable exact tagged control") { tagAction(it, tag, modal) != null }
            return main { checkNotNull(tagAction(it, tag, modal)) }
        }
        fun captureResource(id: Int, modal: Boolean = false): () -> Boolean {
            fun actual(activity: T): (() -> Boolean)? {
                val context = if (modal) dialog(activity)?.dialog?.context ?: return null else activity
                return textAction(activity, context.getString(id), modal)
            }
            await("clickable localized button") { actual(it) != null }
            return main { checkNotNull(actual(it)) }
        }
        fun captureTaggedText(tag: String, label: String): () -> Boolean {
            await("actual exact tagged label action") { textAction(it, label, false, tag) != null }
            return main { checkNotNull(textAction(it, label, false, tag)) }
        }
        fun clickTaggedText(tag: String, label: String) {
            val action = captureTaggedText(tag, label)
            main { check(action()) }
        }
        fun clickTag(tag: String, modal: Boolean = false) {
            val action = captureTag(tag, modal)
            main { check(action()) }
        }
        fun clickText(id: Int, modal: Boolean = false) {
            val action = captureResource(id, modal)
            main { check(action()) }
        }
        fun toolbarBack() {
            fun action(activity: T) = clickAction(nodes(activity, false).firstOrNull {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(activity.getString(R.string.back)) == true
            })
            await("actual toolbar Back") { action(it) != null }
            main { check(checkNotNull(action(it))()) }
        }
        private fun fields(activity: T, modal: Boolean) = nodes(activity, modal).filter {
            it.config.getOrNull(SemanticsActions.SetText)?.action != null
        }.distinctBy { it.id }.sortedBy { it.boundsInRoot.top }
        fun setField(index: Int, value: String, modal: Boolean = false) {
            await("editable field") { fields(it, modal).size > index }
            main { check(checkNotNull(fields(it, modal)[index].config.getOrNull(SemanticsActions.SetText)?.action)(AnnotatedString(value))) }
        }
        fun fieldEquals(index: Int, expected: String, modal: Boolean = false) {
            await("expected editable value") {
                fields(it, modal).getOrNull(index)?.config?.getOrNull(SemanticsProperties.EditableText)?.text == expected
            }
        }
        fun editorReady() = await("settled active editor and measured config pane") {
            hostReady(it) && (it !is AiProviderManageActivity || routeReady(it, "ai-provider-editor-active")) &&
                hasTag(it, "ai-provider-config-pane") && !hasTag(it, "ai-provider-model-pane") &&
                hasTag(it, "ai-provider-save-action") &&
                tagNode(it, "ai-provider-config-tab", false)?.config?.getOrNull(SemanticsProperties.Selected) == true
        }
        fun rootReady() = await("settled active list") {
            routeReady(it, "ai-provider-list-active") &&
                hasText(it, it.getString(R.string.ai_provider_manage_title)) &&
                hasText(it, it.getString(R.string.ai_add_provider)) &&
                !hasTag(it, "ai-provider-config-pane") && !hasTag(it, "ai-provider-model-pane")
        }
        private fun selectedModelTab(activity: T): Boolean =
            tagNode(activity, "ai-provider-model-tab", false)?.config?.let {
                it.getOrNull(SemanticsProperties.Selected) == true && SemanticsActions.OnClick in it
            } == true
        fun modelPaneReady(activity: T): Boolean =
            hostReady(activity) && (activity !is AiProviderManageActivity || routeReady(activity, "ai-provider-editor-active")) &&
                selectedModelTab(activity) && hasTag(activity, "ai-provider-model-pane") &&
                !hasTag(activity, "ai-provider-config-pane") && hasTag(activity, "ai-provider-fetch-action") &&
                !hasTag(activity, "ai-provider-save-action")
        fun modelReady() = await("settled selected model tab and measured fetch control", ::modelPaneReady)
        fun waitModal(title: Int) = await("actual modal") { activity ->
            val context = dialog(activity)?.dialog?.context
            context != null && hasText(activity, context.getString(title), true)
        }
        fun waitModalGone() = await("modal dismissed") { dialog(it) == null }
        fun hardwareBack() = main { it.onBackPressedDispatcher.onBackPressed() }
        fun modalBack() = main {
            val window = checkNotNull(dialog(it)?.dialog) as ComponentDialog
            window.onBackPressedDispatcher.onBackPressed()
        }
        fun modalGestureCancel() = main {
            val fragment = checkNotNull(dialog(it))
            val window = checkNotNull(fragment.dialog) as ComponentDialog
            window.onBackPressedDispatcher.dispatchOnBackStarted(BackEventCompat(0f,400f,0f,BackEventCompat.EDGE_LEFT))
            window.onBackPressedDispatcher.dispatchOnBackProgressed(BackEventCompat(0f,400f,.65f,BackEventCompat.EDGE_LEFT))
            window.onBackPressedDispatcher.dispatchOnBackCancelled()
            // Confirm dialog has no default predictive preview animation;
            // this only proves cancellation did not dismiss or alter authority.
            assertSame(fragment, dialog(it)); assertTrue(window.isShowing)
        }
        fun beginGesture() = main {
            it.onBackPressedDispatcher.dispatchOnBackStarted(BackEventCompat(0f, 400f, 0f, BackEventCompat.EDGE_LEFT))
        }
        fun progressGesture(progress: Float) = main {
            it.onBackPressedDispatcher.dispatchOnBackProgressed(BackEventCompat(0f, 400f, progress, BackEventCompat.EDGE_LEFT))
        }
        fun cancelGesture() = main { it.onBackPressedDispatcher.dispatchOnBackCancelled() }
        fun commitGesture() = hardwareBack()
        private fun scrollNode(activity: T) = nodes(activity, false).firstOrNull {
            it.config.getOrNull(SemanticsActions.ScrollBy)?.action != null &&
                it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null
        }
        fun scrollPosition(): Float {
            await("actual scroll semantics") { scrollNode(it) != null }
            return main { checkNotNull(scrollNode(it)?.config?.getOrNull(SemanticsProperties.VerticalScrollAxisRange)).value() }
        }
        fun scrollDown() {
            await("scrollable provider list") { scrollNode(it) != null }
            main { check(checkNotNull(scrollNode(it)?.config?.getOrNull(SemanticsActions.ScrollBy)?.action)(0f, 440f)) }
        }
        fun settledScroll(): Float {
            var prior = scrollPosition()
            repeat(40) {
                SystemClock.sleep(100)
                val next = scrollPosition()
                if (kotlin.math.abs(next - prior) < .001f) return next
                prior = next
            }
            fail("Actual provider list scroll never settled")
            return prior
        }
        fun firstVisibleProvider(): AiProviderConfig {
            await("visible provider row") { activity -> fixtures.any { provider ->
                val bounds = tagNode(activity, "ai-provider-row-${provider.id}", false)?.boundsInRoot
                bounds != null && bounds.top >= 0 && bounds.bottom <= activity.window.decorView.height
            } }
            val id = main { activity ->
                nodes(activity, false).mapNotNull { node ->
                    val tag = node.config.getOrNull(SemanticsProperties.TestTag) ?: return@mapNotNull null
                    val b = node.boundsInRoot
                    if (!tag.startsWith("ai-provider-row-") || b.top < 0 || b.bottom > activity.window.decorView.height)
                        null
                    else tag.removePrefix("ai-provider-row-") to b.top
                }.minByOrNull { it.second }?.first
            }
            return fixtures.single { it.id == id }
        }
    }

    /** Optional real global touchscreen sequence. Only model-tab/list pixels
     * are captured; configuration forms (credential fields) are not captured.
     * No WindowManager cross-Activity last_back_type assumption for Nav3. */
    private fun physicalCleanBack(ui: Ui<AiProviderManageActivity>, selected: AiProviderConfig, scroll: Float) {
        check(physicalRequested())
        requireOffline()
        val output = File(app.filesDir.canonicalFile, "ai-provider-nav3-owned")
        check(output.absoluteFile == output.canonicalFile && output.parentFile == app.filesDir.canonicalFile)
        val images = mutableListOf<Bitmap>()
        val host = ui.main { it }
        fun verifyForeground() {
            val active = inst.uiAutomation.rootInActiveWindow
            check(active != null && active.packageName?.toString() == app.packageName) {
                "Exact target foreground required for global input and screenshot"
            }
            check(ui.main { it === host && it.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                it.hasWindowFocus() && !it.isFinishing && ui.dialog(it) == null &&
                !ui.visibleConfigForm(it) && !ui.hasTag(it, "ai-provider-save-action") }) {
                "Only same resumed synthetic list/model host may be captured"
            }
        }
        fun image(name: String): Bitmap {
            verifyForeground()
            val bitmap = checkNotNull(inst.uiAutomation.takeScreenshot())
            images += bitmap
            check(bitmap.width in 1..4096 && bitmap.height in 1..4096)
            val file = File(output, name)
            check(file.absoluteFile == file.canonicalFile && file.canonicalFile.parentFile == output &&
                !file.exists()) { "Physical evidence must remain in the owned directory" }
            val encoded = ByteArrayOutputStream().use { bytes ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
                bytes.toByteArray()
            }
            check(encoded.size in 1..(16 * 1024 * 1024))
            check(file.createNewFile()) { "Physical evidence must not overwrite an existing file" }
            file.outputStream().use { it.write(encoded) }
            return bitmap
        }
        fun distance(a: Bitmap, b: Bitmap): Double {
            check(a.width == b.width && a.height == b.height)
            var sum = 0.0; var count = 0
            for (y in a.height / 5 until a.height * 4 / 5 step 6)
                for (x in a.width / 12 until a.width * 11 / 12 step 6) {
                    val p = a.getPixel(x,y); val q = b.getPixel(x,y)
                    sum += abs(Color.red(p)-Color.red(q)) + abs(Color.green(p)-Color.green(q)) + abs(Color.blue(p)-Color.blue(q))
                    count += 3
                }
            return sum / count.coerceAtLeast(1)
        }
        fun gesture(width: Int, height: Int, terminal: Int, held: () -> Unit, reversed: (() -> Unit)? = null) {
            val down = SystemClock.uptimeMillis()
            var last = 1
            var finished = false
            fun send(action: Int, x: Int) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x.toFloat(), height / 2f, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { check(inst.uiAutomation.injectInputEvent(event, true)) { "Global touchscreen input rejected" } }
                finally { event.recycle() }
            }
            verifyForeground()
            check(ui.main { ui.modelPaneReady(it) }) { "Clean settled model-tab context required for gesture start" }
            send(MotionEvent.ACTION_DOWN, last)
            try {
                repeat(10) { index ->
                    SystemClock.sleep(32); last = 1 + (width * 4 / 5 - 1) * (index + 1) / 10
                    send(MotionEvent.ACTION_MOVE, last)
                }
                SystemClock.sleep(220); held()
                if (reversed != null) {
                    check(terminal == MotionEvent.ACTION_CANCEL)
                    val outer = last; val inner = width / 5
                    repeat(8) { index ->
                        SystemClock.sleep(32); last = outer - (outer - inner) * (index + 1) / 8
                        send(MotionEvent.ACTION_MOVE, last)
                    }
                    SystemClock.sleep(180); reversed()
                }
                send(terminal,last);finished = true
            } finally { if (!finished) send(MotionEvent.ACTION_CANCEL,last) }
        }
        try {
            ui.rootReady(); ui.fieldEquals(0, "Nav3 fixture")
            check(ui.main { ValueAnimator.areAnimatorsEnabled() && it.hasWindowFocus() })
            val root = image("physical-before-list.png")
            ui.clickTaggedText("ai-provider-row-${selected.id}", selected.name)
            ui.editorReady()
            ui.clickTag("ai-provider-model-tab")
            ui.modelReady()
            check(ui.main { it === host && it.hasWindowFocus() })
            val before = image("physical-before-editor-model-tab.png")
            val separation = distance(before,root)
            check(separation > .5) { "Actual editor and list images must differ" }
            lateinit var held: Bitmap
            lateinit var reversed: Bitmap
            gesture(before.width,before.height,MotionEvent.ACTION_CANCEL, held = {
                held = image("physical-held.png")
                check(ui.main { it === host && !it.isFinishing })
            }, reversed = {
                reversed = image("physical-reversed.png")
            })
            ui.modelReady()
            val cancelled = image("physical-cancelled.png")
            check(distance(held,root) < separation &&
                distance(reversed,before) < distance(held,before) &&
                distance(cancelled,before) < distance(held,before)) {
                "Actual held/reverse/cancel pixels did not show retained parent and recovered editor"
            }
            gesture(before.width,before.height,MotionEvent.ACTION_UP, held = {
                image("physical-commit-held.png")
            })
            ui.rootReady(); ui.fieldEquals(0, "Nav3 fixture")
            assertEquals(scroll, ui.settledScroll(), .05f)
            check(ui.main { it === host && !it.isFinishing && AppConfig.aiProviderList == fixtures })
            val returned = image("physical-returned.png")
            check(distance(returned,root) < distance(before,root)) { "Committed gesture did not reveal retained list pixels" }
            checkpoint("physical-touch-cancel-reverse-commit-same-host")
        } finally { images.forEach { it.recycle() } }
    }

    @Test fun realProviderNav3EditorRoutesOnDisposableOfflineEmulator() {
        requireFreshFixture()
        inst.runOnMainSync {
            check(prefs.edit().putString(PreferKey.language, "en").commit())
            AppConfig.isEInkMode = false
            AppConfig.aiProviderList = fixtures
            AppConfig.aiModelConfigList = fixtureModels
            check(AppConfig.setDefaultAiProvider(fixtures.first().id, fixtureModels.first().id))
            check(AppConfig.aiProviderList == fixtures && AppConfig.aiModelConfigList == fixtureModels)
        }
        requireOffline()
        checkpoint("fixture-ready")
        val changedProviderPreference = AtomicInteger()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == PreferKey.aiProviderList) changedProviderPreference.incrementAndGet()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        try {
            val intent = Intent(app, AiProviderManageActivity::class.java)
            ActivityScenario.launch<AiProviderManageActivity>(intent).use { scenario ->
                val ui = Ui(scenario)
                ui.rootReady()
                val originalActivity = ui.main { it }
                ui.setField(0, "Nav3 fixture")
                ui.fieldEquals(0, "Nav3 fixture")
                ui.scrollDown(); ui.scrollDown()
                val scroll = ui.settledScroll()
                check(scroll > 0f) { "Provider list did not scroll" }
                val selected = ui.firstVisibleProvider()
                val row = "ai-provider-row-${selected.id}"
                val staleRow = ui.captureTaggedText(row, selected.name)
                ui.main { check(staleRow()) }
                ui.editorReady(); ui.fieldEquals(0, selected.name); ui.fieldEquals(1, selected.baseUrl)
                ui.main { assertSame(originalActivity, it); staleRow() }
                check(ui.main { AppConfig.aiProviderList } == fixtures)
                val oldSave = ui.captureTag("ai-provider-save-action")
                checkpoint("existing-editor-same-host")

                // Actual injected AndroidX callback sequence, not a physical edge swipe.
                ui.beginGesture(); ui.progressGesture(.65f)
                SystemClock.sleep(300)
                ui.cancelGesture()
                ui.editorReady(); ui.fieldEquals(0, selected.name)
                check(ui.main { AppConfig.aiProviderList } == fixtures)
                ui.beginGesture(); ui.progressGesture(.7f); ui.commitGesture()
                ui.rootReady(); ui.fieldEquals(0, "Nav3 fixture")
                assertEquals(scroll, ui.settledScroll(), .05f)
                ui.main { assertSame(originalActivity, it); assertFalse(it.isFinishing) }
                checkpoint("dispatcher-cancel-commit-parent-restored")
                if (physicalRequested()) physicalCleanBack(ui, selected, scroll)
                else checkpoint("physical-touch-not-requested-HOLD")

                // Reopen exact provider through the retained actual list, then test
                // stale old Save callback and dirty hardware/toolbar ownership.
                ui.clickTaggedText(row, selected.name); ui.editorReady(); ui.fieldEquals(0, selected.name)
                ui.main { oldSave() }
                ui.setField(0, "Synthetic unsaved rotation")
                ui.fieldEquals(0, "Synthetic unsaved rotation")
                val dirtySave = ui.captureTag("ai-provider-save-action")
                val beforeDirty = changedProviderPreference.get()
                ui.hardwareBack(); ui.waitModal(R.string.ai_editor_discard_title)
                ui.modalGestureCancel()
                check(ui.main { AppConfig.aiProviderList == fixtures })
                ui.modalBack(); ui.waitModalGone(); ui.fieldEquals(0, "Synthetic unsaved rotation")
                ui.toolbarBack(); ui.waitModal(R.string.ai_editor_discard_title)
                ui.clickText(R.string.cancel, true); ui.waitModalGone()
                ui.fieldEquals(0, "Synthetic unsaved rotation")
                // Real Activity recreation keeps only the retained in-memory draft.
                scenario.recreate()
                ui.editorReady(); ui.fieldEquals(0, "Synthetic unsaved rotation")
                ui.fieldEquals(1, selected.baseUrl)
                ui.main { assertNotSame(originalActivity, it); dirtySave() }
                check(ui.main { AppConfig.aiProviderList } == fixtures)
                assertEquals(beforeDirty, changedProviderPreference.get())
                ui.toolbarBack(); ui.waitModal(R.string.ai_editor_discard_title)
                val staleDiscard = ui.captureResource(R.string.ai_editor_discard, true)
                ui.main { check(staleDiscard()) }
                ui.rootReady(); ui.fieldEquals(0, "Nav3 fixture")
                ui.main { staleDiscard(); dirtySave(); assertFalse(it.isFinishing) }
                check(ui.main { AppConfig.aiProviderList } == fixtures)
                assertEquals(beforeDirty, changedProviderPreference.get())
                checkpoint("dirty-modal-priority-rotation-discard")

                // Clean model-action modal: Back cancels the exact dialog,
                // stale default-model action cannot write or navigate.
                ui.setField(0, fixtures[1].name)
                ui.clickTaggedText("ai-provider-row-${fixtures[1].id}", fixtures[1].name)
                ui.editorReady()
                ui.clickTag("ai-provider-model-tab")
                ui.modelReady()
                ui.await("actual model action row") {
                    ui.hasTag(it, "ai-model-row-${fixtureModels[1].id}") &&
                        ui.hasText(it, fixtureModels[1].modelId)
                }
                val modelAction = ui.captureTaggedText("ai-model-row-${fixtureModels[1].id}", fixtureModels[1].modelId)
                ui.main { check(modelAction()) }
                ui.waitModal(R.string.ai_set_current)
                val staleDefault = ui.captureResource(R.string.ai_set_current, true)
                ui.modalBack(); ui.waitModalGone()
                ui.main { staleDefault() }
                ui.modelReady()
                ui.await("clean editor retained exact model row after modal Back") {
                    ui.hasTag(it, "ai-model-row-${fixtureModels[1].id}") &&
                        ui.hasText(it, fixtureModels[1].modelId)
                }
                check(ui.main { AppConfig.aiCurrentModelId == fixtureModels.first().id })
                ui.hardwareBack(); ui.rootReady()
                checkpoint("clean-model-modal-stale-default-denied")

                // Actual preset picker and same-host editor, no fetch or persistence.
                ui.setField(0, "")
                ui.clickText(R.string.ai_add_provider)
                ui.await("preset picker") { ui.hasTag(it, "ai-provider-preset-picker", true) }
                ui.setField(0, "ollama", true)
                ui.clickTag("ai-provider-preset:ollama", true)
                ui.editorReady()
                val preset = checkNotNull(AiProviderPresets.find("ollama"))
                ui.fieldEquals(0, preset.name); ui.fieldEquals(1, preset.baseUrl)
                ui.hardwareBack(); ui.rootReady()
                check(ui.main { AppConfig.aiProviderList } == fixtures)
                checkpoint("preset-same-host-no-write")

                // Actual custom prompt -> one changed provider preference event.
                ui.clickText(R.string.ai_add_provider)
                ui.clickTag("ai-provider-preset-custom", true)
                ui.editorReady(); ui.fieldEquals(0, "")
                ui.setField(0, "Synthetic custom provider")
                ui.setField(1, "https://custom.invalid/v1")
                ui.setField(2, "synthetic-custom-only")
                val before = changedProviderPreference.get()
                val save = ui.captureTag("ai-provider-save-action")
                ui.main { check(save()) }
                ui.await("custom explicit save") { AppConfig.aiProviderList.size == fixtures.size + 1 &&
                    changedProviderPreference.get() == before + 1 }
                val savedId = ui.main {
                    val added = AppConfig.aiProviderList.single { it.id !in fixtures.map { f -> f.id } }
                    check(added.name == "Synthetic custom provider" && added.baseUrl == "https://custom.invalid/v1" &&
                        added.apiKey == "synthetic-custom-only")
                    added.id
                }
                ui.hardwareBack(); ui.rootReady()
                ui.setField(0, "Synthetic custom provider")
                ui.clickTaggedText("ai-provider-row-$savedId", "Synthetic custom provider")
                ui.editorReady(); ui.fieldEquals(0, "Synthetic custom provider")
                ui.main { save(); oldSave(); dirtySave(); staleDiscard() }
                SystemClock.sleep(200)
                assertEquals("One changed provider-list preference event, not a disk-I/O counter", before + 1,
                    changedProviderPreference.get())
                check(ui.main { AppConfig.aiProviderList.size == fixtures.size + 1 &&
                    AppConfig.aiModelConfigList == fixtureModels })
                ui.hardwareBack(); ui.rootReady()
                checkpoint("custom-one-observed-write-old-callbacks-denied")
            }

            requireOffline()
            // Existing external direct Intent is still a standalone editor, not
            // an implicit second editor in the list host.
            val direct = Intent(app, AiProviderEditActivity::class.java)
                .putExtra(AiProviderEditActivity.EXTRA_PROVIDER_ID, fixtures.first().id)
            ActivityScenario.launch<AiProviderEditActivity>(direct).use { scenario ->
                val ui = Ui(scenario)
                ui.editorReady(); ui.fieldEquals(0, fixtures.first().name)
                ui.fieldEquals(1, fixtures.first().baseUrl)
                ui.main { assertEquals(AiProviderEditActivity::class.java, it.javaClass) }
                checkpoint("standalone-direct-intent")
            }
            requireOffline()
            checkpoint("fixture-complete")
        } finally {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
            // Deliberately retain the owned synthetic fixture for independent
            // inspection. Host discards the emulator; never reset broad data here.
        }
    }
}
