package io.legado.app.help.storage

import android.app.Application
import androidx.room.Room
import cn.hutool.crypto.symmetric.AES
import io.legado.app.constant.PreferKey
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookParagraphRule
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.ParagraphRule
import io.legado.app.data.entities.ParagraphRuleVar
import io.legado.app.data.entities.ReadMenuCustomButton
import io.legado.app.data.entities.Cache
import io.legado.app.ui.book.read.ReadMenuButtonConfig
import io.legado.app.utils.GSON
import io.legado.app.utils.defaultSharedPreferences
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import splitties.init.injectAsAppCtx
import java.io.File
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
class RestoreExecutableRulesTest {
    private fun db()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),AppDatabase::class.java).allowMainThreadQueries().build()
    private val aes=AES("0123456789abcdef".encodeToByteArray())
    private val encrypt:(String)->String={aes.encryptBase64(it)}
    private val decrypt:(String)->String={aes.decryptStr(it)}
    @Test fun actualTwoRoomDefinitionsRemainInertRuntimeRequiresBothAndOldIdsNeverRevive(){
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val old=db();val target=db()
        val root=createTempDirectory("exec-restore").toFile()
        val dir=File(root,"archive").apply{mkdirs()};val q=File(root,"pending")
        try {
            MockWebServer().use{server->
                val src=BookSource(bookSourceUrl=server.url("/source").toString(),bookSourceName="Synthetic")
                val book=Book(bookUrl=server.url("/book").toString(),origin=src.bookSourceUrl,name="Fixture",author="A")
                old.bookSourceDao.insert(src);target.bookSourceDao.insert(src)
                old.bookDao.insert(book);target.bookDao.insert(book)
                File(dir,"bookshelf.json").writeText(GSON.toJson(listOf(book)))
                val rule=ParagraphRule(id=11,name="Archived rule",script="java.put('never','run');")
                val button=ReadMenuCustomButton(id=11,name="Archived menu",script="java.put('never','run button');")
                old.paragraphRuleDao.insert(rule);old.readMenuCustomButtonDao.insert(button)
                old.paragraphRuleDao.insertBookRule(BookParagraphRule(book.bookUrl,rule.id,true))
                old.paragraphRuleDao.putVar(ParagraphRuleVar(rule.id,"token","synthetic-private-parameter"))
                val local=ParagraphRule(id=11,name="Local rule",script="local script")
                val localButton=ReadMenuCustomButton(id=11,name="Local button",script="local button")
                target.paragraphRuleDao.insert(local);target.readMenuCustomButtonDao.insert(localButton)
                target.paragraphRuleDao.insertBookRule(BookParagraphRule(book.bookUrl,11,true))
                target.paragraphRuleDao.putVar(ParagraphRuleVar(11,"token","keep-local"))
                target.cacheDao.insert(Cache("v_paragraph_rule_99_old","orphan",0),Cache("v_read_menu_button_100_old","orphan",0),
                    Cache("loginHeader_paragraph_rule_111","orphan-header-not-portable",0))
                ExtendedFeatureBackup.exportAll(old,dir,encrypt,decrypt)
                val layout=ReadMenuButtonConfig.ButtonLayout(listOf(ReadMenuButtonConfig.ButtonRef("custom","11")),emptyList())
                RestoreExecutableRules.export(dir,RestoreExecutableRules.LAYOUT_V1,GSON.toJsonTree(GSON.toJson(layout)),encrypt,decrypt)
                val runtime=SourceRuntimeBackup(version=2,items=listOf(
                    SourceRuntimeBackupItem("paragraphRule","paragraph_rule_11",mapOf("token" to "private-login"),null,mapOf("test" to "mapped")),
                    SourceRuntimeBackupItem("readMenuButton","read_menu_button_11",null,"menu-private",mapOf("test" to "mapped"))))
                RestoreExecutableRules.export(dir,RestoreExecutableRules.RUNTIME_V2,GSON.toJsonTree(runtime),encrypt,decrypt)
                assertFalse(File(dir,ExtendedFeatureBackup.PARAGRAPH_RULES_FILE).exists())
                assertFalse(File(dir,RestoreExecutableRules.PARAGRAPH_V1).readText().contains("synthetic-private-parameter"))
                assertTrue(decrypt(File(dir,RestoreExecutableRules.PARAGRAPH_V1).readText()).contains("synthetic-private-parameter"))
                assertFalse(File(dir,RestoreExecutableRules.RUNTIME_V2).readText().contains("private-login"))
                val proof=RestoreSourceApproval.Result(RestoreIdentityPlan.HttpMapping(),setOf(src.bookSourceUrl),emptySet(),
                    emptySet(),emptySet(),emptySet(),mapOf(src.bookSourceUrl to RestoreSourceApproval.contract(src)),
                    emptyMap(),emptySet(),true,"f".repeat(64))
                val knowledge=RestoreKnowledgeReferences.Result(emptySet(),emptyMap(),emptyMap(),emptySet(),mapOf(book.bookUrl to book.bookUrl),0)
                val prefs=linkedMapOf<String,Any?>()
                fun restore(exec:Boolean,rt:Boolean)=RestoreExecutableRules.restore(target,dir,q,proof,knowledge,exec,rt,prefs.toMap(),
                    encrypt,decrypt,{prefs.toMap()},{expected,value->
                        if(prefs[PreferKey.readMenuButtonLayout]!=expected)false else {prefs[PreferKey.readMenuButtonLayout]=GSON.toJson(value);true}
                    },{false})
                val preview=RestoreExecutableRules.preview(target,dir,proof.archiveDigest,prefs,decrypt,{null})
                assertTrue(preview.executablePresent&&preview.executableValid&&preview.runtimePresent&&preview.runtimeValid)
                assertNotEquals(preview.executableToken,preview.runtimeToken)
                assertTrue(restore(false,true).pendingFiles.isNotEmpty())
                assertEquals(1,target.paragraphRuleDao.all().size)
                val first=restore(true,false)
                val ruleId=checkNotNull(first.paragraphs[11]).targetId
                val buttonId=checkNotNull(first.buttons[11]).targetId
                assertTrue(ruleId>111);assertTrue(buttonId>100)
                assertEquals(local,target.paragraphRuleDao.get(11));assertEquals(localButton,target.readMenuCustomButtonDao.get(11))
                assertEquals("keep-local",target.paragraphRuleDao.varValue(11,"token"))
                assertNull(target.paragraphRuleDao.varValue(ruleId,"token"))
                assertEquals(listOf(11L),target.paragraphRuleDao.enabledRuleIdsForBook(book.bookUrl))
                assertFalse(target.paragraphRuleDao.bookRules(book.bookUrl).single{it.ruleId==ruleId}.enabled)
                assertFalse(prefs.containsKey(PreferKey.readMenuButtonLayout))
                val again=restore(true,true)
                assertEquals(ruleId,again.paragraphs[11]?.targetId);assertEquals(buttonId,again.buttons[11]?.targetId)
                assertTrue(again.buttons[11]?.inserted==true) // same archive must not activate new button on retry
                assertFalse(prefs.containsKey(PreferKey.readMenuButtonLayout))
                assertEquals("synthetic-private-parameter",target.paragraphRuleDao.varValue(ruleId,"token"))
                val input=checkNotNull(RestoreExecutableRules.loadRuntime(dir,decrypt).snapshot)
                assertFalse(RestoreMappedReferences.restoreRuntime(target,input,proof,emptyMap(),emptyMap(),encrypt,decrypt,{null},{},q,encrypt,decrypt))
                assertNull(target.cacheDao.get("v_paragraph_rule_${ruleId}_test"))
                assertTrue(RestoreMappedReferences.restoreRuntime(target,input,proof,again.paragraphs,again.buttons,
                    encrypt,decrypt,{null},{},q,encrypt,decrypt))
                assertEquals("mapped",target.cacheDao.get("v_paragraph_rule_${ruleId}_test")?.value)
                assertEquals("menu-private",target.cacheDao.get("sourceVariable_read_menu_button_$buttonId")?.value)
                target.cacheDao.delete("v_paragraph_rule_${ruleId}_test")
                assertFalse(RestoreMappedReferences.restoreRuntime(target,input,proof,again.paragraphs,again.buttons,
                    encrypt,decrypt,{null},{},q,encrypt,decrypt))
                assertNull(target.cacheDao.get("v_paragraph_rule_${ruleId}_test"))
                target.paragraphRuleDao.deleteWithRelations(checkNotNull(target.paragraphRuleDao.get(ruleId)))
                target.readMenuCustomButtonDao.delete(checkNotNull(target.readMenuCustomButtonDao.get(buttonId)))
                val retry=restore(true,true)
                assertNull(retry.paragraphs[11]);assertNull(retry.buttons[11])
                assertEquals(1,target.paragraphRuleDao.all().size);assertEquals(1,target.readMenuCustomButtonDao.all().size)
                assertEquals(0,server.requestCount)
            }
        }finally{old.close();target.close();root.deleteRecursively()}
    }
    @Test fun realLayoutWriterAndMarkerFailureRollbackDoNotOverwriteUser(){
        val app=RuntimeEnvironment.getApplication();app.injectAsAppCtx()
        val target=db();val root=createTempDirectory("exec-layout").toFile()
        val dir=File(root,"archive").apply{mkdirs()};val q=File(root,"pending")
        val proof=RestoreSourceApproval.Result(RestoreIdentityPlan.HttpMapping(),emptySet(),emptySet(),emptySet(),emptySet(),
            emptySet(),emptyMap(),emptyMap(),emptySet(),true,"a".repeat(64))
        val knowledge=RestoreKnowledgeReferences.Result(emptySet(),emptyMap(),emptyMap(),emptySet(),emptyMap(),0)
        val userPrefs=app.defaultSharedPreferences
        userPrefs.edit().remove(PreferKey.readMenuButtonLayout).commit()
        val layout=ReadMenuButtonConfig.defaultLayout()
        val rule=ParagraphRule(id=303,name="Fixture",script="var locally_defined = true;")
        RestoreExecutableRules.export(dir,RestoreExecutableRules.PARAGRAPH_V1,
            GSON.toJsonTree(ExtendedFeatureBackup.ParagraphRuleBackupSnapshot(rules=listOf(rule))),encrypt,decrypt)
        RestoreExecutableRules.export(dir,RestoreExecutableRules.LAYOUT_V1,GSON.toJsonTree(GSON.toJson(layout)),encrypt,decrypt)
        fun restore(writeCipher:(String)->String=encrypt)=RestoreExecutableRules.restore(target,dir,q,proof,knowledge,true,false,
            userPrefs.all,writeCipher,decrypt,{userPrefs.all},
            {raw,output->ReadMenuButtonConfig.commitRestoredLayout(app,raw,output)},{false})
        try{
            assertTrue(restore { it }.pendingFiles.isNotEmpty())
            assertTrue(target.paragraphRuleDao.all().isEmpty())
            assertFalse(userPrefs.contains(PreferKey.readMenuButtonLayout))
            val success=restore()
            assertEquals(2,success.applied)
            assertEquals(layout,ReadMenuButtonConfig.load(app))
            val manual=ReadMenuButtonConfig.ButtonLayout(listOf(ReadMenuButtonConfig.builtin(ReadMenuButtonConfig.Builtin.CATALOG)),emptyList())
            ReadMenuButtonConfig.save(app,manual)
            assertTrue(restore().pendingFiles.contains(RestoreExecutableRules.LAYOUT_V1))
            assertEquals(manual,ReadMenuButtonConfig.load(app))
            assertFalse(ReadMenuButtonConfig.commitRestoredLayout(app,null,layout))
            assertEquals(manual,ReadMenuButtonConfig.load(app))
        }finally{target.close();root.deleteRecursively()}
    }
}
