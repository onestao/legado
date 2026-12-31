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
import java.io.IOException
import java.security.MessageDigest
import android.util.Base64
import kotlinx.coroutines.CancellationException
import io.legado.app.help.config.AtomicByteFileStore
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
        RestoreRoleCacheReferences.EVIDENCE_FILE,
        READ_ALOUD_BGM_FILE,
        AI_MEMORY_FILE,
        AI_CHAPTER_SUMMARY_FILE,
        RestoreAiMemoryReferences.MEMORY_V1,
        RestoreAiMemoryReferences.SUMMARY_V1,
        PARAGRAPH_RULES_FILE,
        READ_MENU_BUTTONS_FILE,
        RestoreExecutableRules.PARAGRAPH_V1,
        RestoreExecutableRules.BUTTONS_V1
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

    fun captureBgm(db:AppDatabase):ReadAloudBgmBackupSnapshot = db.runInTransaction(Callable{
        ReadAloudBgmBackupSnapshot(db.readAloudBgmDao.groups(),db.readAloudBgmDao.tracks(),
            db.readAloudBgmDao.allAssignmentCaches().filter{
                it.status!=ReadAloudBgmAssignmentCache.STATUS_RUNNING
            })
    })

    fun exportAll(
        db: AppDatabase,
        backupDir: File,
        encrypt: (String) -> String,
        decrypt: (String) -> String,
        capturedRoleCache:RestoreRoleCacheReferences.BackupSnapshot?=null,
        capturedBgm:ReadAloudBgmBackupSnapshot?=null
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
            // Fail closed: verify ciphertext/round-trip before writing any bytes.
            writeText(backupDir, TTS_PLUGINS_FILE, encryptVerified(json, encrypt, decrypt))
        }

        val roleCache=capturedRoleCache?:db.runInTransaction(Callable {
            RestoreRoleCacheReferences.captureBackup(db,db.bookCharacterDao.allCharacters())
        })
        if(roleCache.rows.isNotEmpty()){
            writeText(backupDir,AI_ROLE_CACHE_FILE,GSON.toJson(roleCache.rows))
            RestoreRoleCacheReferences.exportEvidence(backupDir,roleCache,encrypt,decrypt)
        }

        val bgmSnapshot = capturedBgm?:captureBgm(db)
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
            RestoreAiMemoryReferences.export(backupDir,RestoreAiMemoryReferences.MEMORY_V1,GSON.toJsonTree(memorySnapshot),encrypt,decrypt)
        }

        val summaries = db.bookAiChapterSummaryDao.all().filter {
            it.cacheKey.isNotBlank() && it.bookUrl.isNotBlank()
        }
        if (summaries.isNotEmpty()) {
            RestoreAiMemoryReferences.export(backupDir,RestoreAiMemoryReferences.SUMMARY_V1,GSON.toJsonTree(summaries),encrypt,decrypt)
        }

        val paragraphSnapshot = db.runInTransaction(Callable {
            ParagraphRuleBackupSnapshot(
                rules = db.paragraphRuleDao.all(),
                bookRules = db.paragraphRuleDao.allBookRules(),
                vars = db.paragraphRuleDao.allVars()
            )
        })
        if (paragraphSnapshot.rules.isNotEmpty() || paragraphSnapshot.bookRules.isNotEmpty() || paragraphSnapshot.vars.isNotEmpty()) {
            RestoreExecutableRules.export(backupDir,RestoreExecutableRules.PARAGRAPH_V1,GSON.toJsonTree(paragraphSnapshot),encrypt,decrypt)
        }

        val buttons = db.readMenuCustomButtonDao.all()
        if (buttons.isNotEmpty()) {
            RestoreExecutableRules.export(backupDir,RestoreExecutableRules.BUTTONS_V1,GSON.toJsonTree(buttons),encrypt,decrypt)
        }
    }

    enum class Status { MISSING, EMPTY, RESTORED, PARTIAL, QUARANTINED, ERROR }
    data class Section(val name: String, val status: Status, val applied: Int = 0, val notes: List<String> = emptyList())
    data class PluginIdentityMap(
        val engineCodes: Map<String,String> = emptyMap(),
        val speakerIds: Map<String,String> = emptyMap(),
        val engineProofs: Map<String,String> = emptyMap(),
        val speakerProofs: Map<String,String> = emptyMap(),
        val newEngineCodes: Set<String> = emptySet(),
        val newSpeakerIds: Set<String> = emptySet()
    )
    data class Report(val sections: List<Section>, val pluginsChanged: Boolean,
        val pluginIdentities: PluginIdentityMap = PluginIdentityMap()) {
        val complete: Boolean get() = sections.none { it.status == Status.PARTIAL || it.status == Status.QUARANTINED || it.status == Status.ERROR }
        fun summary(): String = sections.filter { it.status == Status.PARTIAL || it.status == Status.QUARANTINED || it.status == Status.ERROR }
            .joinToString("；") { "${it.name}：${it.notes.joinToString("、")}" }
    }
    /** In-memory proof only; no config/credential text is stored in receipts or logs. */
    internal fun identityProof(value:Any):String = digest(GSON.toJson(value))
    private class Counts {
        var applied = 0
        val warnings = linkedSetOf<String>()
        fun warn(note: String) { warnings.add(note) }
        fun section(name: String) = Section(name, when {
            warnings.isNotEmpty() -> Status.PARTIAL
            applied == 0 -> Status.EMPTY
            else -> Status.RESTORED
        }, applied, warnings.toList())
    }

    private const val MAX_METADATA_BYTES = 16L * 1024L * 1024L
    // Allow the base64 overhead of a valid maximum-size plaintext on API24+.
    private const val MAX_ENCRYPTED_BYTES = 24L * 1024L * 1024L

    /** Existing AES format only. Never accept a plaintext fallback or write plaintext staging. */
    internal fun encryptVerified(plain: String, encrypt: (String)->String, decrypt: (String)->String): String {
        return try {
            require(plain.length.toLong() <= MAX_METADATA_BYTES && plain.toByteArray(Charsets.UTF_8).size.toLong() <= MAX_METADATA_BYTES)
            val cipher = encrypt(plain)
            require(cipher != plain && cipher.isNotBlank() && !cipher.trimStart().startsWith("{"))
            require(cipher.length.toLong() <= MAX_ENCRYPTED_BYTES && Base64.decode(cipher, Base64.DEFAULT).isNotEmpty())
            require(decrypt(cipher) == plain)
            cipher
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            // Do not expose an arbitrary crypto exception containing input secrets.
            throw IOException("TTS/待处理备份数据加密失败，未写入明文")
        }
    }

    private fun readBounded(file: File, maxBytes: Long = MAX_METADATA_BYTES): String {
        require(file.isFile && file.length() in 1..maxBytes) { "备份配置为空或超过安全大小" }
        return file.readText(Charsets.UTF_8)
    }

    private fun digest(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    /** P0b can decrypt and verify the original content. Fixed private per-section
     * slot; never silently replace another pending backup or accumulate copies. */
    private fun quarantine(file: File, dir: File, encrypt: (String)->String, decrypt: (String)->String) {
        val raw = readBounded(file)
        val hash = digest(raw)
        require(dir.isDirectory || dir.mkdirs())
        val target = File(dir, "${file.name}.pending")
        val store = AtomicByteFileStore(target)
        store.recoverInterruptedCommit()
        fun verify(candidate: File): Boolean = runCatching {
            val content = readBounded(candidate, MAX_ENCRYPTED_BYTES + 128).split("\n", limit=3)
            content.size == 3 && content[0] == "legado-quarantine-v1" && content[1] == hash && digest(decrypt(content[2])) == hash
        }.getOrDefault(false)
        if(target.exists()) {
            check(verify(target)) { "已有其他待恢复资料，保留原待处理包" }
            return
        }
        val cipher = encryptVerified(raw, encrypt, decrypt)
        val encoded = "legado-quarantine-v1\n$hash\n$cipher".toByteArray(Charsets.UTF_8)
        require(dir.usableSpace - encoded.size > 32L * 1024L * 1024L) { "空间不足，保留原备份" }
        // Fixed total cap as well as per-slot size. Never sacrifice a previous
        // unresolved archive to accommodate another incoming backup.
        val currentBytes = dir.listFiles()?.sumOf { it.length() } ?: 0L
        require(currentBytes + encoded.size <= 96L * 1024L * 1024L) { "待恢复资料超过容量，保留原备份" }
        store.writeVerified(encoded, ::verify)
    }

    /** Call only with fixed, known backup filenames; raw pending bytes never leave app-private storage. */
    internal fun deferFile(name: String, file: File, dir: File,
        encrypt: (String)->String, decrypt: (String)->String): Section {
        if (!file.exists()) return Section(name,Status.MISSING)
        return try {
            quarantine(file,dir,encrypt,decrypt)
            Section(name,Status.QUARANTINED,notes=listOf("已加密隔离，保留本机，等待身份核验；未激活"))
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { Section(name,Status.ERROR,notes=listOf("未激活；隔离失败或已有不同待处理资料，请保留原备份")) }
    }

    fun restoreAll(
        db: AppDatabase,
        backupDir: File,
        quarantineDir: File,
        decrypt: (String) -> String,
        encrypt: (String) -> String,
        installedIdentities: Map<String, String> = emptyMap(),
        localPreferences: Map<String,*> = emptyMap<String,Any?>(),
        deferPrivateAi:Boolean=true,
        deferExecutable:Boolean=true
    ): Report = restoreAllWithArchive(db,backupDir,quarantineDir,decrypt,encrypt,decrypt,
        installedIdentities,localPreferences,deferPrivateAi,deferExecutable,allowLegacyPlaintext=true)

    fun restoreAllWithArchive(
        db: AppDatabase,
        backupDir: File,
        quarantineDir: File,
        archiveDecrypt: (String) -> String,
        localEncrypt: (String) -> String,
        localDecrypt: (String) -> String,
        installedIdentities: Map<String, String> = emptyMap(),
        localPreferences: Map<String,*> = emptyMap<String,Any?>(),
        deferPrivateAi:Boolean=true,
        deferExecutable:Boolean=true,
        allowLegacyPlaintext:Boolean=false
    ): Report {
        var pluginsChanged = false
        var pluginIdentities = PluginIdentityMap()
        val sections = mutableListOf<Section>()
        fun run(name: String, fileName: String, action: (File, Counts)->Unit) {
            val file = File(backupDir, fileName)
            if (!file.exists()) { sections.add(Section(name, Status.MISSING)); return }
            val counts = Counts()
            try { action(file, counts); sections.add(counts.section(name)) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { sections.add(Section(name, Status.ERROR, notes=listOf("本项恢复失败，保留原备份；其他分段可能已生效"))) }
        }
        fun defer(name: String, fileName: String) {
            sections.add(deferFile(name,File(backupDir,fileName),quarantineDir,localEncrypt,localDecrypt))
        }
        fun deferVersioned(name:String,legacy:String,current:String) {
            val old=File(backupDir,legacy)
            val modern=File(backupDir,current)
            when {
                old.exists() && modern.exists() -> {
                    // Mixed formats are an ambiguous single logical domain. Retain
                    // both original inputs independently; no fallback or activation.
                    val results=listOf(old,modern).map { file ->
                        deferFile(name,file,quarantineDir,localEncrypt,localDecrypt)
                    }
                    sections.add(Section(name,Status.ERROR,notes=(
                        listOf("同一资料存在两种备份格式，未执行还原，保留原备份")+results.flatMap{it.notes}
                    ).distinct()))
                }
                old.exists() -> defer(name,legacy)
                else -> defer(name,current)
            }
        }
        run("TTS 插件配置", TTS_PLUGINS_FILE) { file, counts ->
            pluginIdentities = restoreTtsPlugins(db, file, archiveDecrypt, installedIdentities, localPreferences, counts, allowLegacyPlaintext)
            pluginsChanged = counts.applied > 0
        }
        defer("章节角色识别缓存", AI_ROLE_CACHE_FILE)
        defer("章节角色缓存核验证据",RestoreRoleCacheReferences.EVIDENCE_FILE)
        // Safe BGM metadata can be restored; the original snapshot (including
        // old track IDs and unavailable asset state) stays encrypted and inert.
        val bgmFile = File(backupDir, READ_ALOUD_BGM_FILE)
        // The modern protected-asset scope owns every audio metadata row.
        // Never generate legacy placeholders first: that would obstruct exact
        // byte matching and could alias old assignments. Even a malformed or
        // unauthenticated modern scope remains pending, not a legacy fallback.
        if(File(backupDir,ProtectedBgmAssets.DIRECTORY).exists()){
            if(bgmFile.isFile)defer("朗读 BGM 与音效",READ_ALOUD_BGM_FILE)
            else sections.add(Section("朗读 BGM 与音效",Status.ERROR,notes=listOf("现代音频清单缺少资料，保留原备份；未激活")))
        } else if (!bgmFile.exists()) sections.add(Section("朗读 BGM 与音效", Status.MISSING))
        else {
            try {
                quarantine(bgmFile, quarantineDir, localEncrypt, localDecrypt)
                val counts = Counts()
                restoreReadAloudBgm(db, bgmFile, counts)
                counts.warn("旧播放映射已加密隔离，未激活；缺失音频需重新导入")
                sections.add(counts.section("朗读 BGM 与音效"))
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { sections.add(Section("朗读 BGM 与音效",Status.ERROR,notes=listOf("恢复或隔离失败，保留原备份；未激活旧映射"))) }
        }
        if(deferPrivateAi) {
            deferVersioned("AI 记忆",AI_MEMORY_FILE,RestoreAiMemoryReferences.MEMORY_V1)
            deferVersioned("AI 章节摘要",AI_CHAPTER_SUMMARY_FILE,RestoreAiMemoryReferences.SUMMARY_V1)
        }
        if(deferExecutable) {
            deferVersioned("段落规则",PARAGRAPH_RULES_FILE,RestoreExecutableRules.PARAGRAPH_V1)
            deferVersioned("自定义阅读菜单按钮",READ_MENU_BUTTONS_FILE,RestoreExecutableRules.BUTTONS_V1)
        }
        return Report(sections, pluginsChanged, pluginIdentities)
    }

    private fun restoreTtsPlugins(
        db: AppDatabase,
        file: File,
        decrypt: (String) -> String,
        installedIdentities: Map<String, String>,
        localPreferences: Map<String,*>,
        counts: Counts,
        allowLegacyPlaintext:Boolean
    ): PluginIdentityMap {
        val raw = readBounded(file, MAX_ENCRYPTED_BYTES)
        // Only read legacy plaintext for backward compatibility; never generate it.
        val json = if (raw.trimStart().startsWith("{")) {
            require(allowLegacyPlaintext) { "Protected archive requires encrypted plugin metadata" }
            counts.warn("旧版插件配置为明文，恢复后请重新生成备份")
            raw
        } else decrypt(raw)
        require(json.length.toLong() <= MAX_METADATA_BYTES && json.toByteArray(Charsets.UTF_8).size.toLong() <= MAX_METADATA_BYTES)
        val snapshot = requireNotNull(GSON.fromJson(json, TtsPluginBackupSnapshot::class.java))
        return db.runInTransaction(Callable {
            val dao = db.ttsPluginDao
            // Source/presence is local evidence, never restored from archive, even on a no-op restore.
            dao.invalidateAllDynamicSources()
            dao.clearAllDynamicPresence()
            check(dao.advanceDynamicGeneration() == 1)
            val localTrust = dao.allTrust().associateBy { it.packageName }
            val incomingTrust = snapshot.trusts.orEmpty().groupBy { it.packageName.trim() }
            val blockedOwners = mutableSetOf<String>()
            // Restore an enable only when this device already explicitly trusted
            // that pin and current installed plugin identity matches it.
            incomingTrust.forEach { (pkg, rows) ->
                if (pkg.isBlank() || rows.size != 1) { counts.warn("插件信任记录冲突"); blockedOwners.add(pkg); return@forEach }
                val trust = rows.single()
                val cert = trust.pinnedCertSha256.trim().lowercase()
                val existing = localTrust[pkg]
                if (!trust.enabled) {
                    // A backup's disabled preference is not authorization to
                    // revoke a currently valid locally chosen trust/voice. A
                    // genuinely invalid/missing installed signer remains inert.
                    if(existing?.enabled==true && existing.pinnedCertSha256.isNotBlank() &&
                        installedIdentities[pkg]?.equals(existing.pinnedCertSha256,ignoreCase=true)==true) {
                        counts.warn("保留本机已验证启用状态，旧禁用设置待确认")
                        blockedOwners.add(pkg);return@forEach
                    }
                    val localPin = existing?.pinnedCertSha256.orEmpty()
                    val pinConflict = localPin.isNotBlank() && cert.isNotBlank() && !localPin.equals(cert,ignoreCase=true)
                    if(pinConflict) {
                        counts.warn("禁用记录签名冲突，保留本机 pin，仅撤销启用")
                        blockedOwners.add(pkg)
                    }
                    dao.upsertTrust(trust.copy(packageName=pkg, enabled=false,
                        pinnedCertSha256=localPin.ifBlank { cert.takeIf(sha256Pattern::matches).orEmpty() }))
                    counts.applied++
                    return@forEach
                }
                if (!sha256Pattern.matches(cert)) { counts.warn("启用信任缺少有效签名，未恢复"); blockedOwners.add(pkg); return@forEach }
                val oldPin = existing?.pinnedCertSha256.orEmpty()
                if (oldPin.isNotBlank() && !oldPin.equals(cert,ignoreCase=true)) {
                    counts.warn("签名冲突，保留本机信任和配置"); blockedOwners.add(pkg); return@forEach
                }
                val installedPin = installedIdentities[pkg]
                if (installedPin != null && !installedPin.equals(cert,ignoreCase=true)) {
                    counts.warn("实际安装签名不一致，未恢复该插件配置"); blockedOwners.add(pkg); return@forEach
                }
                val enabled = existing?.enabled == true && oldPin.equals(cert,ignoreCase=true) && installedPin?.equals(cert,ignoreCase=true)==true
                if (!enabled) counts.warn("插件需在本机重新确认启用")
                dao.upsertTrust(trust.copy(packageName=pkg, enabled=enabled, pinnedCertSha256=cert))
                counts.applied++
            }
            val engineMap = mutableMapOf<String,String>()
            val newEngineCodes=linkedSetOf<String>()
            val newSpeakerIds=linkedSetOf<String>()
            val sourceEngines = snapshot.engines.orEmpty().groupBy { it.engineCode.trim().lowercase() }
            sourceEngines.forEach { (normalized, rows) ->
                if (normalized.isBlank() || rows.size != 1) { counts.warn("引擎标识重复或无效"); return@forEach }
                val engine = rows.single()
                val code = engine.engineCode.trim()
                val owner = engine.sourcePluginId.trim()
                val localMatches = dao.allEngines().filter { it.engineCode.equals(code,ignoreCase=true) }
                if(localMatches.size > 1 || owner in blockedOwners) { counts.warn("引擎身份冲突，保留本机配置"); return@forEach }
                val existing = localMatches.singleOrNull()
                if (existing != null && existing.sourcePluginId != owner) { counts.warn("引擎归属冲突，保留本机配置"); return@forEach }
                // Never import an unknown source credential into a locally enabled package.
                if (localTrust[owner]?.enabled == true && incomingTrust[owner]?.singleOrNull()?.let {
                        it.enabled && it.pinnedCertSha256.equals(localTrust[owner]?.pinnedCertSha256,ignoreCase=true)
                    } != true) { counts.warn("缺少对应源签名证明，保留本机配置"); return@forEach }
                val canonical = existing?.engineCode ?: code
                // Foreign absolute paths are not portable identities. Only retain local existing assets.
                val localPath = existing?.packPath.orEmpty()
                if (engine.isOffline && existingPathOrEmpty(localPath).isBlank()) counts.warn("离线语音包未随配置恢复，需重新导入")
                val restored = engine.copy(engineCode=canonical, sourcePluginId=owner, packPath=localPath,
                    configJson=engine.configJson.ifBlank { "{}" })
                if(existing != null && existing.copy(name=restored.name,note=restored.note,
                        updatedAt=restored.updatedAt) != restored) {
                    counts.warn("引擎本机配置不同，保留本机配置");return@forEach
                }
                if (existing == null) {
                    if(RestoreMappedReferences.localPluginReference(db,canonical,localPreferences)) {
                        counts.warn("旧引擎标识仍有本机引用，未重新激活");return@forEach
                    }
                    dao.insertRestoredEngine(restored);newEngineCodes.add(canonical)
                }
                engineMap[normalized] = canonical
                counts.applied++
            }
            // Portable identity evidence must be restricted to the subset whose
            // source pin matches an actually installed and locally enabled pin.
            val verifiedEngines = engineMap.filter { (old, _) ->
                val owner = sourceEngines[old]?.singleOrNull()?.sourcePluginId?.trim()
                val pin = owner?.let { incomingTrust[it]?.singleOrNull()?.pinnedCertSha256 }
                owner != null && !pin.isNullOrBlank() &&
                    sourceEngines[old]?.singleOrNull()?.isOffline==false &&
                    dao.getTrust(owner)?.let { it.enabled && it.pinnedCertSha256.equals(pin,ignoreCase=true) } == true &&
                    installedIdentities[owner]?.equals(pin,ignoreCase=true) == true
            }
            val verifiedSpeakers = linkedMapOf<String,String>()
            val speakers = snapshot.speakers.orEmpty()
            val speakerIdentityCounts = speakers.groupingBy { it.engineCode.trim().lowercase() to it.code.trim() }.eachCount()
            val speakerIdCounts = speakers.groupingBy { it.id.trim() }.eachCount()
            speakers.forEach { speaker ->
                val canonical = engineMap[speaker.engineCode.trim().lowercase()]
                val id = speaker.id.trim(); val code = speaker.code.trim()
                if (canonical == null || id.isBlank() || code.isBlank() || speakerIdCounts[id] != 1 ||
                    speakerIdentityCounts[speaker.engineCode.trim().lowercase() to code] != 1) {
                    counts.warn("音色归属未验证或标识重复，未恢复"); return@forEach
                }
                val matches = dao.speakersByEngine(canonical).filter { it.code == code }
                val existing = matches.singleOrNull()
                val idCollision = dao.getSpeakerById(id)
                if (matches.size > 1 || (idCollision != null && (idCollision.engineCode != canonical || idCollision.code != code))) {
                    counts.warn("音色标识冲突，保留本机音色"); return@forEach
                }
                val avatar = existing?.avatarPath.orEmpty()
                if (speaker.avatarPath.isNotBlank() && avatar.isBlank()) counts.warn("本机缺少音色头像")
                val restored = speaker.copy(id=existing?.id ?: id,engineCode=canonical,code=code,avatarPath=avatar,
                    stylesJson=speaker.stylesJson.ifBlank { "[]" },tagsJson=speaker.tagsJson.ifBlank { "[]" })
                if(existing != null && existing.copy(name=restored.name,desc=restored.desc,
                        sortOrder=restored.sortOrder) != restored) {
                    counts.warn("音色本机配置不同，保留本机参数");return@forEach
                }
                if(existing == null) {
                    // An existing engine may have local unresolved tone
                    // selections; never silently resurrect a missing tone.
                    if(canonical !in newEngineCodes &&
                        RestoreMappedReferences.localPluginReference(db,canonical,localPreferences,code)) {
                        counts.warn("本机有旧发言人引用，未重新激活");return@forEach
                    }
                    dao.upsertSpeakers(listOf(restored));newSpeakerIds.add(restored.id)
                }
                if(speaker.engineCode.trim().lowercase() in verifiedEngines) verifiedSpeakers[id] = restored.id
                counts.applied++
            }
            PluginIdentityMap(verifiedEngines,verifiedSpeakers,
                verifiedEngines.values.associateWith { code -> identityProof(checkNotNull(dao.getEngine(code))) },
                verifiedSpeakers.values.associateWith { id -> identityProof(checkNotNull(dao.getSpeakerById(id))) },
                newEngineCodes,newSpeakerIds)
        })
    }

    private fun restoreReadAloudBgm(db: AppDatabase, file: File, counts: Counts) {
        if (!file.isFile) return
        val snapshot = requireNotNull(GSON.fromJson(readBounded(file), ReadAloudBgmBackupSnapshot::class.java))
        db.runInTransaction {
            val dao = db.readAloudBgmDao
            val existingGroups = dao.groups().toMutableList()
            val usedGroupIds = mutableSetOf<Long>()
            val groupIdMap = mutableMapOf<Pair<String, Long>, Long>()
            val sourceGroupCounts = snapshot.groups.orEmpty().groupingBy { ReadAloudBgmTrack.normalizeAssetType(it.assetType) to it.id }.eachCount()

            snapshot.groups.orEmpty().forEach { group ->
                val name = group.name.trim()
                if (name.isBlank()) { counts.warn("无效音频分组"); return@forEach }
                val assetType = ReadAloudBgmTrack.normalizeAssetType(group.assetType)
                if(sourceGroupCounts[assetType to group.id] != 1) { counts.warn("重复音频分组标识"); return@forEach }
                val unused = existingGroups.filterNot { it.id in usedGroupIds }
                val matches = unused.filter {
                    ReadAloudBgmTrack.normalizeAssetType(it.assetType) == assetType &&
                        it.name == name &&
                        it.createdAt == group.createdAt
                }
                if(matches.size > 1) { counts.warn("音频分组身份冲突，旧配置待确认"); return@forEach }
                val match = matches.singleOrNull()
                if (match != null) {
                    // Identity is only a mapping aid, not consent to overwrite
                    // the local user's grouping, ordering or timestamps.
                    counts.warn("已有本机音频分组设置保留，旧配置待确认")
                    usedGroupIds.add(match.id)
                    if (group.id > 0L) groupIdMap[assetType to group.id] = match.id
                } else {
                    val insertedId = dao.insertGroup(group.copy(id = 0L, name = name, assetType = assetType))
                    usedGroupIds.add(insertedId)
                    existingGroups.add(group.copy(id = insertedId, name = name, assetType = assetType))
                    if (group.id > 0L) groupIdMap[assetType to group.id] = insertedId
                    counts.applied++
                }
            }

            val existingTracks = dao.tracks().toMutableList()
            val usedTrackIds = mutableSetOf<Long>()
            snapshot.tracks.orEmpty().forEach { track ->
                val assetType = ReadAloudBgmTrack.normalizeAssetType(track.assetType)
                val mappedGroupId = if (track.groupId == 0L) 0L else groupIdMap[assetType to track.groupId]
                    ?: run { counts.warn("音频分组未映射"); return@forEach }
                val unused = existingTracks.filterNot { it.id in usedTrackIds }
                val matches = if (track.checksum.isNotBlank()) {
                    unused.filter { ReadAloudBgmTrack.normalizeAssetType(it.assetType) == assetType && it.checksum == track.checksum }
                } else {
                    unused.filter {
                        ReadAloudBgmTrack.normalizeAssetType(it.assetType) == assetType &&
                            it.fileName == track.fileName && it.name == track.name && it.createdAt == track.createdAt
                    }
                }
                val match = matches.singleOrNull() ?: if(track.checksum.isNotBlank())
                    matches.singleOrNull { it.createdAt == track.createdAt && it.name == track.name } else null
                if(matches.isNotEmpty() && match == null) {
                    counts.warn("音频曲目身份冲突，旧配置待确认")
                    return@forEach
                }
                val resolvedPath = match?.filePath.orEmpty()
                if(existingPathOrEmpty(resolvedPath).isBlank()) counts.warn("音频文件未恢复")
                if (match != null) {
                    // A checksum or legacy metadata match does not authorize
                    // replacing a local track's name, group, tags, volume,
                    // order, timing or enabled state. The original encrypted
                    // snapshot remains available for later explicit restore.
                    counts.warn("已有本机音频曲目设置保留，旧配置待确认")
                    usedTrackIds.add(match.id)
                } else {
                    val inserted = track.copy(
                        id = 0L,
                        groupId = mappedGroupId,
                        assetType = assetType,
                        filePath = "",
                        enabled = false
                    )
                    val newId = dao.insertTrack(inserted)
                    usedTrackIds.add(newId)
                    existingTracks.add(inserted.copy(id = newId))
                    counts.applied++
                }
            }
            // assignmentCaches intentionally not activated until P0b maps track IDs.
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

}
