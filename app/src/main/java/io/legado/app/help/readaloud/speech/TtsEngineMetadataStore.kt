package io.legado.app.help.readaloud.speech

import androidx.annotation.VisibleForTesting
import io.legado.app.constant.PreferKey
import io.legado.app.data.entities.HttpTTS
import io.legado.app.utils.MD5Utils
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import splitties.init.appCtx
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.round

data class KnownPluginEngine(
    val engineCode: String,
    val displayName: String,
    val mode: String = "online",
    val maxConcurrency: Int = 1
)

data class HttpTtsCustomGroup(
    val id: String,
    val name: String,
    val sortOrder: Int = 0,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L
)

/** Local visibility/use policy; REMOVED never deletes provider or voice-pack resources. */
enum class PluginSpeakerStatus {
    ENABLED, DISABLED, REMOVED
}

enum class HttpTtsProbeStatus {
    UNCHECKED,
    AVAILABLE,
    NEED_AUTH_OR_CONFIG,
    TRANSIENT_FAILURE,
    UNAVAILABLE
}

data class HttpTtsProbeRecord(
    val httpTtsId: Long,
    val status: HttpTtsProbeStatus,
    val testedAt: Long,
    val toneID: String = "",
    val speakerName: String = "",
    val emotionTag: String = "",
    val reason: String = "",
    val configSignature: String = "",
    val stale: Boolean = false
)

data class HttpTtsArchiveRecord(
    val httpTtsId: Long,
    val archivedAt: Long,
    val reason: String = "",
    val testedAt: Long = 0L,
    val previousGroupId: String? = null,
    val previousGroupName: String = ""
)

data class RestoreHttpArchiveResult(
    val restoredGroupId: String?,
    val restoredGroupName: String?
)

/**
 * Host-side metadata store for TTS engine management without altering Room schema v115.
 * Backs plugin sub-engine switches, HTTP custom groups/membership, probe & archive states,
 * speaker-group fold/expand states, and per-engine/per-voice speed corrections.
 */
object TtsEngineMetadataStore {

    interface Storage {
        fun getString(key: String): String?
        fun putString(key: String, value: String)
        fun putStrings(values: Map<String, String>) {
            values.forEach { (key, value) -> putString(key, value) }
        }
    }

    class InMemoryStorage : Storage {
        private val map = ConcurrentHashMap<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) {
            map[key] = value
        }
    }

    private class SharedPrefsStorage : Storage {
        private val fallback = InMemoryStorage()

        private fun prefs() = runCatching { appCtx.defaultSharedPreferences }.getOrNull()

        override fun getString(key: String): String? {
            val sp = prefs() ?: return fallback.getString(key)
            return runCatching { sp.getString(key, null) }.getOrElse { fallback.getString(key) }
        }

        override fun putString(key: String, value: String) {
            putStrings(mapOf(key to value))
        }

        // A group and its membership must become visible together to Backup and readers.
        override fun putStrings(values: Map<String, String>) {
            val sp = prefs()
            if (sp == null) {
                fallback.putStrings(values)
                return
            }
            val saved = runCatching {
                val editor = sp.edit()
                values.forEach { (key, value) -> editor.putString(key, value) }
                editor.apply()
            }.isSuccess
            if (!saved) {
                fallback.putStrings(values)
            }
        }
    }

    private val RESERVED_GROUP_NAMES = setOf(
        "全部",
        "未分组",
        "失效归档",
        "失效发言人",
        "系统",
        "系统默认",
        "插件",
        "all",
        "ungrouped",
        "archived"
    )

    private const val MIN_SPEED = 0.50f
    private const val MAX_SPEED = 2.00f
    private const val SPEED_STEP = 0.05f

    private val lock = Any()
    // HTTP group operations use the metadata lock while checking local DAO rows.
    // Speaker admission/Room reference checks use a separate short preference
    // lock, avoiding a room → general-metadata → room lock-order cycle.
    private val speakerPolicyLock = Any()

    @Volatile
    private var storage: Storage = SharedPrefsStorage()

    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()

    @VisibleForTesting
    fun resetForTest(customStorage: Storage = InMemoryStorage()) {
        synchronized(lock) {
            storage = customStorage
            httpGroupingUndo = null
            bumpVersionLocked()
        }
    }

    @VisibleForTesting
    fun useStorageForTest(customStorage: Storage) {
        synchronized(lock) {
            storage = customStorage
            httpGroupingUndo = null
            bumpVersionLocked()
        }
    }

    private fun bumpVersionLocked() {
        // Two independent preference locks publish one monotonic UI generation.
        _version.update { it + 1L }
    }

    // -------------------------------------------------------------------------
    // 1. Plugin sub-engines (Req 2)
    // -------------------------------------------------------------------------

    // Per exact engine instance (case-insensitive engine identity; case-sensitive
    // speaker code). No provider aliases, credentials, descriptions or URLs stored.
    fun pluginSpeakerStatuses(engineCode: String): Map<String, PluginSpeakerStatus> = synchronized(speakerPolicyLock) {
        readPluginSpeakerPoliciesLocked()[engineCode.trim().lowercase()].orEmpty().toMap()
    }

    fun pluginSpeakerStatus(engineCode: String, speakerCode: String): PluginSpeakerStatus = synchronized(speakerPolicyLock) {
        readPluginSpeakerPoliciesLocked()[engineCode.trim().lowercase()]?.get(speakerCode)
            ?: PluginSpeakerStatus.ENABLED
    }

    /** An unresolved engine default could ask the provider for a suppressed voice. */
    fun pluginSpeakerPlaybackSuppression(
        engineCode: String,
        speakerCode: String,
        explicitSample: Boolean = false
    ): PluginSpeakerStatus? = synchronized(speakerPolicyLock) {
        val policies = readPluginSpeakerPoliciesLocked()[engineCode.trim().lowercase()].orEmpty()
        if (speakerCode.isBlank()) return if (policies.isEmpty()) null else PluginSpeakerStatus.DISABLED
        when (val status = policies[speakerCode]) {
            PluginSpeakerStatus.DISABLED -> if (explicitSample) null else status
            PluginSpeakerStatus.REMOVED -> status
            else -> null
        }
    }

    /** New backups distinguish an explicitly empty policy from legacy backups
     * that predate this preference. Restore's existing merge preserves legacy
     * missing keys but replaces a present map, including an empty one. */
    internal fun withPluginSpeakerPolicyBackupDefault(preferences: Map<String, *>): Map<String, *> =
        if (PreferKey.ttsPluginSpeakerPolicy in preferences) preferences
        else preferences + (PreferKey.ttsPluginSpeakerPolicy to "{}")

    /** Management entry points validate catalog and references before mutation. */
    internal fun setPluginSpeakerStatus(
        engineCode: String,
        speakerCode: String,
        status: PluginSpeakerStatus
    ): Boolean = synchronized(speakerPolicyLock) {
        val engine = engineCode.trim().lowercase()
        require(engine.isNotBlank() && speakerCode.isNotBlank()) { "发音人标识无效" }
        val policies = readPluginSpeakerPoliciesLocked().toMutableMap()
        val voices = policies[engine].orEmpty().toMutableMap()
        if ((voices[speakerCode] ?: PluginSpeakerStatus.ENABLED) == status) return false
        if (status == PluginSpeakerStatus.ENABLED) voices.remove(speakerCode) else voices[speakerCode] = status
        if (voices.isEmpty()) policies.remove(engine) else policies[engine] = voices
        val root = JSONObject()
        policies.forEach { (key, entries) ->
            val obj = JSONObject()
            entries.forEach { (code, value) -> obj.put(code, value.name) }
            root.put(key, obj)
        }
        storage.putString(PreferKey.ttsPluginSpeakerPolicy, root.toString())
        check(readPluginSpeakerPoliciesLocked() == policies) { "发音人设置未保存，请刷新后重试" }
        bumpVersionLocked()
        true
    }

    private fun readPluginSpeakerPoliciesLocked(): Map<String, Map<String, PluginSpeakerStatus>> {
        val raw = storage.getString(PreferKey.ttsPluginSpeakerPolicy).orEmpty()
        if (raw.isBlank()) return emptyMap()
        // Corrupt/unknown preference values must not invent disabled or removed IDs.
        return runCatching {
            val root = JSONObject(raw)
            buildMap {
                root.keys().forEach { engine ->
                    val obj = root.optJSONObject(engine) ?: return@forEach
                    val entries = buildMap {
                        obj.keys().forEach { code ->
                            if (code.isNotBlank()) {
                                when (obj.optString(code)) {
                                    PluginSpeakerStatus.DISABLED.name -> put(code, PluginSpeakerStatus.DISABLED)
                                    PluginSpeakerStatus.REMOVED.name -> put(code, PluginSpeakerStatus.REMOVED)
                                }
                            }
                        }
                    }
                    if (engine.isNotBlank() && entries.isNotEmpty()) put(engine.trim().lowercase(), entries)
                }
            }
        }.getOrDefault(emptyMap())
    }

    fun pluginSubEngineKey(ownerPackage: String, canonicalEngineCode: String): String {
        return "${ownerPackage.trim().lowercase()}|${canonicalEngineCode.trim().lowercase()}"
    }

    fun disabledPluginEngineKeys(): Set<String> = synchronized(lock) {
        readDisabledPluginKeysLocked()
    }

    fun isPluginEngineDisabled(ownerPackage: String, canonicalEngineCode: String): Boolean {
        if (ownerPackage.isBlank() || canonicalEngineCode.isBlank()) return false
        val key = pluginSubEngineKey(ownerPackage, canonicalEngineCode)
        return synchronized(lock) {
            key in readDisabledPluginKeysLocked()
        }
    }

    fun setPluginEngineDisabled(
        ownerPackage: String,
        canonicalEngineCode: String,
        disabled: Boolean
    ) {
        if (ownerPackage.isBlank() || canonicalEngineCode.isBlank()) return
        val key = pluginSubEngineKey(ownerPackage, canonicalEngineCode)
        synchronized(lock) {
            val set = readDisabledPluginKeysLocked().toMutableSet()
            val changed = if (disabled) set.add(key) else set.remove(key)
            if (changed) {
                writeDisabledPluginKeysLocked(set)
                bumpVersionLocked()
            }
        }
    }

    fun recordKnownPluginEngines(ownerPackage: String, engines: List<KnownPluginEngine>) {
        val pkg = ownerPackage.trim()
        if (pkg.isEmpty()) return
        synchronized(lock) {
            val all = readKnownPluginEnginesLocked().toMutableMap()
            val normalized = engines
                .filter { it.engineCode.isNotBlank() }
                .distinctBy { it.engineCode.lowercase() }
            if (all[pkg] != normalized) {
                all[pkg] = normalized
                writeKnownPluginEnginesLocked(all)
                bumpVersionLocked()
            }
        }
    }

    fun knownPluginEngines(ownerPackage: String): List<KnownPluginEngine> {
        val pkg = ownerPackage.trim()
        if (pkg.isEmpty()) return emptyList()
        return synchronized(lock) {
            readKnownPluginEnginesLocked()[pkg].orEmpty()
        }
    }

    fun findKnownOwnerForEngine(engineCode: String): Pair<String, String>? {
        val target = engineCode.trim()
        if (target.isEmpty()) return null
        return synchronized(lock) {
            val all = readKnownPluginEnginesLocked()
            for ((pkg, engines) in all) {
                val match = engines.firstOrNull { it.engineCode.equals(target, ignoreCase = true) }
                if (match != null) return@synchronized pkg to match.engineCode
            }
            null
        }
    }

    private fun readDisabledPluginKeysLocked(): Set<String> {
        val raw = storage.getString(PreferKey.ttsDisabledPluginEngines).orEmpty()
        if (raw.isBlank()) return emptySet()
        return runCatching {
            val arr = JSONArray(raw)
            buildSet {
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().lowercase().takeIf { it.isNotEmpty() }?.let(::add)
                }
            }
        }.getOrDefault(emptySet())
    }

    private fun writeDisabledPluginKeysLocked(keys: Set<String>) {
        val arr = JSONArray()
        keys.sorted().forEach(arr::put)
        storage.putString(PreferKey.ttsDisabledPluginEngines, arr.toString())
    }

    private fun readKnownPluginEnginesLocked(): Map<String, List<KnownPluginEngine>> {
        val raw = storage.getString(PreferKey.ttsKnownPluginEngines).orEmpty()
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val result = LinkedHashMap<String, List<KnownPluginEngine>>()
            root.keys().forEach { pkg ->
                val arr = root.optJSONArray(pkg) ?: return@forEach
                val list = ArrayList<KnownPluginEngine>(arr.length())
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val code = obj.optString("code").trim()
                    if (code.isEmpty()) continue
                    list.add(
                        KnownPluginEngine(
                            engineCode = code,
                            displayName = obj.optString("name").ifBlank { code },
                            mode = obj.optString("mode").ifBlank { "online" },
                            maxConcurrency = obj.optInt("maxConcurrency", 1).coerceIn(1, 8)
                        )
                    )
                }
                result[pkg] = list
            }
            result
        }.getOrDefault(emptyMap())
    }

    private fun writeKnownPluginEnginesLocked(map: Map<String, List<KnownPluginEngine>>) {
        val root = JSONObject()
        map.forEach { (pkg, engines) ->
            val arr = JSONArray()
            engines.forEach { e ->
                arr.put(
                    JSONObject().apply {
                        put("code", e.engineCode)
                        put("name", e.displayName)
                        put("mode", e.mode)
                        put("maxConcurrency", e.maxConcurrency)
                    }
                )
            }
            root.put(pkg, arr)
        }
        storage.putString(PreferKey.ttsKnownPluginEngines, root.toString())
    }

    // -------------------------------------------------------------------------
    // 2. HTTP Custom Groups (Req 4)
    // -------------------------------------------------------------------------

    fun validateCustomGroupName(
        rawName: String,
        excludeGroupId: String? = null
    ): Result<String> = synchronized(lock) {
        validateCustomGroupNameLocked(rawName, readHttpGroupsLocked(), excludeGroupId)
    }

    /** Uses the actual management name validation without reading or mutating live state. */
    internal fun validateRestoredGroupName(name:String,existing:List<HttpTtsCustomGroup>):Boolean =
        validateCustomGroupNameLocked(name,existing).getOrNull()==name

    private fun validateCustomGroupNameLocked(
        rawName: String,
        groups: List<HttpTtsCustomGroup>,
        excludeGroupId: String? = null
    ): Result<String> {
        val trimmed = rawName.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("分组名称不能为空"))
        }
        if (trimmed.length > 40) {
            return Result.failure(IllegalArgumentException("分组名称不能超过 40 个字符"))
        }
        if (RESERVED_GROUP_NAMES.any { it.equals(trimmed, ignoreCase = true) }) {
            return Result.failure(IllegalArgumentException("“$trimmed”为系统保留名称，请换一个名称"))
        }
        val duplicate = groups.any {
            it.id != excludeGroupId && it.name.equals(trimmed, ignoreCase = true)
        }
        if (duplicate) {
            return Result.failure(IllegalArgumentException("已存在同名分组“$trimmed”"))
        }
        return Result.success(trimmed)
    }

    fun httpCustomGroups(): List<HttpTtsCustomGroup> = synchronized(lock) {
        readHttpGroupsLocked()
    }

    fun httpGroupMembership(): Map<Long, String> = synchronized(lock) {
        readHttpMembershipLocked()
    }

    fun httpGroupIdOf(httpTtsId: Long): String? = synchronized(lock) {
        val groupId = readHttpMembershipLocked()[httpTtsId] ?: return null
        groupId.takeIf { id -> readHttpGroupsLocked().any { it.id == id } }
    }

    // Only presentation metadata is retained; undo is session-local and never part
    // of a backup. It cannot roll back source configuration, identity or login state.
    private data class HttpGroupingState(
        val groups: List<HttpTtsCustomGroup>,
        val membership: Map<Long, String>
    )

    private data class HttpGroupingUndo(
        val before: HttpGroupingState,
        val after: HttpGroupingState
    )

    private var httpGroupingUndo: HttpGroupingUndo? = null

    private fun readHttpGroupingLocked() = HttpGroupingState(
        readHttpGroupsLocked(), readHttpMembershipLocked()
    )

    private fun writeHttpGroupingLocked(state: HttpGroupingState) {
        storage.putStrings(
            mapOf(
                PreferKey.ttsHttpCustomGroups to encodeHttpGroups(state.groups),
                PreferKey.ttsHttpGroupMembership to encodeHttpMembership(state.membership)
            )
        )
    }

    private fun commitHttpGroupingLocked(
        before: HttpGroupingState,
        after: HttpGroupingState
    ): Boolean {
        if (before == after) return true
        writeHttpGroupingLocked(after)
        val saved = readHttpGroupingLocked() == after
        httpGroupingUndo = if (saved) HttpGroupingUndo(before, after) else null
        bumpVersionLocked()
        return saved
    }

    private fun invalidateHttpGroupingUndoLocked(): Boolean {
        val changed = httpGroupingUndo != null
        httpGroupingUndo = null
        return changed
    }

    fun canUndoHttpGroupingChange(): Boolean = synchronized(lock) {
        val undo = httpGroupingUndo ?: return false
        if (readHttpGroupingLocked() != undo.after) {
            invalidateHttpGroupingUndoLocked()
            return false
        }
        true
    }

    /** Call on a background thread with a current DAO lookup, like a group move. */
    fun undoLastHttpGroupingChange(lookup: (Long) -> HttpTTS?): Result<Unit> = synchronized(lock) {
        val undo = httpGroupingUndo
            ?: return Result.failure(IllegalStateException("没有可撤销的服务分组操作"))
        // Check the exact post-edit state: a newer preference restore or edit may have
        // changed it outside this store. No partial undo or reassignment of stale IDs.
        val affectedIds = (undo.before.membership.keys + undo.after.membership.keys).filter {
            undo.before.membership[it] != undo.after.membership[it]
        }
        val stale = readHttpGroupingLocked() != undo.after ||
            affectedIds.any { runCatching { lookup(it) == null }.getOrDefault(true) }
        if (stale) {
            invalidateHttpGroupingUndoLocked()
            bumpVersionLocked()
            return Result.failure(IllegalStateException("分组或音源已变更，无法安全撤销，请刷新后重试"))
        }
        writeHttpGroupingLocked(undo.before)
        val saved = readHttpGroupingLocked() == undo.before
        invalidateHttpGroupingUndoLocked()
        bumpVersionLocked()
        if (saved) Result.success(Unit)
        else Result.failure(IllegalStateException("分组撤销未保存，请刷新后重试"))
    }

    /** Exact expected values under the same locks as all metadata writers.
     * No Room access, plugin load, or playback notification while holding locks. */
    internal fun commitRestoredPreferences(expected:Map<String,Any?>,updates:Map<String,String>):Boolean =
        synchronized(lock) { synchronized(speakerPolicyLock) commit@{
            if(updates.isEmpty()) return@commit true
            val allowed=setOf(PreferKey.ttsDisabledPluginEngines,PreferKey.ttsPluginSpeakerPolicy,
                PreferKey.ttsKnownPluginEngines,PreferKey.ttsHttpCustomGroups,PreferKey.ttsHttpGroupMembership,
                PreferKey.ttsHttpProbeStates,PreferKey.ttsHttpArchivedSources,PreferKey.ttsHttpGatewayProfiles,
                PreferKey.ttsVoiceSpeedCorrections,PreferKey.ttsSpeakerGroupExpandedIds)
            if(!allowed.containsAll(updates.keys) || !expected.keys.containsAll(updates.keys)) return@commit false
            val prefs=appCtx.defaultSharedPreferences
            val current=prefs.all
            if(expected.any{(key,value)->current[key]!=value}) return@commit false
            val edit=prefs.edit()
            updates.forEach{(key,value)->edit.putString(key,value)}
            if(!edit.commit()) return@commit false
            invalidateHttpGroupingUndoLocked()
            bumpVersionLocked()
            true
        } }

    /** Restore writes the existing preference keys outside this store. Never undo
     * a pre-restore edit against restored source IDs; refresh active catalog UIs. */
    fun onHttpGroupingPreferencesRestored() = synchronized(lock) {
        invalidateHttpGroupingUndoLocked()
        bumpVersionLocked()
    }

    fun createHttpGroup(rawName: String): Result<HttpTtsCustomGroup> = synchronized(lock) {
        val before = readHttpGroupingLocked()
        val groups = before.groups.toMutableList()
        val name = validateCustomGroupNameLocked(rawName, groups).getOrElse {
            return Result.failure(it)
        }
        val now = System.currentTimeMillis()
        val nextOrder = (groups.maxOfOrNull { it.sortOrder } ?: -1) + 1
        val created = HttpTtsCustomGroup(
            id = "grp_${UUID.randomUUID().toString().replace("-", "").take(16)}",
            name = name,
            sortOrder = nextOrder,
            createdAt = now,
            updatedAt = now
        )
        groups.add(created)
        if (!commitHttpGroupingLocked(before, before.copy(groups = groups))) {
            return Result.failure(IllegalStateException("服务分组未保存，请刷新后重试"))
        }
        Result.success(created)
    }

    fun renameHttpGroup(groupId: String, rawName: String): Result<HttpTtsCustomGroup> = synchronized(lock) {
        val before = readHttpGroupingLocked()
        val groups = before.groups.toMutableList()
        val index = groups.indexOfFirst { it.id == groupId }
        if (index < 0) {
            return Result.failure(IllegalStateException("分组不存在或已被删除"))
        }
        val name = validateCustomGroupNameLocked(rawName, groups, excludeGroupId = groupId).getOrElse {
            return Result.failure(it)
        }
        if (name == groups[index].name) return Result.success(groups[index])
        val updated = groups[index].copy(name = name, updatedAt = System.currentTimeMillis())
        groups[index] = updated
        if (!commitHttpGroupingLocked(before, before.copy(groups = groups))) {
            return Result.failure(IllegalStateException("服务分组未保存，请刷新后重试"))
        }
        Result.success(updated)
    }

    fun deleteHttpGroup(groupId: String): Boolean = synchronized(lock) {
        val before = readHttpGroupingLocked()
        val groups = before.groups.filterNot { it.id == groupId }
        if (before.groups.size == groups.size) return false
        val membership = before.membership.filterValues { it != groupId }
        commitHttpGroupingLocked(before, HttpGroupingState(groups, membership))
    }

    fun moveHttpSourcesToGroup(
        expectedSources: List<HttpTTS>,
        targetGroupId: String?,
        lookup: (Long) -> HttpTTS?
    ): Result<Int> = synchronized(lock) {
        if (expectedSources.isEmpty()) {
            return Result.failure(IllegalStateException("请先选择 HTTP 音源"))
        }
        val distinctSources = expectedSources.distinctBy { it.id }
        val before = readHttpGroupingLocked()
        val groups = before.groups
        if (targetGroupId != null && groups.none { it.id == targetGroupId }) {
            return Result.failure(IllegalStateException("目标分组已变更或被删除，未修改任何分组，请刷新后重试"))
        }
        val stale = distinctSources.any { source ->
            runCatching { lookup(source.id) != source }.getOrDefault(true)
        }
        if (stale) {
            return Result.failure(IllegalStateException("选中的音源在提交前已变更或被删除，未修改任何分组，请刷新后重试"))
        }
        val membership = before.membership.toMutableMap()
        distinctSources.forEach { src ->
            if (targetGroupId == null) {
                membership.remove(src.id)
            } else {
                membership[src.id] = targetGroupId
            }
        }
        if (!commitHttpGroupingLocked(before, before.copy(membership = membership))) {
            return Result.failure(IllegalStateException("服务分组未保存，请刷新后重试"))
        }
        Result.success(distinctSources.size)
    }

    fun moveHttpSourcesToNewGroup(
        expectedSources: List<HttpTTS>,
        rawName: String,
        lookup: (Long) -> HttpTTS?
    ): Result<HttpTtsCustomGroup> =
        moveHttpSourcesToNewGroup(expectedSources, rawName, requireUngrouped = false, lookup = lookup)

    /** Accepting a recommendation must not take a source out of another service,
     * or pull an archived source back into the active source list. */
    fun moveHttpSourcesToNewGroup(
        expectedSources: List<HttpTTS>,
        rawName: String,
        requireUngrouped: Boolean,
        lookup: (Long) -> HttpTTS?
    ): Result<HttpTtsCustomGroup> = synchronized(lock) {
        if (expectedSources.isEmpty()) {
            return Result.failure(IllegalStateException("请先选择 HTTP 音源"))
        }
        val distinctSources = expectedSources.distinctBy { it.id }
        val before = readHttpGroupingLocked()
        val groups = before.groups.toMutableList()
        val name = validateCustomGroupNameLocked(rawName, groups).getOrElse {
            return Result.failure(it)
        }
        val stale = distinctSources.any { source ->
            runCatching { lookup(source.id) != source }.getOrDefault(true)
        }
        if (stale) {
            return Result.failure(IllegalStateException("选中的音源在提交前已变更或被删除，未新建分组也未修改任何音源，请刷新后重试"))
        }
        if (requireUngrouped) {
            val validGroupIds = groups.mapTo(HashSet()) { it.id }
            val archivedIds = readArchiveRecordsLocked().keys
            if (distinctSources.any { it.id in archivedIds || before.membership[it.id] in validGroupIds }) {
                return Result.failure(IllegalStateException("推荐音源已分组或归档，请刷新推荐后重试"))
            }
        }
        val now = System.currentTimeMillis()
        val nextOrder = (groups.maxOfOrNull { it.sortOrder } ?: -1) + 1
        val created = HttpTtsCustomGroup(
            id = "grp_${UUID.randomUUID().toString().replace("-", "").take(16)}",
            name = name,
            sortOrder = nextOrder,
            createdAt = now,
            updatedAt = now
        )
        groups.add(created)
        val membership = before.membership.toMutableMap()
        distinctSources.forEach { src -> membership[src.id] = created.id }
        if (!commitHttpGroupingLocked(before, HttpGroupingState(groups, membership))) {
            return Result.failure(IllegalStateException("服务分组未保存，请刷新后重试"))
        }
        Result.success(created)
    }

    private fun readHttpGroupsLocked(): List<HttpTtsCustomGroup> {
        val raw = storage.getString(PreferKey.ttsHttpCustomGroups).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    val name = obj.optString("name").trim()
                    if (id.isEmpty() || name.isEmpty()) continue
                    add(
                        HttpTtsCustomGroup(
                            id = id,
                            name = name,
                            sortOrder = obj.optInt("sortOrder", i),
                            createdAt = obj.optLong("createdAt", 0L),
                            updatedAt = obj.optLong("updatedAt", 0L)
                        )
                    )
                }
            }.sortedWith(compareBy<HttpTtsCustomGroup> { it.sortOrder }.thenBy { it.createdAt })
        }.getOrDefault(emptyList())
    }

    private fun encodeHttpGroups(groups: List<HttpTtsCustomGroup>): String {
        val arr = JSONArray()
        groups.forEach { g ->
            arr.put(
                JSONObject().apply {
                    put("id", g.id)
                    put("name", g.name)
                    put("sortOrder", g.sortOrder)
                    put("createdAt", g.createdAt)
                    put("updatedAt", g.updatedAt)
                }
            )
        }
        return arr.toString()
    }

    private fun readHttpMembershipLocked(): Map<Long, String> {
        val raw = storage.getString(PreferKey.ttsHttpGroupMembership).orEmpty()
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val map = LinkedHashMap<Long, String>()
            root.keys().forEach { key ->
                val id = key.toLongOrNull() ?: return@forEach
                val groupId = root.optString(key).trim()
                if (groupId.isNotEmpty()) map[id] = groupId
            }
            map
        }.getOrDefault(emptyMap())
    }

    private fun encodeHttpMembership(map: Map<Long, String>): String {
        val root = JSONObject()
        map.forEach { (id, groupId) -> root.put(id.toString(), groupId) }
        return root.toString()
    }

    private fun writeHttpMembershipLocked(map: Map<Long, String>) {
        storage.putString(PreferKey.ttsHttpGroupMembership, encodeHttpMembership(map))
    }

    // -------------------------------------------------------------------------
    // 3. HTTP Probe States & Archive (Req 3)
    // -------------------------------------------------------------------------

    fun configSignature(source: HttpTTS): String {
        val raw = listOf(
            source.url,
            source.contentType.orEmpty(),
            source.header.orEmpty(),
            source.loginUrl.orEmpty(),
            source.loginUi.orEmpty(),
            source.loginCheckJs.orEmpty(),
            source.jsLib.orEmpty(),
            (source.enabledCookieJar == true).toString(),
            source.speakersJson,
            source.emotionsJson
        ).joinToString("\u0001")
        return MD5Utils.md5Encode16(raw)
    }

    fun probeRecordFor(source: HttpTTS): HttpTtsProbeRecord? = synchronized(lock) {
        val rec = readProbeRecordsLocked()[source.id] ?: return null
        val currentSig = configSignature(source)
        if (rec.configSignature.isNotBlank() && rec.configSignature != currentSig) {
            rec.copy(stale = true)
        } else {
            rec
        }
    }

    fun allProbeRecords(): Map<Long, HttpTtsProbeRecord> = synchronized(lock) {
        readProbeRecordsLocked()
    }

    fun saveProbeResult(
        source: HttpTTS,
        route: SpeechRoute,
        status: HttpTtsProbeStatus,
        reason: String,
        testedAt: Long = System.currentTimeMillis()
    ) {
        synchronized(lock) {
            val map = readProbeRecordsLocked().toMutableMap()
            map[source.id] = HttpTtsProbeRecord(
                httpTtsId = source.id,
                status = status,
                testedAt = testedAt,
                toneID = route.toneID,
                speakerName = route.speakerName,
                emotionTag = route.emotionTag,
                reason = reason.take(120),
                configSignature = configSignature(source),
                stale = false
            )
            writeProbeRecordsLocked(map)
            bumpVersionLocked()
        }
    }

    fun markHttpProbeStaleIfConfigChanged(source: HttpTTS) {
        synchronized(lock) {
            val map = readProbeRecordsLocked().toMutableMap()
            val existing = map[source.id] ?: return
            val newSig = configSignature(source)
            if (existing.configSignature != newSig && !existing.stale) {
                map[source.id] = existing.copy(stale = true)
                writeProbeRecordsLocked(map)
                bumpVersionLocked()
            }
        }
    }

    fun markHttpProbeStale(httpTtsId: Long) {
        synchronized(lock) {
            val map = readProbeRecordsLocked().toMutableMap()
            val existing = map[httpTtsId] ?: return
            if (!existing.stale) {
                map[httpTtsId] = existing.copy(stale = true)
                writeProbeRecordsLocked(map)
                bumpVersionLocked()
            }
        }
    }

    fun archivedHttpRecords(): Map<Long, HttpTtsArchiveRecord> = synchronized(lock) {
        readArchiveRecordsLocked()
    }

    fun isHttpArchived(httpTtsId: Long): Boolean = synchronized(lock) {
        httpTtsId in readArchiveRecordsLocked()
    }

    fun archiveHttpSources(
        expectedSources: List<HttpTTS>,
        explicitReason: String? = null,
        lookup: (Long) -> HttpTTS?
    ): Result<Int> = synchronized(lock) {
        if (expectedSources.isEmpty()) {
            return Result.failure(IllegalStateException("请先选择要归档的 HTTP 音源"))
        }
        val distinctSources = expectedSources.distinctBy { it.id }
        val stale = distinctSources.any { lookup(it.id) == null }
        if (stale) {
            return Result.failure(IllegalStateException("选中的音源在归档前已变更或被删除，未归档任何音源，请刷新后重试"))
        }
        val now = System.currentTimeMillis()
        val archive = readArchiveRecordsLocked().toMutableMap()
        val probes = readProbeRecordsLocked()
        val membership = readHttpMembershipLocked()
        val groupsById = readHttpGroupsLocked().associateBy { it.id }
        distinctSources.forEach { src ->
            val probe = probes[src.id]
            val prevGroupId = membership[src.id]?.takeIf { it in groupsById }
            val prevGroupName = prevGroupId?.let { groupsById[it]?.name }.orEmpty()
            val existing = archive[src.id]
            val reason = explicitReason?.takeIf { it.isNotBlank() }
                ?: probe?.reason?.takeIf { it.isNotBlank() }
                ?: existing?.reason?.takeIf { it.isNotBlank() }
                ?: "用户手动移入失效归档"
            archive[src.id] = HttpTtsArchiveRecord(
                httpTtsId = src.id,
                archivedAt = now,
                reason = reason.take(120),
                testedAt = probe?.testedAt ?: existing?.testedAt ?: 0L,
                previousGroupId = prevGroupId ?: existing?.previousGroupId,
                previousGroupName = prevGroupName.ifBlank { existing?.previousGroupName.orEmpty() }
            )
        }
        writeArchiveRecordsLocked(archive)
        invalidateHttpGroupingUndoLocked()
        bumpVersionLocked()
        Result.success(distinctSources.size)
    }

    fun restoreArchivedHttpSource(httpTtsId: Long): Result<RestoreHttpArchiveResult> = synchronized(lock) {
        val archive = readArchiveRecordsLocked().toMutableMap()
        val record = archive.remove(httpTtsId)
            ?: return Result.failure(IllegalStateException("该音源不在失效归档中"))
        writeArchiveRecordsLocked(archive)
        val groupsById = readHttpGroupsLocked().associateBy { it.id }
        val targetGroupId = record.previousGroupId?.takeIf { it in groupsById }
        val membership = readHttpMembershipLocked().toMutableMap()
        if (targetGroupId != null) {
            membership[httpTtsId] = targetGroupId
        } else if (record.previousGroupId != null) {
            membership.remove(httpTtsId)
        }
        writeHttpMembershipLocked(membership)
        invalidateHttpGroupingUndoLocked()
        bumpVersionLocked()
        Result.success(
            RestoreHttpArchiveResult(
                restoredGroupId = targetGroupId,
                restoredGroupName = targetGroupId?.let { groupsById[it]?.name }
            )
        )
    }

    private fun readProbeRecordsLocked(): Map<Long, HttpTtsProbeRecord> {
        val raw = storage.getString(PreferKey.ttsHttpProbeStates).orEmpty()
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val result = LinkedHashMap<Long, HttpTtsProbeRecord>()
            root.keys().forEach { key ->
                val id = key.toLongOrNull() ?: return@forEach
                val obj = root.optJSONObject(key) ?: return@forEach
                val statusName = obj.optString("status")
                val status = HttpTtsProbeStatus.entries.firstOrNull { it.name == statusName }
                    ?: HttpTtsProbeStatus.UNCHECKED
                result[id] = HttpTtsProbeRecord(
                    httpTtsId = id,
                    status = status,
                    testedAt = obj.optLong("testedAt", 0L),
                    toneID = obj.optString("toneID"),
                    speakerName = obj.optString("speakerName"),
                    emotionTag = obj.optString("emotionTag"),
                    reason = obj.optString("reason"),
                    configSignature = obj.optString("configSignature"),
                    stale = obj.optBoolean("stale", false)
                )
            }
            result
        }.getOrDefault(emptyMap())
    }

    private fun writeProbeRecordsLocked(map: Map<Long, HttpTtsProbeRecord>) {
        val root = JSONObject()
        map.forEach { (id, rec) ->
            root.put(
                id.toString(),
                JSONObject().apply {
                    put("status", rec.status.name)
                    put("testedAt", rec.testedAt)
                    put("toneID", rec.toneID)
                    put("speakerName", rec.speakerName)
                    put("emotionTag", rec.emotionTag)
                    put("reason", rec.reason)
                    put("configSignature", rec.configSignature)
                    put("stale", rec.stale)
                }
            )
        }
        storage.putString(PreferKey.ttsHttpProbeStates, root.toString())
    }

    private fun readArchiveRecordsLocked(): Map<Long, HttpTtsArchiveRecord> {
        val raw = storage.getString(PreferKey.ttsHttpArchivedSources).orEmpty()
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val result = LinkedHashMap<Long, HttpTtsArchiveRecord>()
            root.keys().forEach { key ->
                val id = key.toLongOrNull() ?: return@forEach
                val obj = root.optJSONObject(key) ?: return@forEach
                result[id] = HttpTtsArchiveRecord(
                    httpTtsId = id,
                    archivedAt = obj.optLong("archivedAt", 0L),
                    reason = obj.optString("reason"),
                    testedAt = obj.optLong("testedAt", 0L),
                    previousGroupId = obj.optString("previousGroupId").takeIf { it.isNotBlank() },
                    previousGroupName = obj.optString("previousGroupName")
                )
            }
            result
        }.getOrDefault(emptyMap())
    }

    private fun writeArchiveRecordsLocked(map: Map<Long, HttpTtsArchiveRecord>) {
        val root = JSONObject()
        map.forEach { (id, rec) ->
            root.put(
                id.toString(),
                JSONObject().apply {
                    put("archivedAt", rec.archivedAt)
                    put("reason", rec.reason)
                    put("testedAt", rec.testedAt)
                    put("previousGroupId", rec.previousGroupId.orEmpty())
                    put("previousGroupName", rec.previousGroupName)
                }
            )
        }
        storage.putString(PreferKey.ttsHttpArchivedSources, root.toString())
    }

    // -------------------------------------------------------------------------
    // 4. Speaker Group Fold / Expand State (Req 6)
    // -------------------------------------------------------------------------

    fun expandedSpeakerGroupIds(): Set<Long> = synchronized(lock) {
        readExpandedSpeakerGroupIdsLocked()
    }

    fun isSpeakerGroupExpanded(groupId: Long): Boolean = synchronized(lock) {
        groupId in readExpandedSpeakerGroupIdsLocked()
    }

    fun setSpeakerGroupExpanded(groupId: Long, expanded: Boolean) {
        synchronized(lock) {
            val set = readExpandedSpeakerGroupIdsLocked().toMutableSet()
            val changed = if (expanded) set.add(groupId) else set.remove(groupId)
            if (changed) {
                writeExpandedSpeakerGroupIdsLocked(set)
                bumpVersionLocked()
            }
        }
    }

    fun setAllSpeakerGroupsExpanded(groupIds: Collection<Long>, expanded: Boolean) {
        synchronized(lock) {
            val set = readExpandedSpeakerGroupIdsLocked().toMutableSet()
            val changed = if (expanded) {
                set.addAll(groupIds)
            } else {
                set.removeAll(groupIds.toSet())
            }
            if (changed) {
                writeExpandedSpeakerGroupIdsLocked(set)
                bumpVersionLocked()
            }
        }
    }

    fun onSpeakerGroupDeleted(groupId: Long) {
        setSpeakerGroupExpanded(groupId, false)
    }

    private fun readExpandedSpeakerGroupIdsLocked(): Set<Long> {
        val raw = storage.getString(PreferKey.ttsSpeakerGroupExpandedIds).orEmpty()
        if (raw.isBlank()) return emptySet()
        return runCatching {
            val arr = JSONArray(raw)
            buildSet {
                for (i in 0 until arr.length()) {
                    val id = arr.optLong(i, 0L)
                    if (id > 0L) add(id)
                }
            }
        }.getOrDefault(emptySet())
    }

    private fun writeExpandedSpeakerGroupIdsLocked(ids: Set<Long>) {
        val arr = JSONArray()
        ids.sorted().forEach(arr::put)
        storage.putString(PreferKey.ttsSpeakerGroupExpandedIds, arr.toString())
    }

    // -------------------------------------------------------------------------
    // 5. Speed Corrections (Req 8)
    // -------------------------------------------------------------------------

    fun allSpeedCorrections(): Map<String, Float> = synchronized(lock) {
        readSpeedCorrectionsLocked()
    }

    fun speedCorrection(key: String): Float? = synchronized(lock) {
        readSpeedCorrectionsLocked()[key]
    }

    fun setSpeedCorrection(key: String, multiplier: Float) {
        if (key.isBlank()) return
        val quantized = (round(multiplier.coerceIn(MIN_SPEED, MAX_SPEED) / SPEED_STEP) * SPEED_STEP)
            .coerceIn(MIN_SPEED, MAX_SPEED)
        synchronized(lock) {
            val map = readSpeedCorrectionsLocked().toMutableMap()
            val prev = map[key]
            if (prev == null || kotlin.math.abs(prev - quantized) >= 0.001f) {
                map[key] = quantized
                writeSpeedCorrectionsLocked(map)
                bumpVersionLocked()
            }
        }
    }

    fun removeSpeedCorrection(key: String) {
        if (key.isBlank()) return
        synchronized(lock) {
            val map = readSpeedCorrectionsLocked().toMutableMap()
            if (map.remove(key) != null) {
                writeSpeedCorrectionsLocked(map)
                bumpVersionLocked()
            }
        }
    }

    private fun readSpeedCorrectionsLocked(): Map<String, Float> {
        val raw = storage.getString(PreferKey.ttsVoiceSpeedCorrections).orEmpty()
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val map = LinkedHashMap<String, Float>()
            root.keys().forEach { key ->
                val v = root.optDouble(key, Double.NaN).toFloat()
                if (v.isFinite()) {
                    map[key] = v.coerceIn(MIN_SPEED, MAX_SPEED)
                }
            }
            map
        }.getOrDefault(emptyMap())
    }

    private fun writeSpeedCorrectionsLocked(map: Map<String, Float>) {
        val root = JSONObject()
        map.forEach { (k, v) -> root.put(k, v.toDouble()) }
        storage.putString(PreferKey.ttsVoiceSpeedCorrections, root.toString())
    }

    // -------------------------------------------------------------------------
    // 5b. HTTP TTS Gateway Profiles (No-JSON Visual Wizard Config)
    // -------------------------------------------------------------------------

    fun httpGatewayProfileJson(httpTtsId: Long): String? = synchronized(lock) {
        readGatewayProfilesLocked()[httpTtsId]
    }

    fun setHttpGatewayProfileJson(httpTtsId: Long, json: String) {
        if (httpTtsId == 0L || json.isBlank()) return
        synchronized(lock) {
            val map = readGatewayProfilesLocked().toMutableMap()
            if (map[httpTtsId] != json) {
                map[httpTtsId] = json
                writeGatewayProfilesLocked(map)
                bumpVersionLocked()
            }
        }
    }

    fun removeHttpGatewayProfileJson(httpTtsId: Long) {
        if (httpTtsId == 0L) return
        synchronized(lock) {
            val map = readGatewayProfilesLocked().toMutableMap()
            if (map.remove(httpTtsId) != null) {
                writeGatewayProfilesLocked(map)
                bumpVersionLocked()
            }
        }
    }

    private fun readGatewayProfilesLocked(): Map<Long, String> {
        val raw = storage.getString(PreferKey.ttsHttpGatewayProfiles).orEmpty()
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val map = LinkedHashMap<Long, String>()
            root.keys().forEach { key ->
                val id = key.toLongOrNull() ?: return@forEach
                val value = root.optString(key, "").takeIf { it.isNotBlank() } ?: return@forEach
                map[id] = value
            }
            map
        }.getOrDefault(emptyMap())
    }

    private fun writeGatewayProfilesLocked(map: Map<Long, String>) {
        val root = JSONObject()
        map.forEach { (id, json) -> root.put(id.toString(), json) }
        storage.putString(PreferKey.ttsHttpGatewayProfiles, root.toString())
    }

    // -------------------------------------------------------------------------
    // 6. Lifecycle Hygiene
    // -------------------------------------------------------------------------

    fun onHttpTtsDeleted(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        clearHttpTtsMetadataLocked(ids)
    }

    fun onHttpTtsNewlyCreated(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        clearHttpTtsMetadataLocked(ids)
    }

    private fun clearHttpTtsMetadataLocked(ids: Collection<Long>) {
        val idSet = ids.toSet()
        synchronized(lock) {
            var changed = invalidateHttpGroupingUndoLocked()
            val membership = readHttpMembershipLocked().toMutableMap()
            if (membership.keys.removeAll(idSet)) {
                writeHttpMembershipLocked(membership)
                changed = true
            }
            val archive = readArchiveRecordsLocked().toMutableMap()
            if (archive.keys.removeAll(idSet)) {
                writeArchiveRecordsLocked(archive)
                changed = true
            }
            val probes = readProbeRecordsLocked().toMutableMap()
            if (probes.keys.removeAll(idSet)) {
                writeProbeRecordsLocked(probes)
                changed = true
            }
            val speeds = readSpeedCorrectionsLocked().toMutableMap()
            val prefixes = idSet.flatMap { id -> listOf("http:$id", "http:$id#tone:") }
            val speedChanged = speeds.keys.removeAll { key ->
                idSet.any { id -> key == "http:$id" || key.startsWith("http:$id#tone:") }
            }
            if (speedChanged && prefixes.isNotEmpty()) {
                writeSpeedCorrectionsLocked(speeds)
                changed = true
            }
            val gateways = readGatewayProfilesLocked().toMutableMap()
            if (gateways.keys.removeAll(idSet)) {
                writeGatewayProfilesLocked(gateways)
                changed = true
            }
            if (changed) {
                bumpVersionLocked()
            }
        }
    }
}
