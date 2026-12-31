package io.legado.app.lib.cloud

import cn.hutool.crypto.symmetric.AES
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import io.legado.app.constant.PreferKey
import io.legado.app.help.storage.BackupConfigurationOwner
import io.legado.app.help.config.AppConfig
import io.legado.app.utils.GSON
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.getPrefString
import io.legado.app.utils.putPrefString
import splitties.init.appCtx
import java.io.StringReader

object S3ContainerManager {

    const val SCOPE_DEFAULT = "default"
    const val SCOPE_BACKUP = "backup"
    const val SCOPE_THEME = "theme"
    const val SCOPE_TOP_BAR = "topBar"
    const val SCOPE_NAVIGATION_BAR = "navigationBar"
    const val SCOPE_COVER_COLLECTION = "coverCollection"
    const val SCOPE_BUBBLE = "bubble"
    const val SCOPE_CACHE = "cache"

    private val lock = BackupConfigurationOwner.lock

    /** Restore commits already reviewed dormant definitions under the same
     * lock as ordinary edits and upload accounting. Never call HTTP here. */
    internal fun <T> withRestoreWriteLock(block:()->T):T=synchronized(lock){block()}


    fun containers(): List<S3Container> = synchronized(lock) {
        val configured = GSON.fromJsonObject<List<S3Container>>(appCtx.getPrefString(PreferKey.s3Containers))
            .getOrDefault(emptyList())
            .map { it.normalized() }
            .filter { it.id.isNotBlank() }
        if (configured.isNotEmpty()) return@synchronized configured
        legacyContainer()?.let { legacy ->
            saveContainersLocked(listOf(legacy))
            return@synchronized listOf(legacy)
        }
        emptyList()
    }

    /** Establish the existing legacy representation before an automatic raw
     * witness is made. A malformed serialized list is not an empty account. */
    internal fun prepareAutomaticSnapshot() = synchronized(lock) {
        val prefs=appCtx.defaultSharedPreferences
        val raw=prefs.getString(PreferKey.s3Containers,null)
        // Only truly absent catalogue may represent an old pre-catalogue
        // account. An explicit [] can be the result of a deliberate deletion.
        val configured=if(raw==null) null else {
            require(raw.isNotBlank()){ "自动备份账户列表无效" }
            // Validate raw JSON *before* the model adapter can synthesize a
            // missing ID or coerce another primitive into a String/Boolean.
            val identities=readAutomaticCatalogIdentities(raw)
            GSON.fromJsonObject<List<S3Container>>(raw).getOrThrow().also{rows->
                require(rows.map{it.id to it.enabled}==identities){
                    "自动备份账户标识无效"
                }
            }.map{it.normalized()}
        }
        val items=configured?:listOfNotNull(legacyContainer())
        require(items.any{it.enabled}){ "自动备份账户未配置" }
        val selectionRaw=prefs.getString(PreferKey.s3ContainerSelections,null)
        if(selectionRaw!=null) {
            require(selectionRaw.isNotBlank()){ "自动备份账户选择无效" }
            val choices=readAutomaticSelectors(selectionRaw)
            require(GSON.fromJsonObject<Map<String,String>>(selectionRaw).getOrThrow()==choices){
                "自动备份账户选择无效"
            }
            val selected=choices[SCOPE_BACKUP]?:choices[SCOPE_DEFAULT]
            require(selected==null||items.any{it.id==selected&&it.enabled}){ "自动备份账户选择无效" }
        }
        // Existing representation migration is not a user edit; only do it
        // after the logical route and selector have been validated.
        if(configured==null)saveContainersLocked(items)
        Unit
    }

    /** Strict, duplicate-aware raw admission only for automatic scheduling.
     * Never normalize/repair or expose raw settings, never alter manual reads. */
    private fun validAutomaticIdentity(value:String):Boolean =
        value.isNotBlank()&&value.none{it.isISOControl()}

    private fun readAutomaticString(reader:JsonReader):String {
        require(reader.peek()==JsonToken.STRING){"自动备份账户标识无效"}
        return reader.nextString().also{
            require(validAutomaticIdentity(it)){"自动备份账户标识无效"}
        }
    }

    private fun readUniqueAutomaticName(reader:JsonReader,seen:MutableSet<String>):String =
        reader.nextName().also{require(seen.add(it)){"自动备份设置存在重复字段"}}

    // JsonReader.skipValue would silently skip duplicate nested object fields.
    // Consume unknown model members strictly and bound recursion.
    private fun skipAutomaticValue(reader:JsonReader,depth:Int=0) {
        require(depth<=64){"自动备份设置结构无效"}
        when(reader.peek()){
            JsonToken.BEGIN_OBJECT->{
                reader.beginObject()
                val seen=hashSetOf<String>()
                while(reader.hasNext()){
                    readUniqueAutomaticName(reader,seen)
                    skipAutomaticValue(reader,depth+1)
                }
                reader.endObject()
            }
            JsonToken.BEGIN_ARRAY->{
                reader.beginArray()
                while(reader.hasNext())skipAutomaticValue(reader,depth+1)
                reader.endArray()
            }
            JsonToken.STRING,JsonToken.NUMBER->reader.nextString()
            JsonToken.BOOLEAN->reader.nextBoolean()
            JsonToken.NULL->reader.nextNull()
            else->error("自动备份设置结构无效")
        }
    }

    private fun readAutomaticCatalogIdentities(raw:String):List<Pair<String,Boolean>> =
        JsonReader(StringReader(raw)).use{reader->
            reader.strictness=Strictness.STRICT
            reader.beginArray()
            val identities=mutableListOf<Pair<String,Boolean>>()
            val ids=hashSetOf<String>()
            while(reader.hasNext()){
                reader.beginObject()
                val seen=hashSetOf<String>()
                var id:String?=null
                var enabled:Boolean?=null
                while(reader.hasNext()){
                    when(readUniqueAutomaticName(reader,seen)){
                        "id"->id=readAutomaticString(reader)
                        "enabled"->{
                            require(reader.peek()==JsonToken.BOOLEAN){"自动备份账户启用状态无效"}
                            enabled=reader.nextBoolean()
                        }
                        else->skipAutomaticValue(reader)
                    }
                }
                reader.endObject()
                val exactId=requireNotNull(id){"自动备份账户标识无效"}
                val exactEnabled=requireNotNull(enabled){"自动备份账户启用状态无效"}
                require(ids.add(exactId)){"自动备份账户标识重复"}
                identities+=exactId to exactEnabled
            }
            reader.endArray()
            require(identities.isNotEmpty()&&reader.peek()==JsonToken.END_DOCUMENT){
                "自动备份账户列表无效"
            }
            identities
        }

    private fun readAutomaticSelectors(raw:String):Map<String,String> =
        JsonReader(StringReader(raw)).use{reader->
            reader.strictness=Strictness.STRICT
            reader.beginObject()
            val choices=linkedMapOf<String,String>()
            val seen=hashSetOf<String>()
            while(reader.hasNext()){
                val scope=readUniqueAutomaticName(reader,seen)
                require(validAutomaticIdentity(scope)){"自动备份账户选择无效"}
                choices[scope]=readAutomaticString(reader)
            }
            reader.endObject()
            require(reader.peek()==JsonToken.END_DOCUMENT){"自动备份账户选择无效"}
            choices
        }

    fun enabledContainers(): List<S3Container> = containers().filter { it.enabled }

    fun saveContainers(containers: List<S3Container>) = synchronized(lock) {
        BackupConfigurationOwner.invalidate()
        saveContainersLocked(containers.map { it.normalized() }.distinctBy { it.id })
    }

    fun upsert(container: S3Container) = synchronized(lock) {
        BackupConfigurationOwner.invalidate()
        val normalized = container.normalized().let {
            if (it.id.isBlank()) it.copy(id = S3Container.newId()) else it
        }
        val items = containers().toMutableList()
        val index = items.indexOfFirst { it.id == normalized.id }
        if (index >= 0) items[index] = normalized else items += normalized
        saveContainersLocked(items)
        normalized
    }

    fun delete(id: String) = synchronized(lock) {
        BackupConfigurationOwner.invalidate()
        val items = containers().filterNot { it.id == id }
        saveContainersLocked(items)
        val selections = selections().filterValues { it != id }.toMutableMap()
        saveSelectionsLocked(selections)
    }

    fun get(id: String?): S3Container? {
        if (id.isNullOrBlank()) return null
        return containers().firstOrNull { it.id == id }
    }

    fun selected(scope: String = SCOPE_DEFAULT): S3Container? {
        val items = enabledContainers()
        if (items.isEmpty()) return null
        val selectedId = selections()[scope] ?: selections()[SCOPE_DEFAULT]
        return items.firstOrNull { it.id == selectedId } ?: items.firstOrNull { !it.isFull } ?: items.firstOrNull()
    }

    fun selectedId(scope: String = SCOPE_DEFAULT): String? = selected(scope)?.id

    fun select(scope: String, id: String?) = synchronized(lock) {
        BackupConfigurationOwner.invalidate()
        selectLocked(scope,id)
    }

    private fun selectLocked(scope:String,id:String?) {
        val selections = selections().toMutableMap()
        if (id.isNullOrBlank()) {
            selections.remove(scope)
        } else {
            selections[scope] = id
            if (scope == SCOPE_DEFAULT) selections.putIfAbsent(SCOPE_BACKUP, id)
        }
        saveSelectionsLocked(selections)
    }

    fun updateUsage(id: String, usedBytes: Long, isFull: Boolean? = null): S3Container? = synchronized(lock) {
        val items = containers().toMutableList()
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) return@synchronized null
        val current = items[index]
        val full = isFull ?: current.capacityBytes()?.let { usedBytes >= it } ?: false
        val updated = current.copy(
            usedBytes = usedBytes.coerceAtLeast(0),
            lastRefreshTime = System.currentTimeMillis(),
            isFull = full
        )
        items[index] = updated
        saveContainersLocked(items)
        updated
    }

    fun markFull(id: String): S3Container? = synchronized(lock) {
        val items = containers().toMutableList()
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) return@synchronized null
        val updated = items[index].copy(isFull = true, lastRefreshTime = System.currentTimeMillis())
        items[index] = updated
        saveContainersLocked(items)
        updated
    }

    fun chooseForUpload(scope: String, bytesToAdd: Long): S3Container? {
        val items = enabledContainers()
        if (items.isEmpty()) return null
        val preferred = selected(scope)
        val ordered = buildList {
            preferred?.let { add(it) }
            addAll(items.filterNot { it.id == preferred?.id })
        }
        if (!AppConfig.autoSwitchS3Container) {
            return ordered.firstOrNull()?.takeIf { it.hasCapacityFor(bytesToAdd) }
        }
        return ordered.firstOrNull { it.hasCapacityFor(bytesToAdd) }
    }


    fun listContainers(): List<S3Container> = containers()

    fun addContainer(container: S3Container): S3Container = upsert(container)

    fun updateContainer(container: S3Container) {
        upsert(container)
    }

    fun deleteContainer(id: String) = delete(id)

    /** Explicit operations may read an existing legacy default, but probing an
     * absent ID must never create/migrate a different configuration. */
    internal fun fixedContainerForOperation(id: String): S3Container? = synchronized(lock) {
        if (id.isBlank()) return@synchronized null
        try {
            val prefs = appCtx.defaultSharedPreferences
            val raw = prefs.getString(PreferKey.s3Containers, null)
            val configured = if (raw.isNullOrBlank()) emptyList()
                else GSON.fromJsonObject<List<S3Container>>(raw).getOrThrow()
            if (configured.isNotEmpty()) {
                return@synchronized configured.filter { it.id == id }.singleOrNull()?.normalized()
            }
            if (id != S3Container.LEGACY_DEFAULT_ID) return@synchronized null
            legacyContainer { key, default -> prefs.getString(key, default) }
        } catch (_: Exception) {
            null
        }
    }

    /** Read-only strict DEFAULT catalogue. No legacy migration or malformed
     * selection repair: those representations stay on HOLD until explicitly configured. */
    internal fun captureDefaultProgressContainer(): S3Container? = synchronized(lock) {
        try {
            val prefs = appCtx.defaultSharedPreferences
            val raw = prefs.getString(PreferKey.s3Containers, null) ?: return@synchronized null
            val ids = readAutomaticCatalogIdentities(raw)
            val json = com.google.gson.JsonParser.parseString(raw).asJsonArray
            require(json.size() == ids.size)
            for (element in json) {
                val row = element.asJsonObject
                for (key in listOf("id", "endpoint", "bucket", "prefix", "region", "accessKey", "secretKey"))
                    require(row.get(key)?.let { it.isJsonPrimitive && it.asJsonPrimitive.isString } == true)
                for (key in listOf("enabled", "isFull"))
                    require(row.get(key)?.let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean } == true)
                require(row.get("capacityMb")?.let { it.isJsonPrimitive && it.asJsonPrimitive.isNumber &&
                    it.asString.matches(Regex("0|[1-9][0-9]*")) && it.asString.toLongOrNull() != null } == true)
                require(row.get("pathStyle")?.let { it.isJsonNull || it.isJsonPrimitive && it.asJsonPrimitive.isBoolean } != false)
                require(row.get("sessionToken")?.let { it.isJsonNull || it.isJsonPrimitive && it.asJsonPrimitive.isString } != false)
            }
            val items = GSON.fromJsonObject<List<S3Container>>(raw).getOrThrow()
            require(items.map { it.id to it.enabled } == ids)
            val enabled = items.map { it.normalized() }.filter { it.enabled }
            val selectionRaw = prefs.getString(PreferKey.s3ContainerSelections, null)
            val selections = selectionRaw?.let(::readAutomaticSelectors).orEmpty()
            val selectedId = selections[SCOPE_DEFAULT]
            // An explicit stale/disabled choice must not silently pick another account.
            val selected = if (selectedId != null) enabled.singleOrNull { it.id == selectedId }
                else enabled.firstOrNull { !it.isFull } ?: enabled.firstOrNull()
            selected?.also { it.requireValid(); require(CloudTargetPolicy.target(it.toConfig()) != null) }
        } catch (_: Exception) { null }
    }

    /** Final local accounting and any existing auto-switch choice belong under
     * the same writer lock as explicit account/scope edits. Never hold it while
     * doing HTTP; re-check the caller's actual captured route before writing.
     * The caller passes only containers whose real capacity was insufficient.
     */
    internal fun finishUploadIfCurrent(
        guard: () -> Unit,
        full: List<S3Container>,
        uploaded: S3Container? = null,
        delta: Long = 0L,
        switchedScope: S3ContainerScope? = null,
        absoluteUsage: Long? = null,
        afterAccounting: () -> Unit = {}
    ): Unit = synchronized(lock) {
        guard()
        full.forEach { item ->
            if (CloudTargetPolicy.sameRoute(fixedContainerForOperation(item.id), item)) markFull(item.id, true)
        }
        if (uploaded != null) {
            if (absoluteUsage != null) saveContainerUsage(uploaded.id, absoluteUsage)
            else adjustContainerUsage(uploaded.id, delta)
            // An explicitly fixed upload does not select its container for other tasks.
            if (switchedScope != null) selectLocked(switchedScope.key, uploaded.id)
            afterAccounting()
        }
    }

    fun container(id: String?): S3Container? = get(id)

    fun selectedContainer(scope: S3ContainerScope = S3ContainerScope.DEFAULT): S3Container? = selected(scope.key)

    fun selectedContainerId(scope: S3ContainerScope = S3ContainerScope.DEFAULT): String? = selectedId(scope.key)

    fun selectContainer(scope: S3ContainerScope, id: String?) = select(scope.key, id)

    fun saveContainerUsage(containerId: String, usedBytes: Long, lastRefreshTime: Long = System.currentTimeMillis()) {
        updateUsage(containerId, usedBytes)
    }

    fun adjustContainerUsage(containerId: String, deltaBytes: Long) {
        val current = get(containerId) ?: return
        updateUsage(containerId, (current.usedBytes + deltaBytes).coerceAtLeast(0L))
    }

    fun markFull(containerId: String, full: Boolean = true) {
        val current = get(containerId) ?: return
        updateUsage(containerId, current.usedBytes, full)
    }

    fun displayLabel(container: S3Container?): String = label(container)

    fun toEncryptedBackupJson(aes: AES): String? {
        val items = containers()
        if (items.isEmpty()) return null
        return GSON.toJson(items.map { item ->
            item.copy(
                secretKey = encryptForBackup(aes, item.secretKey),
                sessionToken = item.sessionToken?.let { encryptForBackup(aes, it) }
            )
        })
    }

    fun restoreEncryptedBackupJson(raw: String, aes: AES): String {
        val items = GSON.fromJsonObject<List<S3Container>>(raw).getOrNull() ?: return raw
        return GSON.toJson(items.map { item ->
            item.copy(
                secretKey = decryptFromBackup(aes, item.secretKey),
                sessionToken = item.sessionToken?.let { decryptFromBackup(aes, it) }
            )
        })
    }

    private fun encryptForBackup(aes: AES, value: String): String {
        if (value.isBlank()) return value
        return aes.runCatching { encryptBase64(value) }.getOrDefault(value)
    }

    private fun decryptFromBackup(aes: AES, value: String): String {
        if (value.isBlank()) return value
        return aes.runCatching { decryptStr(value) }.getOrDefault(value)
    }

    fun label(container: S3Container?): String {
        return container?.name?.takeIf { it.isNotBlank() }
            ?: container?.bucket?.takeIf { it.isNotBlank() }
            ?: container?.id.orEmpty()
    }

    private fun saveContainersLocked(containers: List<S3Container>) {
        // Even usage/full-state changes can move the implicit DEFAULT selection.
        // Do not invalidate scheduled backup tickets for their own accounting.
        BackupConfigurationOwner.invalidateProgress()
        appCtx.putPrefString(PreferKey.s3Containers, GSON.toJson(containers))
    }

    private fun selections(): Map<String, String> {
        return GSON.fromJsonObject<Map<String, String>>(appCtx.getPrefString(PreferKey.s3ContainerSelections))
            .getOrDefault(emptyMap())
    }

    private fun saveSelectionsLocked(selections: Map<String, String>) {
        // Includes the private automatic upload switch, not only explicit edits.
        BackupConfigurationOwner.invalidateProgress()
        appCtx.putPrefString(PreferKey.s3ContainerSelections, GSON.toJson(selections))
    }

    private fun legacyContainer(
        read: (String, String?) -> String? = { key, default -> appCtx.getPrefString(key, default) }
    ): S3Container? {
        val endpoint = read(PreferKey.s3Endpoint, null).orEmpty()
        val accessKey = read(PreferKey.s3AccessKey, null).orEmpty()
        val secretKey = read(PreferKey.s3SecretKey, null).orEmpty()
        if (endpoint.isBlank() || accessKey.isBlank() || secretKey.isBlank()) return null
        val prefs = appCtx.defaultSharedPreferences
        val pathStyle = if (prefs.contains(PreferKey.s3PathStyle))
            runCatching { prefs.getBoolean(PreferKey.s3PathStyle, false) }.getOrNull() else null
        val parsed = S3Config.parseAddress(
            endpoint,
            read(PreferKey.s3Bucket, null).orEmpty(),
            read(PreferKey.s3Region, null).orEmpty(),
            pathStyle
        )
        return S3Container(
            id = S3Container.LEGACY_DEFAULT_ID,
            name = parsed.bucket.ifBlank { "Default" },
            endpoint = parsed.endpoint,
            region = parsed.region,
            bucket = parsed.bucket,
            prefix = read(PreferKey.s3Prefix, "legado").orEmpty(),
            accessKey = accessKey,
            secretKey = secretKey,
            sessionToken = read(PreferKey.s3SessionToken, null),
            pathStyle = parsed.pathStyle,
            enabled = true
        ).normalized()
    }

}
