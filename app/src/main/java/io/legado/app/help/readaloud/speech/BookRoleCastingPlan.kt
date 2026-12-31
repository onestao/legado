package io.legado.app.help.readaloud.speech

import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.KnowledgeRecord
import io.legado.app.help.character.BookCharacterProfileMeta
import io.legado.app.help.knowledge.KnowledgeCastingCatalogScope
import io.legado.app.help.knowledge.KnowledgeCastingMode
import io.legado.app.help.knowledge.KnowledgeCastingOptions
import io.legado.app.help.knowledge.KnowledgeCastingRole
import io.legado.app.help.knowledge.KnowledgeCastingPlan
import io.legado.app.help.knowledge.KnowledgeRole
import io.legado.app.help.knowledge.KnowledgeRoleMetadata
import io.legado.app.help.knowledge.KnowledgeStore
import io.legado.app.help.knowledge.KnowledgeVoiceAssignment
import io.legado.app.help.knowledge.KnowledgeVoiceCatalog
import io.legado.app.help.knowledge.KnowledgeVoiceHint
import io.legado.app.help.knowledge.KnowledgeVoiceWorkflow
import io.legado.app.utils.GSON

/**
 * Shared role input and fill-only planner. No catalog discovery, synthesis,
 * provider invocation or persistence. The caller owns the exact source/row
 * lease and its write transaction. Explicit reassignment stays in the user UI.
 */
internal object BookRoleCastingPlan {
    data class Request(
        val allowReuse: Boolean = false,
        val selectedGroupIds: Set<String> = emptySet(),
        val preferSelectedGroups: Boolean = false,
        val selectedGroupsOnly: Boolean = false,
        val excludedVoiceKeys: Set<String> = emptySet(),
        val preferredTags: List<String> = emptyList()
    )

    data class Assignment(val row: BookCharacter, val route: SpeechRoute)
    data class Result(val plan: KnowledgeCastingPlan, val assignments: List<Assignment>)

    // Existing persisted role IDs support the existing UI explicit auto-mode
    // contract. Drafts have independent temporary names only within this exact
    // book projection; never synthesize a persisted ID or UUID.
    fun roleKey(row: BookCharacter): String = if (row.id > 0L) row.id.toString()
        else "draft:${row.name.length}:${row.name}"

    fun importedHints(bookKey: String, metadata: List<KnowledgeRecord>): Map<String,KnowledgeVoiceHint?> =
        metadata.filter { it.kind == KnowledgeStore.ROLE_META && it.scope == bookKey }.mapNotNull {
            runCatching { GSON.fromJson(it.payload, KnowledgeRoleMetadata::class.java) }.getOrNull()
        }.filter { it.bookKey == bookKey && BookCharacter.validEntityUuid(it.entityUuid) }
            .groupBy { checkNotNull(it.entityUuid) }
            .mapValues { (_, rows) -> rows.singleOrNull()?.role?.voice }

    // The same role shape/identity/occupancy projection used by the full-pool UI.
    fun input(row: BookCharacter, importedVoice: KnowledgeVoiceHint?, editable: Boolean,
              lockReason: String, requestedVoiceKey: String? = null): KnowledgeCastingRole {
        val old = SpeechRoute.fromJson(row.speechRouteJson)
        return KnowledgeCastingRole(roleKey(row),
            KnowledgeRole(name = row.name, gender = row.gender, age = BookCharacterProfileMeta.ageOf(row),
                roleType = row.roleLabel(), identity = row.identity, voice = importedVoice),
            old.takeIf { it.isConfigured }?.let(SpeechVoiceGroupRepository::routeKey),
            locked = !editable, requestedVoiceKey = requestedVoiceKey, lockReason = lockReason,
            existingAllocationId = old.takeIf { it.isConfigured }?.let(KnowledgeVoiceCatalog::physicalAllocationId)
                ?.takeIf { it.isNotBlank() })
    }

    // Plugin management may retain configured sources with no speakers. They
    // are not voices. A declared built-in concrete speaker is a genuine voice;
    // never invent a default plugin route just from the source being present.
    internal fun isAdmittedVoice(entry: KnowledgeVoiceCatalog.Entry): Boolean =
        entry.voice.available && entry.route.isConfigured &&
            entry.route.engineType in setOf(SpeechRoute.ENGINE_SYSTEM,SpeechRoute.ENGINE_HTTP,SpeechRoute.ENGINE_PLUGIN) &&
            (entry.route.engineType != SpeechRoute.ENGINE_PLUGIN ||
                entry.option.explicitSpeaker && entry.route.engineValue.isNotBlank() && entry.route.toneID.isNotBlank())

    /** Preserve the full exact guard set for stale checks while exposing only
     * concrete admitted candidates to UI/AI. Unavailable historical entries
     * remain data-only; they are never offered as new assignments. */
    fun projectGuarded(observed: List<KnowledgeVoiceCatalog.Entry>,
                       verifiedKeys: Set<String>): List<KnowledgeVoiceCatalog.Entry> {
        val exact = KnowledgeVoiceCatalog.canonicalEntries(observed)
        val guarded = exact.filter { it.voice.available && it.route.isConfigured && it.voice.key in verifiedKeys }
            .map { it.voice.key }.toSet()
        require(guarded == verifiedKeys) { "可用音色已变化，请重新刷新。" }
        return exact.map { entry ->
            entry.copy(voice = entry.voice.copy(available = entry.voice.key in verifiedKeys && isAdmittedVoice(entry)))
        }
    }

    fun options(catalog: List<KnowledgeVoiceCatalog.Entry>, request: Request = Request()): KnowledgeCastingOptions {
        val available = KnowledgeVoiceCatalog.canonicalEntries(catalog).filter(::isAdmittedVoice)
        val byKey = available.associateBy { it.voice.key }
        require(request.excludedVoiceKeys.all { it in byKey }) { "排除音色已变化或不在已核验目录，请重新预览。" }
        val groups = available.flatMap { it.voice.enabledGroups }.map { it.id }.toSet()
        require(request.selectedGroupIds.all { it in groups }) { "所选分组已变化或未启用，请重新预览。" }
        return KnowledgeCastingOptions(
            allowReuse = request.allowReuse, replaceExisting = false, mode = KnowledgeCastingMode.FILL_BLANKS,
            catalogScope = if (request.selectedGroupsOnly) KnowledgeCastingCatalogScope.SELECTED_GROUPS_ONLY
                else KnowledgeCastingCatalogScope.ALL_VERIFIED,
            selectedGroupIds = request.selectedGroupIds, preferSelectedGroups = request.preferSelectedGroups,
            preferredTags = request.preferredTags,
            excludedAllocationIds = request.excludedVoiceKeys.map { KnowledgeVoiceAssignment.allocationIdentity(byKey.getValue(it).voice) }.toSet()
        )
    }

    /** Same inputs (including selected targets) yield the same solver result.
     * Other book roles are not candidates but still reserve their original seats.
     * allowDrafts is for an in-memory caller-owned recognition projection, never for Room writes. */
    fun fill(bookKey: String, roles: List<BookCharacter>, targetKeys: Set<String>,
             catalog: List<KnowledgeVoiceCatalog.Entry>, imported: Map<String,KnowledgeVoiceHint?>,
             options: KnowledgeCastingOptions = BookRoleCastingPlan.options(catalog),
             allowDrafts: Boolean = false): Result {
        require(bookKey.isNotBlank() && roles.all { it.bookUrl == bookKey })
        require(roles.all { it.id > 0L || allowDrafts && it.id == 0L && it.name.isNotBlank() && it.entityUuid.isBlank() })
        require(roles.map(::roleKey).distinct().size == roles.size)
        require(targetKeys.all { key -> roles.any { roleKey(it) == key } })
        require(options.mode == KnowledgeCastingMode.FILL_BLANKS && !options.replaceExisting &&
            options.autoRoleIds.isEmpty() && options.catalogScope != KnowledgeCastingCatalogScope.LEGACY_SELECTED_GROUPS)
        val available = KnowledgeVoiceCatalog.canonicalEntries(catalog).filter(::isAdmittedVoice)
        val byKey = available.associateBy { it.voice.key }
        val targets = roles.filter { roleKey(it) in targetKeys &&
            it.mayAutoAssignVoice() &&
            (BookCharacter.validEntityUuid(it.entityUuid) || allowDrafts && it.id == 0L && it.entityUuid.isBlank()) }
        val eligible = targets.map(::roleKey).toSet()
        val inputs = roles.map { row ->
            val old = SpeechRoute.fromJson(row.speechRouteJson)
            val verified = old.isConfigured && SpeechVoiceGroupRepository.routeKey(old) in byKey &&
                old.engineType in setOf(SpeechRoute.ENGINE_SYSTEM,SpeechRoute.ENGINE_HTTP,SpeechRoute.ENGINE_PLUGIN)
            val access = KnowledgeVoiceWorkflow.castAccess(row,verified,KnowledgeCastingMode.FILL_BLANKS)
            val canFill = roleKey(row) in eligible && (access.editable || allowDrafts && row.id == 0L)
            input(row,imported[row.entityUuid],canFill,
                if (roleKey(row) !in targetKeys) "未选入本次配音" else access.label)
        }
        val plan = KnowledgeVoiceAssignment.plan(inputs, available.map { it.voice }, options)
        val rowByKey = roles.associateBy(::roleKey)
        val assignments = plan.changed.map { entry ->
            val row = rowByKey.getValue(entry.roleKey)
            check(entry.roleKey in eligible && row.mayAutoAssignVoice())
            val chosen = byKey.getValue(checkNotNull(entry.proposedVoiceKey))
            check(chosen.route.isConfigured && chosen.voice.available)
            Assignment(row,chosen.route.copy(source = SpeechRoute.SOURCE_AUTO))
        }
        return Result(plan, assignments)
    }

    /**
     * Process-only, last exact explicit casting-page snapshot. No hidden provider
     * discovery from an AI tool or background chapter. The role page still owns
     * its unchanged UI preview/commit/undo; this is not a UI proposal authorization.
     */
    internal class AuthorizedPool internal constructor(
        val bookKey: String, private val prepared: PreparedCastingCatalog,
        val entries: List<KnowledgeVoiceCatalog.Entry>, private val verifiedKeys: Set<String>,
        private val voiceMetadata: List<KnowledgeRecord>, val revision: Long, private val capturedAtNanos: Long
    ) {
        fun requireCurrent() {
            // Optimistic local reads: never hold the publication lock while
            // acquiring Room outside a transaction (writer order is Room→pool).
            fun owns() = latest === this && System.nanoTime() - capturedAtNanos in 0..MAX_AGE_NANOS
            check(owns() && prepared.matchesSource() && prepared.validRouteKeysAtCommit() == verifiedKeys &&
                voiceMetadata == readVoiceMetadata() && owns()) { HOLD_MESSAGE }
        }

        // Called inside the existing Room transaction for a reference write.
        // Publication replacement cannot invalidate the captured owner mid-write.
        // UI publication only takes this same memory lock, never Room.
        fun <T> whileCurrent(write: () -> T): T = synchronized(poolOwner) {
            requireCurrent()
            write()
        }
    }

    private const val MAX_AGE_NANOS = 10L * 60L * 1_000_000_000L
    internal const val HOLD_MESSAGE = "没有仍有效的已核验音色目录，请在本书角色管理的批量配音页刷新可用音色后重试。未修改配音。"
    private val poolOwner = Any()
    private var lastRevision = 0L
    @Volatile private var latest: AuthorizedPool? = null

    fun readVoiceMetadata(): List<KnowledgeRecord> = (KnowledgeStore.instance.records(
        KnowledgeStore.VOICE_REVIEW, KnowledgeStore.GLOBAL_SCOPE) + KnowledgeStore.instance.records(
        KnowledgeStore.VOICE_TAGS, KnowledgeStore.GLOBAL_SCOPE)).sortedBy { it.id }

    fun readRoleMetadata(bookKey: String): List<KnowledgeRecord> =
        KnowledgeStore.instance.records(KnowledgeStore.ROLE_META, bookKey).sortedBy { it.id }

    /** Only the existing explicit UI loader calls this after its established checks.
     * Copies only the immutable data snapshot and guard lease; never accesses Room on Main. */
    fun rememberExplicitPool(bookKey: String, prepared: PreparedCastingCatalog,
                             observed: List<KnowledgeVoiceCatalog.Entry>, verifiedKeys: Set<String>,
                             voiceMetadata: List<KnowledgeRecord>) {
        require(bookKey.isNotBlank() && bookKey != KnowledgeStore.GLOBAL_SCOPE)
        val admitted = projectGuarded(observed,verifiedKeys).filter(::isAdmittedVoice)
        synchronized(poolOwner) {
            latest = AuthorizedPool(bookKey, prepared, admitted, verifiedKeys.toSet(),
                voiceMetadata.map { it.copy() }, ++lastRevision, System.nanoTime())
        }
    }

    /* Obtain only a snapshot for this exact book. Caller validates again inside
       its existing Room transaction; no fallback or fresh SDK/catalog call. */
    fun authorizedPool(bookKey: String): AuthorizedPool {
        val pool = latest?.takeIf { it.bookKey == bookKey } ?: error(HOLD_MESSAGE)
        pool.requireCurrent()
        check(pool.entries.isNotEmpty()) { "当前没有已核验可用的音色；请刷新可用音色或启用音源，未修改配音。" }
        return pool
    }
}
