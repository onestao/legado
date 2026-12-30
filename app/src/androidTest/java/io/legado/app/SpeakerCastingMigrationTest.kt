package io.legado.app

import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.Settings
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.data.AppDatabase
import io.legado.app.data.DatabaseMigrations
import io.legado.app.data.entities.BookCharacter
import io.legado.app.service.AudioPlayService
import io.legado.app.service.BaseReadAloudService
import io.legado.app.utils.NetworkUtils
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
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

    /**
     * P0-B compatibility only: the actual additive migrations preserve old
     * six-group memberships, duplicate physical rows and role bindings.
     * This is NOT a test of a new priority-layer strategy or backup import.
     * Old empty route provenance was not recorded; do not infer manual default.
     */
    @Test
    fun migration113To118PreservesSixLegacyGroups57MembersAndUnshownGroup() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext
        val args = InstrumentationRegistry.getArguments()
        // Generic instrumentation runs do not opt in. A supplied argument,
        // including malformed values, must pass every strict device gate.
        assumeTrue("Explicit six-group migration fixture opt-in required",
            args.containsKey("casting_migration_fixture"))
        check(BuildConfig.DEBUG && app.packageName == "io.legado.app.tts.test" &&
            inst.context.packageName == app.packageName + ".test" &&
            app.applicationInfo.uid == Process.myUid())
        check(args.getString("casting_migration_fixture") == "disposable-emulator-only" &&
            Build.VERSION.SDK_INT == 36 &&
            (Build.FINGERPRINT.contains("sdk_gphone", true) || Build.FINGERPRINT.contains("generic", true) ||
                Build.FINGERPRINT == "Android/sdk_phone64_x86_64/emu64x:16/BE2A.250530.026.D1/13818094:userdebug/test-keys") &&
            Build.FINGERPRINT == args.getString("casting_migration_fingerprint"))
        val owner = checkNotNull(args.getString("casting_migration_owner"))
        check(owner.matches(Regex("[0-9a-f]{48}")))
        val root = app.dataDir.canonicalFile
        val marker = File(root, "knowledge-casting-migration-fixture-owner")
        check(marker.isFile && marker.absoluteFile == marker.canonicalFile &&
            marker.parentFile == root && marker.length() == 48L &&
            marker.readText(Charsets.US_ASCII) == owner)
        check(Settings.Global.getInt(app.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1 &&
            !NetworkUtils.isAvailable() && !AudioPlayService.isRun && !BaseReadAloudService.isRun)

        // Same bounded read-only shell gate as the owned casting device fixture.
        val pipes = inst.uiAutomation.executeShellCommandRw("/system/bin/sh")
        val task = FutureTask(Callable {
            val script = "set -eu\n" +
                "test \"\$(getprop ro.kernel.qemu)\" = 1\n" +
                "test \"\$(am get-current-user)\" = 0\n" +
                "test \"\$(settings get global airplane_mode_on)\" = 1\n" +
                "test -z \"\$(ip -4 route show default)\"\n" +
                "test -z \"\$(ip -6 route show default)\"\n" +
                "printf 'CAST_MIGRATION_OFFLINE_OK\n'\n"
            ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use { it.write(script.toByteArray(Charsets.UTF_8)) }
            ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use {
                val bytes = ByteArray(48)
                var size = 0
                while (size < bytes.size) {
                    val n = it.read(bytes, size, bytes.size - size)
                    if (n < 0) break
                    if (n > 0) size += n
                }
                size < bytes.size && String(bytes, 0, size, Charsets.UTF_8) == "CAST_MIGRATION_OFFLINE_OK\n"
            }
        })
        try {
            Thread(task, "casting-migration-offline").apply { isDaemon = true; start() }
            check(task.get(10, TimeUnit.SECONDS))
        } finally {
            if (!task.isDone) task.cancel(true)
            pipes.forEach { runCatching { it.close() } }
        }
        val database = "casting-six-migration-$owner"
        val dbPath = app.getDatabasePath(database)
        // Accept Android's legitimate /data/user/0 vs /data/data alias,
        // but only the exact canonical target database directory and fresh files.
        check(dbPath.canonicalFile.parentFile == File(root, "databases") && dbPath.canonicalFile.name == database)
        check(listOf("", "-wal", "-shm", "-journal").all { suffix ->
            val file = File(dbPath.path + suffix)
            !file.exists() && !java.nio.file.Files.isSymbolicLink(file.toPath())
        })
        val consumed = File(root, "knowledge-casting-migration-$owner.started")
        check(consumed.absoluteFile == consumed.canonicalFile && consumed.createNewFile())

        val groups = listOf(
            "大模型男" to 9, "大模型女" to 9, "豆包男" to 22,
            "豆包女" to 8, "微软男" to 4, "微软女" to 5,
            "合成未展示分组" to 2
        )
        val groupColumns = "id,name,enabled,sortOrder,createdAt,updatedAt"
        val itemColumns = "id,groupId,engineType,engineValue,engineName,speakerName,toneID," +
            "sourceGroupId,sourceGroupName,sortOrder,createdAt,updatedAt"
        val roleColumns = "id,bookUrl,name,speechRouteJson,autoCreated,roleLevel,createdAt,updatedAt"
        fun rows(db: SupportSQLiteDatabase, sql: String): List<List<String?>> = db.query(sql).use { cursor ->
            buildList { while (cursor.moveToNext()) add((0 until cursor.columnCount).map { cursor.getString(it) }) }
        }
        val manualRoute = """{"engineType":"http","engineValue":"42","toneID":"shared","source":"manual"}"""
        val unknownRoute = "synthetic-legacy-unparseable"
        lateinit var groupsBefore: List<List<String?>>
        lateinit var itemsBefore: List<List<String?>>
        lateinit var rolesBefore: List<List<String?>>
        helper.createDatabase(database, 113).apply {
            try {
                var memberId = 100
                groups.forEachIndexed { groupIndex, (name, count) ->
                    val groupId = 10 + groupIndex
                    execSQL("INSERT INTO read_aloud_speaker_groups ($groupColumns) VALUES (?,?,?,?,?,?)",
                        arrayOf<Any>(groupId, name, if (groupIndex in setOf(1, 6)) 0 else 1,
                            20 + groupIndex * 3, 1000 + groupIndex, 2000 + groupIndex))
                    repeat(count) { memberIndex ->
                        // One exact voice in two groups. Rows must not be deduplicated.
                        val shared = memberIndex == 0 && groupIndex in setOf(0, 2)
                        execSQL("INSERT INTO read_aloud_speaker_group_items ($itemColumns) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                            arrayOf<Any>(memberId++, groupId, "http", if (shared) "42" else "fixture-engine-$groupId",
                                "合成音源", if (shared) "共同音色" else "合成音色-$groupId-$memberIndex",
                                if (shared) "shared" else "voice-$groupId-$memberIndex",
                                "source-$groupId", "原始目录-$groupId", memberIndex, 3000 + memberIndex, 4000 + memberIndex))
                    }
                }
                listOf(manualRoute, "", unknownRoute).forEachIndexed { i, route ->
                    execSQL("INSERT INTO book_characters ($roleColumns) VALUES (?,?,?,?,?,?,?,?)",
                        arrayOf<Any>(11 + i, "fixture-book", "合成角色-$i", route, 0, i, 6000+i, 7000+i))
                }
                groupsBefore = rows(this, "SELECT $groupColumns FROM read_aloud_speaker_groups ORDER BY id")
                itemsBefore = rows(this, "SELECT $itemColumns FROM read_aloud_speaker_group_items ORDER BY id")
                rolesBefore = rows(this, "SELECT $roleColumns FROM book_characters ORDER BY id")
                assertEquals(7, groupsBefore.size)
                assertEquals(59, itemsBefore.size) // exactly 57 displayed + 2 unshown
                assertEquals(3, rolesBefore.size)
            } finally { close() }
        }
        val migrated = helper.runMigrationsAndValidate(database, 118, true,
            DatabaseMigrations.MIGRATION_113_114, DatabaseMigrations.MIGRATION_114_115,
            DatabaseMigrations.MIGRATION_115_116, DatabaseMigrations.MIGRATION_116_117,
            DatabaseMigrations.MIGRATION_117_118)
        try {
            assertEquals(groupsBefore, rows(migrated, "SELECT $groupColumns FROM read_aloud_speaker_groups ORDER BY id"))
            assertEquals(itemsBefore, rows(migrated, "SELECT $itemColumns FROM read_aloud_speaker_group_items ORDER BY id"))
            assertEquals(rolesBefore, rows(migrated, "SELECT $roleColumns FROM book_characters ORDER BY id"))
            migrated.query("SELECT castingGender FROM read_aloud_speaker_groups ORDER BY id").use { c ->
                repeat(7) { assertTrue(c.moveToNext()); assertEquals("auto", c.getString(0)) }
                assertFalse(c.moveToNext())
            }
            migrated.query("SELECT groupId,COUNT(*) FROM read_aloud_speaker_group_items GROUP BY groupId ORDER BY groupId").use { c ->
                groups.forEachIndexed { i, (_, count) ->
                    assertTrue(c.moveToNext()); assertEquals(10 + i,c.getInt(0)); assertEquals(count,c.getInt(1))
                }
                assertFalse(c.moveToNext())
            }
            migrated.query("SELECT groupId FROM read_aloud_speaker_group_items WHERE engineType='http' AND engineValue='42' AND toneID='shared' ORDER BY groupId").use { c ->
                assertTrue(c.moveToNext());assertEquals(10,c.getInt(0))
                assertTrue(c.moveToNext());assertEquals(12,c.getInt(0))
                assertFalse(c.moveToNext())
            }
            val identities = mutableSetOf<String>()
            migrated.query("SELECT id,bookUrl,name,speechRouteJson,entityUuid,voiceBindingPolicy,roleLevelSource FROM book_characters ORDER BY id").use { c ->
                repeat(3) { i ->
                    assertTrue(c.moveToNext())
                    val id = c.getString(4)
                    assertTrue(BookCharacter.validEntityUuid(id)); assertTrue(identities.add(id))
                    assertEquals(BookCharacter.VOICE_BINDING_LEGACY, c.getInt(5))
                    assertEquals(BookCharacter.ROLE_LEVEL_SOURCE_UNKNOWN, c.getInt(6))
                    val migratedRole = BookCharacter(id = c.getLong(0), bookUrl = c.getString(1),
                        name = c.getString(2), speechRouteJson = c.getString(3),
                        entityUuid = id, voiceBindingPolicy = c.getInt(5))
                    // Legacy blank remains eligible, manual or unknown nonblank
                    // route remains protected. No old blank is falsely tagged manual-default.
                    assertEquals(i == 1, migratedRole.mayAutoAssignVoice())
                }
                assertFalse(c.moveToNext())
            }
        } finally { migrated.close() }
        // Keep only this uniquely named isolated database in the disposable guest;
        // no actual application database or other fixture cleanup is performed.
    }

    companion object {
        private const val DATABASE = "speaker-casting-migration-test"
        private const val ROUTE = """{"engineType":"http","engineValue":"42","toneID":"sample-tone","source":"manual"}"""
    }
}
