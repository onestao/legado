package io.legado.app.lib.cloud

import cn.hutool.crypto.symmetric.AES
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.utils.GSON
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.getPrefString
import io.legado.app.utils.putPrefString
import splitties.init.appCtx

object S3ContainerManager {

    const val SCOPE_DEFAULT = "default"
    const val SCOPE_BACKUP = "backup"
    const val SCOPE_THEME = "theme"
    const val SCOPE_TOP_BAR = "topBar"
    const val SCOPE_NAVIGATION_BAR = "navigationBar"
    const val SCOPE_COVER_COLLECTION = "coverCollection"
    const val SCOPE_BUBBLE = "bubble"
    const val SCOPE_CACHE = "cache"

    private val lock = Any()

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

    fun enabledContainers(): List<S3Container> = containers().filter { it.enabled }

    fun saveContainers(containers: List<S3Container>) = synchronized(lock) {
        saveContainersLocked(containers.map { it.normalized() }.distinctBy { it.id })
    }

    fun upsert(container: S3Container) = synchronized(lock) {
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
        absoluteUsage: Long? = null
    ): Unit = synchronized(lock) {
        guard()
        full.forEach { item ->
            if (CloudTargetPolicy.sameRoute(fixedContainerForOperation(item.id), item)) markFull(item.id, true)
        }
        if (uploaded != null) {
            if (absoluteUsage != null) saveContainerUsage(uploaded.id, absoluteUsage)
            else adjustContainerUsage(uploaded.id, delta)
            // An explicitly fixed upload does not select its container for other tasks.
            if (switchedScope != null) selectContainer(switchedScope, uploaded.id)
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
        appCtx.putPrefString(PreferKey.s3Containers, GSON.toJson(containers))
    }

    private fun selections(): Map<String, String> {
        return GSON.fromJsonObject<Map<String, String>>(appCtx.getPrefString(PreferKey.s3ContainerSelections))
            .getOrDefault(emptyMap())
    }

    private fun saveSelectionsLocked(selections: Map<String, String>) {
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
