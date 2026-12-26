package io.legado.app.ui.book.read.config

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.BookParagraphRule
import io.legado.app.data.entities.ParagraphRule
import io.legado.app.help.CacheManager
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.ui.association.ParagraphRuleImportPolicy
import io.legado.app.ui.code.CodeEditActivity
import io.legado.app.ui.widget.code.CodeView
import io.legado.app.utils.GSON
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
import splitties.init.injectAsAppCtx
import java.io.File
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "zh-rCN-w390dp-h820dp-mdpi", application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeParagraphRuleEditComposeTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun nativeOnly() {
        // Same required native runner contract as the existing stage2 management host.
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val fixture = checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if (fixture.signatures.isNullOrEmpty()) fixture.signatures = arrayOf(Signature(byteArrayOf(11, 12, 13)))
    }

    private fun <T> io(block: () -> T): T {
        val task = FutureTask(Callable { block() })
        Thread(task).start()
        return task.get(20, TimeUnit.SECONDS)
    }

    private fun theme(engine: UiDesignEngine, dark: Boolean) {
        val mode = if (dark) "2" else "1"
        app.defaultSharedPreferences.edit().putString(PreferKey.themeMode, mode).commit()
        AppConfig.themeMode = mode
        AppConfig.isEInkMode = false
        UiDesignPreferences.write(app, UiDesignPreferences.read(app).copy(engine = engine,
            colorMode = UiDesignColorMode.SEED, seedArgb = 0xff983b42.toInt(), uiFontScale = 10, glass = false))
    }

    private fun seed(script: String = "const original = true;\n") = io {
        val dao = appDb.paragraphRuleDao
        assertTrue("native fixture requires clean private Room", dao.all().isEmpty())
        val id = dao.insert(ParagraphRule(name = "fixture", script = script, jsLib = "let lib = 1;",
            loginUrl = "@js:login()", loginUi = "[]", timeoutMillisecond = 4_000, order = 17, updateTime = 123))
        val other = dao.insert(ParagraphRule(name = "untouched", script = "true", order = 31))
        dao.insertBookRule(BookParagraphRule("fixture://edit-book", id, true, 9))
        checkNotNull(dao.get(id)) to checkNotNull(dao.get(other))
    }

    /** Traverses real AndroidView child fields, real Compose semantics and real Room. */
    private inner class Host(id: Long, private val width: Int, private val height: Int) : AutoCloseable {
        val owner = Robolectric.buildActivity(ParagraphRuleEditActivity::class.java,
            Intent(app, ParagraphRuleEditActivity::class.java).putExtra("id", id)).setup()
        val activity get() = owner.get()
        private val root get() = activity.findViewById<ViewGroup>(android.R.id.content)
        private val frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        // A popup can schedule recurring position callbacks before its window is
        // attached, and again while disposal/pending action awaits a frame.
        // Once this host opens a real overflow, never drain the Looper through
        // an entire time slice; preserve the one-task boundary through save.
        private var popupTransition = false
        private var modalFrame = 0
        fun checkpoint(step: String) {
            println("PARAGRAPH-EDITOR-NATIVE $step")
            System.out.flush()
        }
        private fun views(view: View): List<View> = listOf(view) +
            if (view is ViewGroup) (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
        private fun windowViews(): List<View> {
            val type = Class.forName("android.view.WindowManagerGlobal")
            val global = type.getMethod("getInstance").invoke(null)
            return (type.getDeclaredField("mViews").apply { isAccessible = true }.get(global) as List<*>)
                .filterIsInstance<View>()
        }
        fun nodes(merged: Boolean = true) = (views(root) + windowViews().filter {
            it.isAttachedToWindow && it.javaClass.name == "androidx.compose.ui.window.PopupLayout"
        }.flatMap(::views)).filterIsInstance<ViewRootForTest>().distinct()
            .flatMap { it.semanticsOwner.getAllSemanticsNodes(merged) }
        fun settle(trace: Boolean = false) {
            fun step(name: String, action: () -> Unit) {
                if (trace) checkpoint("$name begin")
                action()
                if (trace) checkpoint("$name end")
            }
            repeat(4) { turn ->
                step("snapshot $turn") { Snapshot.sendApplyNotifications() }
                val looper = shadowOf(Looper.getMainLooper())
                val modal = popupTransition || windowViews().any {
                    it.javaClass.name == "androidx.compose.ui.window.PopupLayout"
                }
                step(if (modal) "modal single task $turn" else "normal frame $turn") {
                    if (modal) looper.runOneTask() else looper.idleFor(Duration.ofMillis(16))
                }
                val refresh = !modal || root.isLayoutRequested || modalFrame++ % 8 == 0
                step("root layout $turn") {
                    root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                    root.layout(0, 0, width, height)
                }
                step("root draw $turn") {
                    if (refresh) {
                        frame.eraseColor(0)
                        root.draw(Canvas(frame))
                    }
                }
                if (popupTransition) {
                    // Actual PopupLayout owns a separate View tree. Draw only a
                    // placed window, on geometry requests or periodic refresh,
                    // as in the established native overflow fixture.
                    step("actual popup draw $turn") {
                        windowViews().filter {
                            it.javaClass.name == "androidx.compose.ui.window.PopupLayout" &&
                                it.isAttachedToWindow && it.width > 0 && it.height > 0 &&
                                (refresh || it.isLayoutRequested)
                        }.forEach { popup ->
                            frame.eraseColor(0)
                            popup.draw(Canvas(frame))
                        }
                    }
                }
            }
        }
        fun await(label: String, cond: () -> Boolean) {
            if (popupTransition) checkpoint("await $label begin")
            repeat(100) { iteration ->
                val trace = popupTransition && iteration % 25 == 0
                if (trace) checkpoint("await $label task $iteration")
                settle(trace)
                if (cond()) {
                    if (popupTransition) checkpoint("await $label passed")
                    return
                }
                Thread.sleep(20)
            }
            val native = ParagraphEditField.entries.map { field ->
                val view = activity.findViewById<EditText>(field.viewId)
                "${field.name}:attached=${view?.isAttachedToWindow},enabled=${view?.isEnabled},length=${view?.text?.length}"
            }
            val chrome = nodes(true).filter { SemanticsActions.OnClick in it.config }.map {
                "${it.config.getOrNull(SemanticsProperties.ContentDescription)}" +
                    " text=${it.config.getOrNull(SemanticsProperties.Text)}" +
                    " disabled=${SemanticsProperties.Disabled in it.config} bounds=${it.boundsInRoot}"
            }
            // Compact diagnostic retains the exact field and chrome state but not
            // synthetic script bytes or an entire repeated semantics dump.
            fail("missing actual $label, native=$native, merged actions=$chrome")
        }
        fun edit(field: ParagraphEditField): EditText = checkNotNull(activity.findViewById<EditText>(field.viewId))
        fun action(label: Int): (() -> Boolean)? {
            val exact = activity.getString(label)
            fun matches(node: SemanticsNode): Boolean =
                node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(exact) == true ||
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == exact } == true
            fun actionable(node: SemanticsNode): Boolean =
                SemanticsProperties.Disabled !in node.config &&
                    node.config.getOrNull(SemanticsActions.OnClick)?.action != null &&
                    node.boundsInRoot.width > 0f && node.boundsInRoot.height > 0f

            // Production icon buttons publish their name on the Icon child and
            // OnClick on its parent. User-visible merged semantics combines both;
            // the six failed XML trees were unmerged and could never match.
            val merged = nodes(true).filter { matches(it) && actionable(it) }
            if (merged.size > 1) return null // never guess among duplicate controls
            merged.singleOrNull()?.let { return it.config.getOrNull(SemanticsActions.OnClick)?.action }

            // Some engine/interop controls keep an unmerged text/icon child.
            // Follow that exact named descendant to its nearest action owner;
            // do not select a generic sibling button or invoke an Activity method.
            val owners = nodes(false).filter(::matches).mapNotNull { labelNode ->
                generateSequence(labelNode) { it.parent }
                    .firstOrNull { SemanticsActions.OnClick in it.config }
                    ?.takeIf(::actionable)
            }.distinctBy { it.id }
            return owners.singleOrNull()?.config?.getOrNull(SemanticsActions.OnClick)?.action
        }
        fun click(label: Int) {
            await("action " + app.getString(label)) { action(label) != null }
            if (popupTransition) checkpoint("click actual resource $label begin")
            assertTrue(checkNotNull(action(label))())
            if (popupTransition) checkpoint("click actual resource $label end")
        }
        fun openMore() {
            await("overflow anchor") { action(R.string.more) != null || action(R.string.more_menu) != null }
            // Set before invoking the real semantics action. Checking only for
            // an existing PopupLayout is too late on Robolectric.
            popupTransition = true
            checkpoint("overflow click begin")
            assertTrue(checkNotNull(action(R.string.more) ?: action(R.string.more_menu))())
            checkpoint("overflow click end")
        }
        fun awaitBindingStarts() {
            checkpoint("await actual paste busy begin")
            fun busyNow() = activity.findViewById<EditText>(R.id.et_script)?.isEnabled == false
            repeat(1000) { iteration ->
                if (iteration % 100 == 0) checkpoint("await actual paste busy task $iteration")
                // Check before advancing; parsingPaste disables fields
                // synchronously if the callback has just dispatched.
                if (!busyNow()) {
                    Snapshot.sendApplyNotifications()
                    // One real main-Looper turn: don't idle across all three staged
                    // bind posts, or the busy window disappears before the probe.
                    shadowOf(Looper.getMainLooper()).runOneTask()
                }
                if (busyNow()) {
                    assertTrue("All real editor fields disabled in paste busy window",
                        ParagraphEditField.entries.all { !edit(it).isEnabled })
                    checkpoint("await actual paste busy passed")
                    return
                }
                Thread.sleep(2)
            }
            fail("new binding did not disable native actions")
        }
        fun ready() = ParagraphEditField.entries.all { field ->
            activity.findViewById<EditText>(field.viewId)?.let { it.isAttachedToWindow && it.isEnabled } == true
        } && action(R.string.action_save) != null
        fun waitReady() = await("editable fields and save") { ready() }
        fun screenshot(name: String) {
            System.getProperty("native.qa.preview.dir")?.let { path ->
                settle()
                File(path).mkdirs()
                File(File(path), "$name.png").outputStream().use {
                    assertTrue(frame.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
        }
        override fun close() {
            owner.pause().stop().destroy()
            frame.recycle()
        }
    }

    @Test fun materialExistingRuleProfessionalFieldsSaveRealRoom() =
        exerciseSave(UiDesignEngine.MATERIAL_EXPRESSIVE, false, 390, 820)

    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun miuixDarkNarrowProfessionalFieldsSaveRealRoom() =
        exerciseSave(UiDesignEngine.MIUIX, true, 320, 640)

    private fun exerciseSave(engine: UiDesignEngine, dark: Boolean, w: Int, h: Int) {
        theme(engine, dark)
        val (original, other) = seed()
        Host(original.id, w, h).use { host ->
            host.waitReady()
            assertNotNull(host.activity.findViewById<View>(R.id.compose_root))
            assertTrue(host.edit(ParagraphEditField.SCRIPT) is CodeView)
            assertTrue(host.edit(ParagraphEditField.LIBRARY) is CodeView)
            assertTrue(host.edit(ParagraphEditField.LOGIN_UI) is CodeView)
            assertTrue(host.edit(ParagraphEditField.LOGIN_URL) is CodeView)
            assertEquals(original.script, host.edit(ParagraphEditField.SCRIPT).text.toString())
            host.screenshot("paragraph-editor-actual-$engine-$w")
            val script = host.edit(ParagraphEditField.SCRIPT)
            script.setText("const edited = true;\n")
            script.setSelection(6)
            host.edit(ParagraphEditField.NAME).setText(" edited ")
            host.edit(ParagraphEditField.TIMEOUT).setText("")
            host.settle()
            // Native View remains the same despite recompositions; caret unchanged.
            assertSame(script, host.edit(ParagraphEditField.SCRIPT))
            assertEquals(6, script.selectionStart)
            assertEquals(original, io { appDb.paragraphRuleDao.get(original.id) })
            host.click(R.string.action_save)
            host.await("actual saved row") { io { appDb.paragraphRuleDao.get(original.id)?.name == "edited" } }
            val saved = io { checkNotNull(appDb.paragraphRuleDao.get(original.id)) }
            assertEquals("const edited = true;\n", saved.script)
            assertEquals(3_000L, saved.timeoutMillisecond)
            assertEquals(original.id, saved.id)
            assertEquals(original.order, saved.order)
            assertEquals(original.loginUrl, saved.loginUrl)
            assertEquals(original.loginUi, saved.loginUi)
            assertEquals(original.jsLib, saved.jsLib)
            assertEquals(other, io { appDb.paragraphRuleDao.get(other.id) })
            assertEquals(listOf(BookParagraphRule("fixture://edit-book", original.id, true, 9)),
                io { appDb.paragraphRuleDao.bookRules("fixture://edit-book") })
        }
    }

    @Test fun largeEditorResultAndRecreateKeepExactFieldAndOriginalRoom() {
        theme(UiDesignEngine.MATERIAL_EXPRESSIVE, false)
        val large = "const example = 1;\n".repeat(10_000)
        val (original, other) = seed(large)
        Host(original.id, 390, 820).use { host ->
            host.waitReady()
            val script = host.edit(ParagraphEditField.SCRIPT)
            assertEquals(large, script.text.toString())
            assertTrue(script.requestFocus())
            script.setSelection(70_000)
            host.click(R.string.edit_content)
            val launched = checkNotNull(shadowOf(host.activity).nextStartedActivityForResult)
            assertEquals(CodeEditActivity::class.java.name, launched.intent.component?.className)
            assertNull(launched.intent.getStringExtra("text"))
            val inputKey = checkNotNull(launched.intent.getStringExtra("cacheKey"))
            assertEquals(true, launched.intent.getBooleanExtra("writable", false))
            assertEquals(large, CacheManager.getFromMemory(inputKey))
            assertEquals(70_000, launched.intent.getIntExtra("cursorPosition", -1))
            // A real activity recreation must retain exact pending field and draft;
            // a different focused field after return must not receive the code.
            host.owner.recreate()
            val replacement = large + "\nconst end = 2;"
            val key = "code_edit_result_fixture_large"
            CacheManager.putMemory(key, replacement)
            try {
                assertTrue(host.activity.activityResultRegistry.dispatchResult(launched.requestCode, Activity.RESULT_OK,
                    Intent().putExtra("cacheKey", key).putExtra("cursorPosition", 80_000)))
                host.waitReady()
                assertEquals(replacement, host.edit(ParagraphEditField.SCRIPT).text.toString())
                assertEquals(80_000, host.edit(ParagraphEditField.SCRIPT).selectionStart)
                assertEquals(original.jsLib, host.edit(ParagraphEditField.LIBRARY).text.toString())
                assertNull(CacheManager.getFromMemory(inputKey))
                assertNull(CacheManager.getFromMemory(key))
                assertEquals(original, io { appDb.paragraphRuleDao.get(original.id) })
                host.screenshot("paragraph-editor-large-return")
                host.owner.recreate()
                host.waitReady()
                assertEquals(replacement, host.edit(ParagraphEditField.SCRIPT).text.toString())
                assertEquals(80_000, host.edit(ParagraphEditField.SCRIPT).selectionStart)
                assertEquals(other, io { appDb.paragraphRuleDao.get(other.id) })
                // Leaving without an explicit save never persists the draft.
                host.activity.finish()
                assertEquals(original, io { appDb.paragraphRuleDao.get(original.id) })
            } finally {
                CacheManager.deleteMemory(inputKey)
                CacheManager.deleteMemory(key)
            }
        }
    }

    @Test fun pasteInvalidatesStaleSaveAndKeepsIdentityOrder() {
        theme(UiDesignEngine.MATERIAL_EXPRESSIVE, false)
        val (original, other) = seed()
        Host(original.id, 390, 820).use { host ->
            host.checkpoint("paste test actual host created")
            host.waitReady()
            host.checkpoint("paste test initial fields and save ready")
            val staleSave = checkNotNull(host.action(R.string.action_save))
            val imported = ParagraphRule(id = other.id, name = "clipboard", script = "const imported = 2;",
                jsLib = "let newLib = 3;", order = 99)
            val clip = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clip.setPrimaryClip(ClipData.newPlainText("fixture", GSON.toJson(imported)))
            host.checkpoint("paste test clipboard set")
            host.openMore()
            host.click(R.string.paste_rule)
            host.awaitBindingStarts()
            // Invoke the previously exposed save action before the newly posted binds.
            // The Activity must refuse this stale action, independent of stale semantics.
            host.checkpoint("stale save action begin")
            staleSave()
            host.checkpoint("stale save action returned")
            assertEquals(original, io { appDb.paragraphRuleDao.get(original.id) })
            host.checkpoint("original Room row unchanged during paste")
            host.waitReady()
            assertEquals(imported.script, host.edit(ParagraphEditField.SCRIPT).text.toString())
            assertEquals(imported.jsLib, host.edit(ParagraphEditField.LIBRARY).text.toString())
            host.click(R.string.action_save)
            host.await("clipboard saved to original") { io { appDb.paragraphRuleDao.get(original.id)?.name == imported.name } }
            val saved = checkNotNull(io { appDb.paragraphRuleDao.get(original.id) })
            assertEquals(original.id, saved.id)
            assertEquals(original.order, saved.order)
            assertEquals(imported.script, saved.script)
            assertEquals(other, io { appDb.paragraphRuleDao.get(other.id) })
            host.checkpoint("paste test identity/order/other row passed")
        }
    }

    @Test fun deletedOrChangedRowCannotBeOverwrittenAndLargeRuleReadOnly() {
        theme(UiDesignEngine.MATERIAL_EXPRESSIVE, false)
        val (original, other) = seed()
        Host(original.id, 390, 820).use { host ->
            host.waitReady()
            host.edit(ParagraphEditField.SCRIPT).setText("const stale = false;")
            val concurrent = original.copy(name = "newer", updateTime = 456)
            io { appDb.paragraphRuleDao.update(concurrent) }
            host.click(R.string.action_save)
            host.await("draft remains open after conflict") { host.ready() }
            assertEquals(concurrent, io { appDb.paragraphRuleDao.get(original.id) })
            assertEquals("const stale = false;", host.edit(ParagraphEditField.SCRIPT).text.toString())
            assertEquals(other, io { appDb.paragraphRuleDao.get(other.id) })
        }
        val large = other.copy(script = "x".repeat(4 * 1024 * 1024 + 1))
        assertFalse(ParagraphRuleImportPolicy.isEditable(large))
        io { appDb.paragraphRuleDao.update(large) }
        Host(other.id, 390, 820).use { host ->
            // Devices with smaller CursorWindow limits can refuse this row at
            // load, before the explicit editable-size guard. Both must fail closed.
            host.await("read-only rule closed or visible load failure") {
                host.activity.isFinishing || host.action(R.string.load_error_retry) != null
            }
            assertFalse(host.ready())
            assertNull(host.action(R.string.action_save))
        }
    }
    @Test fun newRuleValidationAndMissingEditorPayloadNeverWriteWrongField() {
        theme(UiDesignEngine.MATERIAL_EXPRESSIVE, false)
        val (original, other) = seed()
        Host(0L, 390, 820).use { host ->
            host.waitReady()
            host.edit(ParagraphEditField.SCRIPT).setText("const newRule = true;")
            host.click(R.string.action_save) // empty name
            assertEquals(listOf(original, other), io { appDb.paragraphRuleDao.all() })
            host.edit(ParagraphEditField.NAME).setText("new")
            val script = host.edit(ParagraphEditField.SCRIPT)
            assertTrue(script.requestFocus())
            script.setSelection(4)
            host.click(R.string.edit_content)
            val launched = checkNotNull(shadowOf(host.activity).nextStartedActivityForResult)
            val input = checkNotNull(launched.intent.getStringExtra("cacheKey"))
            val lost = "code_edit_result_fixture_absent"
            CacheManager.deleteMemory(lost)
            assertTrue(host.activity.activityResultRegistry.dispatchResult(launched.requestCode, Activity.RESULT_OK,
                Intent().putExtra("cacheKey", lost).putExtra("cursorPosition", 0)))
            host.waitReady()
            assertEquals("const newRule = true;", host.edit(ParagraphEditField.SCRIPT).text.toString())
            assertEquals("", host.edit(ParagraphEditField.LIBRARY).text.toString())
            assertNull(CacheManager.getFromMemory(input))
            assertEquals(listOf(original, other), io { appDb.paragraphRuleDao.all() })
            host.click(R.string.action_save)
            host.await("validated new rule appended") { io { appDb.paragraphRuleDao.all().size == 3 } }
            val rows = io { appDb.paragraphRuleDao.all() }
            assertEquals(listOf(original, other), rows.take(2))
            assertEquals("new", rows.last().name)
            assertEquals(other.order + 1, rows.last().order)
            assertEquals("const newRule = true;", rows.last().script)
            assertNotEquals(original.id, rows.last().id)
            assertNotEquals(other.id, rows.last().id)
        }
    }

}
