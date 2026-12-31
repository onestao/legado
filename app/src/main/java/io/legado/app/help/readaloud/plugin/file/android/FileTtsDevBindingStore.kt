package io.legado.app.help.readaloud.plugin.file.android

import com.google.gson.stream.JsonWriter
import io.legado.app.help.readaloud.plugin.file.BlobMissingException
import io.legado.app.help.readaloud.plugin.file.DefaultFileTtsStoragePort
import io.legado.app.help.readaloud.plugin.file.FileEngineId
import io.legado.app.help.readaloud.plugin.file.FilePluginId
import io.legado.app.help.readaloud.plugin.file.FilePluginSource
import io.legado.app.help.readaloud.plugin.file.FileTtsIdentity
import io.legado.app.help.readaloud.plugin.file.FileTtsStoragePort
import io.legado.app.help.readaloud.plugin.file.StrictJsonParser
import io.legado.app.help.readaloud.plugin.file.StrictJsonValue
import io.legado.app.help.readaloud.plugin.file.freezeSet
import java.io.File
import java.io.StringWriter

enum class DevBindingPauseReason {
    PERMISSION_LOST,
    BINDING_PERSISTENCE_FAILED,
    REPO_STATE_MISMATCH,
    ROLLED_BACK_HOLD,
    DOCUMENT_IDENTITY_CHANGED,
    REAUTH_REQUIRED,
    MANUAL_CONFIRMATION_REQUIRED,
    PLUGIN_DISABLED_OR_REMOVED
}

/**
 * Persisted explicit binding between one user-selected SAF document and one managed `DEV` plugin.
 * `toString()` never reveals raw tree URIs.
 */
data class DevPluginBinding(
    val bindingId: String,
    val treeUri: String,
    val documentId: String,
    val displayName: String,
    val pluginId: FilePluginId,
    val engineId: FileEngineId,
    val authInstanceId: String,
    val autoReloadEnabled: Boolean,
    val appliedVersion: String,
    val appliedGeneration: Long,
    val appliedContentSha256: String,
    val appliedPackageSha256: String,
    val permissionMode: DevPermissionMode,
    val ownsPersistableGrant: Boolean,
    val pausedReason: DevBindingPauseReason? = null,
    val rollbackSuppressedPackageSha256: String? = null
) {
    override fun toString(): String =
        "DevPluginBinding(bindingId=$bindingId, treeHash=${FileTtsSanitizer.hashOpaqueRef(treeUri)}, " +
            "docHash=${FileTtsSanitizer.hashOpaqueRef(documentId)}, pluginId=$pluginId, " +
            "version=$appliedVersion, gen=$appliedGeneration, auto=$autoReloadEnabled, " +
            "mode=$permissionMode, owns=$ownsPersistableGrant, paused=$pausedReason)"
}

/**
 * Complete persisted snapshot of dev bindings plus directory-level persistable grant ownership.
 * Ownership is tracked per tree URI so unbinding the original binding never drops ownership while
 * another binding on the same directory still depends on it across restarts.
 */
data class DevBindingsSnapshot(
    val bindings: List<DevPluginBinding>,
    val ownedPersistableTrees: Set<String>
) {
    val frozenOwnedTrees: Set<String> = freezeSet(ownedPersistableTrees)
}

/**
 * Atomic integrity-checked persistence for dev directory bindings in its own isolated directory.
 */
class FileTtsDevBindingStore(
    private val bindingsDir: File,
    private val storage: FileTtsStoragePort = DefaultFileTtsStoragePort()
) {
    private val bindingsFile = File(bindingsDir, BINDINGS_FILE_NAME)

    init {
        storage.ensureDir(bindingsDir)
        cleanupLeftoverTempFiles()
    }

    fun loadBindings(): List<DevPluginBinding> = loadSnapshot().bindings

    fun loadSnapshot(): DevBindingsSnapshot {
        val bytes = try {
            storage.readBytes(bindingsFile, MAX_BINDINGS_BYTES)
        } catch (_: BlobMissingException) {
            return DevBindingsSnapshot(emptyList(), emptySet())
        } catch (_: Throwable) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
                "读取开发绑定配置失败"
            )
        }
        val text = bytes.toString(Charsets.UTF_8)
        val root = try {
            StrictJsonParser.parse(text) as? StrictJsonValue.ObjectValue
        } catch (_: Throwable) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
                "开发绑定配置格式损坏"
            )
        } ?: throw FileTtsAdapterException(
            FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
            "开发绑定配置顶层必须为对象"
        )

        val versionRaw = (root.entries["formatVersion"] as? StrictJsonValue.NumberValue)?.raw
        if (versionRaw != FORMAT_VERSION_V1.toString() && versionRaw != FORMAT_VERSION_V2.toString()) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
                "不支持的开发绑定配置版本"
            )
        }
        val isV2 = versionRaw == FORMAT_VERSION_V2.toString()
        val expectedSha = (root.entries["payloadSha256"] as? StrictJsonValue.StringValue)?.value
            ?: throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
                "开发绑定配置缺少校验摘要"
            )
        val arrayVal = root.entries["bindings"] as? StrictJsonValue.ArrayValue
            ?: throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
                "开发绑定配置缺少 bindings 数组"
            )

        val parsed = ArrayList<DevPluginBinding>(arrayVal.items.size)
        for (item in arrayVal.items) {
            val obj = item as? StrictJsonValue.ObjectValue
                ?: throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
                    "开发绑定条目必须为对象"
                )
            parsed.add(parseBinding(obj))
        }

        val ownedTrees = LinkedHashSet<String>()
        if (isV2) {
            val ownedArr = root.entries["ownedPersistableTrees"] as? StrictJsonValue.ArrayValue
                ?: throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
                    "开发绑定配置缺少 ownedPersistableTrees 数组"
                )
            for (item in ownedArr.items) {
                val uri = (item as? StrictJsonValue.StringValue)?.value
                    ?: throw FileTtsAdapterException(
                        FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
                        "ownedPersistableTrees 条目必须为字符串"
                    )
                if (uri.isNotBlank()) {
                    ownedTrees.add(uri)
                }
            }
            val recomputedSha = FileTtsIdentity.sha256Hex(
                serializePayloadV2(parsed, ownedTrees).toByteArray(Charsets.UTF_8)
            )
            if (recomputedSha != expectedSha) {
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
                    "开发绑定配置校验摘要不匹配"
                )
            }
        } else {
            val recomputedSha = FileTtsIdentity.sha256Hex(
                serializeBindingsPayloadV1(parsed).toByteArray(Charsets.UTF_8)
            )
            if (recomputedSha != expectedSha) {
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
                    "开发绑定配置校验摘要不匹配"
                )
            }
            for (b in parsed) {
                if (b.ownsPersistableGrant && b.permissionMode == DevPermissionMode.PERSISTABLE) {
                    ownedTrees.add(b.treeUri)
                }
            }
        }
        return DevBindingsSnapshot(parsed, freezeSet(ownedTrees))
    }

    fun saveBindings(bindings: List<DevPluginBinding>) {
        val ownedTrees = bindings
            .filter { it.ownsPersistableGrant && it.permissionMode == DevPermissionMode.PERSISTABLE }
            .mapTo(LinkedHashSet()) { it.treeUri }
        saveSnapshot(DevBindingsSnapshot(bindings, ownedTrees))
    }

    fun saveSnapshot(snapshot: DevBindingsSnapshot) {
        val sortedOwned = snapshot.ownedPersistableTrees.filter { it.isNotBlank() }.toSortedSet()
        val payloadJson = serializePayloadV2(snapshot.bindings, sortedOwned)
        val payloadSha = FileTtsIdentity.sha256Hex(payloadJson.toByteArray(Charsets.UTF_8))
        val sw = StringWriter()
        JsonWriter(sw).use { w ->
            w.beginObject()
            w.name("formatVersion").value(FORMAT_VERSION_V2.toLong())
            w.name("payloadSha256").value(payloadSha)
            w.name("bindings").beginArray()
            for (b in snapshot.bindings) {
                writeBinding(w, b)
            }
            w.endArray()
            w.name("ownedPersistableTrees").beginArray()
            for (treeUri in sortedOwned) {
                w.value(treeUri)
            }
            w.endArray()
            w.endObject()
        }
        val bytes = sw.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BINDINGS_BYTES) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
                "开发绑定配置超过大小上限"
            )
        }
        val fileSha = FileTtsIdentity.sha256Hex(bytes)
        try {
            storage.writeAtomic(bindingsFile, bytes, fileSha)
        } catch (_: Throwable) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
                "原子持久化开发绑定配置失败"
            )
        }
    }

    private fun serializeBindingsPayloadV1(bindings: List<DevPluginBinding>): String {
        val sw = StringWriter()
        JsonWriter(sw).use { w ->
            w.beginArray()
            for (b in bindings) {
                writeBinding(w, b)
            }
            w.endArray()
        }
        return sw.toString()
    }

    private fun serializePayloadV2(bindings: List<DevPluginBinding>, ownedTrees: Set<String>): String {
        val sw = StringWriter()
        JsonWriter(sw).use { w ->
            w.beginObject()
            w.name("bindings").beginArray()
            for (b in bindings) {
                writeBinding(w, b)
            }
            w.endArray()
            w.name("ownedPersistableTrees").beginArray()
            for (treeUri in ownedTrees) {
                w.value(treeUri)
            }
            w.endArray()
            w.endObject()
        }
        return sw.toString()
    }

    private fun writeBinding(w: JsonWriter, b: DevPluginBinding) {
        w.beginObject()
        w.name("bindingId").value(b.bindingId)
        w.name("treeUri").value(b.treeUri)
        w.name("documentId").value(b.documentId)
        w.name("displayName").value(b.displayName)
        w.name("pluginSource").value(b.pluginId.source.code)
        w.name("pluginId").value(b.pluginId.pluginId)
        w.name("engineLocalId").value(b.engineId.localId)
        w.name("authInstanceId").value(b.authInstanceId)
        w.name("autoReloadEnabled").value(b.autoReloadEnabled)
        w.name("appliedVersion").value(b.appliedVersion)
        w.name("appliedGeneration").value(b.appliedGeneration)
        w.name("appliedContentSha256").value(b.appliedContentSha256)
        w.name("appliedPackageSha256").value(b.appliedPackageSha256)
        w.name("permissionMode").value(b.permissionMode.name)
        w.name("ownsPersistableGrant").value(b.ownsPersistableGrant)
        if (b.pausedReason != null) {
            w.name("pausedReason").value(b.pausedReason.name)
        }
        if (b.rollbackSuppressedPackageSha256 != null) {
            w.name("rollbackSuppressedPackageSha256").value(b.rollbackSuppressedPackageSha256)
        }
        w.endObject()
    }

    private fun parseBinding(obj: StrictJsonValue.ObjectValue): DevPluginBinding {
        fun reqStr(key: String): String =
            (obj.entries[key] as? StrictJsonValue.StringValue)?.value
                ?: throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
                    "开发绑定条目缺少字符串字段 $key"
                )
        fun optStr(key: String): String? =
            (obj.entries[key] as? StrictJsonValue.StringValue)?.value
        fun reqBool(key: String): Boolean =
            (obj.entries[key] as? StrictJsonValue.BooleanValue)?.value
                ?: throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
                    "开发绑定条目缺少布尔字段 $key"
                )
        fun reqLong(key: String): Long =
            (obj.entries[key] as? StrictJsonValue.NumberValue)?.raw?.toLongOrNull()
                ?: throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
                    "开发绑定条目缺少整数字段 $key"
                )

        val source = FilePluginSource.fromCode(reqStr("pluginSource"))
            ?: throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
                "开发绑定来源非法"
            )
        val pluginId = try {
            FilePluginId(source, reqStr("pluginId"))
        } catch (_: Throwable) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
                "开发绑定 pluginId 非法"
            )
        }
        if (pluginId.source != FilePluginSource.DEV) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
                "开发绑定必须固定为 DEV 来源"
            )
        }
        val engineId = try {
            FileEngineId(pluginId, reqStr("engineLocalId"))
        } catch (_: Throwable) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
                "开发绑定 engineId 非法"
            )
        }
        val permissionMode = try {
            DevPermissionMode.valueOf(reqStr("permissionMode"))
        } catch (_: Throwable) {
            throw FileTtsAdapterException(
                FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
                "开发绑定权限模式非法"
            )
        }
        val pausedReason = optStr("pausedReason")?.let { raw ->
            try {
                DevBindingPauseReason.valueOf(raw)
            } catch (_: Throwable) {
                throw FileTtsAdapterException(
                    FileTtsAdapterErrorCode.BINDING_PERSISTENCE_FAILED,
                    "开发绑定暂停原因非法"
                )
            }
        }
        return DevPluginBinding(
            bindingId = reqStr("bindingId"),
            treeUri = reqStr("treeUri"),
            documentId = reqStr("documentId"),
            displayName = FileTtsSanitizer.sanitizeDisplayNameOrNull(reqStr("displayName")) ?: "plugin.json",
            pluginId = pluginId,
            engineId = engineId,
            authInstanceId = reqStr("authInstanceId"),
            autoReloadEnabled = reqBool("autoReloadEnabled"),
            appliedVersion = reqStr("appliedVersion"),
            appliedGeneration = reqLong("appliedGeneration"),
            appliedContentSha256 = reqStr("appliedContentSha256"),
            appliedPackageSha256 = reqStr("appliedPackageSha256"),
            permissionMode = permissionMode,
            ownsPersistableGrant = reqBool("ownsPersistableGrant"),
            pausedReason = pausedReason,
            rollbackSuppressedPackageSha256 = optStr("rollbackSuppressedPackageSha256")
        )
    }

    private fun cleanupLeftoverTempFiles() {
        val entries = runCatching { storage.listFiles(bindingsDir) }.getOrDefault(emptyList())
        for (file in entries) {
            if (file.isFile && file.name.endsWith(".tmp")) {
                runCatching { storage.deleteIfExists(file) }
            }
        }
    }

    companion object {
        const val BINDINGS_FILE_NAME = "bindings.json"
        private const val FORMAT_VERSION_V1 = 1
        private const val FORMAT_VERSION_V2 = 2
        private const val MAX_BINDINGS_BYTES = 1 * 1024 * 1024
    }
}
