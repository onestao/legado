package io.legado.app.help.readaloud.plugin.file

import java.io.File

/**
 * In-process registry and atomic reload coordinator for declarative file TTS plugins.
 *
 * Guarantees:
 * - Rejects duplicate `pluginId` or `engineCode` registrations.
 * - Reload validates the new package completely BEFORE swapping the immutable snapshot.
 * - A broken reload preserves the previous active snapshot, speakers, and saved user config.
 * - Content digest (`contentSha256`) updates even when `version` stays identical.
 */
class FileTtsPluginRuntime @JvmOverloads constructor(
    private val transport: FilePluginHttpTransport,
    private val loader: FileTtsPackageLoader = FileTtsPackageLoader(),
    private val renderLimits: FileTtsRenderLimits = FileTtsRenderLimits()
) {
    private val lock = Any()
    private val providersByPluginId = LinkedHashMap<FilePluginId, FileTtsEngineProvider>()
    private val pluginIdByEngineCode = LinkedHashMap<String, FilePluginId>()

    fun registerFromFile(source: FilePluginSource, file: File): FileTtsEngineProvider {
        val loaded = loader.loadFromFile(source, file)
        return registerLoaded(loaded)
    }

    fun registerFromBytes(
        source: FilePluginSource,
        fileName: String,
        bytes: ByteArray
    ): FileTtsEngineProvider {
        val loaded = loader.loadFromBytes(source, fileName, bytes)
        return registerLoaded(loaded)
    }

    fun reloadFromFile(pluginId: FilePluginId, file: File): FileTtsPluginSnapshot {
        val loaded = loader.loadFromFile(pluginId.source, file)
        return applyReload(pluginId, loaded)
    }

    fun reloadFromBytes(
        pluginId: FilePluginId,
        fileName: String,
        bytes: ByteArray
    ): FileTtsPluginSnapshot {
        val loaded = loader.loadFromBytes(pluginId.source, fileName, bytes)
        return applyReload(pluginId, loaded)
    }

    fun getProvider(pluginId: FilePluginId): FileTtsEngineProvider? =
        synchronized(lock) { providersByPluginId[pluginId] }

    fun getProviderByEngineCode(engineCode: String): FileTtsEngineProvider? = synchronized(lock) {
        val id = pluginIdByEngineCode[engineCode.trim()] ?: return null
        providersByPluginId[id]
    }

    fun listSnapshots(): List<FileTtsPluginSnapshot> = synchronized(lock) {
        freezeList(providersByPluginId.values.map { it.currentSnapshot() })
    }

    fun unload(pluginId: FilePluginId): Boolean {
        val removed = synchronized(lock) {
            val provider = providersByPluginId.remove(pluginId) ?: return false
            pluginIdByEngineCode.remove(provider.currentSnapshot().engineId.canonicalEngineCode)
            provider
        }
        removed.release()
        return true
    }

    private fun registerLoaded(loaded: LoadedManifestPackage): FileTtsEngineProvider {
        val snapshot = FileTtsPluginSnapshot.fromPackage(loaded, revision = 1L)
        val provider = FileTtsEngineProvider(snapshot, transport, renderLimits)
        synchronized(lock) {
            if (providersByPluginId.containsKey(loaded.pluginId)) {
                throw FileTtsPluginException("文件插件 '${loaded.pluginId}' 已注册，请使用重载入口")
            }
            val code = loaded.engineId.canonicalEngineCode
            if (pluginIdByEngineCode.containsKey(code)) {
                throw FileTtsPluginException("引擎身份 '$code' 冲突，已拒绝注册")
            }
            providersByPluginId[loaded.pluginId] = provider
            pluginIdByEngineCode[code] = loaded.pluginId
        }
        return provider
    }

    private fun applyReload(
        expectedPluginId: FilePluginId,
        loaded: LoadedManifestPackage
    ): FileTtsPluginSnapshot {
        if (loaded.pluginId != expectedPluginId) {
            throw FileTtsPluginException(
                "重载包插件 ID '${loaded.pluginId}' 与目标 '$expectedPluginId' 不一致，已保留旧版本"
            )
        }
        synchronized(lock) {
            val provider = providersByPluginId[expectedPluginId]
                ?: throw FileTtsPluginException("未找到已注册的文件插件 '$expectedPluginId'")
            val prev = provider.currentSnapshot()
            if (loaded.engineId != prev.engineId) {
                throw FileTtsPluginException(
                    "重载包引擎 ID '${loaded.engineId}' 与现有 '${prev.engineId}' 不一致，已保留旧版本"
                )
            }
            val next = FileTtsPluginSnapshot.fromPackage(loaded, revision = prev.revision + 1L)
            provider.replaceSnapshot(next)
            return next
        }
    }
}
