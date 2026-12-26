package io.legado.app

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.data.AppDatabase
import io.legado.app.data.DatabaseMigrations
import io.legado.app.data.entities.RssArticle
import io.legado.app.data.entities.RssReadRecord
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual exported historical Room schema and explicit migrations. Schema119
 * must come from the real KSP build, never a hand-written identity hash. */
@RunWith(AndroidJUnit4::class)
class RssReadHistoryIdentityMigrationTest {
    @get:Rule val helper=MigrationTestHelper(InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java.canonicalName,FrameworkSQLiteOpenHelperFactory())
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun migration118To119PreservesAllFieldsAndIndependentSourceHistoryAndArticleReadState() {
        val dbName="rss-read-history-118-119"
        val link="fixture://same-record"
        val old=RssReadRecord(link,"old title",123L,true,"fixture://source-a","old sort",
            "fixture://old-image",2,78,"old publication date")
        val blank=RssReadRecord("fixture://legacy-blank",null,null,false,"","",null,0,0,null)
        val second=RssReadRecord(link,"second title",456L,true,"fixture://source-b","second-sort",null,0,19,null)
        try {
            helper.createDatabase(dbName,118).apply{
                execSQL("""INSERT INTO rssReadRecords
                    (record,title,readTime,read,origin,sort,image,type,durPos,pubDate) VALUES(?,?,?,?,?,?,?,?,?,?)""",
                    arrayOf<Any?>(old.record,old.title,old.readTime,1,old.origin,old.sort,old.image,old.type,old.durPos,old.pubDate))
                execSQL("""INSERT INTO rssReadRecords
                    (record,title,readTime,read,origin,sort,image,type,durPos,pubDate) VALUES(?,?,?,?,?,?,?,?,?,?)""",
                    arrayOf<Any?>(blank.record,blank.title,blank.readTime,0,blank.origin,blank.sort,blank.image,blank.type,blank.durPos,blank.pubDate))
                // Unrelated real table sentinel to catch global destructive migration.
                execSQL("INSERT INTO knowledge_records(id,kind,scope,payload,updatedAt) VALUES('fixture-rss','condition','book','{}',1)")
                close()
            }
            val migrated=helper.runMigrationsAndValidate(dbName,119,true,DatabaseMigrations.MIGRATION_118_119)
            try{
                migrated.query("SELECT payload FROM knowledge_records WHERE id='fixture-rss'").use {
                    assertTrue(it.moveToFirst());assertEquals("{}",it.getString(0))
                }
                migrated.query("PRAGMA table_info('rssReadRecords')").use{cursor->
                    val keys=mutableMapOf<String,Int>()
                    val name=cursor.getColumnIndexOrThrow("name")
                    val pk=cursor.getColumnIndexOrThrow("pk")
                    while(cursor.moveToNext())if(cursor.getInt(pk)>0)keys[cursor.getString(name)]=cursor.getInt(pk)
                    assertEquals(mapOf("record" to 1,"origin" to 2),keys)
                }
            }finally{migrated.close()}
            val database=Room.databaseBuilder(context,AppDatabase::class.java,dbName)
                .addMigrations(*DatabaseMigrations.migrations).allowMainThreadQueries().build()
            try{
                    val dao=database.rssReadRecordDao
                    assertEquals(old,dao.getRecord(link,old.origin))
                    assertEquals(blank,dao.getRecord(blank.record,blank.origin))
                    assertEquals(setOf(old,blank),dao.getRecords().toSet())
                    dao.insertRecord(second)
                    dao.insertRecord(old.copy(title="ignored duplicate"))
                    assertEquals(old,dao.getRecord(link,old.origin))
                    assertEquals(second,dao.getRecord(link,second.origin))
                    assertEquals(setOf(old,blank,second),dao.getRecords().toSet())
                    val updated=second.copy(durPos=129)
                    dao.update(updated)
                    assertEquals(updated,dao.getRecord(link,second.origin))
                    assertEquals(old,dao.getRecord(link,old.origin))
                    // Existing source/article sort relation must not duplicate a row
                    // or mark a third source as read for a shared record URL.
                    val sources=listOf(old.origin,second.origin,"fixture://source-unread")
                    database.rssArticleDao.insert(*sources.map{source->
                        RssArticle(origin=source,link=link,sort="fixture-sort",title="Same article")
                    }.toTypedArray())
                    runBlocking {
                        sources.forEachIndexed{index,source->
                            val rows=database.rssArticleDao.flowByOriginSort(source,"fixture-sort").first()
                            assertEquals(1,rows.size)
                            assertEquals(source,rows.single().origin)
                            assertEquals(index!=2,rows.single().read)
                        }
                    }
                    dao.deleteRecordsByOrigin(second.origin)
                    assertNull(dao.getRecord(link,second.origin))
                    assertEquals(old,dao.getRecord(link,old.origin))
                    assertEquals(blank,dao.getRecord(blank.record,""))
            }finally{database.close()}
        }finally{context.deleteDatabase(dbName)}
    }

    @Test fun migration117Through119RetainsRolePolicyDefaultsAndLegacyHistory() {
        val dbName="rss-read-history-117-119"
        try{
            helper.createDatabase(dbName,117).apply{
                execSQL("INSERT INTO book_characters(id,bookUrl,name,entityUuid,speechRouteJson,roleLevel) VALUES(11,'fixture-book','A','aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa','',2)")
                execSQL("INSERT INTO rssReadRecords(record,read,origin,sort,type,durPos) VALUES('fixture://old-record',1,'fixture://old-origin','fixture-sort',2,123)")
                close()
            }
            val migrated=helper.runMigrationsAndValidate(dbName,119,true,
                DatabaseMigrations.MIGRATION_117_118,DatabaseMigrations.MIGRATION_118_119)
            try{
                migrated.query("SELECT entityUuid,roleLevel,voiceBindingPolicy,roleLevelSource FROM book_characters WHERE id=11").use{
                    assertTrue(it.moveToFirst())
                    assertEquals("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",it.getString(0));assertEquals(2,it.getInt(1))
                    assertEquals(0,it.getInt(2));assertEquals(0,it.getInt(3));assertFalse(it.moveToNext())
                }
                migrated.query("SELECT origin,sort,type,durPos FROM rssReadRecords WHERE record='fixture://old-record'").use{
                    assertTrue(it.moveToFirst());assertEquals("fixture://old-origin",it.getString(0))
                    assertEquals("fixture-sort",it.getString(1));assertEquals(2,it.getInt(2));assertEquals(123,it.getInt(3))
                    assertFalse(it.moveToNext())
                }
                migrated.execSQL("INSERT INTO rssReadRecords(record,read,origin) VALUES('fixture://old-record',1,'fixture://another-origin')")
                migrated.query("SELECT COUNT(*) FROM rssReadRecords WHERE record='fixture://old-record'").use{
                    assertTrue(it.moveToFirst());assertEquals(2,it.getInt(0))
                }
            }finally{migrated.close()}
        }finally{context.deleteDatabase(dbName)}
    }
}
