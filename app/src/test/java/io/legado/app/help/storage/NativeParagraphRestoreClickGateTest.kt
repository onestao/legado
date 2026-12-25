package io.legado.app.help.storage

import android.app.Application
import android.content.pm.Signature
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookParagraphRule
import io.legado.app.data.entities.ParagraphRule
import io.legado.app.help.CacheManager
import io.legado.app.help.book.ParagraphRuleProcessor
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import splitties.init.injectAsAppCtx
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Actual Rhino execution for the explicitly enabled current book only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
class NativeParagraphRestoreClickGateTest{
    @Test fun actualCurrentBookGateAllowsExistingEnabledScriptOnly(){
        check(System.getProperty("native.qa.resources.enabled")=="true")
        val app=RuntimeEnvironment.getApplication();app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val info=checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if(info.signatures.isNullOrEmpty())info.signatures=arrayOf(Signature(byteArrayOf(1,2,3,4)))
        val work=FutureTask{
            MockWebServer().use{server->
                val book=Book(bookUrl=server.url("/book").toString(),name="Book")
                val other=book.copy(bookUrl=server.url("/other").toString())
                val chapter=BookChapter(bookUrl=book.bookUrl,url=server.url("/chapter").toString(),title="Chapter")
                val rule=ParagraphRule(id=776,name="Existing rule",script="var legitimate = true;")
                val imported=ParagraphRule(id=777,name="Disabled new rule",script="var dormant = true;")
                appDb.paragraphRuleDao.insert(rule);appDb.paragraphRuleDao.insert(imported)
                appDb.paragraphRuleDao.insertBookRule(BookParagraphRule(book.bookUrl,rule.id,true))
                appDb.paragraphRuleDao.insertBookRule(BookParagraphRule(book.bookUrl,imported.id,false))
                val cb=object:ParagraphRuleProcessor.BrowserCallback{
                    override fun showBrowser(url:String,html:String?,preloadJs:String?,config:String?,sourceKey:String?):Boolean=false
                }
                val js="java.put('fixture_gate','executed');"
                val click="paragraphRule:rule:${rule.id}\n$js"
                assertFalse(ParagraphRuleProcessor.evalClick(other,chapter.copy(bookUrl=other.bookUrl),click,"text",cb))
                assertFalse(ParagraphRuleProcessor.evalClick(book,chapter.copy(bookUrl=other.bookUrl),click,"text",cb))
                assertFalse(ParagraphRuleProcessor.evalClick(book,chapter,"paragraphRule:rule:${imported.id}\n$js","text",cb))
                assertFalse(ParagraphRuleProcessor.evalClick(book,chapter,"paragraphRule:rule:9999\n$js","text",cb))
                assertNull(CacheManager.get("v_paragraph_rule_${rule.id}_fixture_gate"))
                assertNull(CacheManager.get("v_paragraph_rule_${imported.id}_fixture_gate"))
                assertTrue(ParagraphRuleProcessor.evalClick(book,chapter,click,"text",cb))
                assertEquals("executed",CacheManager.get("v_paragraph_rule_${rule.id}_fixture_gate"))
                appDb.paragraphRuleDao.updateBookRule(BookParagraphRule(book.bookUrl,rule.id,false))
                assertFalse(ParagraphRuleProcessor.evalClick(book,chapter,click,"text",cb))
                assertEquals(0,server.requestCount)
            }
        }
        val worker=Thread(work,"actual-paragraph-click-test").apply{isDaemon=true;start()}
        try{work.get(25,TimeUnit.SECONDS)}finally{if(!work.isDone){work.cancel(true);worker.interrupt()}}
    }
}
