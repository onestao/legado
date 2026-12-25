package io.legado.app.help.storage

import android.app.Application
import android.content.Context
import androidx.room.Room
import cn.hutool.crypto.symmetric.AES
import io.legado.app.data.AppDatabase
import io.legado.app.data.entities.AiMemoryFragment
import io.legado.app.data.entities.AiMemoryItem
import io.legado.app.data.entities.AiReadAloudRoleCache
import io.legado.app.data.entities.BookAiChapterSummary
import io.legado.app.data.entities.BookParagraphRule
import io.legado.app.data.entities.ParagraphRule
import io.legado.app.data.entities.ParagraphRuleVar
import io.legado.app.data.entities.ReadAloudBgmAssignmentCache
import io.legado.app.data.entities.ReadAloudBgmGroup
import io.legado.app.data.entities.ReadAloudBgmTrack
import io.legado.app.data.entities.ReadMenuCustomButton
import io.legado.app.data.entities.TtsPluginTrust
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.data.entities.TtsVoicePackSpeaker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class ExtendedFeatureBackupTest {

    private fun newDb(): AppDatabase = Room.inMemoryDatabaseBuilder(
        RuntimeEnvironment.getApplication(),
        AppDatabase::class.java
    ).allowMainThreadQueries().build()

    private fun newAes(): AES = AES("0123456789abcdef".encodeToByteArray())

    @Test
    fun ttsPluginsRoundTripEncryptsSecretsAndSanitizesPathsAndTrust() {
        val sourceDb = newDb()
        val targetDb = newDb()
        val tempDir = createTempDirectory("extended_backup_tts").toFile()
        val aes = newAes()
        try {
            val validCert = "A1".repeat(32)
            val missingPackPath = File(tempDir, "foreign_missing_pack").absolutePath
            val localPackDir = File(tempDir, "local_existing_pack").apply { mkdirs() }
            val secretJson = """{"apiKey":"sk-secret-123","cookie":"sessionid=abc"}"""

            sourceDb.ttsPluginDao.upsertEngine(
                TtsVoicePackEngine(
                    engineCode = "cloud_doubao_1234",
                    name = "豆包实例A",
                    engineType = "plugin_instance",
                    packPath = missingPackPath,
                    configJson = secretJson,
                    sourcePluginId = "io.legado.plugin.tts.doubao",
                    updatedAt = 100L
                )
            )
            sourceDb.ttsPluginDao.upsertSpeakers(
                listOf(
                    TtsVoicePackSpeaker(
                        id = "cloud_doubao_1234::zh_female",
                        engineCode = "cloud_doubao_1234",
                        code = "zh_female",
                        name = "甜美女声",
                        speed = 1.15f,
                        pitch = 0.95f,
                        volume = 1.05f,
                        stylesJson = """[{"code":"happy","name":"开心"}]""",
                        tagsJson = """["女","温柔"]""",
                        sortOrder = 3
                    )
                )
            )
            sourceDb.ttsPluginDao.upsertTrust(
                TtsPluginTrust(
                    packageName = "io.legado.plugin.tts.doubao",
                    enabled = true,
                    pinnedCertSha256 = validCert,
                    displayName = "豆包语音",
                    versionCode = 200L,
                    updatedAt = 200L
                )
            )
            sourceDb.ttsPluginDao.upsertTrust(
                TtsPluginTrust(
                    packageName = "io.legado.plugin.unpinned",
                    enabled = true,
                    pinnedCertSha256 = "not-a-sha256"
                )
            )

            // Export
            val backupDir = File(tempDir, "backup").apply { mkdirs() }
            ExtendedFeatureBackup.exportAll(sourceDb, backupDir) { aes.encryptBase64(it) }
            val rawFile = File(backupDir, ExtendedFeatureBackup.TTS_PLUGINS_FILE)
            assertTrue(rawFile.isFile)
            assertFalse(rawFile.readText(Charsets.UTF_8).contains("sk-secret-123"))

            // Seed target with an existing valid local packPath on the same engineCode
            targetDb.ttsPluginDao.upsertEngine(
                TtsVoicePackEngine(
                    engineCode = "cloud_doubao_1234",
                    name = "旧名",
                    packPath = localPackDir.absolutePath,
                    configJson = "{}"
                )
            )

            val restoredPlugins = ExtendedFeatureBackup.restoreAll(
                db = targetDb,
                backupDir = backupDir,
                decrypt = { aes.decryptStr(it) }
            )
            assertTrue(restoredPlugins)

            val engine = targetDb.ttsPluginDao.getEngine("cloud_doubao_1234")
            assertNotNull(engine)
            assertEquals("豆包实例A", engine?.name)
            assertEquals(secretJson, engine?.configJson)
            assertEquals(localPackDir.absolutePath, engine?.packPath)

            val speaker = targetDb.ttsPluginDao.getSpeaker("cloud_doubao_1234", "zh_female")
            assertNotNull(speaker)
            assertEquals(1.15f, speaker?.speed)
            assertEquals("""["女","温柔"]""", speaker?.tagsJson)

            val validTrust = targetDb.ttsPluginDao.getTrust("io.legado.plugin.tts.doubao")
            assertNotNull(validTrust)
            assertEquals(validCert.lowercase(), validTrust?.pinnedCertSha256)
            assertNull(targetDb.ttsPluginDao.getTrust("io.legado.plugin.unpinned"))
        } finally {
            sourceDb.close()
            targetDb.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun extendedTablesRoundTripIdempotentlyWithForeignKeyRemappingAndFts() {
        val sourceDb = newDb()
        val targetDb = newDb()
        val tempDir = createTempDirectory("extended_backup_tables").toFile()
        val aes = newAes()
        try {
            sourceDb.aiReadAloudRoleCacheDao.upsert(
                AiReadAloudRoleCache(
                    cacheKey = "book1:0:success",
                    bookUrl = "https://example.com/book1",
                    chapterIndex = 0,
                    status = AiReadAloudRoleCache.STATUS_SUCCESS,
                    segmentsJson = """[{"role":"林渊","text":"出发"}]"""
                )
            )
            sourceDb.aiReadAloudRoleCacheDao.upsert(
                AiReadAloudRoleCache(
                    cacheKey = "book1:1:running",
                    bookUrl = "https://example.com/book1",
                    chapterIndex = 1,
                    status = AiReadAloudRoleCache.STATUS_RUNNING,
                    segmentsJson = ""
                )
            )

            val groupId = sourceDb.readAloudBgmDao.insertGroup(
                ReadAloudBgmGroup(name = "战斗配乐", assetType = ReadAloudBgmTrack.TYPE_BGM, createdAt = 111L)
            )
            sourceDb.readAloudBgmDao.insertTrack(
                ReadAloudBgmTrack(
                    groupId = groupId,
                    assetType = ReadAloudBgmTrack.TYPE_BGM,
                    name = "燃曲",
                    fileName = "battle.mp3",
                    filePath = File(tempDir, "missing.mp3").absolutePath,
                    checksum = "deadbeef"
                )
            )
            sourceDb.readAloudBgmDao.upsertAssignmentCache(
                ReadAloudBgmAssignmentCache(
                    cacheKey = "bgm:book1:0",
                    bookUrl = "https://example.com/book1",
                    chapterIndex = 0,
                    assignmentsJson = """[{"track":"燃曲"}]""",
                    status = ReadAloudBgmAssignmentCache.STATUS_SUCCESS
                )
            )

            val memoryItem = AiMemoryItem(
                memoryId = "mem-1",
                scope = AiMemoryItem.SCOPE_BOOK,
                bookKey = "book1",
                subject = "林渊",
                predicate = "身份",
                objectValue = "剑修",
                content = "主角林渊是青云宗剑修 sword",
                fingerprint = "fp-1"
            )
            val memoryFragment = AiMemoryFragment(
                fragmentId = "frag-1",
                scope = AiMemoryItem.SCOPE_BOOK,
                bookKey = "book1",
                title = "初入宗门",
                content = "风雪夜拜入山门 snow",
                chapterTitle = "第一章",
                contentHash = "hash-1"
            )
            sourceDb.aiMemoryDao.upsertItem(memoryItem)
            sourceDb.aiMemoryDao.upsertFragment(memoryFragment)

            sourceDb.bookAiChapterSummaryDao.upsert(
                BookAiChapterSummary(
                    cacheKey = "sum:book1:0",
                    bookUrl = "https://example.com/book1",
                    chapterIndex = 0,
                    summary = "本章介绍主角背景"
                )
            )

            val ruleId = sourceDb.paragraphRuleDao.insert(
                ParagraphRule(name = "去广告", script = "text.replace('ad', '')", updateTime = 333L)
            )
            sourceDb.paragraphRuleDao.insertBookRule(
                BookParagraphRule(bookUrl = "https://example.com/book1", ruleId = ruleId, enabled = true, order = 2)
            )
            sourceDb.paragraphRuleDao.putVar(
                ParagraphRuleVar(ruleId = ruleId, name = "prefix", value = "test")
            )

            sourceDb.readMenuCustomButtonDao.insert(
                ReadMenuCustomButton(
                    name = "快捷AI",
                    iconPath = File(tempDir, "missing_icon.png").absolutePath,
                    script = "openAi()",
                    updateTime = 444L
                )
            )

            // Offset targetDb autoincrement IDs to prove FK remapping works
            val dummyGroupId = targetDb.readAloudBgmDao.insertGroup(ReadAloudBgmGroup(name = "占位组", createdAt = 1L))
            val dummyRuleId = targetDb.paragraphRuleDao.insert(ParagraphRule(name = "占位规则", script = "noop()", updateTime = 1L))
            assertTrue(dummyGroupId > 0L && dummyRuleId > 0L)

            val backupDir = File(tempDir, "backup").apply { mkdirs() }
            ExtendedFeatureBackup.exportAll(sourceDb, backupDir) { aes.encryptBase64(it) }

            val errors = mutableListOf<Pair<String, Throwable>>()
            ExtendedFeatureBackup.restoreAll(targetDb, backupDir, { aes.decryptStr(it) }) { label, e ->
                errors.add(label to e)
            }
            assertTrue("Unexpected restore errors: $errors", errors.isEmpty())

            // Restore a second time to verify idempotency
            ExtendedFeatureBackup.restoreAll(targetDb, backupDir, { aes.decryptStr(it) }) { label, e ->
                errors.add(label to e)
            }
            assertTrue("Unexpected second restore errors: $errors", errors.isEmpty())

            // Role caches: success restored, running excluded
            assertEquals(1, targetDb.aiReadAloudRoleCacheDao.all().size)
            assertNotNull(targetDb.aiReadAloudRoleCacheDao.get("book1:0:success"))
            assertNull(targetDb.aiReadAloudRoleCacheDao.get("book1:1:running"))

            // BGM: remapped FK & idempotent
            val restoredGroups = targetDb.readAloudBgmDao.groups()
            assertEquals(2, restoredGroups.size)
            val battleGroup = restoredGroups.first { it.name == "战斗配乐" }
            val restoredTracks = targetDb.readAloudBgmDao.tracks()
            assertEquals(1, restoredTracks.size)
            assertEquals(battleGroup.id, restoredTracks.single().groupId)
            assertEquals("", restoredTracks.single().filePath)
            assertEquals(1, targetDb.readAloudBgmDao.allAssignmentCaches().size)

            // AI memory + FTS index rows synced (query raw FTS4 tables because existing searchItems uses FTS5 bm25())
            assertEquals(1, targetDb.aiMemoryDao.allItems().size)
            assertEquals(1, targetDb.aiMemoryDao.allFragments().size)
            targetDb.openHelper.readableDatabase.query(
                "SELECT memoryId FROM ai_memory_items_fts WHERE ai_memory_items_fts MATCH ?",
                arrayOf("sword")
            ).use { cursor ->
                assertEquals(1, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals("mem-1", cursor.getString(0))
            }
            targetDb.openHelper.readableDatabase.query(
                "SELECT fragmentId FROM ai_memory_fragments_fts WHERE ai_memory_fragments_fts MATCH ?",
                arrayOf("snow")
            ).use { cursor ->
                assertEquals(1, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals("frag-1", cursor.getString(0))
            }

            // Chapter summary
            assertEquals("本章介绍主角背景", targetDb.bookAiChapterSummaryDao.get("sum:book1:0")?.summary)

            // Paragraph rules: remapped FK & idempotent
            val restoredRules = targetDb.paragraphRuleDao.all()
            assertEquals(2, restoredRules.size)
            val adRule = restoredRules.first { it.name == "去广告" }
            assertEquals(adRule.id, targetDb.paragraphRuleDao.allBookRules().single().ruleId)
            assertEquals("test", targetDb.paragraphRuleDao.varValue(adRule.id, "prefix"))

            // Read menu custom buttons: idempotent
            val restoredButtons = targetDb.readMenuCustomButtonDao.all()
            assertEquals(1, restoredButtons.size)
            assertEquals("快捷AI", restoredButtons.single().name)
            assertEquals("", restoredButtons.single().iconPath)
        } finally {
            sourceDb.close()
            targetDb.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun legacyBackupWithoutExtendedFilesIsNoOp() {
        val db = newDb()
        val emptyDir = createTempDirectory("legacy_empty_backup").toFile()
        try {
            db.readMenuCustomButtonDao.insert(ReadMenuCustomButton(name = "已有按钮", script = "ok()"))
            val restoredPlugins = ExtendedFeatureBackup.restoreAll(db, emptyDir, { it })
            assertFalse(restoredPlugins)
            assertEquals(1, db.readMenuCustomButtonDao.all().size)
        } finally {
            db.close()
            emptyDir.deleteRecursively()
        }
    }

    @Test
    fun restorePreferenceValuePreservesStringSet() {
        val sp = RuntimeEnvironment.getApplication()
            .getSharedPreferences("restore_string_set_test", Context.MODE_PRIVATE)
        val expected = setOf("alpha", "beta", "gamma")
        sp.edit().apply {
            Restore.putPreferenceValue(this, "tags", expected)
            commit()
        }
        assertEquals(expected, sp.getStringSet("tags", emptySet()))
    }
}
