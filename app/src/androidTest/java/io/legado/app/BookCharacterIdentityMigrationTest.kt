package io.legado.app

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.data.AppDatabase
import io.legado.app.data.DatabaseMigrations
import io.legado.app.data.entities.BookCharacter
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BookCharacterIdentityMigrationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java.canonicalName, FrameworkSQLiteOpenHelperFactory())

    @Test fun migration116To117PreservesRolesRoutesEdgesAndHistory() {
        val route = """{"toneID":"manual-private"}"""
        helper.createDatabase("character-identity-migration", 116).apply {
            execSQL("INSERT INTO book_characters(id,bookUrl,name,speechRouteJson) VALUES(?,?,?,?)",
                arrayOf<Any>(11, "test-book", "甲", route))
            execSQL("INSERT INTO book_characters(id,bookUrl,name) VALUES(12,'test-book','乙')")
            execSQL("INSERT INTO book_character_relations(id,bookUrl,fromCharacterId,toCharacterId,relationName) VALUES(21,'test-book',11,12,'好友')")
            execSQL("INSERT INTO knowledge_records(id,kind,scope,payload,updatedAt) VALUES('old','condition','test-book','\"保留\"',1)")
            close()
        }
        val migrated = helper.runMigrationsAndValidate("character-identity-migration", 117, true,
            DatabaseMigrations.MIGRATION_116_117)
        try {
            val identities = mutableListOf<String>()
            migrated.query("SELECT id,entityUuid,speechRouteJson FROM book_characters ORDER BY id").use {
                assertTrue(it.moveToFirst()); assertEquals(11L, it.getLong(0)); assertEquals(route, it.getString(2))
                identities.add(it.getString(1))
                assertTrue(it.moveToNext()); assertEquals(12L, it.getLong(0)); identities.add(it.getString(1))
                assertFalse(it.moveToNext())
            }
            assertTrue(identities.all { BookCharacter.validEntityUuid(it) })
            assertEquals(2, identities.distinct().size)
            migrated.query("SELECT fromCharacterId,toCharacterId,relationName FROM book_character_relations WHERE id=21").use {
                assertTrue(it.moveToFirst()); assertEquals(11L,it.getLong(0)); assertEquals(12L,it.getLong(1)); assertEquals("好友",it.getString(2))
            }
            migrated.query("SELECT payload FROM knowledge_records WHERE id='old'").use {
                assertTrue(it.moveToFirst()); assertEquals("\"保留\"",it.getString(0))
            }
            assertTrue(runCatching { migrated.execSQL("UPDATE book_characters SET entityUuid=? WHERE id=12", arrayOf(identities[0])) }.isFailure)
        } finally { migrated.close() }
    }
}
