package io.legado.app.ui.book.read.config

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inspector.WindowInspector
import android.widget.ImageButton
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.model.ReadBook
import io.legado.app.service.AudioPlayService
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.ReadMenuButtonConfig
import io.legado.app.ui.widget.TitleBar
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** R2 ordinary protected return only. No native predictive, real picker, file,
 * settings traversal, moved order, data mutation, credentials or external calls. */
@RunWith(AndroidJUnit4::class)
class ReadMenuProtectedReturnDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val handler = Handler(Looper.getMainLooper())
    private val args = InstrumentationRegistry.getArguments()
    private val adapterField = ReadMenuButtonManageActivity::class.java.getDeclaredField("adapter").apply { isAccessible = true }
    private val rowField = ReadMenuButtonManageActivity::class.java.getDeclaredField("rowIndex").apply { isAccessible = true }
    private val dragField = ReadMenuButtonManageActivity::class.java.getDeclaredField("drag").apply { isAccessible = true }
    private val epochField = ReadMenuButtonManageActivity::class.java.getDeclaredField("dragEpoch").apply { isAccessible = true }
    private fun pending(card: Activity): Boolean {
        val epoch = checkNotNull(epochField.get(card))
        return epoch.javaClass.getDeclaredField("rebindPending").apply { isAccessible = true }.getBoolean(epoch)
    }
    private val modelField = ReadMenuButtonManageActivity::class.java.getDeclaredField("modelReady").apply { isAccessible = true }
    private val dialogsField = ReadMenuButtonManageActivity::class.java.getDeclaredField("dialogs").apply { isAccessible = true }

    private fun <T> main(block: () -> T): T {
        check(Looper.myLooper() != Looper.getMainLooper())
        val task = FutureTask(Callable { block() })
        check(handler.post(task))
        try { return task.get(6, TimeUnit.SECONDS) }
        catch (e: ExecutionException) { throw (e.cause ?: e) }
        finally { handler.removeCallbacks(task); task.cancel(false) }
    }
    private fun await(label: String, check: () -> Boolean) {
        val stop = SystemClock.uptimeMillis() + 15_000L
        while (SystemClock.uptimeMillis() < stop) { if (check()) return; SystemClock.sleep(80) }
        fail("R2 protected route missing: $label")
    }
    private fun owner() {
        assertEquals("io.legado.app.tts.test", ctx.packageName)
        assertEquals(36, Build.VERSION.SDK_INT)
        assertTrue(Build.FINGERPRINT.lowercase().contains("generic") ||
            (Build.FINGERPRINT.startsWith("google/sdk_gphone64_x86_64/") && Build.MODEL.lowercase().contains("sdk")))
        assertTrue(Build.FINGERPRINT.endsWith(":userdebug/dev-keys"))
        assertEquals(ctx.applicationInfo.uid, android.os.Process.myUid())
        assertTrue(ctx.applicationInfo.uid in 10000..19999)
        assertEquals("disposable-emulator-only", args.getString("legadoReadMenuProtectedFixture"))
        val token = checkNotNull(args.getString("legadoReadMenuProtectedOwner"))
        assertTrue(token.matches(Regex("[a-f0-9]{48}")))
        val marker = File(ctx.dataDir, "read-menu-protected-fixture-owner")
        assertTrue(marker.isFile && !Files.isSymbolicLink(marker.toPath()) && marker.length() == 48L &&
            marker.canonicalFile.parentFile == ctx.dataDir.canonicalFile && marker.readText(Charsets.US_ASCII) == token)
    }
    private fun offline() {
        owner()
        val pipe = inst.uiAutomation.executeShellCommandRw("/system/bin/sh")
        try {
            val script = "set -eu\n" +
                "test \"\$(settings get global airplane_mode_on)\" = 1\n" +
                "test -z \"\$(ip -4 route show default)\"\n" +
                "test -z \"\$(ip -6 route show default)\"\n" +
                "printf 'READ_MENU_OFFLINE_OK\\n'\n"
            ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { it.write(script.toByteArray(Charsets.UTF_8)) }
            val task = FutureTask(Callable {
                ParcelFileDescriptor.AutoCloseInputStream(pipe[0]).use { input ->
                    val bytes = ByteArray(64); var n = 0
                    while (n < bytes.size) { val k = input.read(bytes, n, bytes.size - n); if (k < 0) break; if (k > 0) n += k }
                    n < bytes.size && String(bytes, 0, n, Charsets.UTF_8) == "READ_MENU_OFFLINE_OK\n"
                }
            })
            Thread(task, "r2-offline").apply { isDaemon = true; start() }
            assertTrue(task.get(8, TimeUnit.SECONDS))
        } finally { pipe.forEach { runCatching { it.close() } } }
        assertNull(ReadBook.book)
        assertFalse(BaseReadAloudService.isRun)
        assertFalse(AudioPlayService.isRun)
    }
    private fun unchanged() {
        assertNull("no raw layout write", ctx.defaultSharedPreferences.all[PreferKey.readMenuButtonLayout])
        assertEquals(ReadMenuButtonConfig.defaultLayout(), ReadMenuButtonConfig.load(ctx))
        assertTrue("fixture custom DAO stays empty", appDb.readMenuCustomButtonDao.all().isEmpty())
    }
    private fun alive(card: Activity) = !card.isDestroyed && !card.isFinishing
    private fun focused(card: Activity): Boolean = alive(card) && card.hasWindowFocus() &&
        card.window.decorView.isShown && card.window.decorView.isAttachedToWindow
    private fun settled(card: ReadMenuButtonManageActivity) = focused(card) &&
        modelField.getBoolean(card) && dragField.get(card) == null && !pending(card) &&
        card.onBackPressedDispatcher.hasEnabledCallbacks()
    private fun dialogs(card: Activity) = (dialogsField.get(card) as Map<*, *>).size
    private data class Target(val view: View, val windowToken: android.os.IBinder, val rect: Rect)
    private fun target(card: Activity, view: View?): Target? {
        if (!focused(card) || view == null || !view.isAttachedToWindow || !view.isShown || !view.isEnabled) return null
        val token = view.windowToken ?: return null
        if (token != card.window.decorView.windowToken) return null
        val rect = Rect()
        if (!view.getGlobalVisibleRect(rect) || rect.isEmpty || rect.width() < 12 || rect.height() < 12) return null
        // Actual screen coordinates (getGlobalVisibleRect is in root space).
        val root = view.rootView; val offset = IntArray(2); root.getLocationOnScreen(offset)
        rect.offset(offset[0], offset[1])
        return Target(view, token, rect)
    }
    private fun stable(card: Activity, provider: () -> View?): Target {
        var previous: Target? = null; var found: Target? = null
        await("stable actual view") {
            val s = main { target(card, provider()) }; val equal = s != null && s == previous
            previous = s; if (equal) found = s; equal
        }
        val t = checkNotNull(found)
        assertEquals(t, main { target(card, provider()) })
        return t
    }
    private fun nav(card: ReadMenuButtonManageActivity): View? {
        val bar = card.findViewById<TitleBar>(R.id.title_bar).toolbar
        val icon = bar.navigationIcon ?: return null
        return (0 until bar.childCount).map { bar.getChildAt(it) }.filterIsInstance<ImageButton>()
            .singleOrNull { it.drawable === icon && it.isClickable }
    }
    private fun adapterRow(card: ReadMenuButtonManageActivity): List<*> {
        val adapter = checkNotNull(adapterField.get(card))
        assertSame(adapter, card.findViewById<RecyclerView>(R.id.recycler_view).adapter)
        assertEquals(0, rowField.getInt(card))
        return (adapter.javaClass.getDeclaredField("itemList").apply { isAccessible = true }.get(adapter) as List<*>).toList()
    }
    private fun adapterUnchanged(card: ReadMenuButtonManageActivity) = main {
        assertEquals(ReadMenuButtonConfig.defaultLayout().firstRow, adapterRow(card))
    }
    private fun dragTarget(card: ReadMenuButtonManageActivity): View? {
        assertEquals(ReadMenuButtonConfig.defaultLayout().firstRow, adapterRow(card))
        assertEquals(ReadMenuButtonConfig.builtin(ReadMenuButtonConfig.Builtin.SEARCH), adapterRow(card).first())
        val rv = card.findViewById<RecyclerView>(R.id.recycler_view)
        val holder = rv.findViewHolderForAdapterPosition(0) ?: return null
        return holder.itemView.findViewById<TextView>(R.id.tv_name)?.takeIf {
            holder.bindingAdapterPosition == 0 && it.text.toString() == card.getString(R.string.search_content)
        }
    }
    private fun input(down: Long, action: Int, t: Target): Boolean {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, t.rect.exactCenterX(), t.rect.exactCenterY(), 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        return try { inst.uiAutomation.injectInputEvent(event, true) } finally { event.recycle() }
    }
    private fun tap(t: Target) {
        val down = SystemClock.uptimeMillis(); assertTrue(input(down, MotionEvent.ACTION_DOWN, t)); var up = false
        try { SystemClock.sleep(40); assertTrue(input(down, MotionEvent.ACTION_UP, t)); up = true }
        finally { if (!up) input(down, MotionEvent.ACTION_CANCEL, t) }
    }
    private fun back() {
        val down = SystemClock.uptimeMillis()
        fun send(action: Int): Boolean = inst.uiAutomation.injectInputEvent(KeyEvent(down, SystemClock.uptimeMillis(), action,
            KeyEvent.KEYCODE_BACK, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD), true)
        assertTrue(send(KeyEvent.ACTION_DOWN)); assertTrue(send(KeyEvent.ACTION_UP))
    }
    private fun hold(card: ReadMenuButtonManageActivity, backWhileHeld: Boolean) {
        val t = stable(card) { dragTarget(card) }; val down = SystemClock.uptimeMillis()
        assertTrue(input(down, MotionEvent.ACTION_DOWN, t)); var released = false
        try {
            SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 150L)
            await("actual drag owner") { main { focused(card) && dragField.get(card) != null } }
            if (backWhileHeld) {
                back()
                await("Back settled drag without finish") { main { settled(card) } }
                assertTrue(input(down, MotionEvent.ACTION_CANCEL, t))
            } else assertTrue(input(down, MotionEvent.ACTION_UP, t))
            released = true
        } finally { if (!released) input(down, MotionEvent.ACTION_CANCEL, t) }
        await("helper reattached and same activity") { main { settled(card) } }
        unchanged(); adapterUnchanged(card)
    }
    private fun screenshot(dir: File, name: String) {
        owner()
        val bitmap = checkNotNull(inst.uiAutomation.takeScreenshot())
        try { val f = File(dir, "$name.png"); check(!f.exists()); f.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
        finally { bitmap.recycle() }
    }
    @Test fun actualOrdinaryProtectedReturnNoMove() {
        offline(); unchanged()
        val parent = File(ctx.filesDir.canonicalFile, "visual-device-instrumentation")
        assertTrue(!Files.isSymbolicLink(parent.toPath()) && parent.canonicalFile.parentFile == ctx.filesDir.canonicalFile)
        if (!parent.exists()) assertTrue(parent.mkdir())
        val dir = File(parent, "read-menu-protected-r2")
        assertTrue(!dir.exists() && !Files.isSymbolicLink(dir.toPath()) && dir.canonicalFile.parentFile == parent.canonicalFile && dir.mkdir())
        val scenario = ActivityScenario.launch(ReadMenuButtonManageActivity::class.java)
        try {
            lateinit var card: ReadMenuButtonManageActivity
            scenario.onActivity { card = it }
            await("manager ready with protected callback") { main { settled(card) } }
            unchanged(); adapterUnchanged(card); screenshot(dir, "manager-before")
            hold(card, false); screenshot(dir, "no-move-after")
            hold(card, true); screenshot(dir, "drag-back-after")
            tap(stable(card) { card.findViewById<View>(R.id.btn_add) })
            await("owned Add dialog") { main { alive(card) && dialogs(card) == 1 &&
                (dialogsField.get(card) as Map<*, *>).values.singleOrNull().let { d ->
                    val top = (d as? androidx.appcompat.app.AlertDialog)?.window?.decorView
                    top != null && top.hasWindowFocus() && top.isShown && top.isAttachedToWindow &&
                        WindowInspector.getGlobalWindowViews().filter { it.hasWindowFocus() && it.isShown && it.isAttachedToWindow }.singleOrNull() === top
                } && !card.hasWindowFocus() } }
            adapterUnchanged(card); screenshot(dir, "add-dialog")
            back(); await("dialog dismissed, manager retained") { main { settled(card) && dialogs(card) == 0 } }
            unchanged(); adapterUnchanged(card); screenshot(dir, "dialog-back-after")
            tap(stable(card) { nav(card) })
            await("actual toolbar finishes clean manager") { main { card.isFinishing || card.isDestroyed } }
            unchanged()
        } finally { scenario.close() }
        offline(); unchanged(); owner()
        File(dir, "metrics.txt").writeText("READ_MENU_PROTECTED_R2=PASS\n" +
            "ACTUAL_MANAGER_DIRECT_LAUNCH=PASS\nPROTECTED_CALLBACK_ENABLED=PASS\n" +
            "PHYSICAL_LONG_PRESS_NO_MOVE_RELEASE=PASS\nPHYSICAL_LONG_PRESS_BACK_CANCEL_SAME_ACTIVITY=PASS\n" +
            "ACTUAL_OWN_ADD_DIALOG_BACK_RETAINED=PASS\nACTUAL_TOOLBAR_CLEAN_FINISH=PASS\n" +
            "RAW_LAYOUT_ABSENT_DEFAULT_ROWS_UNCHANGED_CUSTOM_DAO_EMPTY=PASS\nACTUAL_FIRST_DEFAULT_ADAPTER_ROW_UNCHANGED=PASS\nOFFLINE_OWNER=PASS\n" +
            "MOVED_ORDER_PICKER_ROTATION_CROSSSTORE_NATIVE_SETTINGS_ROUTE=NOT_EVALUATED\n")
    }
}
