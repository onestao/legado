package io.legado.app.ui.book.read.config

import android.app.Activity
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
import android.content.DialogInterface
import android.view.accessibility.AccessibilityNodeInfo
import java.security.MessageDigest
import io.legado.app.utils.GSON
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

/** Future isolated real input gate. No custom DAO mutation or synthetic handler calls. */
@RunWith(AndroidJUnit4::class)
class ReadMenuMovedOrderDeviceTest {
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
        fail("R3 moved route missing: $label")
    }
    private fun owner() {
        assertEquals("io.legado.app.tts.test", ctx.packageName)
        assertEquals(36, Build.VERSION.SDK_INT)
        assertTrue(Build.FINGERPRINT.lowercase().contains("generic") ||
            (Build.FINGERPRINT.startsWith("google/sdk_gphone64_x86_64/") && Build.MODEL.lowercase().contains("sdk")))
        assertTrue(Build.FINGERPRINT.endsWith(":userdebug/dev-keys"))
        assertEquals(ctx.applicationInfo.uid, android.os.Process.myUid())
        assertTrue(ctx.applicationInfo.uid in 10000..19999)
        assertEquals("disposable-emulator-only", args.getString("legadoReadMenuMoveFixture"))
        val token = checkNotNull(args.getString("legadoReadMenuMoveOwner"))
        assertTrue(token.matches(Regex("[a-f0-9]{48}")))
        val marker = File(ctx.dataDir, "read-menu-move-fixture-owner")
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
            Thread(task, "r3-move-offline").apply { isDaemon = true; start() }
            assertTrue(task.get(8, TimeUnit.SECONDS))
        } finally { pipe.forEach { runCatching { it.close() } } }
        assertNull(ReadBook.book)
        assertFalse(BaseReadAloudService.isRun)
        assertFalse(AudioPlayService.isRun)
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

    private val baseline = ReadMenuButtonConfig.defaultLayout()
    private val first = baseline.firstRow[0]
    private val second = baseline.firstRow[1]
    private val moved = baseline.copy(firstRow = listOf(second, first) + baseline.firstRow.drop(2))
    private fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    private fun raw(): String? {
        val prefs = ctx.defaultSharedPreferences
        if (!prefs.contains(PreferKey.readMenuButtonLayout)) return null
        return prefs.getString(PreferKey.readMenuButtonLayout, null) ?: error("unexpected raw layout type")
    }
    private fun canonical(layout: ReadMenuButtonConfig.ButtonLayout): String = GSON.toJson(layout)
    private fun rawHash(value: String?) = digest(if (value == null) "absent" else "present:" + value)
    private fun orderHash(layout: ReadMenuButtonConfig.ButtonLayout): String {
        fun frame(value:String)="${value.length}:$value"
        fun row(refs:List<ReadMenuButtonConfig.ButtonRef>)=frame(refs.size.toString())+refs.joinToString("") { ref ->
            listOf(ref.type,ref.id,ref.titleOverride,ref.iconPath,ref.nightIconPath).joinToString(""){frame(it)}
        }
        return digest(row(layout.firstRow)+row(layout.secondRow))
    }
    private fun daoEmpty() {
        // Strict read-only table inventory. No custom test row insertion or deletion.
        assertTrue(appDb.readMenuCustomButtonDao.all().isEmpty())
        appDb.openHelper.readableDatabase.query("SELECT COUNT(*) FROM read_menu_custom_buttons").use {
            assertTrue(it.moveToFirst()); assertEquals(0L, it.getLong(0))
        }
    }
    private fun checked(expected: ReadMenuButtonConfig.ButtonLayout, expectedRaw: String?) {
        owner()
        assertTrue("raw layout mismatch", expectedRaw == raw())
        assertTrue("typed layout mismatch", expected == ReadMenuButtonConfig.load(ctx))
        daoEmpty()
    }
    @Suppress("UNCHECKED_CAST")
    private fun adapterRow(card: ReadMenuButtonManageActivity, row: Int): List<ReadMenuButtonConfig.ButtonRef> {
        val adapter = checkNotNull(adapterField.get(card))
        assertSame(adapter, card.findViewById<RecyclerView>(R.id.recycler_view).adapter)
        assertEquals(row, rowField.getInt(card))
        return (adapter.javaClass.getDeclaredField("itemList").apply { isAccessible = true }.get(adapter)
            as List<ReadMenuButtonConfig.ButtonRef>).toList()
    }
    private fun rowView(card: ReadMenuButtonManageActivity, index: Int, ref: ReadMenuButtonConfig.ButtonRef): View? {
        if (adapterRow(card, 0).getOrNull(index) != ref) return null
        val rv = card.findViewById<RecyclerView>(R.id.recycler_view)
        val holder = rv.findViewHolderForAdapterPosition(index) ?: return null
        val label = if (ref == first) R.string.search_content else if (ref == second) R.string.auto_next_page else return null
        return holder.itemView.findViewById<TextView>(R.id.tv_name)?.takeIf {
            holder.bindingAdapterPosition == index && it.text.toString() == card.getString(label)
        }
    }
    private fun pointer(down: Long, action: Int, x: Float, y: Float): Boolean {
        val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
        e.source = InputDevice.SOURCE_TOUCHSCREEN
        return try { inst.uiAutomation.injectInputEvent(e, true) } finally { e.recycle() }
    }
    private fun tapAt(rect: Rect) {
        owner()
        val d=SystemClock.uptimeMillis(); val x=rect.exactCenterX();val y=rect.exactCenterY()
        assertTrue(pointer(d, MotionEvent.ACTION_DOWN,x,y))
        var up=false
        try { assertTrue(pointer(d,MotionEvent.ACTION_UP,x,y));up=true }
        finally { if(!up) pointer(d,MotionEvent.ACTION_CANCEL,x,y) }
    }
    private fun tap(t: Target) = tapAt(t.rect)
    private fun back() {
        val down = SystemClock.uptimeMillis()
        for(action in listOf(KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP)) assertTrue(inst.uiAutomation.injectInputEvent(
            KeyEvent(down,SystemClock.uptimeMillis(),action,KeyEvent.KEYCODE_BACK,0,0,-1,0,0,InputDevice.SOURCE_KEYBOARD),true))
    }
    private data class MoveProof(val adapter: String, val rawWhileHeld: String, val saved: String, val rawSaved: String)
    private fun move(card: ReadMenuButtonManageActivity, from: ReadMenuButtonConfig.ButtonLayout,
                     fromRaw: String?, to: ReadMenuButtonConfig.ButtonLayout, settleWithBack: Boolean): MoveProof {
        offline(); checked(from,fromRaw)
        assertEquals(from.firstRow, main { adapterRow(card,0) })
        val a=stable(card){rowView(card,0,from.firstRow[0])}
        val b=stable(card){rowView(card,1,from.firstRow[1])}
        assertEquals(a,main{target(card,rowView(card,0,from.firstRow[0]))})
        assertEquals(b,main{target(card,rowView(card,1,from.firstRow[1]))})
        val x=a.rect.exactCenterX();val y=a.rect.exactCenterY();val by=b.rect.exactCenterY()
        assertTrue(by>y && b.rect.contains(x.toInt(),by.toInt())) // exact downward visible adjacent item
        val down=SystemClock.uptimeMillis();var terminal=false;var lastY=y
        assertTrue(pointer(down,MotionEvent.ACTION_DOWN,x,y))
        try {
            SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong()+150L)
            await("actual drag owner") { main { focused(card) && dragField.get(card)!=null } }
            // Move physically through the two visible row centers, stop once the
            // actual adapter shows the exact expected adjacent permutation.
            for(step in 1..12) {
                lastY=y+(by-y)*step/12
                assertTrue(pointer(down,MotionEvent.ACTION_MOVE,x,lastY))
                val actual=main{adapterRow(card,0)}
                assertTrue(actual==from.firstRow || actual==to.firstRow)
                if(actual==to.firstRow) break
            }
            await("actual displaced adapter while owner live") { main {
                focused(card) && dragField.get(card)!=null && adapterRow(card,0)==to.firstRow
            } }
            checked(from,fromRaw) // actual persisted order still old, adapter differs
            val mid=orderHash(from.copy(firstRow=main{adapterRow(card,0)}))
            val pre=rawHash(raw())
            if(settleWithBack) {
                back()
                await("Back settled moved order while manager retained") { main { settled(card) } }
                assertTrue(pointer(down,MotionEvent.ACTION_CANCEL,x,lastY))
            } else assertTrue(pointer(down,MotionEvent.ACTION_UP,x,lastY))
            terminal=true
            await("exact moved layout retained") { main { settled(card) && adapterRow(card,0)==to.firstRow } }
            checked(to,canonical(to))
            return MoveProof(mid,pre,orderHash(ReadMenuButtonConfig.load(ctx)),rawHash(raw()))
        } finally { if(!terminal) pointer(down,MotionEvent.ACTION_CANCEL,x,lastY) }
    }
    private fun selectRow(card: ReadMenuButtonManageActivity, row:Int, expected:ReadMenuButtonConfig.ButtonLayout) {
        offline()
        tap(stable(card){card.findViewById<View>(if(row==0)R.id.btn_day else R.id.btn_night)})
        await("actual selected row") { main { settled(card) && rowField.getInt(card)==row &&
            adapterRow(card,row)==if(row==0)expected.firstRow else expected.secondRow } }
    }
    private fun uniqueNode(root: AccessibilityNodeInfo, text: String): Rect? {
        val found=root.findAccessibilityNodeInfosByText(text).filter { it.text?.toString()==text && it.isVisibleToUser }
        if(found.size!=1) return null
        return Rect().also { found.single().getBoundsInScreen(it) }.takeUnless{it.isEmpty}
    }
    private fun resetDialog(card: ReadMenuButtonManageActivity): androidx.appcompat.app.AlertDialog {
        offline()
        val description=card.getString(androidx.appcompat.R.string.abc_action_menu_overflow_description)
        fun find(v:View):List<View> = (if(v.contentDescription?.toString()==description && v.isClickable)listOf(v) else emptyList()) +
            if(v is android.view.ViewGroup)(0 until v.childCount).flatMap{find(v.getChildAt(it))}else emptyList()
        tap(stable(card){find(card.findViewById<TitleBar>(R.id.title_bar).toolbar).singleOrNull()})
        val text=card.getString(R.string.reset)
        fun actualPopupTarget():Pair<Int,Rect>? {
            val root=inst.uiAutomation.rootInActiveWindow ?: return null
            if(root.packageName?.toString()!=ctx.packageName || !root.isVisibleToUser) return null
            if(!main { alive(card) && !card.hasWindowFocus() && dialogs(card)==0 }) return null
            val rect=uniqueNode(root,text) ?: return null
            return root.windowId to rect
        }
        var previous:Pair<Int,Rect>?=null
        var chosen:Pair<Int,Rect>?=null
        await("stable exact app overflow reset item") {
            val current=actualPopupTarget()
            val same=current!=null&&current==previous
            previous=current;if(same)chosen=current
            same
        }
        offline();assertEquals(chosen,actualPopupTarget());tapAt(checkNotNull(chosen).second)
        var dialog:androidx.appcompat.app.AlertDialog?=null
        await("exact owned reset modal") { main {
            dialog=(dialogsField.get(card) as Map<*,*>).values.singleOrNull() as? androidx.appcompat.app.AlertDialog
            val top=dialog?.window?.decorView
            top!=null && top.hasWindowFocus() && top.isAttachedToWindow && top.isShown &&
                WindowInspector.getGlobalWindowViews().filter{it.hasWindowFocus()&&it.isShown&&it.isAttachedToWindow}.singleOrNull()===top
        } }
        return checkNotNull(dialog)
    }
    private fun dialogAction(card: ReadMenuButtonManageActivity, d:androidx.appcompat.app.AlertDialog, positive:Boolean) {
        offline()
        fun liveBounds()=main {
            assertSame(d,(dialogsField.get(card) as Map<*,*>).values.singleOrNull())
            val top=checkNotNull(d.window?.decorView)
            assertTrue(top.hasWindowFocus() && top.isShown && top.isAttachedToWindow)
            assertSame(top,WindowInspector.getGlobalWindowViews().filter{it.hasWindowFocus()&&it.isShown&&it.isAttachedToWindow}.singleOrNull())
            val button=d.getButton(if(positive)DialogInterface.BUTTON_POSITIVE else DialogInterface.BUTTON_NEGATIVE)
            assertTrue(button.isShown&&button.isEnabled&&button.windowToken==top.windowToken)
            val location=IntArray(2);button.getLocationOnScreen(location)
            Rect(location[0],location[1],location[0]+button.width,location[1]+button.height).also {assertFalse(it.isEmpty)}
        }
        val bounds=liveBounds()
        offline();assertEquals(bounds,liveBounds());tapAt(bounds)
        await("actual modal choice dismissed") {main{settled(card)&&dialogs(card)==0}}
    }
    @Test fun actualMovedOrderAndRecreation() {
        offline()
        assertTrue("synthetic pristine raw layout only",raw()==null)
        assertEquals(ReadMenuButtonConfig.builtin(ReadMenuButtonConfig.Builtin.SEARCH),first)
        assertEquals(ReadMenuButtonConfig.builtin(ReadMenuButtonConfig.Builtin.AUTO_PAGE),second)
        checked(baseline,null)
        val initialRaw=rawHash(raw());val baselineHash=orderHash(ReadMenuButtonConfig.load(ctx));val moveHash=orderHash(moved)
        val dir=File(ctx.filesDir,"read-menu-move-r3-evidence")
        assertTrue(!dir.exists()&&!Files.isSymbolicLink(dir.toPath())&&dir.canonicalFile.parentFile==ctx.filesDir.canonicalFile)
        assertTrue(dir.mkdir())
        val scenario=ActivityScenario.launch(ReadMenuButtonManageActivity::class.java)
        var admittedRaw:String?=null
        var complete=false
        lateinit var forward:MoveProof
        lateinit var reverse:MoveProof
        lateinit var repeated:MoveProof
        lateinit var recreated:String
        lateinit var canceled:String
        lateinit var confirmed:String
        try {
            lateinit var card:ReadMenuButtonManageActivity
            scenario.onActivity{card=it};await("fresh row ready"){main{settled(card)}}
            checked(baseline,null)
            val firstMid=move(card,baseline,null,moved,false);assertEquals(moveHash,firstMid.adapter)
            forward=firstMid
            admittedRaw=canonical(moved)
            val reverseMid=move(card,moved,admittedRaw,baseline,true);assertEquals(baselineHash,reverseMid.adapter)
            reverse=reverseMid
            admittedRaw=canonical(baseline)
            val againMid=move(card,baseline,admittedRaw,moved,false);assertEquals(moveHash,againMid.adapter)
            repeated=againMid
            admittedRaw=canonical(moved)
            selectRow(card,1,moved)
            val old=card
            offline();scenario.recreate()
            scenario.onActivity{card=it}
            assertNotSame(old,card)
            await("new activity exact restored row"){main{old.isDestroyed&&settled(card)&&rowField.getInt(card)==1&&adapterRow(card,1)==moved.secondRow}}
            checked(moved,admittedRaw)
            recreated=orderHash(ReadMenuButtonConfig.load(ctx))
            selectRow(card,0,moved)
            val cancel=resetDialog(card);checked(moved,admittedRaw)
            dialogAction(card,cancel,false);checked(moved,admittedRaw)
            canceled=orderHash(ReadMenuButtonConfig.load(ctx))
            assertEquals(moved.firstRow,main{adapterRow(card,0)})
            val yes=resetDialog(card);checked(moved,admittedRaw)
            dialogAction(card,yes,true);checked(baseline,canonical(baseline))
            admittedRaw=canonical(baseline)
            confirmed=orderHash(ReadMenuButtonConfig.load(ctx))
            assertEquals(baseline.firstRow,main{adapterRow(card,0)})
            complete=true
        } finally {
            scenario.close()
            // No broad reset, only the exact last admitted raw value following
            // successful UI reset and closed Activity, with owned empty DAO.
            // On interrupted/unknown stage quarantine guest; never pretend clean.
            if(complete) {
                offline();checked(baseline,admittedRaw)
                assertTrue(ctx.defaultSharedPreferences.edit().remove(PreferKey.readMenuButtonLayout).commit())
                checked(baseline,null)
            }
        }
        offline();checked(baseline,null)
        val nonce=checkNotNull(args.getString("legadoReadMenuMoveOwner"))
        File(dir,"metrics.txt").writeText(
            "READ_MENU_MOVE_R3=PASS\nOWNER_SHA256=${digest(nonce)}\n" +
            "BASE_ORDER_SHA256=$baselineHash\nMOVE_INTERMEDIATE_SHA256=${forward.adapter}\nMOVE_SAVED_SHA256=${forward.saved}\n" +
            "MOVE_HELD_RAW_SHA256=${forward.rawWhileHeld}\nMOVE_RAW_SAVED_SHA256=${forward.rawSaved}\n" +
            "REVERSE_INTERMEDIATE_SHA256=${reverse.adapter}\nREVERSE_SAVED_SHA256=${reverse.saved}\nREVERSE_HELD_RAW_SHA256=${reverse.rawWhileHeld}\nREVERSE_RAW_SAVED_SHA256=${reverse.rawSaved}\n" +
            "REPEAT_INTERMEDIATE_SHA256=${repeated.adapter}\nREPEAT_SAVED_SHA256=${repeated.saved}\nREPEAT_HELD_RAW_SHA256=${repeated.rawWhileHeld}\nREPEAT_RAW_SAVED_SHA256=${repeated.rawSaved}\n" +
            "RECREATE_SAVED_SHA256=$recreated\nCANCEL_SAVED_SHA256=$canceled\nCONFIRM_SAVED_SHA256=$confirmed\n" +
            "RAW_BEFORE_SHA256=$initialRaw\nRAW_AFTER_SHA256=${rawHash(raw())}\nDAO_BEFORE_COUNT=0\nDAO_AFTER_COUNT=0\n" +
            "TARGET_IDS=search,autoPage\nPHYSICAL_MOVED_RELEASE=PASS\nPHYSICAL_MOVED_BACK_SETTLES=PASS\n" +
            "DISTINCT_ACTIVITY_RECREATION_ROW_1=PASS\nRESET_NEGATIVE_POSITIVE=PASS\n" +
            "CUSTOM_CROSSSTORE_ROTATION_NATIVE_ACTIVE_DRAG_RECREATE=NOT_EVALUATED\n")
    }
}
