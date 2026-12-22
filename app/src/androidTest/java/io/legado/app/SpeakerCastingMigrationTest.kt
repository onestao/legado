package io.legado.app

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.data.AppDatabase
import io.legado.app.data.DatabaseMigrations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SpeakerCastingMigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java.canonicalName,
        FrameworkSQLiteOpenHelperFactory()
    )

    @Test
    fun migration113To114KeepsExistingGroupsItemsAndRoutes() {
        helper.createDatabase(DATABASE, 113).apply {
            execSQL("INSERT INTO read_aloud_speaker_groups (id, name, enabled) VALUES (2, '男声', 0)")
            execSQL("INSERT INTO read_aloud_speaker_group_items (groupId, toneID) VALUES (2, 'sample-tone')")
            execSQL(
                "INSERT INTO book_characters (bookUrl, name, speechRouteJson) VALUES (?, ?, ?)",
                arrayOf("test-book", "角色", ROUTE)
            )
            close()
        }
        val db = helper.runMigrationsAndValidate(DATABASE, 114, true, DatabaseMigrations.MIGRATION_113_114)
        try {
            db.query("SELECT name, enabled, castingGender FROM read_aloud_speaker_groups WHERE id = 2").use {
                assertTrue(it.moveToFirst())
                assertEquals("男声", it.getString(0))
                assertEquals(0, it.getInt(1))
                assertEquals("auto", it.getString(2))
            }
            db.query("SELECT toneID FROM read_aloud_speaker_group_items WHERE groupId = 2").use {
                assertTrue(it.moveToFirst())
                assertEquals("sample-tone", it.getString(0))
            }
            db.query("SELECT speechRouteJson FROM book_characters WHERE bookUrl = 'test-book'").use {
                assertTrue(it.moveToFirst())
                assertEquals(ROUTE, it.getString(0))
            }
        } finally {
            db.close()
        }
    }

    companion object {
        private const val DATABASE = "speaker-casting-migration-test"
        private const val ROUTE = """{"engineType":"http","engineValue":"42","toneID":"sample-tone","source":"manual"}"""
    }
}
