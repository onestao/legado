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
            ExtendedFeatureBackup.exportAll(sourceDb, backupDir, { aes.encryptBase64(it) }, { aes.decryptStr(it) })
            val rawFile = File(backupDir, ExtendedFeatureBackup.TTS_PLUGINS_FILE)
            assertTrue(rawFile.isFile)
            assertFalse(rawFile.readText(Charsets.UTF_8).contains("sk-secret-123"))

            // Seed target with an existing valid local packPath on the same engineCode
            targetDb.ttsPluginDao.upsertEngine(
                TtsVoicePackEngine(
                    engineCode = "cloud_doubao_1234",
                    name = "旧名",
                    packPath = localPackDir.absolutePath,
                    configJson = "{}",
                    sourcePluginId = "io.legado.plugin.tts.doubao"
                )
            )

            val localAvatar = File(tempDir,"target-avatar.png").apply { writeText("synthetic avatar") }
            targetDb.ttsPluginDao.upsertSpeakers(listOf(
                TtsVoicePackSpeaker(id="cloud_doubao_1234::zh_female",engineCode="cloud_doubao_1234",code="zh_female",name="Old",avatarPath=localAvatar.absolutePath),
                TtsVoicePackSpeaker(id="unrelated",engineCode="cloud_doubao_1234",code="target-only",name="Keep")
            ))
            targetDb.ttsPluginDao.upsertTrust(TtsPluginTrust("io.legado.plugin.tts.doubao",true,validCert))
            sourceDb.ttsPluginDao.upsertTrust(TtsPluginTrust("fixture.disabled",false,""))
            targetDb.ttsPluginDao.upsertTrust(TtsPluginTrust("fixture.disabled",true,validCert))
            // Re-export the explicit disabled record.
            ExtendedFeatureBackup.exportAll(sourceDb,backupDir,{aes.encryptBase64(it)},{aes.decryptStr(it)})
            val quarantine = File(tempDir,"quarantine")
            val report = ExtendedFeatureBackup.restoreAll(targetDb, backupDir, quarantine,
                { aes.decryptStr(it) }, { aes.encryptBase64(it) }, mapOf("io.legado.plugin.tts.doubao" to validCert))
            assertTrue(report.pluginsChanged)
            assertFalse(report.complete) // malformed trust rejected explicitly
            assertEquals(ExtendedFeatureBackup.Status.PARTIAL,report.sections.first().status)
            assertFalse(targetDb.ttsPluginDao.getTrust("fixture.disabled")!!.enabled)
            assertEquals(validCert,targetDb.ttsPluginDao.getTrust("fixture.disabled")!!.pinnedCertSha256)
            assertTrue(report.pluginIdentities.engineCodes.isEmpty())
            assertTrue(report.pluginIdentities.speakerIds.isEmpty())

            val engine = targetDb.ttsPluginDao.getEngine("cloud_doubao_1234")
            assertNotNull(engine)
            assertEquals("旧名", engine?.name)
            assertEquals("{}", engine?.configJson)
            assertEquals(localPackDir.absolutePath, engine?.packPath)

            val speaker = targetDb.ttsPluginDao.getSpeaker("cloud_doubao_1234", "zh_female")
            assertNotNull(speaker)
            assertEquals(1.0f, speaker?.speed)
            assertEquals("[]", speaker?.tagsJson)
            assertEquals(localAvatar.absolutePath,speaker?.avatarPath)
            assertEquals("Keep",targetDb.ttsPluginDao.getSpeakerById("unrelated")?.name)

            val validTrust = targetDb.ttsPluginDao.getTrust("io.legado.plugin.tts.doubao")
            assertNotNull(validTrust)
            assertEquals(validCert.lowercase(), validTrust?.pinnedCertSha256)
            assertTrue(validTrust!!.enabled)
            assertNull(targetDb.ttsPluginDao.getTrust("io.legado.plugin.unpinned"))
            // A genuine new device may keep the undeployed engine disabled;
            // existing exact locally approved configuration can be mapped.
            targetDb.ttsPluginDao.updateRestoredEngine(sourceDb.ttsPluginDao.getEngine("cloud_doubao_1234")!!
                .copy(packPath=localPackDir.absolutePath))
            targetDb.ttsPluginDao.updateSpeaker(sourceDb.ttsPluginDao.getSpeaker("cloud_doubao_1234","zh_female")!!
                .copy(avatarPath=localAvatar.absolutePath))
            val exactReport=ExtendedFeatureBackup.restoreAll(targetDb,backupDir,quarantine,
                {aes.decryptStr(it)},{aes.encryptBase64(it)},mapOf("io.legado.plugin.tts.doubao" to validCert))
            assertEquals(mapOf("cloud_doubao_1234" to "cloud_doubao_1234"),exactReport.pluginIdentities.engineCodes)
            assertEquals(mapOf("cloud_doubao_1234::zh_female" to "cloud_doubao_1234::zh_female"),exactReport.pluginIdentities.speakerIds)
            // Repeat under different actual installed signature: do not overwrite the locally approved config.
            targetDb.ttsPluginDao.updateEngineConfig("cloud_doubao_1234","{\"local\":true}",300L)
            val mismatch = ExtendedFeatureBackup.restoreAll(targetDb,backupDir,quarantine,
                {aes.decryptStr(it)},{aes.encryptBase64(it)},mapOf("io.legado.plugin.tts.doubao" to "B2".repeat(32)))
            assertFalse(mismatch.complete)
            assertTrue(mismatch.pluginIdentities.engineCodes.isEmpty())
            assertTrue(mismatch.pluginIdentities.speakerIds.isEmpty())
            assertEquals("{\"local\":true}",targetDb.ttsPluginDao.getEngine("cloud_doubao_1234")?.configJson)
            assertEquals("Keep",targetDb.ttsPluginDao.getSpeakerById("unrelated")?.name)
        } finally {
            sourceDb.close()
            targetDb.close()
            tempDir.deleteRecursively()
        }
    }

    /** The modern scope must not pre-populate legacy empty audio rows, even
     * when its manifest fails validation. Authentication alone is not approval. */
    @Test fun modernAudioMetadataIsQuarantinedWithoutLegacyPlaceholders(){
        val source=newDb();val target=newDb()
        val root=createTempDirectory("modern-audio-deferred").toFile()
        val aes=newAes()
        try {
            val group=source.readAloudBgmDao.insertGroup(ReadAloudBgmGroup(name="Foreign fixture"))
            source.readAloudBgmDao.insertTrack(ReadAloudBgmTrack(groupId=group,name="Foreign sound",
                fileName="foreign.wav",checksum="a".repeat(32),enabled=true))
            val keptGroup=ReadAloudBgmGroup(id=44,name="Local fixture")
            val kept=ReadAloudBgmTrack(id=45,groupId=44,name="Local audio",checksum="b".repeat(32),enabled=true)
            target.readAloudBgmDao.insertGroup(keptGroup);target.readAloudBgmDao.insertTrack(kept)
            val assignment=ReadAloudBgmAssignmentCache(cacheKey="local",bookUrl="fixture",
                assignmentsJson="""{"assignments":[{"trackId":45}],"soundEffects":[]}""")
            target.readAloudBgmDao.upsertAssignmentCache(assignment)
            val backup=File(root,"backup").apply{mkdir()}
            val quarantine=File(root,"quarantine")
            ExtendedFeatureBackup.exportAll(source,backup,aes::encryptBase64,aes::decryptStr)
            val metadata=File(backup,ExtendedFeatureBackup.READ_ALOUD_BGM_FILE)
            File(backup,ProtectedBgmAssets.DIRECTORY).mkdir()
            val report=ExtendedFeatureBackup.restoreAll(target,backup,quarantine,aes::decryptStr,aes::encryptBase64)
            assertFalse(report.complete)
            val section=report.sections.single{it.name=="朗读 BGM 与音效"}
            assertEquals(ExtendedFeatureBackup.Status.QUARANTINED,section.status)
            assertEquals(0,section.applied)
            assertEquals(listOf(keptGroup),target.readAloudBgmDao.groups())
            assertEquals(listOf(kept),target.readAloudBgmDao.tracks())
            assertEquals(listOf(assignment),target.readAloudBgmDao.allAssignmentCaches())
            val encrypted=File(quarantine,metadata.name+".pending").readText()
            assertEquals(metadata.readText(),aes.decryptStr(encrypted.split("\n",limit=3)[2]))
            assertTrue(metadata.delete())
            val broken=ExtendedFeatureBackup.restoreAll(target,backup,quarantine,aes::decryptStr,aes::encryptBase64)
            assertFalse(broken.complete)
            assertEquals(ExtendedFeatureBackup.Status.ERROR,broken.sections.single{it.name=="朗读 BGM 与音效"}.status)
            assertEquals(listOf(kept),target.readAloudBgmDao.tracks())
            assertEquals(listOf(assignment),target.readAloudBgmDao.allAssignmentCaches())
        }finally{source.close();target.close();root.deleteRecursively()}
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
            ExtendedFeatureBackup.exportAll(sourceDb, backupDir, { aes.encryptBase64(it) }, { aes.decryptStr(it) })

            val quarantine = File(tempDir,"quarantine")
            val report = ExtendedFeatureBackup.restoreAll(targetDb, backupDir, quarantine, {aes.decryptStr(it)}, {aes.encryptBase64(it)})
            assertFalse(report.complete)
            assertTrue(report.sections.none { it.status == ExtendedFeatureBackup.Status.ERROR })
            assertEquals(ExtendedFeatureBackup.Status.QUARANTINED,report.sections.single { it.name == "章节角色识别缓存" }.status)
            assertEquals(ExtendedFeatureBackup.Status.QUARANTINED,report.sections.single { it.name == "自定义阅读菜单按钮" }.status)
            val firstQuarantine = quarantine.listFiles()!!.associate { it.name to it.readText() }
            assertEquals(6,firstQuarantine.size)
            for ((name, encrypted) in firstQuarantine) {
                val split = encrypted.split("\n",limit=3)
                assertEquals("legado-quarantine-v1",split[0])
                assertFalse(encrypted.contains("林渊")); assertFalse(encrypted.contains("openAi()"))
                assertEquals(File(backupDir,name.removeSuffix(".pending")).readText(),aes.decryptStr(split[2]))
            }
            // First import still remaps the group and creates an inactive,
            // unresolved placeholder. A subsequent user adjustment must not
            // be overwritten by the archived metadata during a retry.
            val importedGroup = targetDb.readAloudBgmDao.groups().single { it.name == "战斗配乐" }
            val importedTrack = targetDb.readAloudBgmDao.tracks().single()
            assertEquals(importedGroup.id, importedTrack.groupId)
            assertEquals("", importedTrack.filePath)
            assertFalse(importedTrack.enabled)
            assertTrue(targetDb.readAloudBgmDao.allAssignmentCaches().isEmpty())
            val localAudio = File(tempDir,"local-bgm.mp3").apply { writeBytes(byteArrayOf(19,23,42)) }
            val localBytes = localAudio.readBytes()
            val localGroup = importedGroup.copy(sortOrder=37, updatedAt=987L)
            val localTrack = importedTrack.copy(groupId=dummyGroupId, name="Local track",
                fileName=localAudio.name, filePath=localAudio.absolutePath, tags="local-tag",
                defaultVolume=0.34f, durationMs=1234L, enabled=true, sortOrder=42, updatedAt=988L)
            val localAssignment = ReadAloudBgmAssignmentCache(
                cacheKey="bgm:book1:0", bookUrl="https://example.com/book1", chapterIndex=0,
                assignmentsJson="[]", status=ReadAloudBgmAssignmentCache.STATUS_SUCCESS)
            targetDb.readAloudBgmDao.updateGroup(localGroup)
            targetDb.readAloudBgmDao.updateTrack(localTrack)
            targetDb.readAloudBgmDao.upsertAssignmentCache(localAssignment)
            val second = ExtendedFeatureBackup.restoreAll(targetDb, backupDir, quarantine, {aes.decryptStr(it)}, {aes.encryptBase64(it)})
            assertTrue(second.sections.none { it.status == ExtendedFeatureBackup.Status.ERROR })
            assertEquals(firstQuarantine,quarantine.listFiles()!!.associate { it.name to it.readText() })
            assertEquals(0,targetDb.aiReadAloudRoleCacheDao.all().size)
            assertNull(targetDb.aiReadAloudRoleCacheDao.get("book1:0:success"))
            assertNull(targetDb.aiReadAloudRoleCacheDao.get("book1:1:running"))

            // BGM: original inactive import proved above; same-checksum retry
            // preserves the live record and the encrypted pending snapshot.
            val restoredGroups = targetDb.readAloudBgmDao.groups()
            assertEquals(2, restoredGroups.size)
            assertEquals(localGroup, restoredGroups.single { it.id == localGroup.id })
            assertEquals(listOf(localTrack), targetDb.readAloudBgmDao.tracks())
            assertEquals(listOf(localAssignment), targetDb.readAloudBgmDao.allAssignmentCaches())
            assertTrue(localBytes.contentEquals(localAudio.readBytes()))
            val bgmResult=second.sections.single { it.name=="朗读 BGM 与音效" }
            assertEquals(ExtendedFeatureBackup.Status.PARTIAL,bgmResult.status)
            assertEquals(0,bgmResult.applied)
            assertTrue(bgmResult.notes.any { it.contains("本机音频曲目设置保留") })

            // Two different user records with the archived checksum and no
            // unique name/time proof: neither is a verified restore target.
            val duplicateId=targetDb.readAloudBgmDao.insertTrack(
                localTrack.copy(id=0L,name="Other local track",tags="other-local"))
            val duplicate=checkNotNull(targetDb.readAloudBgmDao.track(duplicateId))
            assertTrue(duplicate.id!=localTrack.id)
            val third=ExtendedFeatureBackup.restoreAll(targetDb,backupDir,quarantine,
                {aes.decryptStr(it)},{aes.encryptBase64(it)})
            assertEquals(setOf(localTrack,duplicate),targetDb.readAloudBgmDao.tracks().toSet())
            assertEquals(localGroup,targetDb.readAloudBgmDao.groups().single { it.id==localGroup.id })
            assertEquals(listOf(localAssignment),targetDb.readAloudBgmDao.allAssignmentCaches())
            assertEquals(firstQuarantine,quarantine.listFiles()!!.associate { it.name to it.readText() })
            assertTrue(localBytes.contentEquals(localAudio.readBytes()))
            assertTrue(third.sections.single{it.name=="朗读 BGM 与音效"}.notes.any{it.contains("音频曲目身份冲突")})

            // P0b.1 intermediate guard: until scoped identity mapping exists,
            // these original P0a snapshots must remain encrypted and inert.
            // End-to-end restore/search expectations return in the later mapping stage.
            assertTrue(targetDb.aiMemoryDao.allItems().isEmpty())
            assertTrue(targetDb.aiMemoryDao.allFragments().isEmpty())
            assertTrue(targetDb.aiMemoryDao.searchItems("\"sword\"",AiMemoryItem.SCOPE_BOOK,"book1","").isEmpty())
            assertTrue(targetDb.aiMemoryDao.searchFragments("\"mountain\"",AiMemoryItem.SCOPE_BOOK,"book1","").isEmpty())
            assertNull(targetDb.bookAiChapterSummaryDao.get("sum:book1:0"))
            val restoredRules = targetDb.paragraphRuleDao.all()
            assertEquals(listOf(dummyRuleId),restoredRules.map { it.id })
            assertTrue(targetDb.paragraphRuleDao.allBookRules().isEmpty())
            listOf("AI 记忆","AI 章节摘要","段落规则").forEach { section ->
                assertEquals(ExtendedFeatureBackup.Status.QUARANTINED,report.sections.single { it.name==section }.status)
            }

            // Imported scripts remain inert until identity mapping and explicit review.
            assertTrue(targetDb.readMenuCustomButtonDao.all().isEmpty())
            // Another import must not overwrite unreconciled identity data.
            File(backupDir,ExtendedFeatureBackup.AI_ROLE_CACHE_FILE).writeText("[]")
            val conflict=ExtendedFeatureBackup.restoreAll(targetDb,backupDir,quarantine,{aes.decryptStr(it)},{aes.encryptBase64(it)})
            assertEquals(ExtendedFeatureBackup.Status.ERROR,conflict.sections.single{it.name=="章节角色识别缓存"}.status)
            assertEquals(firstQuarantine,quarantine.listFiles()!!.associate{it.name to it.readText()})
            assertTrue(targetDb.aiReadAloudRoleCacheDao.all().isEmpty())
        } finally {
            sourceDb.close()
            targetDb.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun encryptionFailureCannotPublishPlaintextAndNewDeviceRequiresConsent() {
        val source = newDb(); val target = newDb()
        val dir=createTempDirectory("tts_fail_closed").toFile(); val aes=newAes()
        try {
            val cert="AB".repeat(32)
            source.ttsPluginDao.upsertEngine(TtsVoicePackEngine("fixture_engine",name="Fixture",configJson="{\"token\":\"synthetic-only\"}",sourcePluginId="fixture.pkg"))
            source.ttsPluginDao.upsertTrust(TtsPluginTrust("fixture.pkg",true,cert))
            val failed=runCatching { ExtendedFeatureBackup.exportAll(source,dir,{ throw IllegalStateException("synthetic-only") },{it}) }
            assertTrue(failed.isFailure)
            assertFalse(failed.exceptionOrNull()!!.message.orEmpty().contains("synthetic-only"))
            assertFalse(File(dir,ExtendedFeatureBackup.TTS_PLUGINS_FILE).exists())
            assertTrue(runCatching { ExtendedFeatureBackup.exportAll(source,dir,{it},{it}) }.isFailure)
            assertFalse(File(dir,ExtendedFeatureBackup.TTS_PLUGINS_FILE).exists())
            ExtendedFeatureBackup.exportAll(source,dir,{aes.encryptBase64(it)},{aes.decryptStr(it)})
            val report=ExtendedFeatureBackup.restoreAll(target,dir,File(dir,"quarantine"),{aes.decryptStr(it)},{aes.encryptBase64(it)},mapOf("fixture.pkg" to cert))
            assertFalse(report.complete)
            assertTrue(report.pluginsChanged)
            assertFalse(target.ttsPluginDao.getTrust("fixture.pkg")!!.enabled)
            assertEquals(cert.lowercase(),target.ttsPluginDao.getTrust("fixture.pkg")!!.pinnedCertSha256)
            assertNotNull(target.ttsPluginDao.getEngine("fixture_engine"))
        } finally { source.close();target.close();dir.deleteRecursively() }
    }

    @Test
    fun corruptSectionReportsFailureWhileUnmappedSummaryStaysPending() {
        val db=newDb();val dir=createTempDirectory("partial_restore").toFile();val aes=newAes()
        try {
            db.ttsPluginDao.upsertTrust(TtsPluginTrust("fixture.local",true,"AB".repeat(32)))
            File(dir,ExtendedFeatureBackup.TTS_PLUGINS_FILE).writeText("broken synthetic ciphertext")
            File(dir,ExtendedFeatureBackup.AI_CHAPTER_SUMMARY_FILE).writeText(io.legado.app.utils.GSON.toJson(listOf(BookAiChapterSummary(cacheKey="fixture",bookUrl="fixture://book",summary="synthetic"))))
            val report=ExtendedFeatureBackup.restoreAll(db,dir,File(dir,"quarantine"),{aes.decryptStr(it)},{aes.encryptBase64(it)})
            assertFalse(report.complete);assertFalse(report.pluginsChanged)
            assertEquals(ExtendedFeatureBackup.Status.ERROR,report.sections.first().status)
            assertTrue(db.ttsPluginDao.getTrust("fixture.local")!!.enabled)
            assertNull(db.bookAiChapterSummaryDao.get("fixture"))
            assertEquals(ExtendedFeatureBackup.Status.QUARANTINED,report.sections.single { it.name=="AI 章节摘要" }.status)
            assertTrue(File(dir,"quarantine/${ExtendedFeatureBackup.AI_CHAPTER_SUMMARY_FILE}.pending").isFile)
        } finally {db.close();dir.deleteRecursively()}
    }

    @Test
    fun mixedVersionedSectionReportsOneErrorRetainsBothAndNeverActivates() {
        val db=newDb(); val dir=createTempDirectory("mixed_versions").toFile(); val aes=newAes()
        try {
            // All four versioned logical domains exercise the same real quarantine path.
            val pairs=listOf(
                Triple("AI 记忆",ExtendedFeatureBackup.AI_MEMORY_FILE,RestoreAiMemoryReferences.MEMORY_V1),
                Triple("AI 章节摘要",ExtendedFeatureBackup.AI_CHAPTER_SUMMARY_FILE,RestoreAiMemoryReferences.SUMMARY_V1),
                Triple("段落规则",ExtendedFeatureBackup.PARAGRAPH_RULES_FILE,RestoreExecutableRules.PARAGRAPH_V1),
                Triple("自定义阅读菜单按钮",ExtendedFeatureBackup.READ_MENU_BUTTONS_FILE,RestoreExecutableRules.BUTTONS_V1)
            )
            pairs.forEach { (_,old,current) ->
                File(dir,old).writeText("[]")
                File(dir,current).writeText(aes.encryptBase64("{\"version\":1}"))
            }
            val quarantine=File(dir,"quarantine")
            fun restore()=ExtendedFeatureBackup.restoreAll(db,dir,quarantine,{aes.decryptStr(it)},{aes.encryptBase64(it)})
            val first=restore()
            assertFalse(first.complete)
            assertEquals(first.sections.size,first.sections.map{it.name}.distinct().size)
            pairs.forEach { (label,_,_) -> assertEquals(ExtendedFeatureBackup.Status.ERROR,
                first.sections.single{it.name==label}.status) }
            val expected=pairs.flatMap{listOf(it.second,it.third)}.toSet()
            val stored=quarantine.listFiles()!!.associate{it.name to it.readText()}
            assertEquals(expected.map{"$it.pending"}.toSet(),stored.keys)
            expected.forEach { name ->
                val envelope=stored.getValue("$name.pending").split("\n",limit=3)
                assertEquals("legado-quarantine-v1",envelope[0])
                assertEquals(File(dir,name).readText(),aes.decryptStr(envelope[2]))
            }
            assertEquals(first,restore())
            assertEquals(stored,quarantine.listFiles()!!.associate{it.name to it.readText()})
            assertTrue(db.aiMemoryDao.allItems().isEmpty())
            assertTrue(db.aiMemoryDao.allFragments().isEmpty())
            assertTrue(db.bookAiChapterSummaryDao.all().isEmpty())
            assertTrue(db.paragraphRuleDao.all().isEmpty())
            assertTrue(db.readMenuCustomButtonDao.all().isEmpty())
        } finally { db.close();dir.deleteRecursively() }
    }

    @Test
    fun legacyBackupWithoutExtendedFilesIsNoOp() {
        val db = newDb()
        val emptyDir = createTempDirectory("legacy_empty_backup").toFile()
        try {
            db.readMenuCustomButtonDao.insert(ReadMenuCustomButton(name = "已有按钮", script = "ok()"))
            val report = ExtendedFeatureBackup.restoreAll(db,emptyDir,File(emptyDir,"quarantine"),{it},{it})
            assertFalse(report.pluginsChanged)
            assertTrue(report.complete)
            assertTrue(report.sections.all { it.status == ExtendedFeatureBackup.Status.MISSING })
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
