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
 * All confirmed knowledge mutations use one transaction. Character history uses portable UUIDs,
 * not local Room ids; legacy batches retain unique-name lookup and exact snapshot guards.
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
        val relationName: String = "",
        val entityUuid: String? = null,
        val toEntityUuid: String? = null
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

    fun roleTarget(bookKey: String, name: String, entityUuid: String? = null) =
        Target(ROLE, bookKey, name, entityUuid = entityUuid)
    fun relationTarget(bookKey: String, from: String, to: String, relation: String,
                       fromEntityUuid: String? = null, toEntityUuid: String? = null) =
        Target(RELATION, bookKey, from, to, relation, fromEntityUuid, toEntityUuid)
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
        if (target.entityUuid != null) require(target.kind in setOf(ROLE, RELATION) &&
            BookCharacter.validEntityUuid(target.entityUuid))
        if (target.kind == RELATION) {
            require((target.entityUuid == null) == (target.toEntityUuid == null))
            if (target.toEntityUuid != null) require(BookCharacter.validEntityUuid(target.toEntityUuid) &&
                target.entityUuid != target.toEntityUuid)
        } else require(target.toEntityUuid == null)
    }

    private fun character(scope: String, name: String, uuid: String?): BookCharacter? =
        if (uuid == null) db.bookCharacterDao.getCharacter(scope, name)
        else db.bookCharacterDao.getCharacterByUuid(uuid)?.takeIf { it.bookUrl == scope }

    private fun equivalent(target: Target, actual: String?, expected: String?): Boolean {
        if (equalSnapshot(actual, expected)) return true
        if (target.kind != ROLE || target.entityUuid != null || actual == null || expected == null) return false
        // Legacy backup snapshots did not contain UUID. Only a unique-name target with an
        // exact remaining snapshot, including its original creation time, may still be compared.
        return runCatching {
            val old = JsonParser.parseString(expected).asJsonObject
            if (old.has("entityUuid") || (old.get("createdAt")?.asLong ?: 0L) <= 0L) false
            else {
                val current = JsonParser.parseString(actual).asJsonObject
                current.remove("entityUuid")
                current == old
            }
        }.getOrDefault(false)
    }

    // Two labels referring to the same portable ID are still one target.
    private fun targetIdentity(target: Target): Target = if (target.entityUuid == null) target else
        target.copy(name = target.entityUuid, to = target.toEntityUuid.orEmpty())

    fun snapshot(target: Target): String? {
        requireTarget(target)
        val chars = db.bookCharacterDao
        return when (target.kind) {
            ROLE -> character(target.scope, target.name, target.entityUuid)?.let(::roleJson)
            RELATION -> {
                val from = character(target.scope, target.name, target.entityUuid)?.id ?: return null
                val to = character(target.scope, target.to, target.toEntityUuid)?.id ?: return null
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
        val uuid = expected?.entityUuid.orEmpty().ifBlank { value.entityUuid.orEmpty() }
            .ifBlank { BookCharacter.newEntityUuid() }
        require(value.entityUuid.orEmpty().isBlank() || value.entityUuid == uuid)
        val target = roleTarget(bookKey, value.name, uuid)
        return Change(target, expected?.let(::roleJson), roleJson(value.copy(bookUrl = bookKey, entityUuid = uuid)))
    }

    fun relationChange(bookKey: String, from: String, to: String, value: BookCharacterRelation,
                       expected: BookCharacterRelation? = null,
                       fromEntityUuid: String? = null, toEntityUuid: String? = null): Change {
        require((fromEntityUuid == null) == (toEntityUuid == null))
        // Callers may still pass old names. Use IDs if both already exist; newly created
        // endpoints in the same preview must be supplied explicitly by the planner.
        val resolvedFrom = fromEntityUuid ?: character(bookKey, from, null)?.entityUuid
        val resolvedTo = toEntityUuid ?: character(bookKey, to, null)?.entityUuid
        val target = if (!resolvedFrom.isNullOrBlank() && !resolvedTo.isNullOrBlank())
            relationTarget(bookKey, from, to, value.relationName, resolvedFrom, resolvedTo)
        else relationTarget(bookKey, from, to, value.relationName)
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

    /** Numeric IDs are proof-only sidecar data, not imported DB primary keys. */
    internal fun groupsWithIdentityForBackup(): List<Pair<Long,VoiceGroupSnapshot>> {
        val dao=db.readAloudSpeakerGroupDao
        val items=dao.items().groupBy{it.groupId}
        return dao.groups().map{group->group.id to VoiceGroupSnapshot(group.copy(id=0),
            items[group.id].orEmpty().map{it.copy(id=0,groupId=0)})}
    }

    /** Reuse actual validators. No normal commit, history write or notification. */
    internal fun validateRestoredRecord(row:KnowledgeRecord) = validateRecord(row)
    internal fun validateRestoredGroup(value:VoiceGroupSnapshot) = validateGroup(value,value.group.name)

    fun records(kind: String, scope: String): List<KnowledgeRecord> = db.knowledgeDao.scoped(kind, scope)
    fun recordById(id: String): KnowledgeRecord? = db.knowledgeDao.get(id)

    fun plan(title: String, scope: String, changes: List<Change>): Plan {
        require(title.isNotBlank() && scope.isNotBlank())
        val meaningful = changes.filterNot { equalSnapshot(it.before, it.after) }
        require(meaningful.size <= MAX_CHANGES && meaningful.map { targetIdentity(it.target) }.distinct().size == meaningful.size)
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
                    if (change.target.entityUuid != null) require(row.entityUuid == change.target.entityUuid)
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
            require(batch.changes.size <= MAX_CHANGES && batch.changes.map { targetIdentity(it.target) }.distinct().size == batch.changes.size)
            batch.changes.forEach { change ->
                require(change.target.scope == batch.scope ||
                    (change.target.kind in setOf(RECORD, GROUP) && change.target.scope == GLOBAL_SCOPE))
                validate(change)
            }
        }
    }

    fun commit(preview: Plan, explicitRouteGuard: () -> Unit = {}): Result {
        val checked = plan(preview.title, preview.scope, preview.changes)
        if (preview.token != checked.token || checked.changes.isEmpty())
            return Result(false, reason = "预览已变化或没有可应用内容")
        val result = try {
            db.runInTransaction(Callable {
                if (checked.changes.any { !equivalent(it.target, snapshot(it.target), it.before) })
                    return@Callable Result(false, reason = "资料已发生变化，请重新预览")
                explicitRouteGuard()
                checked.changes.forEach { write(it.target, it.after) }
                // Ensure the persisted snapshot truly reflects what was written.
                check(checked.changes.all { equivalent(it.target, snapshot(it.target), it.after) })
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
        if (!equivalent(it.target, snapshot(it.target), it.after)) it.target else null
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
                check(batch.changes.all { equivalent(it.target, snapshot(it.target), it.before) })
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
                val current = character(target.scope, target.name, target.entityUuid)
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
                    if (current == null) dao.insertKnowledgeCharacter(row.copy(id = 0L, entityUuid = row.entityUuid.orEmpty()))
                    else dao.updateCharacter(row.copy(id = current.id, entityUuid = row.entityUuid.orEmpty().ifBlank { current.entityUuid }))
                }
            }
            RELATION -> {
                val fromId = character(target.scope, target.name, target.entityUuid)?.id
                val toId = character(target.scope, target.to, target.toEntityUuid)?.id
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
        restoreBackup(emptyList(), emptyList(), restored, groups)
    }

    /** Character rows, endpoint remapping, metadata, history and groups restore atomically. */
    fun restoreBackup(characters: List<BookCharacter>, relations: List<BookCharacterRelation>,
                      restored: List<KnowledgeRecord>, groups: List<VoiceGroupSnapshot> = emptyList()) {
        require(restored.size <= 25_000 && restored.map { it.id }.distinct().size == restored.size)
        restored.forEach(::validateRecord)
        require(groups.size <= 1000)
        groups.forEach { validateGroup(it, it.group.name) }
        require(characters.size <= 25_000 && relations.size <= 100_000)
        require(characters.all { it.id > 0 && it.bookUrl.orEmpty().isNotBlank() && it.name.orEmpty().isNotBlank() &&
            (it.entityUuid.orEmpty().isBlank() || BookCharacter.validEntityUuid(it.entityUuid)) })
        require(characters.map { it.id }.distinct().size == characters.size)
        require(characters.map { it.bookUrl to it.name }.distinct().size == characters.size)
        val uuids = characters.map { it.entityUuid.orEmpty() }.filter(String::isNotBlank)
        require(uuids.distinct().size == uuids.size)
        val sourceById = characters.associateBy { it.id }
        require(relations.all { it.fromCharacterId != it.toCharacterId && it.bookUrl.orEmpty().isNotBlank() &&
            sourceById[it.fromCharacterId]?.bookUrl == it.bookUrl && sourceById[it.toCharacterId]?.bookUrl == it.bookUrl })
        require(relations.map { listOf(it.bookUrl, it.fromCharacterId, it.toCharacterId,
            it.relationName.orEmpty().ifBlank { "关系" }) }.distinct().size == relations.size)
        db.runInTransaction {
            restoreBackupCharacters(characters, relations)
            restored.forEach(db.knowledgeDao::put)
            restoreBackupGroups(groups)
        }
        if (characters.isNotEmpty() || relations.isNotEmpty() || restored.isNotEmpty() || groups.isNotEmpty()) onChanged()
    }

    private fun restoreBackupCharacters(characters: List<BookCharacter>, relations: List<BookCharacterRelation>) {
        val dao = db.bookCharacterDao
        val idMap = mutableMapOf<Long, Long>()
        for (source in characters) {
            val uuid = source.entityUuid.orEmpty()
            val byName = dao.getCharacter(source.bookUrl, source.name)
            val byUuid = uuid.takeIf(String::isNotBlank)?.let(dao::getCharacterByUuid)
            // A portable UUID must never overwrite another entity which happens to share its name.
            if (byUuid != null) require(byUuid.bookUrl == source.bookUrl && (byName == null || byName.id == byUuid.id))
            if (uuid.isNotBlank() && byUuid == null) require(byName == null) { "备份角色身份与本机同名角色不同" }
            val existing = if (uuid.isNotBlank()) byUuid else byName
            val stable = uuid.ifBlank { existing?.entityUuid ?: BookCharacter.newEntityUuid() }
            val saving = source.copy(id = existing?.id ?: 0L, entityUuid = stable,
                // Old backup didn't carry an identity/possibly lacked a route: don't clear a local configured route.
                speechRouteJson = source.speechRouteJson.orEmpty().ifBlank {
                    if (uuid.isBlank()) existing?.speechRouteJson.orEmpty() else ""
                }, updatedAt = source.updatedAt.takeIf { it > 0 } ?: System.currentTimeMillis())
            val localId = if (existing == null) dao.insertKnowledgeCharacter(saving) else {
                dao.updateCharacter(saving)
                existing.id
            }
            idMap[source.id] = localId
        }
        for (source in relations) {
            val from = idMap.getValue(source.fromCharacterId)
            val to = idMap.getValue(source.toCharacterId)
            val saving = source.copy(id = 0L, fromCharacterId = from, toCharacterId = to,
                relationName = source.relationName.orEmpty().ifBlank { "关系" },
                updatedAt = source.updatedAt.takeIf { it > 0 } ?: System.currentTimeMillis())
            val existing = dao.getRelation(saving.bookUrl, from, to, saving.relationName)
            if (existing == null) dao.insertKnowledgeRelation(saving)
            else dao.updateRelation(saving.copy(id = existing.id))
        }
    }
}
