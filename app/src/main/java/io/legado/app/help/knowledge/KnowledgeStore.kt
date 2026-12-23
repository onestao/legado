package io.legado.app.help.knowledge

import androidx.annotation.Keep
import com.google.gson.JsonParser
import io.legado.app.data.AppDatabase
import io.legado.app.data.appDb
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.BookCharacterRelation
import io.legado.app.data.entities.KnowledgeRecord
import io.legado.app.data.entities.ReadAloudSpeakerGroup
import io.legado.app.data.entities.ReadAloudSpeakerGroupItem
import io.legado.app.help.readaloud.ReadAloudConfigChangeNotifier
import io.legado.app.utils.GSON
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Callable

/**
 * All confirmed knowledge mutations use one transaction. History uses semantic names/keys,
 * not local Room ids. A later edit or ambiguous restore blocks undo rather than overwriting it.
 */
class KnowledgeStore(
    private val db: AppDatabase,
    private val onChanged: () -> Unit = {}
) {
    @Keep data class Target(
        val kind: String,
        val scope: String,
        val name: String,
        val to: String = "",
        val relationName: String = ""
    )
    @Keep data class Change(val target: Target, val before: String?, val after: String?)
    @Keep data class Plan(
        val title: String,
        val scope: String,
        val changes: List<Change>,
        val token: String
    )
    @Keep data class Batch(
        val id: String,
        val title: String,
        val scope: String,
        val createdAt: Long,
        val changes: List<Change>,
        val undoneAt: Long = 0
    )
    @Keep data class VoiceGroupSnapshot(val group: ReadAloudSpeakerGroup, val items: List<ReadAloudSpeakerGroupItem>)
    data class Result(val applied: Boolean, val count: Int = 0, val batchId: String = "", val reason: String = "")

    companion object {
        const val ROLE = "role"
        const val RELATION = "relation"
        const val RECORD = "record"
        const val GROUP = "speaker_group"
        const val BATCH = "batch"
        const val ROLE_META = "role_meta"
        const val RELATION_META = "relation_meta"
        const val VOICE_REVIEW = "voice_review"
        const val VOICE_TAGS = "voice_tags"
        const val MAPPING = "mapping"
        const val CONDITION = "condition"
        const val GROUP_HINT = "group_hint"
        const val GLOBAL_SCOPE = "global"
        private const val MAX_CHANGES = 5000
        private const val MAX_PAYLOAD_CHARS = 12_000_000
        private val allowedRecordKinds = setOf(ROLE_META, RELATION_META, VOICE_REVIEW, VOICE_TAGS, MAPPING, CONDITION, GROUP_HINT)
        val instance: KnowledgeStore by lazy { KnowledgeStore(appDb) { ReadAloudConfigChangeNotifier.notifySpeech() } }

        fun stableRecordId(kind: String, scope: String, vararg keys: String): String =
            "$kind:" + sha(listOf(scope, *keys).joinToString("") { "${it.length}:$it" })

        fun roleJson(value: BookCharacter): String = GSON.toJson(value.copy(id = 0))
        fun relationJson(value: BookCharacterRelation): String =
            GSON.toJson(value.copy(id = 0, fromCharacterId = 0, toCharacterId = 0))
        fun groupJson(value: VoiceGroupSnapshot): String = GSON.toJson(VoiceGroupSnapshot(
            value.group.copy(id = 0),
            value.items.map { it.copy(id = 0, groupId = 0) }
        ))
        private fun sha(value: String): String =
            MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 255) }

        internal fun equalSnapshot(a: String?, b: String?): Boolean =
            if (a == null || b == null) a == b
            else runCatching { JsonParser.parseString(a) == JsonParser.parseString(b) }.getOrDefault(false)

        fun record(kind: String, scope: String, id: String, value: Any, now: Long = System.currentTimeMillis()): KnowledgeRecord {
            require(kind in allowedRecordKinds)
            return KnowledgeRecord(id, kind, scope, GSON.toJson(value), now)
        }
    }

    fun roleTarget(bookKey: String, name: String) = Target(ROLE, bookKey, name)
    fun relationTarget(bookKey: String, from: String, to: String, relation: String) =
        Target(RELATION, bookKey, from, to, relation)
    fun recordTarget(record: KnowledgeRecord) = Target(RECORD, record.scope, record.id)
    fun groupTarget(name: String) = Target(GROUP, GLOBAL_SCOPE, name)

    private fun requireTarget(target: Target) {
        require(target.scope.isNotBlank() && target.name.isNotBlank())
        require(target.scope.length <= 4096 && target.name.length <= 512)
        require(target.kind in setOf(ROLE, RELATION, RECORD, GROUP))
        if (target.kind == GROUP) require(target.scope == GLOBAL_SCOPE)
        if (target.kind == RELATION) {
            require(target.to.isNotBlank() && target.to != target.name && target.relationName.isNotBlank())
            require(target.to.length <= 512 && target.relationName.length <= 200)
        } else require(target.to.isEmpty() && target.relationName.isEmpty())
    }

    fun snapshot(target: Target): String? {
        requireTarget(target)
        val chars = db.bookCharacterDao
        return when (target.kind) {
            ROLE -> chars.getCharacter(target.scope, target.name)?.let(::roleJson)
            RELATION -> {
                val from = chars.getCharacter(target.scope, target.name)?.id ?: return null
                val to = chars.getCharacter(target.scope, target.to)?.id ?: return null
                chars.getRelation(target.scope, from, to, target.relationName)?.let(::relationJson)
            }
            RECORD -> db.knowledgeDao.get(target.name)?.also {
                require(it.scope == target.scope && it.kind in allowedRecordKinds)
            }?.let { GSON.toJson(it) }
            GROUP -> groupSnapshot(target.name)?.let(::groupJson)
            else -> error("Unknown knowledge target")
        }
    }

    fun roleChange(bookKey: String, value: BookCharacter, expected: BookCharacter? = null): Change {
        val target = roleTarget(bookKey, value.name)
        return Change(target, expected?.let(::roleJson), roleJson(value.copy(bookUrl = bookKey)))
    }

    fun relationChange(bookKey: String, from: String, to: String, value: BookCharacterRelation,
                       expected: BookCharacterRelation? = null): Change {
        val target = relationTarget(bookKey, from, to, value.relationName)
        return Change(target, expected?.let(::relationJson), relationJson(value.copy(bookUrl = bookKey)))
    }

    fun recordChange(record: KnowledgeRecord, expected: KnowledgeRecord? = null) =
        Change(recordTarget(record), expected?.let { GSON.toJson(it) }, GSON.toJson(record))

    fun groupSnapshot(name: String): VoiceGroupSnapshot? {
        val matches = db.readAloudSpeakerGroupDao.groups().filter { it.name == name }
        require(matches.size <= 1)
        val group = matches.singleOrNull() ?: return null
        return VoiceGroupSnapshot(group, db.readAloudSpeakerGroupDao.itemsByGroup(group.id))
    }

    fun groupChange(value: VoiceGroupSnapshot, expected: VoiceGroupSnapshot? = null) =
        Change(groupTarget(value.group.name), expected?.let(::groupJson), groupJson(value))

    fun groupsForBackup(): List<VoiceGroupSnapshot> {
        val dao = db.readAloudSpeakerGroupDao
        val items = dao.items().groupBy { it.groupId }
        return dao.groups().map { VoiceGroupSnapshot(it.copy(id = 0),
            items[it.id].orEmpty().map { item -> item.copy(id = 0, groupId = 0) }) }
    }

    fun records(kind: String, scope: String): List<KnowledgeRecord> = db.knowledgeDao.scoped(kind, scope)
    fun recordById(id: String): KnowledgeRecord? = db.knowledgeDao.get(id)

    fun plan(title: String, scope: String, changes: List<Change>): Plan {
        require(title.isNotBlank() && scope.isNotBlank())
        val meaningful = changes.filterNot { equalSnapshot(it.before, it.after) }
        require(meaningful.size <= MAX_CHANGES && meaningful.map { it.target }.distinct().size == meaningful.size)
        require(meaningful.all { it.target.scope == scope ||
            (it.target.kind in setOf(RECORD, GROUP) && it.target.scope == GLOBAL_SCOPE) })
        meaningful.forEach { validate(it) }
        // Composite key order is deterministic from the planner. Roles must exist before new edges.
        val ordered = meaningful.sortedBy { when (it.target.kind) { ROLE -> 0; RELATION -> 1; else -> 2 } }
        val token = sha(GSON.toJson(listOf(title, scope, ordered)))
        return Plan(title, scope, ordered, token)
    }

    private fun validate(change: Change) {
        requireTarget(change.target)
        require(change.before != null || change.after != null)
        for (raw in listOfNotNull(change.before, change.after)) {
            require(raw.length <= MAX_PAYLOAD_CHARS)
            when (change.target.kind) {
                ROLE -> {
                    val row = GSON.fromJson(raw, BookCharacter::class.java)
                    require(row.bookUrl == change.target.scope && row.name == change.target.name && row.id == 0L)
                }
                RELATION -> {
                    val row = GSON.fromJson(raw, BookCharacterRelation::class.java)
                    require(row.bookUrl == change.target.scope && row.relationName == change.target.relationName)
                    require(row.id == 0L && row.fromCharacterId == 0L && row.toCharacterId == 0L)
                }
                RECORD -> {
                    val row = GSON.fromJson(raw, KnowledgeRecord::class.java)
                    require(row.id == change.target.name && row.scope == change.target.scope &&
                        row.kind in allowedRecordKinds)
                    validateRecord(row)
                }
                GROUP -> validateGroup(GSON.fromJson(raw, VoiceGroupSnapshot::class.java), change.target.name)
            }
        }
    }

    private fun validateRecord(row: KnowledgeRecord) {
        require(row.id.isNotBlank() && row.id.length <= 160 && row.scope.isNotBlank() && row.scope.length <= 4096)
        require(row.kind in allowedRecordKinds || row.kind == BATCH)
        require(row.payload.length <= MAX_PAYLOAD_CHARS && row.updatedAt >= 0)
        val parsed = JsonParser.parseString(row.payload)
        if (row.kind == CONDITION) require(parsed.isJsonPrimitive && parsed.asJsonPrimitive.isString && parsed.asString.length <= 1500)
        if (row.kind == VOICE_TAGS) {
            require(parsed.isJsonObject)
            val tag = GSON.fromJson(row.payload,KnowledgeManualVoiceTags::class.java)
            require(tag.localKey.isNotBlank() && tag.localIdentity.engine.isNotBlank() && tag.localIdentity.voiceId.isNotBlank())
            require(tag.tags.size <= 30 && tag.tags.all { it.isNotBlank() && it.length <= 100 })
        }
        if (row.kind == BATCH) {
            val batch = GSON.fromJson(row.payload, Batch::class.java)
            require(batch.id == row.id && batch.scope == row.scope && batch.createdAt >= 0 && batch.undoneAt >= 0)
            require(batch.changes.size <= MAX_CHANGES && batch.changes.map { it.target }.distinct().size == batch.changes.size)
            batch.changes.forEach { change ->
                require(change.target.scope == batch.scope ||
                    (change.target.kind in setOf(RECORD, GROUP) && change.target.scope == GLOBAL_SCOPE))
                validate(change)
            }
        }
    }

    fun commit(preview: Plan): Result {
        val checked = plan(preview.title, preview.scope, preview.changes)
        if (preview.token != checked.token || checked.changes.isEmpty())
            return Result(false, reason = "预览已变化或没有可应用内容")
        val result = try {
            db.runInTransaction(Callable {
                if (checked.changes.any { !equalSnapshot(snapshot(it.target), it.before) })
                    return@Callable Result(false, reason = "资料已发生变化，请重新预览")
                checked.changes.forEach { write(it.target, it.after) }
                // Ensure the persisted snapshot truly reflects what was written.
                check(checked.changes.all { equalSnapshot(snapshot(it.target), it.after) })
                val now = System.currentTimeMillis()
                val batch = Batch("batch:" + UUID.randomUUID().toString(), checked.title, checked.scope, now, checked.changes)
                val row = KnowledgeRecord(batch.id, BATCH, batch.scope, GSON.toJson(batch), now)
                validateRecord(row)
                db.knowledgeDao.put(row)
                Result(true, checked.changes.size, batch.id)
            })
        } catch (_: Exception) {
            Result(false, reason = "没有保存：本次操作无法安全完成")
        }
        if (result.applied) onChanged()
        return result
    }

    fun history(scope: String? = null): List<Batch> =
        (if (scope == null) db.knowledgeDao.byKind(BATCH) else db.knowledgeDao.scoped(BATCH, scope))
            .mapNotNull { runCatching { GSON.fromJson(it.payload, Batch::class.java) }.getOrNull() }

    /** Snapshot comparison is also performed again inside the undo transaction. */
    fun undoConflicts(batch: Batch): List<Target> = batch.changes.mapNotNull {
        if (!equalSnapshot(snapshot(it.target), it.after)) it.target else null
    }

    fun undo(batchId: String, scope: String): Result {
        val result = try {
            db.runInTransaction(Callable {
                val row = db.knowledgeDao.get(batchId)
                    ?: return@Callable Result(false, reason = "找不到操作记录")
                if (row.kind != BATCH || row.scope != scope) return@Callable Result(false, reason = "操作范围不一致")
                validateRecord(row)
                val batch = GSON.fromJson(row.payload, Batch::class.java)
                if (batch.undoneAt != 0L) return@Callable Result(false, reason = "已撤销")
                if (undoConflicts(batch).isNotEmpty()) return@Callable Result(false,
                    reason = "存在后续修改，保留当前数据，请先检查冲突")
                // Reverse order: remove imported edges before deleting a newly imported role.
                batch.changes.asReversed().forEach { write(it.target, it.before) }
                check(batch.changes.all { equalSnapshot(snapshot(it.target), it.before) })
                val now = System.currentTimeMillis()
                db.knowledgeDao.put(row.copy(payload = GSON.toJson(batch.copy(undoneAt = now)), updatedAt = now))
                Result(true, batch.changes.size, batch.id)
            })
        } catch (_: Exception) {
            Result(false, reason = "没有撤销：存在其他引用或资料不一致")
        }
        if (result.applied) onChanged()
        return result
    }

    private fun write(target: Target, raw: String?) {
        val dao = db.bookCharacterDao
        when (target.kind) {
            ROLE -> {
                val current = dao.getCharacter(target.scope, target.name)
                if (raw == null) {
                    if (current != null) {
                        // Do not cascade-delete relationships added by later unrelated operations.
                        check(dao.relations(target.scope).none {
                            it.fromCharacterId == current.id || it.toCharacterId == current.id
                        })
                        dao.deleteCharacter(current)
                    }
                } else {
                    val row = GSON.fromJson(raw, BookCharacter::class.java)
                    if (current == null) dao.insertKnowledgeCharacter(row.copy(id = 0L))
                    else dao.updateCharacter(row.copy(id = current.id))
                }
            }
            RELATION -> {
                val fromId = dao.getCharacter(target.scope, target.name)?.id
                val toId = dao.getCharacter(target.scope, target.to)?.id
                if (fromId == null || toId == null) {
                    check(raw == null)
                    return
                }
                val current = dao.getRelation(target.scope, fromId, toId, target.relationName)
                if (raw == null) current?.let(dao::deleteRelation)
                else {
                    val row = GSON.fromJson(raw, BookCharacterRelation::class.java)
                        .copy(fromCharacterId = fromId, toCharacterId = toId)
                    if (current == null) dao.insertKnowledgeRelation(row.copy(id = 0L))
                    else dao.updateRelation(row.copy(id = current.id))
                }
            }
            RECORD -> {
                if (raw == null) db.knowledgeDao.delete(target.name)
                else db.knowledgeDao.put(GSON.fromJson(raw, KnowledgeRecord::class.java))
            }
            GROUP -> writeGroup(target.name, raw?.let { GSON.fromJson(it, VoiceGroupSnapshot::class.java) })
        }
    }

    private fun validateGroup(data: VoiceGroupSnapshot, name: String) {
        require(data.group.name == name && name.isNotBlank() && name.length <= 200)
        require(data.group.id == 0L && data.items.size <= 5000)
        require(data.items.all { it.id == 0L && it.groupId == 0L && it.engineType.length <= 64 &&
            it.engineValue.length <= 4096 && it.speakerName.length <= 512 && it.toneID.length <= 512 })
    }

    private fun writeGroup(name: String, value: VoiceGroupSnapshot?) {
        val dao = db.readAloudSpeakerGroupDao
        val existing = groupSnapshot(name)
        if (value == null) {
            existing?.let {
                dao.deleteItemsByGroup(it.group.id)
                dao.deleteGroup(it.group.id)
            }
            return
        }
        validateGroup(value, name)
        saveGroupSnapshot(value, existing?.group?.id)
    }

    private fun saveGroupSnapshot(value: VoiceGroupSnapshot, existingId: Long?): Long {
        val dao = db.readAloudSpeakerGroupDao
        val id = existingId ?: dao.insertGroup(value.group.copy(id = 0))
        if (existingId != null) dao.updateGroup(value.group.copy(id = id))
        // Never use old local row ids when restoring the members of a portable snapshot.
        dao.deleteItemsByGroup(id)
        if (value.items.isNotEmpty()) dao.insertItems(value.items.map { it.copy(id = 0, groupId = id) })
        return id
    }

    /** Older clients allowed duplicate names. Restore exact duplicates one-to-one; never overwrite
     * an ambiguous pre-existing group. The optimistic undo path still rejects duplicate names. */
    private fun restoreBackupGroups(groups: List<VoiceGroupSnapshot>) {
        val dao = db.readAloudSpeakerGroupDao
        val items = dao.items().groupBy { it.groupId }
        val existing = dao.groups().map { VoiceGroupSnapshot(it, items[it.id].orEmpty()) }
        fun key(value: VoiceGroupSnapshot) = value.group.name to value.group.createdAt
        val oldByKey = existing.groupBy(::key)
        val countByKey = groups.groupingBy(::key).eachCount()
        val used = mutableSetOf<Long>()
        for (group in groups) {
            val candidates = oldByKey[key(group)].orEmpty().filterNot { it.group.id in used }
            val exact = candidates.firstOrNull { equalSnapshot(groupJson(it), groupJson(group)) }
            if (exact != null) {
                used.add(exact.group.id)
                continue
            }
            val unique = candidates.singleOrNull()?.takeIf { countByKey[key(group)] == 1 }
            used.add(saveGroupSnapshot(group, unique?.group?.id))
        }
    }

    /** New data is merged by stable record id. Missing file in a legacy backup is a no-op. */
    fun restoreRecords(restored: List<KnowledgeRecord>, groups: List<VoiceGroupSnapshot> = emptyList()) {
        require(restored.size <= 25_000 && restored.map { it.id }.distinct().size == restored.size)
        restored.forEach(::validateRecord)
        require(groups.size <= 1000)
        groups.forEach { validateGroup(it, it.group.name) }
        db.runInTransaction {
            restored.forEach(db.knowledgeDao::put)
            restoreBackupGroups(groups)
        }
        if (restored.isNotEmpty() || groups.isNotEmpty()) onChanged()
    }
}
