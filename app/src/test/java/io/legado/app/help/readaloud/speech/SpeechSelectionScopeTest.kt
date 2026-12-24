package io.legado.app.help.readaloud.speech

import android.app.Application
import androidx.room.Room
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCharacter
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,manifest=Config.NONE)
class SpeechSelectionScopeTest {
    @Test fun onlyExplicitScopeChanges() {
        val a=SpeechSelection.plan(SpeechSelectionScope.CURRENT_BOOK,"global","old-a","new-a")
        assertEquals("global",a.global);assertEquals("new-a",a.effective)
        val g=SpeechSelection.plan(SpeechSelectionScope.GLOBAL_DEFAULT,a.global,a.book,"new-global")
        assertEquals("new-a",g.effective)
        assertEquals("new-global",SpeechSelection.plan(SpeechSelectionScope.GLOBAL_DEFAULT,"global",null,"new-global").effective)
        assertEquals("new-global",SpeechSelection.plan(SpeechSelectionScope.FOLLOW_GLOBAL,g.global,g.book,null).effective)
    }
    @Test fun exactPluginInstanceMustNotFallBackToParentRouter(){
        assertTrue(SpeechSelection.hasExactPluginCode("router","router",null))
        assertTrue(SpeechSelection.hasExactPluginCode("cloud_1","router","cloud_1"))
        assertFalse(SpeechSelection.hasExactPluginCode("cloud_1","router",null))
        assertFalse(SpeechSelection.hasExactPluginCode("cloud_1","router","cloud_2"))
    }
    @Test fun implicitAndExplicitSystemDefaultHaveSameEffectiveSynthesis(){
        val explicit=SpeechRoute(engineType="system",engineValue="""{"title":"System default","value":""}""",speakerName="System default").toJson()
        assertEquals(SpeechSelection.identity(null),SpeechSelection.identity(explicit))
        assertEquals("",SpeechSelection.systemPackage("""{"title":"Default","value":""}"""))
        assertEquals("my.engine",SpeechSelection.systemPackage("""{"title":"Engine","value":"my.engine"}"""))
        assertEquals("my.engine",SpeechSelection.systemPackage("my.engine"))
        assertNull(resolveSystemSpeechEnginePackage(""))
        assertNull(resolveSystemSpeechEnginePackage("  "))
        assertNull(resolveSystemSpeechEnginePackage("""{"title":"默认","value":" "}"""))
        assertEquals("my.engine",resolveSystemSpeechEnginePackage("my.engine"))
        val named=SpeechRoute(engineType="system",engineValue="""{"title":"Engine","value":"my.engine"}""",speakerName="Engine").toJson()
        assertNotEquals(SpeechSelection.identity(null),SpeechSelection.identity(named))
        val selected=SpeechRoute(engineType="system",speakerName="系统默认").toJson()
        assertTrue(selected.isNotBlank())
        assertEquals(selected,SpeechSelection.plan(SpeechSelectionScope.CURRENT_BOOK,"global",null,selected).book)
    }
    @Test fun invalidOrCancelledChoiceDoesNotProduceWritePlan(){
        assertTrue(runCatching{SpeechSelection.plan(SpeechSelectionScope.CURRENT_BOOK,"global","old",null)}.isFailure)
        assertTrue(runCatching{SpeechSelection.plan(SpeechSelectionScope.GLOBAL_DEFAULT,"global","old","")}.isFailure)
    }
    @Test fun resyncNeverStopsAnotherOrUnknownActiveBook(){
        assertTrue(SpeechSelection.mayResync("a","a",true,"a"))
        assertFalse(SpeechSelection.mayResync("a","a",true,"b"))
        assertFalse(SpeechSelection.mayResync("a","a",true,""))
        assertFalse(SpeechSelection.mayResync("a","b",false,""))
        assertTrue(SpeechSelection.mayResync("a","a",false,""))
    }
    @Test fun daoUpdatesOnlyOneBooksReadConfigAndPersistsAfterReload(){
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val routeA=SpeechRoute(engineType="http",engineValue="10",speakerName="Same",toneID="voice").toJson()
            val routeB=SpeechRoute(engineType="http",engineValue="20",speakerName="Same",toneID="voice").toJson()
            val a=Book(bookUrl="book-a",name="A",durChapterIndex=5,durChapterPos=123,readConfig=Book.ReadConfig(reverseToc=true,ttsEngine=routeA))
            val b=Book(bookUrl="book-b",name="B",durChapterIndex=3,durChapterPos=333,readConfig=Book.ReadConfig(ttsEngine=routeA))
            db.bookDao.insertRaw(a,b)
            db.bookCharacterDao.insertKnowledgeCharacter(BookCharacter(bookUrl="book-a",name="Role",speechRouteJson=routeA))
            assertTrue(SpeechSelection.persistBookOverride(db,"book-a",routeB))
            val loaded=db.bookDao.getBook("book-a")!!
            assertEquals(routeB,loaded.getTtsEngine());assertEquals(123,loaded.durChapterPos);assertEquals(5,loaded.durChapterIndex)
            assertTrue(loaded.config.reverseToc)
            assertEquals(routeA,db.bookDao.getBook("book-b")!!.getTtsEngine())
            assertTrue(SpeechSelection.persistBookOverride(db,"book-a",null))
            assertNull(db.bookDao.getBook("book-a")!!.getTtsEngine())
            assertEquals(routeA,db.bookDao.getBook("book-b")!!.getTtsEngine())
            assertFalse(SpeechSelection.persistBookOverride(db,"missing",routeB))
            assertNull(db.bookDao.getBook("missing"))
            assertEquals(routeA,db.bookCharacterDao.getCharacter("book-a","Role")!!.speechRouteJson)
        }finally{db.close()}
    }
}
