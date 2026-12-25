package io.legado.app.ui.config

import android.app.Application
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import splitties.init.injectAsAppCtx
import java.time.Duration
import java.io.File
import java.util.IdentityHashMap
import androidx.fragment.app.DialogFragment

/** Actual Activity, existing real popup, persistent order/default. No HTTP or user data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE, qualifiers = "w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeAiProviderDefaultManagementTest {
    @Test fun materialActualDefaultAndOrder() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE)
    @Test fun materialActualMultiModelChoice() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE, multiModel = true)
    @Config(qualifiers = "w390dp-h844dp-night-mdpi")
    @Test fun miuixActualDefaultAndOrder() = verify(UiDesignEngine.MIUIX)

    private fun verify(engine: UiDesignEngine, multiModel: Boolean = false) {
        // Ordinary resource-free JVM runs are not this gate; dedicated native CI must set true.
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        val app = RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val info = checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if (info.signatures.isNullOrEmpty()) info.signatures = arrayOf(Signature(byteArrayOf(1,2,3,4)))
        @Suppress("DEPRECATION")
        assertTrue(!app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_SIGNATURES).signatures.isNullOrEmpty())
        val prefs = app.defaultSharedPreferences
        prefs.edit().clear().commit()
        AppConfig.isEInkMode = false
        AppConfig.themeMode = if (engine == UiDesignEngine.MIUIX) "2" else "1"
        UiDesignPreferences.write(app, UiDesignSettings(engine=engine,colorMode=UiDesignColorMode.SEED,
            seedArgb=0xff983b42.toInt(),uiFontScale=10))
        AppConfig.aiProviderList = listOf(AiProviderConfig("a","FixtureA","https://a.invalid/v1"),
            AiProviderConfig("b","FixtureB","https://b.invalid/v1"), AiProviderConfig("c","FixtureC","https://c.invalid/v1"))
        AppConfig.aiModelConfigList = listOf(AiModelConfig("a1","a","alpha"), AiModelConfig("b1","b","beta")) +
            if (multiModel) listOf(AiModelConfig("b2","b","beta-2")) else emptyList()
        val wantedModel = if (multiModel) "b2" else "b1"
        AppConfig.aiAskModelId = "a1"
        val owner = Robolectric.buildActivity(AiProviderManageActivity::class.java).setup()
        var root = owner.get().window.decorView
        val frame = Bitmap.createBitmap(390,844,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frame)
        var windowTransitionPending = false
        val drawnGeometry = IdentityHashMap<View, Pair<Int,Int>>()
        fun checkpoint(step: String) {
            println("AI-PROVIDER-NATIVE ${engine.name} $step")
            System.out.flush()
        }
        fun draw(v: View, force: Boolean = true, requested: Boolean = false) {
            if (v.isAttachedToWindow && v.width > 0 && v.height > 0) {
                val geometry = v.width to v.height
                if (force || requested || drawnGeometry[v] != geometry) {
                    frame.eraseColor(android.graphics.Color.TRANSPARENT); v.draw(canvas)
                    drawnGeometry[v] = geometry
                }
            }
        }
        fun windows(): List<View> {
            val type = Class.forName("android.view.WindowManagerGlobal")
            val global = type.getMethod("getInstance").invoke(null)
            return (type.getDeclaredField("mViews").apply { isAccessible = true }.get(global) as List<*>).filterIsInstance<View>()
        }
        fun pump(trace: Boolean = false, refresh: Boolean = true) {
            fun step(name: String, action: ()->Unit) {
                if(trace) checkpoint("$name begin")
                action()
                if(trace) checkpoint("$name end")
            }
            val manager = owner.get().supportFragmentManager
            step("snapshot") { Snapshot.sendApplyNotifications() }
            val looper = shadowOf(Looper.getMainLooper())
            // Modal work may schedule layout before *either* its PopupLayout or
            // DialogFragment is attached. Mark transition at the actual click.
            val modal = windowTransitionPending || manager.fragments.any { it is DialogFragment && it.dialog?.isShowing == true } ||
                windows().any { it.javaClass.name == "androidx.compose.ui.window.PopupLayout" }
            step(if(modal) "modal single task" else "normal frame") {
                if(modal) looper.runOneTask() else looper.idleFor(Duration.ofMillis(16))
            }
            step("fragment transactions") { manager.executePendingTransactions() }
            val rootRequested = root.isLayoutRequested
            step("root layout") {
                root.measure(View.MeasureSpec.makeMeasureSpec(390,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(844,View.MeasureSpec.EXACTLY))
                root.layout(0,0,390,844)
            }
            step("root draw") { draw(root,!modal || refresh,rootRequested) }
            step("dialog layout/draw") {
                manager.fragments.filterIsInstance<DialogFragment>().filter { it.dialog?.isShowing == true }.forEach {
                    it.dialog?.window?.decorView?.takeIf(View::isAttachedToWindow)?.let { dialog ->
                        val requested = dialog.isLayoutRequested
                        dialog.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(760,View.MeasureSpec.AT_MOST))
                        dialog.layout(0,0,dialog.measuredWidth,dialog.measuredHeight)
                        draw(dialog,refresh,requested)
                    }
                }
            }
            step("popup draw") {
                val popups = windows().filter { it.javaClass.name == "androidx.compose.ui.window.PopupLayout" }
                popups.forEach { draw(it,refresh,it.isLayoutRequested) }
                val dialogs = manager.fragments.filterIsInstance<DialogFragment>().mapNotNull { it.dialog?.window?.decorView }
                drawnGeometry.keys.retainAll((listOf(root)+dialogs+popups).toSet())
            }
            step("final snapshot") { Snapshot.sendApplyNotifications() }
        }
        fun roots(v: View): List<ViewRootForTest> = if (v is ViewRootForTest) listOf(v)
            else if (v is ViewGroup) (0 until v.childCount).flatMap { roots(v.getChildAt(it)) } else emptyList()
        fun nodes(merged: Boolean = true) = (roots(root) + windows().flatMap(::roots) +
            owner.get().supportFragmentManager.fragments.filterIsInstance<DialogFragment>()
                .mapNotNull { it.dialog?.window?.decorView?.takeIf(View::isAttachedToWindow) }.flatMap(::roots)).distinct()
            .flatMap { it.semanticsOwner.getAllSemanticsNodes(merged) }
        fun tagged(tag: String) = nodes(false).firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
        fun orderOnScreen(): List<String> = listOf("a","b","c").mapNotNull { id ->
            tagged("ai-provider-row-$id")?.let { id to it.boundsInRoot.top }
        }.sortedBy { it.second }.map { it.first }
        fun search(query: String) {
            val field = checkNotNull(nodes().firstOrNull { SemanticsActions.SetText in it.config })
            assertTrue(checkNotNull(field.config.getOrNull(SemanticsActions.SetText)?.action)(AnnotatedString(query)))
        }
        fun realDragUp(fromId: String, toId: String) {
            val from = checkNotNull(tagged("ai-provider-drag-$fromId")).boundsInRoot
            val to = checkNotNull(tagged("ai-provider-drag-$toId")).boundsInRoot
            val composeRoot = roots(root).first() as View
            assertTrue(from.width >= 47f && from.height >= 47f && to.top < from.top)
            val downTime = SystemClock.uptimeMillis()
            fun send(action: Int, x: Float, y: Float) {
                val event = MotionEvent.obtain(downTime,SystemClock.uptimeMillis(),action,x,y,0)
                try { composeRoot.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            send(MotionEvent.ACTION_DOWN, from.center.x, from.center.y)
            repeat(8) { step ->
                val f = (step+1)/8f
                send(MotionEvent.ACTION_MOVE, from.center.x, from.center.y + (to.center.y-to.height/4-from.center.y)*f)
                pump()
            }
            send(MotionEvent.ACTION_UP,to.center.x,to.center.y-to.height/4)
        }
        fun await(label: String, finishTransition: Boolean = true, ready: ()->Boolean) {
            checkpoint("await $label begin")
            repeat(420) { iteration ->
                val trace = iteration == 0 || iteration % 50 == 0
                pump(trace,refresh=iteration%8==0)
                if(trace) checkpoint("condition $label begin $iteration")
                val reached = ready()
                if(trace) checkpoint("condition $label end $iteration")
                if(reached) {
                    if(finishTransition) windowTransitionPending = false
                    checkpoint("await $label passed")
                    return
                }
                Thread.sleep(3)
            }
            fail("Missing actual $label; ${nodes().map { it.config.toString() }}")
        }
        fun clickMore(name: String) {
            fun action() = nodes().firstOrNull { SemanticsActions.OnClick in it.config &&
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { desc -> desc.startsWith("$name ·") } == true }
            await("fixture more anchor") { action() != null }
            windowTransitionPending = true
            checkpoint("click more begin")
            assertTrue(checkNotNull(action()!!.config.getOrNull(SemanticsActions.OnClick)?.action)())
            checkpoint("click more end")
        }
        fun choose(res: Int, opensDialog: Boolean = false) {
            val label = app.getString(res)
            fun action() = nodes().firstOrNull { SemanticsActions.OnClick in it.config &&
                it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == label } == true }
            // The resource IDs and labels are fixed fixture actions, not account data.
            await("menu item",finishTransition=false) { action() != null }
            windowTransitionPending = true
            checkpoint("choose menu begin")
            assertTrue(checkNotNull(action()!!.config.getOrNull(SemanticsActions.OnClick)?.action)())
            checkpoint("choose menu end")
            await("closed menu",finishTransition=!opensDialog) { windows().none { it.javaClass.name == "androidx.compose.ui.window.PopupLayout" } }
        }
        fun dialogsShowing() = owner.get().supportFragmentManager.fragments.any { it is DialogFragment && it.dialog?.isShowing == true }
        fun capture(label: String) {
            val output = System.getProperty("native.qa.preview.dir") ?: return
            pump(); draw(root)
            val dir = File(output).apply { mkdirs() }
            File(dir,"ai-provider-$label-${engine.name}-$multiModel.png").outputStream().use {
                assertTrue(frame.compress(Bitmap.CompressFormat.PNG,100,it))
            }
        }
        try {
            clickMore("FixtureB"); choose(R.string.ai_set_default_provider,opensDialog=multiModel)
            if (multiModel) {
                fun choice() = nodes().firstOrNull { SemanticsActions.OnClick in it.config &&
                    it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == "beta-2" } == true }
                await("actual B model choice") { choice() != null }
                assertEquals("a1", AppConfig.aiCurrentModelId)
                windowTransitionPending = true
                checkpoint("choose actual model begin")
                assertTrue(checkNotNull(choice()!!.config.getOrNull(SemanticsActions.OnClick)?.action)())
                checkpoint("choose actual model end")
            }
            await("default B") { AppConfig.aiCurrentModelId == wantedModel && !dialogsShowing() }
            capture("default")
            assertEquals("a1", AppConfig.aiAskModelId)
            clickMore("FixtureB"); choose(R.string.move_up)
            await("B first") { AppConfig.aiProviderList.map { it.id } == listOf("b","a","c") }
            clickMore("FixtureB"); choose(R.string.move_down)
            await("B second") { AppConfig.aiProviderList.map { it.id } == listOf("a","b","c") }
            assertEquals("b", AppConfig.aiCurrentProviderId)
            assertEquals("a1", AppConfig.aiAskModelId)
            await("visible ordered rows") { orderOnScreen() == listOf("a","b","c") }
            search("FixtureB")
            await("only B matching") { orderOnScreen() == listOf("b") && tagged("ai-provider-drag-b") == null }
            clickMore("FixtureB")
            val edit = app.getString(R.string.edit)
            await("filtered menu") { nodes().any { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == edit } == true } }
            val moveLabels = setOf(app.getString(R.string.move_up), app.getString(R.string.move_down))
            assertFalse(nodes().any { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text in moveLabels } == true })
            // Actual Back dismissal before clearing search; no data mutation.
            val popup = checkNotNull(windows().firstOrNull { it.javaClass.name == "androidx.compose.ui.window.PopupLayout" })
            windowTransitionPending = true
            checkpoint("popup Back begin")
            val down = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK)
            val up = android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK)
            popup.dispatchKeyEvent(down); popup.dispatchKeyEvent(up)
            checkpoint("popup Back end")
            // The focusable popup receives Back before the parent Activity.
            await("filtered popup dismissed") { windows().none { it.javaClass.name == "androidx.compose.ui.window.PopupLayout" } }
            assertFalse(owner.get().isFinishing)
            search("")
            await("all visible draggable") { orderOnScreen() == listOf("a","b","c") && tagged("ai-provider-drag-b") != null }
            realDragUp("b", "a")
            await("drag persisted") { AppConfig.aiProviderList.map { it.id } == listOf("b","a","c") }
            owner.recreate()
            root = owner.get().window.decorView
            drawnGeometry.clear()
            await("restored visible order") { orderOnScreen() == listOf("b","a","c") }
            assertEquals(wantedModel, AppConfig.aiCurrentModelId)
            capture("restored-order")
            val beforeProviders = AppConfig.aiProviderList
            val beforeModels = AppConfig.aiModelConfigList
            val beforePrefs = prefs.all.toMap()
            clickMore("FixtureA"); choose(R.string.delete,opensDialog=true)
            val warning = aiModelDeletionMessage(app, listOf(io.legado.app.constant.PreferKey.aiAskModelId)).trim()
            assertTrue(warning.isNotBlank())
            await("affected route warning") { dialogsShowing() && nodes(false).any { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text.contains(warning) } == true
            } }
            val cancelLabel = app.getString(R.string.cancel)
            fun cancel() = nodes().firstOrNull { SemanticsActions.OnClick in it.config &&
                it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == cancelLabel } == true }
            await("cancel destructive dialog") { cancel() != null }
            windowTransitionPending = true
            checkpoint("cancel delete begin")
            assertTrue(checkNotNull(cancel()!!.config.getOrNull(SemanticsActions.OnClick)?.action)())
            checkpoint("cancel delete end")
            await("delete dialog dismissed") { !dialogsShowing() }
            assertEquals(beforeProviders,AppConfig.aiProviderList)
            assertEquals(beforeModels,AppConfig.aiModelConfigList)
            // Only AI route/persistence keys, independent of unrelated Activity state.
            assertEquals(beforePrefs.filterKeys { it.startsWith("ai") },prefs.all.filterKeys { it.startsWith("ai") })
            clickMore("FixtureA"); choose(R.string.delete,opensDialog=true)
            await("confirmed route warning") { dialogsShowing() && nodes(false).any { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text.contains(warning) } == true
            } }
            val deleteLabel = app.getString(R.string.delete)
            fun confirm() = nodes().firstOrNull { SemanticsActions.OnClick in it.config &&
                it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == deleteLabel } == true }
            await("confirm destructive dialog") { confirm() != null }
            windowTransitionPending = true
            checkpoint("confirm delete begin")
            assertTrue(checkNotNull(confirm()!!.config.getOrNull(SemanticsActions.OnClick)?.action)())
            checkpoint("confirm delete end")
            await("confirmed removal") { !dialogsShowing() && AppConfig.aiProviderList.none { it.id == "a" } }
            assertEquals(beforeProviders.filterNot { it.id == "a" },AppConfig.aiProviderList)
            assertEquals(beforeModels.filterNot { it.providerId == "a" },AppConfig.aiModelConfigList)
            assertEquals(wantedModel,AppConfig.aiCurrentModelId)
            assertEquals(wantedModel,AppConfig.aiAskModelId)
            assertEquals(AppConfig.AI_FOLLOW_DEFAULT,prefs.getString(io.legado.app.constant.PreferKey.aiAskModelId,null))
        } finally {
            frame.recycle()
            owner.pause().stop().destroy()
        }
    }
}
