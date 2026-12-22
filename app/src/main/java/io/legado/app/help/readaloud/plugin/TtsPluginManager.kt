package io.legado.app.help.readaloud.plugin

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import dalvik.system.PathClassLoader
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.TtsPluginTrust
import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.tts.plugin.api.TtsAudioData
import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsEngineProvider
import io.legado.tts.plugin.api.TtsHttpBridge
import io.legado.tts.plugin.api.TtsPluginCancelledException
import io.legado.tts.plugin.api.TtsPluginContract
import io.legado.tts.plugin.api.TtsPluginFactory
import io.legado.tts.plugin.api.TtsPluginHost
import io.legado.tts.plugin.api.TtsSynthesisRequest
import io.legado.tts.plugin.api.TtsVoicePackImporter
import io.legado.tts.plugin.api.TtsVoiceStyle
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import splitties.init.appCtx
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Discovers, verifies, loads (in-process via PathClassLoader), and invokes companion TTS plugin APKs.
 */
object TtsPluginManager {

    private val lock = Any()
    private val builtInImporters: List<TtsVoicePackImporter> = listOf(MultiTtsPackImporter())
    private val loadedPlugins = LinkedHashMap<String, LoadedPlugin>()
    private val providerMap = LinkedHashMap<String, TtsEngineProvider>()
    private val providerOwnerMap = LinkedHashMap<String, String>()
    private val activeSyntheses = ConcurrentHashMap<String, Pair<TtsEngineProvider, TtsCancellationSignal>>()

    private val _pluginsFlow = MutableStateFlow<List<InstalledTtsPluginInfo>>(emptyList())
    val pluginsFlow: StateFlow<List<InstalledTtsPluginInfo>> = _pluginsFlow.asStateFlow()

    private val _catalogVersion = MutableStateFlow(0L)
    val catalogVersion: StateFlow<Long> = _catalogVersion.asStateFlow()

    @Volatile
    private var initialized = false

    fun initialize() {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            initialized = true
        }
        runCatching { refreshPlugins() }
            .onFailure { AppLog.put("TTS 插件初始化失败: ${it.localizedMessage}", it) }
    }

    fun bumpCatalogVersion() {
        _catalogVersion.value = _catalogVersion.value + 1L
    }

    fun refreshPlugins(): List<InstalledTtsPluginInfo> {
        val context = runCatching { appCtx }.getOrNull() ?: return emptyList()
        val discovered = discoverInstalledPlugins(context)
        val trustByPkg = runCatching { appDb.ttsPluginDao.allTrust() }
            .getOrDefault(emptyList())
            .associateBy { it.packageName }

        val updatedInfos = ArrayList<InstalledTtsPluginInfo>(discovered.size)
        synchronized(lock) {
            // Unload plugins that were uninstalled or disabled
            val discoveredPkgs = discovered.map { it.packageName }.toSet()
            val toUnload = loadedPlugins.keys.filter { pkg ->
                pkg !in discoveredPkgs || trustByPkg[pkg]?.enabled != true
            }
            toUnload.forEach(::unloadPluginLocked)

            for (raw in discovered) {
                val trust = trustByPkg[raw.packageName]
                val enabled = trust?.enabled == true
                val pinnedCert = trust?.pinnedCertSha256.orEmpty()

                val info = when {
                    raw.apiVersion != TtsPluginContract.API_VERSION -> {
                        unloadPluginLocked(raw.packageName)
                        raw.copy(
                            enabled = enabled,
                            pinnedCertSha256 = pinnedCert,
                            status = TtsPluginStatus.API_INCOMPATIBLE,
                            errorMessage = "插件 API v${raw.apiVersion} 与宿主 API v${TtsPluginContract.API_VERSION} 不兼容"
                        )
                    }
                    !enabled -> {
                        unloadPluginLocked(raw.packageName)
                        raw.copy(
                            enabled = false,
                            pinnedCertSha256 = pinnedCert,
                            status = TtsPluginStatus.DISABLED
                        )
                    }
                    pinnedCert.isBlank() || !pinnedCert.equals(raw.certSha256, ignoreCase = true) -> {
                        unloadPluginLocked(raw.packageName)
                        raw.copy(
                            enabled = true,
                            pinnedCertSha256 = pinnedCert,
                            status = TtsPluginStatus.CERT_MISMATCH,
                            errorMessage = "插件签名证书已变化，请重新确认信任"
                        )
                    }
                    else -> {
                        val existing = loadedPlugins[raw.packageName]
                        if (existing != null &&
                            existing.versionCode == raw.versionCode &&
                            existing.certSha256.equals(raw.certSha256, ignoreCase = true)
                        ) {
                            raw.copy(
                                enabled = true,
                                pinnedCertSha256 = pinnedCert,
                                status = TtsPluginStatus.LOADED,
                                loadedEngineCodes = existing.engineCodes
                            )
                        } else {
                            unloadPluginLocked(raw.packageName)
                            loadPluginLocked(context, raw, pinnedCert)
                        }
                    }
                }
                updatedInfos.add(info)
            }
        }
        _pluginsFlow.value = updatedInfos
        bumpCatalogVersion()
        return updatedInfos
    }

    fun setPluginEnabled(packageName: String, enabled: Boolean): InstalledTtsPluginInfo? {
        val context = runCatching { appCtx }.getOrNull() ?: return null
        val discovered = discoverInstalledPlugins(context).firstOrNull { it.packageName == packageName }
            ?: return null
        val trust = TtsPluginTrust(
            packageName = packageName,
            enabled = enabled,
            pinnedCertSha256 = if (enabled) discovered.certSha256 else "",
            displayName = discovered.displayName,
            versionCode = discovered.versionCode,
            updatedAt = System.currentTimeMillis()
        )
        appDb.ttsPluginDao.upsertTrust(trust)
        return refreshPlugins().firstOrNull { it.packageName == packageName }
    }

    fun findProvider(engineCode: String): TtsEngineProvider? {
        if (engineCode.isBlank()) return null
        val key = engineCode.lowercase()
        synchronized(lock) {
            providerMap[key]?.let { return it }
            return providerMap.values.firstOrNull { it.supportsEngine(engineCode) }
        }
    }

    fun allProviders(): List<TtsEngineProvider> {
        synchronized(lock) {
            return providerMap.values.toList()
        }
    }

    fun safeAllProviders(): List<TtsEngineProvider> {
        return runCatching { allProviders() }.getOrDefault(emptyList())
    }

    fun allImporters(): List<TtsVoicePackImporter> {
        synchronized(lock) {
            val pluginImporters = loadedPlugins.values.flatMap { it.importers }
            return pluginImporters + builtInImporters
        }
    }

    fun maxConcurrency(engineCode: String): Int {
        return findProvider(engineCode)?.descriptor?.maxConcurrency?.coerceIn(1, 8) ?: 1
    }

    fun getEngineConfig(engineCode: String): Map<String, String> {
        val engine = runCatching { appDb.ttsPluginDao.getEngine(engineCode) }.getOrNull()
        val stored = parseConfigJson(engine?.configJson)
        val defaults = findProvider(engineCode)?.descriptor?.configFields
            ?.associate { it.key to it.defaultValue }
            .orEmpty()
        return defaults + stored
    }

    fun saveEngineConfig(engineCode: String, config: Map<String, String>) {
        val json = JsonObject().apply {
            config.forEach { (k, v) -> addProperty(k, v) }
        }.toString()
        val existing = appDb.ttsPluginDao.getEngine(engineCode)
        if (existing != null) {
            appDb.ttsPluginDao.updateEngineConfig(engineCode, json, System.currentTimeMillis())
        } else {
            val provider = findProvider(engineCode)
            appDb.ttsPluginDao.upsertEngine(
                io.legado.app.data.entities.TtsVoicePackEngine(
                    engineCode = engineCode,
                    name = provider?.descriptor?.displayName.orEmpty().ifBlank { engineCode },
                    engineType = "plugin",
                    packPath = TtsVoicePackRepository.enginePackDir(engineCode).absolutePath,
                    isOffline = provider?.descriptor?.mode == io.legado.tts.plugin.api.TtsEngineMode.OFFLINE,
                    configJson = json,
                    sourcePluginId = providerOwnerId(engineCode),
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
        bumpCatalogVersion()
    }

    fun synthesizeToBytes(
        route: SpeechRoute,
        text: String,
        speechRate: Int,
        externalCancellation: TtsCancellationSignal? = null
    ): ByteArray {
        val engineCode = route.engineValue
        val provider = findProvider(engineCode)
            ?: throw NoStackTraceException("未找到可用的 TTS 插件引擎：$engineCode（请检查插件是否已安装并启用）")
        val engineEntity = runCatching { appDb.ttsPluginDao.getEngine(engineCode) }.getOrNull()
        val speakerEntity = runCatching {
            if (route.toneID.isNotBlank()) appDb.ttsPluginDao.getSpeaker(engineCode, route.toneID) else null
        }.getOrNull()
        val builtInSpeaker = if (speakerEntity == null && route.toneID.isNotBlank()) {
            provider.builtInSpeakers().firstOrNull { it.code == route.toneID }
        } else {
            null
        }

        val packDir = engineEntity?.packPath
            ?.takeIf { it.isNotBlank() }
            ?.let(::File)
            ?.takeIf { it.exists() }
        val speakerSpeed = speakerEntity?.speed ?: builtInSpeaker?.defaultSpeed ?: 1.0f
        val rateFactor = (speechRate / 10f).coerceIn(0.25f, 3.0f)
        val extendParams = buildExtendParams(speakerEntity, builtInSpeaker, route)

        val requestId = UUID.randomUUID().toString()
        val signal = externalCancellation ?: TtsCancellationSignal()
        val request = TtsSynthesisRequest(
            requestId = requestId,
            engineCode = engineCode,
            speakerCode = route.toneID.ifBlank { speakerEntity?.code.orEmpty() },
            speakerName = route.speakerName.ifBlank { speakerEntity?.name.orEmpty() },
            speakerParam = speakerEntity?.param ?: builtInSpeaker?.param.orEmpty(),
            emotionTag = route.emotionTag,
            emotionName = route.emotionName,
            extendParams = extendParams,
            text = text,
            speed = (rateFactor * speakerSpeed).coerceIn(0.25f, 3.0f),
            pitch = speakerEntity?.pitch ?: builtInSpeaker?.defaultPitch ?: 1.0f,
            volume = speakerEntity?.volume ?: builtInSpeaker?.defaultVolume ?: 1.0f,
            sampleRate = speakerEntity?.sampleRate ?: builtInSpeaker?.sampleRate ?: 24000,
            locale = speakerEntity?.locale ?: builtInSpeaker?.locale ?: "zh-CN",
            packDir = packDir,
            engineConfig = getEngineConfig(engineCode)
        )

        activeSyntheses[requestId] = provider to signal
        return try {
            val audio = provider.synthesize(request, signal)
            when (audio) {
                is TtsAudioData.Encoded -> audio.bytes
                is TtsAudioData.Pcm16Mono -> WavHeaderWriter.wrapPcm16MonoAsWav(audio.bytes, audio.sampleRate)
            }
        } catch (e: TtsPluginCancelledException) {
            throw CancellationException(e.message ?: "TTS plugin synthesis cancelled", e)
        } finally {
            activeSyntheses.remove(requestId)
        }
    }

    fun synthesizeToFile(
        targetFile: File,
        route: SpeechRoute,
        text: String,
        speechRate: Int,
        externalCancellation: TtsCancellationSignal? = null
    ): Boolean {
        val bytes = synthesizeToBytes(route, text, speechRate, externalCancellation)
        if (bytes.isEmpty()) return false
        targetFile.parentFile?.mkdirs()
        targetFile.writeBytes(bytes)
        return targetFile.exists() && targetFile.length() > 0L
    }

    fun synthesizeToStream(
        route: SpeechRoute,
        text: String,
        speechRate: Int,
        externalCancellation: TtsCancellationSignal? = null
    ): InputStream {
        val bytes = synthesizeToBytes(route, text, speechRate, externalCancellation)
        return ByteArrayInputStream(bytes)
    }

    suspend fun synthesizeToFileSuspend(
        targetFile: File,
        route: SpeechRoute,
        text: String,
        speechRate: Int
    ): Boolean {
        val signal = TtsCancellationSignal()
        val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) signal.cancel()
        }
        return try {
            withContext(Dispatchers.IO) {
                synthesizeToFile(targetFile, route, text, speechRate, signal)
            }
        } finally {
            handle?.dispose()
        }
    }

    suspend fun synthesizeToStreamSuspend(
        route: SpeechRoute,
        text: String,
        speechRate: Int
    ): InputStream {
        val signal = TtsCancellationSignal()
        val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) signal.cancel()
        }
        return try {
            withContext(Dispatchers.IO) {
                synthesizeToStream(route, text, speechRate, signal)
            }
        } finally {
            handle?.dispose()
        }
    }

    fun cancelAll() {
        val entries = activeSyntheses.entries.toList()
        entries.forEach { (requestId, pair) ->
            pair.second.cancel()
            runCatching { pair.first.cancel(requestId) }
        }
    }

    private fun providerOwnerId(engineCode: String): String {
        synchronized(lock) {
            return providerOwnerMap[engineCode.lowercase()].orEmpty()
        }
    }

    private fun loadPluginLocked(
        hostContext: Context,
        raw: InstalledTtsPluginInfo,
        pinnedCert: String
    ): InstalledTtsPluginInfo {
        return try {
            val pm = hostContext.packageManager
            val appInfo = pm.getApplicationInfo(raw.packageName, 0)
            val pluginContext = hostContext.createPackageContext(
                raw.packageName,
                Context.CONTEXT_IGNORE_SECURITY
            )
            // Parent MUST be TtsPluginFactory's ClassLoader so API classes are identical across boundary.
            val classLoader = PathClassLoader(
                appInfo.sourceDir,
                appInfo.nativeLibraryDir,
                TtsPluginFactory::class.java.classLoader
            )
            val clazz = classLoader.loadClass(raw.factoryClass)
            val instance = clazz.getDeclaredConstructor().newInstance()
            val factory = instance as? TtsPluginFactory
                ?: throw IllegalStateException("入口类未实现 TtsPluginFactory: ${raw.factoryClass}")
            if (factory.apiVersion != TtsPluginContract.API_VERSION) {
                return raw.copy(
                    enabled = true,
                    pinnedCertSha256 = pinnedCert,
                    status = TtsPluginStatus.API_INCOMPATIBLE,
                    errorMessage = "入口类 API v${factory.apiVersion} 与宿主 API v${TtsPluginContract.API_VERSION} 不兼容"
                )
            }

            val hostBridge = TtsPluginHostImpl(hostContext, pluginContext)
            val providers = factory.createProviders(hostBridge)
            val importers = factory.createPackImporters(hostBridge)
            val loadedCodes = ArrayList<String>(providers.size)
            providers.forEach { provider ->
                val code = provider.descriptor.engineCode.trim()
                if (code.isNotEmpty()) {
                    val key = code.lowercase()
                    providerMap[key] = provider
                    providerOwnerMap[key] = factory.pluginId
                    loadedCodes.add(code)
                }
            }
            loadedPlugins[raw.packageName] = LoadedPlugin(
                packageName = raw.packageName,
                pluginId = factory.pluginId,
                versionCode = raw.versionCode,
                certSha256 = raw.certSha256,
                providers = providers,
                importers = importers,
                engineCodes = loadedCodes
            )
            raw.copy(
                enabled = true,
                pinnedCertSha256 = pinnedCert,
                status = TtsPluginStatus.LOADED,
                loadedEngineCodes = loadedCodes
            )
        } catch (t: Throwable) {
            AppLog.put("加载 TTS 插件失败 (${raw.packageName}): ${t.localizedMessage}", t)
            raw.copy(
                enabled = true,
                pinnedCertSha256 = pinnedCert,
                status = TtsPluginStatus.LOAD_ERROR,
                errorMessage = t.message ?: t.javaClass.simpleName
            )
        }
    }

    private fun unloadPluginLocked(packageName: String) {
        val loaded = loadedPlugins.remove(packageName) ?: return
        loaded.engineCodes.forEach { code ->
            val key = code.lowercase()
            providerMap.remove(key)
            providerOwnerMap.remove(key)
        }
        loaded.providers.forEach { provider ->
            runCatching { provider.release() }
        }
    }

    private fun discoverInstalledPlugins(context: Context): List<InstalledTtsPluginInfo> {
        val pm = context.packageManager
        val intent = Intent(TtsPluginContract.ACTION_TTS_PLUGIN)
        val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(PackageManager.GET_META_DATA.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentServices(intent, PackageManager.GET_META_DATA)
        }
        val seen = HashSet<String>()
        val results = ArrayList<InstalledTtsPluginInfo>()
        for (ri in resolveInfos) {
            val serviceInfo = ri.serviceInfo ?: continue
            val pkg = serviceInfo.packageName ?: continue
            if (!seen.add(pkg)) continue
            val pkgInfo = runCatching {
                getPackageInfoWithSignatures(pm, pkg)
            }.getOrNull() ?: continue
            val appMeta = pkgInfo.applicationInfo?.metaData
            val svcMeta = serviceInfo.metaData
            val rawFactoryClass = svcMeta?.getString(TtsPluginContract.META_FACTORY_CLASS)
                ?: appMeta?.getString(TtsPluginContract.META_FACTORY_CLASS)
                ?: continue
            val factoryClass = if (rawFactoryClass.startsWith(".")) "$pkg$rawFactoryClass" else rawFactoryClass
            val apiVersion = svcMeta?.getInt(TtsPluginContract.META_API_VERSION, -1)
                ?.takeIf { it > 0 }
                ?: appMeta?.getInt(TtsPluginContract.META_API_VERSION, -1)
                ?: -1
            val displayName = svcMeta?.getString(TtsPluginContract.META_DISPLAY_NAME)
                ?: appMeta?.getString(TtsPluginContract.META_DISPLAY_NAME)
                ?: pkgInfo.applicationInfo?.loadLabel(pm)?.toString()
                ?: pkg
            val description = svcMeta?.getString(TtsPluginContract.META_DESCRIPTION)
                ?: appMeta?.getString(TtsPluginContract.META_DESCRIPTION)
                ?: ""
            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pkgInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                pkgInfo.versionCode.toLong()
            }
            val certSha256 = computeCertSha256(pkgInfo)
            results.add(
                InstalledTtsPluginInfo(
                    packageName = pkg,
                    displayName = displayName,
                    description = description,
                    versionName = pkgInfo.versionName.orEmpty(),
                    versionCode = versionCode,
                    apiVersion = apiVersion,
                    factoryClass = factoryClass,
                    certSha256 = certSha256,
                    enabled = false,
                    pinnedCertSha256 = "",
                    status = TtsPluginStatus.DISABLED
                )
            )
        }
        return results
    }

    private fun getPackageInfoWithSignatures(pm: PackageManager, packageName: String): PackageInfo {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(
                packageName,
                PackageManager.PackageInfoFlags.of(
                    (PackageManager.GET_META_DATA or PackageManager.GET_SIGNING_CERTIFICATES).toLong()
                )
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, PackageManager.GET_META_DATA or PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, PackageManager.GET_META_DATA or PackageManager.GET_SIGNATURES)
        }
    }

    private fun computeCertSha256(pkgInfo: PackageInfo): String {
        val certBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = pkgInfo.signingInfo ?: return ""
            val signers = if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo.signingCertificateHistory
            }
            signers?.firstOrNull()?.toByteArray() ?: return ""
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.signatures?.firstOrNull()?.toByteArray() ?: return ""
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(certBytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun buildExtendParams(
        speakerEntity: TtsVoicePackSpeaker?,
        builtInSpeaker: io.legado.tts.plugin.api.TtsSpeakerDescriptor?,
        route: SpeechRoute
    ): Map<String, String> {
        if (route.emotionTag.isBlank()) return emptyMap()
        val paramKey = when {
            speakerEntity != null -> parseStylesJson(speakerEntity.stylesJson)
                .firstOrNull { it.code == route.emotionTag }?.paramKey
            builtInSpeaker != null -> builtInSpeaker.styles
                .firstOrNull { it.code == route.emotionTag }?.paramKey
            else -> null
        } ?: "style"
        return mapOf(paramKey to route.emotionTag)
    }

    internal fun parseStylesJson(stylesJson: String?): List<TtsVoiceStyle> {
        val raw = stylesJson?.trim().orEmpty()
        if (raw.isEmpty() || raw == "[]") return emptyList()
        return runCatching {
            val root = JsonParser.parseString(raw)
            if (!root.isJsonArray) return emptyList()
            buildList {
                for (elem in root.asJsonArray) {
                    if (!elem.isJsonObject) continue
                    val obj = elem.asJsonObject
                    val code = obj.get("code")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
                    val name = obj.get("name")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
                    val paramKey = obj.get("paramKey")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
                        .ifBlank { "style" }
                    if (code.isNotEmpty() && name.isNotEmpty()) {
                        add(TtsVoiceStyle(code = code, name = name, paramKey = paramKey))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun parseConfigJson(json: String?): Map<String, String> {
        val raw = json?.trim().orEmpty()
        if (raw.isEmpty() || raw == "{}") return emptyMap()
        return runCatching {
            val root = JsonParser.parseString(raw)
            if (!root.isJsonObject) return emptyMap()
            val map = LinkedHashMap<String, String>()
            for ((k, v) in root.asJsonObject.entrySet()) {
                if (v != null && v.isJsonPrimitive) {
                    map[k] = v.asString
                }
            }
            map
        }.getOrDefault(emptyMap())
    }

    private class TtsPluginHostImpl(
        override val hostContext: Context,
        override val pluginContext: Context
    ) : TtsPluginHost {
        override val apiVersion: Int = TtsPluginContract.API_VERSION
        override val httpBridge: TtsHttpBridge = OkHttpTtsHttpBridge()

        override fun getEngineDataDir(engineCode: String): File {
            val safe = MultiTtsPackImporter.sanitizeEngineCode(engineCode)
            return File(hostContext.filesDir, "tts_plugin_data/$safe").apply { mkdirs() }
        }

        override fun getEngineCacheDir(engineCode: String): File {
            val safe = MultiTtsPackImporter.sanitizeEngineCode(engineCode)
            return File(hostContext.cacheDir, "tts_plugin_cache/$safe").apply { mkdirs() }
        }

        override fun getEngineConfig(engineCode: String): Map<String, String> {
            return TtsPluginManager.getEngineConfig(engineCode)
        }

        override fun log(level: Int, tag: String, message: String, throwable: Throwable?) {
            if (level >= Log.ERROR) {
                AppLog.put("[$tag] $message", throwable)
            } else {
                AppLog.putDebug("[$tag] $message", throwable)
            }
        }
    }

    private class LoadedPlugin(
        val packageName: String,
        val pluginId: String,
        val versionCode: Long,
        val certSha256: String,
        val providers: List<TtsEngineProvider>,
        val importers: List<TtsVoicePackImporter>,
        val engineCodes: List<String>
    )
}
