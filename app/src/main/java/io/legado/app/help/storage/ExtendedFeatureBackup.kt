package io.legado.app.help.storage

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
import io.legado.app.utils.FileUtils
import io.legado.app.utils.GSON
import java.io.File
import java.util.concurrent.Callable

internal object ExtendedFeatureBackup {

    const val TTS_PLUGINS_FILE = "ttsPlugins.json"
    const val AI_ROLE_CACHE_FILE = "aiReadAloudRoleCache.json"
    const val READ_ALOUD_BGM_FILE = "readAloudBgm.json"
    const val AI_MEMORY_FILE = "aiMemory.json"
    const val AI_CHAPTER_SUMMARY_FILE = "bookAiChapterSummaries.json"
    const val PARAGRAPH_RULES_FILE = "paragraphRules.json"
    const val READ_MENU_BUTTONS_FILE = "readMenuCustomButtons.json"

    val backupFileNames = arrayOf(
        TTS_PLUGINS_FILE,
        AI_ROLE_CACHE_FILE,
        READ_ALOUD_BGM_FILE,
        AI_MEMORY_FILE,
        AI_CHAPTER_SUMMARY_FILE,
        PARAGRAPH_RULES_FILE,
        READ_MENU_BUTTONS_FILE
    )

    private val sha256Pattern = Regex("^[0-9a-fA-F]{64}$")

    data class TtsPluginBackupSnapshot(
        val engines: List<TtsVoicePackEngine> = emptyList(),
        val speakers: List<TtsVoicePackSpeaker> = emptyList(),
        val trusts: List<TtsPluginTrust> = emptyList()
    )

    data class ReadAloudBgmBackupSnapshot(
        val groups: List<ReadAloudBgmGroup> = emptyList(),
        val tracks: List<ReadAloudBgmTrack> = emptyList(),
        val assignmentCaches: List<ReadAloudBgmAssignmentCache> = emptyList()
    )

    data class AiMemoryBackupSnapshot(
        val items: List<AiMemoryItem> = emptyList(),
        val fragments: List<AiMemoryFragment> = emptyList()
    )

    data class ParagraphRuleBackupSnapshot(
        val rules: List<ParagraphRule> = emptyList(),
        val bookRules: List<BookParagraphRule> = emptyList(),
        val vars: List<ParagraphRuleVar> = emptyList()
    )

    fun exportAll(
        db: AppDatabase,
        backupDir: File,
        encrypt: (String) -> String
    ) {
        val ttsSnapshot = db.runInTransaction(Callable {
            TtsPluginBackupSnapshot(
                engines = db.ttsPluginDao.allEngines(),
                speakers = db.ttsPluginDao.allSpeakers(),
                trusts = db.ttsPluginDao.allTrust()
            )
        })
        if (ttsSnapshot.engines.isNotEmpty() || ttsSnapshot.speakers.isNotEmpty() || ttsSnapshot.trusts.isNotEmpty()) {
            // Engine configJson carries API keys, Doubao cookies, and tokens: encrypt like servers.json.
            val json = GSON.toJson(ttsSnapshot)
            writeText(backupDir, TTS_PLUGINS_FILE, encrypt(json))
        }

        val roleCaches = db.aiReadAloudRoleCacheDao.all().filter {
            it.cacheKey.isNotBlank() &&
                it.bookUrl.isNotBlank() &&
                it.status != AiReadAloudRoleCache.STATUS_RUNNING &&
                it.status != AiReadAloudRoleCache.STATUS_PENDING
        }
        if (roleCaches.isNotEmpty()) {
            writeText(backupDir, AI_ROLE_CACHE_FILE, GSON.toJson(roleCaches))
        }

        val bgmSnapshot = db.runInTransaction(Callable {
            ReadAloudBgmBackupSnapshot(
                groups = db.readAloudBgmDao.groups(),
                tracks = db.readAloudBgmDao.tracks(),
                assignmentCaches = db.readAloudBgmDao.allAssignmentCaches().filter {
                    it.status != ReadAloudBgmAssignmentCache.STATUS_RUNNING
                }
            )
        })
        if (bgmSnapshot.groups.isNotEmpty() || bgmSnapshot.tracks.isNotEmpty() || bgmSnapshot.assignmentCaches.isNotEmpty()) {
            writeText(backupDir, READ_ALOUD_BGM_FILE, GSON.toJson(bgmSnapshot))
        }

        val memorySnapshot = db.runInTransaction(Callable {
            AiMemoryBackupSnapshot(
                items = db.aiMemoryDao.allItems(),
                fragments = db.aiMemoryDao.allFragments()
            )
        })
        if (memorySnapshot.items.isNotEmpty() || memorySnapshot.fragments.isNotEmpty()) {
            writeText(backupDir, AI_MEMORY_FILE, GSON.toJson(memorySnapshot))
        }

        val summaries = db.bookAiChapterSummaryDao.all().filter {
            it.cacheKey.isNotBlank() && it.bookUrl.isNotBlank()
        }
        if (summaries.isNotEmpty()) {
            writeText(backupDir, AI_CHAPTER_SUMMARY_FILE, GSON.toJson(summaries))
        }

        val paragraphSnapshot = db.runInTransaction(Callable {
            ParagraphRuleBackupSnapshot(
                rules = db.paragraphRuleDao.all(),
                bookRules = db.paragraphRuleDao.allBookRules(),
                vars = db.paragraphRuleDao.allVars()
            )
        })
        if (paragraphSnapshot.rules.isNotEmpty() || paragraphSnapshot.bookRules.isNotEmpty() || paragraphSnapshot.vars.isNotEmpty()) {
            writeText(backupDir, PARAGRAPH_RULES_FILE, GSON.toJson(paragraphSnapshot))
        }

        val buttons = db.readMenuCustomButtonDao.all()
        if (buttons.isNotEmpty()) {
            writeText(backupDir, READ_MENU_BUTTONS_FILE, GSON.toJson(buttons))
        }
    }

    fun restoreAll(
        db: AppDatabase,
        backupDir: File,
        decrypt: (String) -> String,
        onError: (String, Throwable) -> Unit = { _, _ -> }
    ): Boolean {
        var restoredPlugins = false
        runRestoreSection("TTS 插件配置", onError) {
            restoredPlugins = restoreTtsPlugins(db, File(backupDir, TTS_PLUGINS_FILE), decrypt)
        }
        runRestoreSection("章节角色识别缓存", onError) {
            restoreAiRoleCaches(db, File(backupDir, AI_ROLE_CACHE_FILE))
        }
        runRestoreSection("朗读 BGM 与音效", onError) {
            restoreReadAloudBgm(db, File(backupDir, READ_ALOUD_BGM_FILE))
        }
        runRestoreSection("AI 记忆", onError) {
            restoreAiMemory(db, File(backupDir, AI_MEMORY_FILE))
        }
        runRestoreSection("AI 章节摘要", onError) {
            restoreAiChapterSummaries(db, File(backupDir, AI_CHAPTER_SUMMARY_FILE))
        }
        runRestoreSection("段落规则", onError) {
            restoreParagraphRules(db, File(backupDir, PARAGRAPH_RULES_FILE))
        }
        runRestoreSection("自定义阅读菜单按钮", onError) {
            restoreReadMenuButtons(db, File(backupDir, READ_MENU_BUTTONS_FILE))
        }
        return restoredPlugins
    }

    private fun restoreTtsPlugins(
        db: AppDatabase,
        file: File,
        decrypt: (String) -> String
    ): Boolean {
        if (!file.isFile) return false
        val raw = file.readText(Charsets.UTF_8)
        val json = if (raw.trimStart().startsWith("{")) raw else decrypt(raw)
        val snapshot = GSON.fromJson(json, TtsPluginBackupSnapshot::class.java) ?: return false
        var changed = false
        db.runInTransaction {
            val dao = db.ttsPluginDao
            snapshot.engines.orEmpty().forEach { engine ->
                val code = engine.engineCode.trim()
                if (code.isBlank()) return@forEach
                val existing = dao.getEngine(code)
                val resolvedPackPath = existingPathOrEmpty(existing?.packPath)
                    .ifBlank { existingPathOrEmpty(engine.packPath) }
                dao.upsertEngine(
                    engine.copy(
                        engineCode = code,
                        packPath = resolvedPackPath,
                        configJson = engine.configJson.ifBlank { "{}" }
                    )
                )
                changed = true
            }

            val validSpeakers = snapshot.speakers.orEmpty().mapNotNull { speaker ->
                val id = speaker.id.trim()
                val engineCode = speaker.engineCode.trim()
                val code = speaker.code.trim()
                if (id.isBlank() || engineCode.isBlank() || code.isBlank()) return@mapNotNull null
                // Maintain FK integrity if an engine entry was missing or filtered out.
                if (dao.getEngine(engineCode) == null) return@mapNotNull null
                val existing = dao.getSpeakerById(id)
                val resolvedAvatar = existingPathOrEmpty(existing?.avatarPath)
                    .ifBlank { existingPathOrEmpty(speaker.avatarPath) }
                speaker.copy(
                    id = id,
                    engineCode = engineCode,
                    code = code,
                    avatarPath = resolvedAvatar,
                    stylesJson = speaker.stylesJson.ifBlank { "[]" },
                    tagsJson = speaker.tagsJson.ifBlank { "[]" }
                )
            }
            if (validSpeakers.isNotEmpty()) {
                dao.upsertSpeakers(validSpeakers)
                changed = true
            }

            snapshot.trusts.orEmpty().forEach { trust ->
                val pkg = trust.packageName.trim()
                val cert = trust.pinnedCertSha256.trim()
                // Never restore an unpinned or malformed trust record.
                if (pkg.isBlank() || !sha256Pattern.matches(cert)) return@forEach
                dao.upsertTrust(
                    trust.copy(
                        packageName = pkg,
                        pinnedCertSha256 = cert.lowercase()
                    )
                )
                changed = true
            }
        }
        return changed
    }

    private fun restoreAiRoleCaches(db: AppDatabase, file: File) {
        if (!file.isFile) return
        val rows = GSON.fromJson(file.readText(Charsets.UTF_8), Array<AiReadAloudRoleCache>::class.java)
            ?.toList()
            ?: return
        db.runInTransaction {
            val dao = db.aiReadAloudRoleCacheDao
            rows.forEach { row ->
                if (row.cacheKey.isBlank() || row.bookUrl.isBlank()) return@forEach
                if (row.status == AiReadAloudRoleCache.STATUS_RUNNING ||
                    row.status == AiReadAloudRoleCache.STATUS_PENDING
                ) {
                    return@forEach
                }
                dao.upsert(row)
            }
        }
    }

    private fun restoreReadAloudBgm(db: AppDatabase, file: File) {
        if (!file.isFile) return
        val snapshot = GSON.fromJson(file.readText(Charsets.UTF_8), ReadAloudBgmBackupSnapshot::class.java)
            ?: return
        db.runInTransaction {
            val dao = db.readAloudBgmDao
            val existingGroups = dao.groups().toMutableList()
            val usedGroupIds = mutableSetOf<Long>()
            val groupIdMap = mutableMapOf<Long, Long>()

            snapshot.groups.orEmpty().forEach { group ->
                val name = group.name.trim()
                if (name.isBlank()) return@forEach
                val assetType = ReadAloudBgmTrack.normalizeAssetType(group.assetType)
                val unused = existingGroups.filterNot { it.id in usedGroupIds }
                val match = unused.firstOrNull {
                    ReadAloudBgmTrack.normalizeAssetType(it.assetType) == assetType &&
                        it.name == name &&
                        it.createdAt == group.createdAt
                } ?: unused.filter {
                    ReadAloudBgmTrack.normalizeAssetType(it.assetType) == assetType &&
                        it.name == name
                }.singleOrNull()
                if (match != null) {
                    dao.updateGroup(group.copy(id = match.id, name = name, assetType = assetType))
                    usedGroupIds.add(match.id)
                    if (group.id > 0L) groupIdMap[group.id] = match.id
                } else {
                    val insertedId = dao.insertGroup(group.copy(id = 0L, name = name, assetType = assetType))
                    usedGroupIds.add(insertedId)
                    existingGroups.add(group.copy(id = insertedId, name = name, assetType = assetType))
                    if (group.id > 0L) groupIdMap[group.id] = insertedId
                }
            }

            val existingTracks = dao.tracks().toMutableList()
            val usedTrackIds = mutableSetOf<Long>()
            snapshot.tracks.orEmpty().forEach { track ->
                val assetType = ReadAloudBgmTrack.normalizeAssetType(track.assetType)
                val mappedGroupId = if (track.groupId == 0L) 0L else groupIdMap[track.groupId] ?: 0L
                val unused = existingTracks.filterNot { it.id in usedTrackIds }
                val match = if (track.checksum.isNotBlank()) {
                    unused.firstOrNull {
                        ReadAloudBgmTrack.normalizeAssetType(it.assetType) == assetType &&
                            it.checksum == track.checksum
                    }
                } else {
                    unused.firstOrNull {
                        ReadAloudBgmTrack.normalizeAssetType(it.assetType) == assetType &&
                            it.fileName == track.fileName &&
                            it.name == track.name
                    }
                }
                val resolvedPath = existingPathOrEmpty(match?.filePath)
                    .ifBlank { existingPathOrEmpty(track.filePath) }
                if (match != null) {
                    val updated = track.copy(
                        id = match.id,
                        groupId = mappedGroupId,
                        assetType = assetType,
                        filePath = resolvedPath
                    )
                    dao.updateTrack(updated)
                    usedTrackIds.add(match.id)
                } else {
                    val inserted = track.copy(
                        id = 0L,
                        groupId = mappedGroupId,
                        assetType = assetType,
                        filePath = resolvedPath
                    )
                    val newId = dao.insertTrack(inserted)
                    usedTrackIds.add(newId)
                    existingTracks.add(inserted.copy(id = newId))
                }
            }

            snapshot.assignmentCaches.orEmpty().forEach { cache ->
                if (cache.cacheKey.isBlank() || cache.bookUrl.isBlank()) return@forEach
                if (cache.status == ReadAloudBgmAssignmentCache.STATUS_RUNNING) return@forEach
                dao.upsertAssignmentCache(cache)
            }
        }
    }

    private fun restoreAiMemory(db: AppDatabase, file: File) {
        if (!file.isFile) return
        val snapshot = GSON.fromJson(file.readText(Charsets.UTF_8), AiMemoryBackupSnapshot::class.java)
            ?: return
        db.runInTransaction {
            val dao = db.aiMemoryDao
            val itemIdByFingerprint = dao.allItems()
                .filter { it.fingerprint.isNotBlank() }
                .associate { it.fingerprint to it.memoryId }
                .toMutableMap()
            snapshot.items.orEmpty().forEach { item ->
                if (item.memoryId.isBlank()) return@forEach
                if (item.fingerprint.isNotBlank()) {
                    val supersededId = itemIdByFingerprint[item.fingerprint]
                    if (supersededId != null && supersededId != item.memoryId) {
                        dao.deleteItemFts(supersededId)
                    }
                    itemIdByFingerprint[item.fingerprint] = item.memoryId
                }
                dao.upsertItem(item)
                dao.deleteItemFts(item.memoryId)
                dao.upsertItemFts(
                    memoryId = item.memoryId,
                    subject = item.subject,
                    predicate = item.predicate,
                    objectValue = item.objectValue,
                    content = item.content
                )
            }

            val fragmentIdByHash = dao.allFragments()
                .filter { it.contentHash.isNotBlank() }
                .associate { it.contentHash to it.fragmentId }
                .toMutableMap()
            snapshot.fragments.orEmpty().forEach { fragment ->
                if (fragment.fragmentId.isBlank()) return@forEach
                if (fragment.contentHash.isNotBlank()) {
                    val supersededId = fragmentIdByHash[fragment.contentHash]
                    if (supersededId != null && supersededId != fragment.fragmentId) {
                        dao.deleteFragmentFts(supersededId)
                    }
                    fragmentIdByHash[fragment.contentHash] = fragment.fragmentId
                }
                dao.upsertFragment(fragment)
                dao.deleteFragmentFts(fragment.fragmentId)
                dao.upsertFragmentFts(
                    fragmentId = fragment.fragmentId,
                    title = fragment.title,
                    content = fragment.content,
                    chapterTitle = fragment.chapterTitle
                )
            }
        }
    }

    private fun restoreAiChapterSummaries(db: AppDatabase, file: File) {
        if (!file.isFile) return
        val rows = GSON.fromJson(file.readText(Charsets.UTF_8), Array<BookAiChapterSummary>::class.java)
            ?.toList()
            ?: return
        db.runInTransaction {
            val dao = db.bookAiChapterSummaryDao
            rows.forEach { row ->
                if (row.cacheKey.isBlank() || row.bookUrl.isBlank()) return@forEach
                dao.upsert(row)
            }
        }
    }

    private fun restoreParagraphRules(db: AppDatabase, file: File) {
        if (!file.isFile) return
        val snapshot = GSON.fromJson(file.readText(Charsets.UTF_8), ParagraphRuleBackupSnapshot::class.java)
            ?: return
        db.runInTransaction {
            val dao = db.paragraphRuleDao
            val existingRules = dao.all().toMutableList()
            val usedRuleIds = mutableSetOf<Long>()
            val ruleIdMap = mutableMapOf<Long, Long>()

            snapshot.rules.orEmpty().forEach { rule ->
                val unused = existingRules.filterNot { it.id in usedRuleIds }
                val match = unused.firstOrNull {
                    it.name == rule.name && it.script == rule.script
                } ?: unused.filter {
                    it.name == rule.name && it.updateTime == rule.updateTime
                }.singleOrNull()
                if (match != null) {
                    dao.update(rule.copy(id = match.id))
                    usedRuleIds.add(match.id)
                    if (rule.id > 0L) ruleIdMap[rule.id] = match.id
                } else {
                    val insertedId = dao.insert(rule.copy(id = 0L))
                    usedRuleIds.add(insertedId)
                    existingRules.add(rule.copy(id = insertedId))
                    if (rule.id > 0L) ruleIdMap[rule.id] = insertedId
                }
            }

            snapshot.bookRules.orEmpty().forEach { bookRule ->
                if (bookRule.bookUrl.isBlank()) return@forEach
                val mappedRuleId = ruleIdMap[bookRule.ruleId] ?: return@forEach
                dao.insertBookRule(bookRule.copy(ruleId = mappedRuleId))
            }

            snapshot.vars.orEmpty().forEach { ruleVar ->
                if (ruleVar.name.isBlank()) return@forEach
                val mappedRuleId = ruleIdMap[ruleVar.ruleId] ?: return@forEach
                dao.putVar(ruleVar.copy(ruleId = mappedRuleId))
            }
        }
    }

    private fun restoreReadMenuButtons(db: AppDatabase, file: File) {
        if (!file.isFile) return
        val buttons = GSON.fromJson(file.readText(Charsets.UTF_8), Array<ReadMenuCustomButton>::class.java)
            ?.toList()
            ?: return
        db.runInTransaction {
            val dao = db.readMenuCustomButtonDao
            val existingButtons = dao.all().toMutableList()
            val usedIds = mutableSetOf<Long>()
            buttons.forEach { button ->
                val unused = existingButtons.filterNot { it.id in usedIds }
                val match = unused.firstOrNull {
                    it.name == button.name && it.script == button.script
                } ?: unused.filter {
                    it.name == button.name && it.updateTime == button.updateTime
                }.singleOrNull()
                val resolvedIcon = existingPathOrEmpty(match?.iconPath)
                    .ifBlank { existingPathOrEmpty(button.iconPath) }
                if (match != null) {
                    dao.update(button.copy(id = match.id, iconPath = resolvedIcon))
                    usedIds.add(match.id)
                } else {
                    val inserted = button.copy(id = 0L, iconPath = resolvedIcon)
                    val newId = dao.insert(inserted)
                    usedIds.add(newId)
                    existingButtons.add(inserted.copy(id = newId))
                }
            }
        }
    }

    private fun writeText(backupDir: File, fileName: String, content: String) {
        FileUtils.createFileIfNotExist(File(backupDir, fileName).absolutePath)
            .writeText(content, Charsets.UTF_8)
    }

    private fun existingPathOrEmpty(path: String?): String {
        val candidate = path?.trim().orEmpty()
        if (candidate.isBlank()) return ""
        return if (File(candidate).exists()) candidate else ""
    }

    private inline fun runRestoreSection(
        label: String,
        onError: (String, Throwable) -> Unit,
        block: () -> Unit
    ) {
        runCatching(block).onFailure { onError(label, it) }
    }
}
