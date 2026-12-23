package io.legado.app

import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.data.AppDatabase
import io.legado.app.data.DatabaseMigrations
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.help.character.BookCharacterIdentityMigrator
import io.legado.app.ui.book.character.BookCharacterManageActivity
import io.legado.app.ui.book.character.KnowledgeImportActivity
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Isolated emulator/device smoke test. Never run on the user's production package. */
@RunWith(AndroidJUnit4::class)
class KnowledgeDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation get() = instrumentation.uiAutomation

    @get:Rule val migrationHelper = MigrationTestHelper(
        instrumentation, AppDatabase::class.java.canonicalName,
        FrameworkSQLiteOpenHelperFactory()
    )

    @Test fun migration115To116RetainsExistingRoleAndAddsKnowledgeTable() {
        migrationHelper.createDatabase("knowledge-migration", 115).apply {
            execSQL("INSERT INTO book_characters(bookUrl,name,speechRouteJson) VALUES(?,?,?)",
                arrayOf("smoke", "原角色", "{\"toneID\":\"preserved\"}"))
            close()
        }
        val db = migrationHelper.runMigrationsAndValidate("knowledge-migration",116,true,
            DatabaseMigrations.MIGRATION_115_116)
        try {
            db.query("SELECT speechRouteJson FROM book_characters WHERE name='原角色'").use {
                assertTrue(it.moveToFirst())
                assertEquals("{\"toneID\":\"preserved\"}",it.getString(0))
            }
            db.execSQL("INSERT INTO knowledge_records(id,kind,scope,payload,updatedAt) VALUES('test','condition','smoke','{}',1)")
            db.query("SELECT count(*) FROM knowledge_records").use { assertTrue(it.moveToFirst()); assertEquals(1,it.getInt(0)) }
        } finally { db.close() }
    }

    @Test fun actualRoleImportUiPreviewConfirmAndUndo() {
        assertEquals("io.legado.app.tts.test",context.packageName)
        val id=UUID.randomUUID().toString()
        val book=Book(bookUrl="knowledge-smoke:$id",name="知识导入验收-$id",author="虚构作者")
        appDb.bookDao.insert(book)
        val key=BookCharacterIdentityMigrator.migrate(book)
        val intent=Intent(context,KnowledgeImportActivity::class.java)
            .putExtra(KnowledgeImportActivity.EXTRA_MODE,"ROLES")
            .putExtra(BookCharacterManageActivity.EXTRA_BOOK_URL,book.bookUrl)
            .putExtra(BookCharacterManageActivity.EXTRA_CHARACTER_BOOK_KEY,key)
        val scenario=ActivityScenario.launch<KnowledgeImportActivity>(intent)
        try {
            awaitText("粘贴文本")
            screenshot("01-source")
            click("粘贴文本")
            val input=waitFor("文本输入框") { it.isEditable }
            val text="""{"roles":[{"id":"a","name":"虚构甲"},{"id":"b","name":"虚构乙"}],"relations":[{"from":"a","to":"b","name":"朋友"}]}"""
            assertTrue("填充真实 Compose 输入框",input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
                Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,text) }))
            click("使用此资料")
            click("识别并预览")
            awaitText("核对与确认")
            assertEquals(0,appDb.bookCharacterDao.characters(key).size)
            screenshot("02-preview")
            click("确认应用")
            awaitText("应用所选变更？")
            click("确认应用")
            awaitText("操作结果")
            assertEquals(2,appDb.bookCharacterDao.characters(key).size)
            assertEquals(1,appDb.bookCharacterDao.relations(key).size)
            screenshot("03-result")
            click("撤销本次操作")
            awaitText("撤销预览")
            screenshot("04-undo")
            click("确认撤销")
            awaitText("撤销所选变更？")
            click("确认撤销")
            awaitText("操作结果")
            assertTrue(appDb.bookCharacterDao.characters(key).isEmpty())
            assertTrue(appDb.bookCharacterDao.relations(key).isEmpty())
            screenshot("05-restored")
        } finally {
            scenario.close()
            // Only the test book is removed, never touch anything outside its unique scope.
            appDb.bookDao.delete(book)
        }
    }

    private fun find(node:AccessibilityNodeInfo?, predicate:(AccessibilityNodeInfo)->Boolean):AccessibilityNodeInfo? {
        if(node==null) return null
        if(predicate(node)) return node
        for(i in 0 until node.childCount) find(node.getChild(i),predicate)?.let { return it }
        return null
    }
    private fun waitFor(label:String,predicate:(AccessibilityNodeInfo)->Boolean):AccessibilityNodeInfo {
        val end=SystemClock.uptimeMillis()+20_000
        while(SystemClock.uptimeMillis()<end) {
            find(automation.rootInActiveWindow,predicate)?.let{return it}
            SystemClock.sleep(250)
        }
        throw AssertionError("找不到界面控件：$label")
    }
    private fun awaitText(label:String)=waitFor(label){ it.text?.toString()==label || it.contentDescription?.toString()==label }
    private fun click(label:String) {
        var node:AccessibilityNodeInfo?=awaitText(label)
        while(node!=null) {
            if(node.isEnabled && node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            node=node.parent
        }
        throw AssertionError("界面控件不可点击：$label")
    }
    private fun screenshot(label:String) {
        instrumentation.waitForIdleSync()
        val bitmap=automation.takeScreenshot() ?: return
        try {
            val dir=File(context.filesDir,"knowledge-ui").apply { mkdirs() }
            File(dir,"$label.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
        } finally { bitmap.recycle() }
    }
}
