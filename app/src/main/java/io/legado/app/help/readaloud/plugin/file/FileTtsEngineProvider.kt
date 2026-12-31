package io.legado.app.help.readaloud.plugin.file

import io.legado.tts.plugin.api.TtsAudioData
import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsConfigField
import io.legado.tts.plugin.api.TtsConfigInputType
import io.legado.tts.plugin.api.TtsConfigurableProvider
import io.legado.tts.plugin.api.TtsDiagnosticProvider
import io.legado.tts.plugin.api.TtsEngineDescriptor
import io.legado.tts.plugin.api.TtsEngineHealth
import io.legado.tts.plugin.api.TtsEngineProvider
import io.legado.tts.plugin.api.TtsPluginCancelledException
import io.legado.tts.plugin.api.TtsRichConfigField
import io.legado.tts.plugin.api.TtsRichConfigProvider
import io.legado.tts.plugin.api.TtsSpeakerDescriptor
import io.legado.tts.plugin.api.TtsSynthesisRequest
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Deeply frozen immutable snapshot representing one validated revision of a declarative file TTS plugin.
 */
class FileTtsPluginSnapshot(
    val pluginId: FilePluginId,
    val engineId: FileEngineId,
    val containerKind: PackageContainerKind,
    val manifest: FileTtsPluginManifest,
    val contentSha256: String,
    val revision: Long,
    val descriptor: TtsEngineDescriptor,
    richConfigFields: List<TtsRichConfigField>,
    builtInSpeakers: List<TtsSpeakerDescriptor>,
    val generation: Long = revision,
    val configRevision: Long = 0L
) {
    val richConfigFields: List<TtsRichConfigField> = freezeList(richConfigFields.map(::freezeRichField))
    val builtInSpeakers: List<TtsSpeakerDescriptor> = freezeList(builtInSpeakers.map(::freezeSpeaker))
    val cacheIdentity: FileTtsCacheIdentity = FileTtsCacheIdentity(
        pluginId = pluginId,
        engineId = engineId,
        contentSha256 = contentSha256,
        generation = generation,
        configRevision = configRevision
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FileTtsPluginSnapshot) return false
        return pluginId == other.pluginId &&
            engineId == other.engineId &&
            containerKind == other.containerKind &&
            manifest == other.manifest &&
            contentSha256 == other.contentSha256 &&
            revision == other.revision &&
            generation == other.generation &&
            configRevision == other.configRevision &&
            descriptor == other.descriptor &&
            richConfigFields == other.richConfigFields &&
            builtInSpeakers == other.builtInSpeakers
    }

    override fun hashCode(): Int {
        var result = pluginId.hashCode()
        result = 31 * result + engineId.hashCode()
        result = 31 * result + containerKind.hashCode()
        result = 31 * result + manifest.hashCode()
        result = 31 * result + contentSha256.hashCode()
        result = 31 * result + revision.hashCode()
        result = 31 * result + generation.hashCode()
        result = 31 * result + configRevision.hashCode()
        result = 31 * result + descriptor.hashCode()
        result = 31 * result + richConfigFields.hashCode()
        result = 31 * result + builtInSpeakers.hashCode()
        return result
    }

    override fun toString(): String =
        "FileTtsPluginSnapshot(pluginId=$pluginId, engineId=$engineId, rev=$revision, gen=$generation, cfgRev=$configRevision, sha256=${contentSha256.take(12)})"

    companion object {
        private fun freezeRichField(field: TtsRichConfigField): TtsRichConfigField =
            field.copy(options = freezeList(field.options))

        private fun freezeSpeaker(speaker: TtsSpeakerDescriptor): TtsSpeakerDescriptor =
            speaker.copy(
                tags = freezeList(speaker.tags),
                styles = freezeList(speaker.styles)
            )

        fun fromPackage(
            pkg: LoadedManifestPackage,
            revision: Long,
            generation: Long = revision,
            configRevision: Long = 0L
        ): FileTtsPluginSnapshot {
            val manifest = pkg.manifest
            val richFields = freezeList(manifest.configFields.map { spec ->
                TtsRichConfigField(
                    key = spec.key,
                    label = spec.label,
                    type = spec.type,
                    hint = spec.hint,
                    description = spec.description,
                    defaultValue = spec.defaultValue,
                    required = spec.required,
                    options = freezeList(spec.options)
                )
            })
            val configFields = freezeList(richFields.map { field ->
                TtsConfigField(
                    key = field.key,
                    label = field.label,
                    hint = field.hint,
                    secret = field.type == TtsConfigInputType.SECRET,
                    defaultValue = field.defaultValue,
                    required = field.required
                )
            })
            val descriptor = TtsEngineDescriptor(
                engineCode = pkg.engineId.canonicalEngineCode,
                displayName = manifest.engine.displayName,
                mode = manifest.engine.mode,
                supportsVoicePack = false,
                maxConcurrency = manifest.engine.maxConcurrency,
                configFields = configFields,
                description = manifest.engine.description.ifBlank { manifest.description }
            )
            val speakers = freezeList(manifest.speakers.map { sp ->
                val speakerId = FileSpeakerId(pkg.engineId, sp.id)
                TtsSpeakerDescriptor(
                    code = speakerId.canonicalSpeakerCode,
                    name = sp.name,
                    groupName = sp.groupName.ifBlank { manifest.engine.displayName },
                    gender = sp.gender,
                    locale = sp.locale,
                    sampleRate = sp.sampleRate,
                    param = sp.param.ifBlank { sp.id },
                    defaultSpeed = sp.defaultSpeed,
                    defaultPitch = sp.defaultPitch,
                    defaultVolume = sp.defaultVolume,
                    isOnline = true,
                    description = sp.description,
                    tags = freezeList(sp.tags),
                    styles = freezeList(sp.styles)
                )
            })
            return FileTtsPluginSnapshot(
                pluginId = pkg.pluginId,
                engineId = pkg.engineId,
                containerKind = pkg.containerKind,
                manifest = manifest,
                contentSha256 = pkg.contentSha256,
                revision = revision,
                descriptor = descriptor,
                richConfigFields = richFields,
                builtInSpeakers = speakers,
                generation = generation,
                configRevision = configRevision
            )
        }
    }
}

/**
 * Adapts a validated `legado.tts/v1` snapshot to the existing API v2 [TtsEngineProvider] contract.
 *
 * Isolation & security guarantees:
 * - Pins an immutable [FileTtsSecurityGrant] at registration; incompatible reloads fail before swap.
 * - Combines `(snapshot, savedConfig, retiredConfigKeys)` in one atomically swapped state object so
 *   interleaved config updates and reloads never pair a manifest with mismatched config.
 * - Rejects unknown config keys and prevents re-introducing previously retired config keys.
 * - Registers an isolated per-attempt [TtsCancellationSignal] BEFORE reading request config or
 *   rendering templates, covering the full lifecycle through response validation and return.
 * - Scrubs raw exception causes, suppressed throwables, and secret values from surfaced errors.
 */
class FileTtsEngineProvider @JvmOverloads constructor(
    initialSnapshot: FileTtsPluginSnapshot,
    private val transport: FilePluginHttpTransport,
    private val renderLimits: FileTtsRenderLimits = FileTtsRenderLimits(),
    private val secretStore: FileTtsSecretStore? = null,
    private val managedMode: Boolean = false
) : TtsEngineProvider,
    TtsRichConfigProvider,
    TtsConfigurableProvider,
    TtsDiagnosticProvider {

    val securityGrant: FileTtsSecurityGrant
        get() = stateRef.get().securityGrant

    private val stateLock = Any()
    private val stateRef = AtomicReference(
        ProviderState(
            snapshot = initialSnapshot,
            securityGrant = FileTtsSecurityGrant.fromManifest(initialSnapshot.manifest),
            savedConfig = freezeMap(emptyMap()),
            retiredConfigKeys = freezeSet(emptySet()),
            disabled = false,
            disabledReason = null,
            authInstanceId = "",
            secretSlotRef = null
        )
    )
    private val attemptSeq = AtomicLong(0L)
    private val activeAttempts = ConcurrentHashMap<Long, ActiveAttempt>()
    private val retiredSlotsPendingDelete = ConcurrentHashMap<String, (String) -> Unit>()
    private val released = AtomicBoolean(false)

    fun currentSnapshot(): FileTtsPluginSnapshot = stateRef.get().snapshot

    fun currentCacheIdentity(): FileTtsCacheIdentity = stateRef.get().snapshot.cacheIdentity

    fun isDisabled(): Boolean = stateRef.get().disabled

    fun disabledReason(): String? = stateRef.get().disabledReason

    internal fun replaceSnapshot(next: FileTtsPluginSnapshot) {
        synchronized(stateLock) {
            val cur = stateRef.get()
            cur.securityGrant.verifyReloadCompatible(next.manifest)

            val nextFieldsByKey = next.manifest.configFields.associateBy { it.key }
            for (key in nextFieldsByKey.keys) {
                if (key in cur.retiredConfigKeys) {
                    throw FileTtsPluginException(
                        "配置键 '$key' 曾在历史版本中移除，重新引入需重新授权，已保留旧版本"
                    )
                }
            }

            for (oldField in cur.snapshot.manifest.configFields) {
                val nextField = nextFieldsByKey[oldField.key]
                if (nextField != null && nextField.type != oldField.type) {
                    throw FileTtsPluginException(
                        "热重载变更了配置键 '${oldField.key}' 的类型（${oldField.type} -> ${nextField.type}），需重新授权，已保留旧版本"
                    )
                }
            }

            val removedKeys = LinkedHashSet<String>()
            for (oldField in cur.snapshot.manifest.configFields) {
                if (!nextFieldsByKey.containsKey(oldField.key)) {
                    removedKeys.add(oldField.key)
                }
            }

            val prunedSaved = LinkedHashMap<String, String>()
            for ((k, v) in cur.savedConfig) {
                if (nextFieldsByKey.containsKey(k)) {
                    prunedSaved[k] = v
                }
            }

            stateRef.set(
                cur.copy(
                    snapshot = next,
                    savedConfig = freezeMap(prunedSaved),
                    retiredConfigKeys = freezeSet(cur.retiredConfigKeys + removedKeys)
                )
            )
        }
    }

    internal fun applyCommittedState(
        nextSnapshot: FileTtsPluginSnapshot,
        nextGrant: FileTtsSecurityGrant,
        nextNonSecretConfig: Map<String, String>,
        nextRetiredConfigKeys: Set<String>,
        disabled: Boolean,
        disabledReason: String?,
        authInstanceId: String,
        secretSlotRef: String?
    ) {
        val secretKeys = if (secretStore != null) {
            nextSnapshot.manifest.configFields
                .filter { it.type == TtsConfigInputType.SECRET }
                .mapTo(HashSet()) { it.key }
        } else {
            emptySet()
        }
        val filtered = LinkedHashMap<String, String>()
        for ((k, v) in nextNonSecretConfig) {
            if (k !in secretKeys) {
                filtered[k] = v
            }
        }
        synchronized(stateLock) {
            stateRef.set(
                ProviderState(
                    snapshot = nextSnapshot,
                    securityGrant = nextGrant,
                    savedConfig = freezeMap(filtered),
                    retiredConfigKeys = freezeSet(nextRetiredConfigKeys),
                    disabled = disabled,
                    disabledReason = disabledReason,
                    authInstanceId = authInstanceId,
                    secretSlotRef = secretSlotRef
                )
            )
        }
    }

    internal fun updateCommittedNonSecretConfig(
        nextNonSecretConfig: Map<String, String>,
        nextConfigRevision: Long
    ) {
        synchronized(stateLock) {
            val cur = stateRef.get()
            val secretKeys = cur.snapshot.manifest.configFields
                .filter { it.type == TtsConfigInputType.SECRET }
                .mapTo(HashSet()) { it.key }
            val filtered = LinkedHashMap<String, String>()
            for ((k, v) in nextNonSecretConfig) {
                if (k !in secretKeys) {
                    filtered[k] = v
                }
            }
            val nextSnapshot = FileTtsPluginSnapshot(
                pluginId = cur.snapshot.pluginId,
                engineId = cur.snapshot.engineId,
                containerKind = cur.snapshot.containerKind,
                manifest = cur.snapshot.manifest,
                contentSha256 = cur.snapshot.contentSha256,
                revision = cur.snapshot.revision,
                descriptor = cur.snapshot.descriptor,
                richConfigFields = cur.snapshot.richConfigFields,
                builtInSpeakers = cur.snapshot.builtInSpeakers,
                generation = cur.snapshot.generation,
                configRevision = nextConfigRevision
            )
            stateRef.set(cur.copy(snapshot = nextSnapshot, savedConfig = freezeMap(filtered)))
        }
    }

    internal fun updateCommittedSecretSlot(
        nextSecretSlotRef: String?,
        nextConfigRevision: Long
    ) {
        synchronized(stateLock) {
            val cur = stateRef.get()
            val nextSnapshot = FileTtsPluginSnapshot(
                pluginId = cur.snapshot.pluginId,
                engineId = cur.snapshot.engineId,
                containerKind = cur.snapshot.containerKind,
                manifest = cur.snapshot.manifest,
                contentSha256 = cur.snapshot.contentSha256,
                revision = cur.snapshot.revision,
                descriptor = cur.snapshot.descriptor,
                richConfigFields = cur.snapshot.richConfigFields,
                builtInSpeakers = cur.snapshot.builtInSpeakers,
                generation = cur.snapshot.generation,
                configRevision = nextConfigRevision
            )
            stateRef.set(cur.copy(snapshot = nextSnapshot, secretSlotRef = nextSecretSlotRef))
        }
    }

    internal fun setDisabled(disabled: Boolean, reason: String?) {
        synchronized(stateLock) {
            val cur = stateRef.get()
            stateRef.set(cur.copy(disabled = disabled, disabledReason = if (disabled) reason else null))
        }
        if (disabled) {
            cancelActiveAttempts()
        }
    }

    internal fun cancelActiveAttempts() {
        val snapshot = activeAttempts.values.toList()
        for (attempt in snapshot) {
            if (attempt.active.get()) {
                attempt.signal.cancel()
            }
        }
    }

    internal fun cancelAttemptsForAuthInstance(targetAuthInstanceId: String) {
        val snapshot = activeAttempts.values.toList()
        for (attempt in snapshot) {
            if (attempt.authInstanceId == targetAuthInstanceId && attempt.active.get()) {
                attempt.signal.cancel()
            }
        }
    }

    /**
     * Retires [slotRef] once every in-flight attempt that pinned it has exited.
     * Invokes [deleter] strictly outside [stateLock].
     */
    internal fun retireSecretSlot(slotRef: String, deleter: (String) -> Unit) {
        val deleteNow = synchronized(stateLock) {
            val inUse = activeAttempts.values.any { it.active.get() && it.pinnedSecretSlotRef == slotRef }
            if (inUse) {
                retiredSlotsPendingDelete[slotRef] = deleter
                false
            } else {
                true
            }
        }
        if (deleteNow) {
            deleter(slotRef)
        }
    }

    override val descriptor: TtsEngineDescriptor
        get() = stateRef.get().snapshot.descriptor

    override fun richConfigFields(): List<TtsRichConfigField> =
        stateRef.get().snapshot.richConfigFields

    override fun supportsEngine(engineCode: String): Boolean =
        engineCode.trim() == stateRef.get().snapshot.engineId.canonicalEngineCode

    override fun builtInSpeakers(): List<TtsSpeakerDescriptor> =
        stateRef.get().snapshot.builtInSpeakers

    override fun validatePack(packDir: File): Boolean = false

    override fun onConfigChanged(engineConfig: Map<String, String>) {
        if (managedMode) {
            throw FileTtsPluginException("托管文件插件禁止通过 onConfigChanged 旁路修改配置")
        }
        synchronized(stateLock) {
            val cur = stateRef.get()
            val declaredFields = cur.snapshot.manifest.configFields.associateBy { it.key }
            val filtered = LinkedHashMap<String, String>()
            for ((k, v) in engineConfig) {
                val spec = declaredFields[k] ?: continue
                if (secretStore != null && spec.type == TtsConfigInputType.SECRET) continue
                filtered[k] = v
            }
            stateRef.set(cur.copy(savedConfig = freezeMap(filtered)))
        }
    }

    override fun checkHealth(
        engineConfig: Map<String, String>,
        packDir: File?,
        cancellation: TtsCancellationSignal
    ): TtsEngineHealth {
        cancellation.throwIfCancelled()
        val state = stateRef.get()
        val snapshot = state.snapshot
        if (released.get()) {
            return TtsEngineHealth(
                ok = false,
                message = "文件插件已卸载或释放",
                details = freezeMap(
                    mapOf(
                        "pluginId" to snapshot.pluginId.canonicalKey,
                        "generation" to snapshot.generation.toString(),
                        "configRevision" to snapshot.configRevision.toString()
                    )
                )
            )
        }
        if (state.disabled) {
            return TtsEngineHealth(
                ok = false,
                message = "文件插件已禁用：${state.disabledReason ?: "已手动禁用"}",
                details = freezeMap(
                    mapOf(
                        "pluginId" to snapshot.pluginId.canonicalKey,
                        "generation" to snapshot.generation.toString(),
                        "configRevision" to snapshot.configRevision.toString(),
                        "disabled" to "true"
                    )
                )
            )
        }
        if (managedMode && engineConfig.isNotEmpty()) {
            return TtsEngineHealth(
                ok = false,
                message = "托管文件插件禁止通过外部 engineConfig 注入或覆盖配置",
                details = freezeMap(
                    mapOf(
                        "pluginId" to snapshot.pluginId.canonicalKey,
                        "generation" to snapshot.generation.toString(),
                        "configRevision" to snapshot.configRevision.toString()
                    )
                )
            )
        }
        val transportOk = isTransportCompliant()
        val declaredKeys = snapshot.manifest.configFields.mapTo(HashSet()) { it.key }
        val unknownKeys = if (managedMode) emptyList() else engineConfig.keys.filter { it !in declaredKeys }
        val storedSecrets = readDeclaredSecretsSafe(snapshot, state.secretSlotRef)
        val merged = mergeKnownConfig(
            snapshot.manifest,
            state.savedConfig,
            storedSecrets,
            if (managedMode) emptyMap() else engineConfig
        )
        val missingRequired = snapshot.manifest.configFields
            .filter { it.required && merged[it.key]?.trim().isNullOrEmpty() }
            .map { it.key }
        val details = buildMap {
            put("pluginId", snapshot.pluginId.canonicalKey)
            put("engineCode", snapshot.engineId.canonicalEngineCode)
            put("version", snapshot.manifest.version)
            put("revision", snapshot.revision.toString())
            put("generation", snapshot.generation.toString())
            put("configRevision", snapshot.configRevision.toString())
            put("contentSha256", snapshot.contentSha256)
            put("containerKind", snapshot.containerKind.name)
            put("speakerCount", snapshot.manifest.speakers.size.toString())
            put("transportEnforcesNoRedirects", transport.enforcesNoRedirects.toString())
            put("transportEnforcesStreamingLimit", transport.enforcesStreamingResponseLimit.toString())
            put("transportEnforcesSingleAttempt", transport.enforcesSingleAttempt.toString())
            put("transportEnforcesStrictHttps", transport.enforcesStrictHttps.toString())
            if (unknownKeys.isNotEmpty()) {
                put("unknownConfigKeys", unknownKeys.joinToString(", "))
            }
            if (missingRequired.isNotEmpty()) {
                put("missingConfigKeys", missingRequired.joinToString(", "))
            }
        }
        return when {
            !transportOk -> TtsEngineHealth(
                ok = false,
                message = "HTTP 传输层未满足禁重定向、流式上限、单次发送与严格 HTTPS 保证",
                details = freezeMap(details)
            )
            unknownKeys.isNotEmpty() -> TtsEngineHealth(
                ok = false,
                message = "包含未声明的配置项：${unknownKeys.joinToString(", ")}",
                details = freezeMap(details)
            )
            missingRequired.isNotEmpty() -> TtsEngineHealth(
                ok = false,
                message = "缺少必填配置项：${missingRequired.joinToString(", ")}",
                details = freezeMap(details)
            )
            else -> TtsEngineHealth(
                ok = true,
                message = "清单就绪：${snapshot.manifest.engine.displayName}（gen=${snapshot.generation}，音色 ${snapshot.manifest.speakers.size} 个）",
                details = freezeMap(details)
            )
        }
    }

    override fun synthesize(
        request: TtsSynthesisRequest,
        cancellation: TtsCancellationSignal
    ): TtsAudioData = synthesizeWithMetadata(request, cancellation).audio

    /**
     * Synthesizes audio while pinning the immutable [FileTtsCacheIdentity] captured at request start.
     * In-flight requests started against an older snapshot complete with that older identity or are
     * cancelled; they are never labelled as a newer generation or content digest.
     */
    fun synthesizeWithMetadata(
        request: TtsSynthesisRequest,
        cancellation: TtsCancellationSignal
    ): FileTtsSynthesisResult {
        cancellation.throwIfCancelled()
        if (released.get()) {
            throw TtsPluginCancelledException("文件插件已卸载或释放")
        }
        if (!isTransportCompliant()) {
            throw FileTtsPluginException(
                "HTTP 传输层未满足禁重定向、流式上限、单次发送与严格 HTTPS 保证，已拒绝发送请求",
                cause = null,
                retryable = false
            )
        }
        val requestId = request.requestId.trim()
        if (requestId.isEmpty()) {
            throw FileTtsPluginException("请求缺少有效 requestId，拒绝合成")
        }

        // Atomically capture committed state + secret slot reference and register attempt BEFORE
        // reading config or secrets so deferred slot retirement and targeted reauth cancellation are exact.
        val attemptId = attemptSeq.incrementAndGet()
        val attemptSignal = TtsCancellationSignal()
        val pinnedState: ProviderState
        val attempt: ActiveAttempt
        synchronized(stateLock) {
            if (released.get()) {
                throw TtsPluginCancelledException("文件插件已卸载或释放")
            }
            pinnedState = stateRef.get()
            attempt = ActiveAttempt(
                attemptId = attemptId,
                requestId = requestId,
                authInstanceId = pinnedState.authInstanceId,
                pinnedSecretSlotRef = pinnedState.secretSlotRef,
                signal = attemptSignal
            )
            activeAttempts[attemptId] = attempt
        }
        cancellation.setOnCancelListener {
            if (attempt.active.get()) {
                attemptSignal.cancel()
            }
        }

        var secrets: List<String> = emptyList()
        return try {
            throwIfAttemptCancelled(cancellation, attemptSignal, "开始前")
            if (request.text.isBlank()) {
                throw FileTtsPluginException("合成文本为空")
            }
            if (pinnedState.disabled) {
                throw FileTtsPluginException(
                    "文件插件已禁用：${pinnedState.disabledReason ?: "已手动禁用"}",
                    cause = null,
                    retryable = false
                )
            }
            if (managedMode && request.engineConfig.isNotEmpty()) {
                throw FileTtsPluginException(
                    "托管文件插件禁止通过 request.engineConfig 注入或覆盖配置",
                    cause = null,
                    retryable = false
                )
            }
            val snapshot = pinnedState.snapshot
            val pinnedCacheIdentity = snapshot.cacheIdentity
            if (request.engineCode.trim() != snapshot.engineId.canonicalEngineCode) {
                throw FileTtsPluginException(
                    "请求引擎 '${request.engineCode}' 与当前文件插件 '${snapshot.engineId.canonicalEngineCode}' 不匹配"
                )
            }

            val speaker = resolveSpeaker(snapshot, request.speakerCode)
            val storedSecrets = readDeclaredSecretsSafe(snapshot, pinnedState.secretSlotRef)
            secrets = storedSecrets.values.filter(String::isNotBlank)
            val mergedConfig = mergeConfigStrict(
                manifest = snapshot.manifest,
                saved = pinnedState.savedConfig,
                storedSecrets = storedSecrets,
                requestConfig = if (managedMode) emptyMap() else request.engineConfig
            )
            throwIfAttemptCancelled(cancellation, attemptSignal, "配置读取后")

            val missingRequired = snapshot.manifest.configFields
                .filter { it.required && mergedConfig[it.key]?.trim().isNullOrEmpty() }
                .map { it.key }
            if (missingRequired.isNotEmpty()) {
                throw FileTtsPluginException("缺少必填配置项：${missingRequired.joinToString(", ")}")
            }
            secrets = snapshot.manifest.configFields
                .filter { it.type == TtsConfigInputType.SECRET }
                .mapNotNull { mergedConfig[it.key]?.takeIf(String::isNotBlank) }

            val httpRequest = FileTtsTemplateRenderer.render(
                manifest = snapshot.manifest,
                context = RenderContext(request, speaker, mergedConfig),
                secrets = secrets,
                limits = renderLimits,
                cancellation = attemptSignal
            )
            throwIfAttemptCancelled(cancellation, attemptSignal, "发送前")

            val response = transport.execute(
                request = httpRequest,
                maxResponseBytes = snapshot.manifest.response.maxBytes,
                cancellation = attemptSignal
            )
            throwIfAttemptCancelled(cancellation, attemptSignal, "响应后")

            val audio = FileTtsAudioValidator.validateResponse(
                response = response,
                spec = snapshot.manifest.response,
                secrets = secrets
            )
            throwIfAttemptCancelled(cancellation, attemptSignal, "音频校验后")
            FileTtsSynthesisResult(audio = audio, cacheIdentity = pinnedCacheIdentity)
        } catch (cancelled: TtsPluginCancelledException) {
            throw cancelled
        } catch (e: FileTtsPluginException) {
            val safeMsg = SecretRedactor.redact(e.message ?: "文件 TTS 合成失败", secrets)
            if (safeMsg == e.message && e.cause == null && e.suppressed.isEmpty()) throw e
            throw FileTtsPluginException(safeMsg, cause = null, retryable = e.retryable)
        } catch (t: Throwable) {
            if (released.get() || cancellation.isCancelled || attemptSignal.isCancelled) {
                throw TtsPluginCancelledException("文件 TTS 请求已取消")
            }
            throw FileTtsPluginException(
                "文件 TTS 执行异常（${t.javaClass.simpleName}）",
                cause = null,
                retryable = false
            )
        } finally {
            var deferredDeleter: ((String) -> Unit)? = null
            val slot = attempt.pinnedSecretSlotRef
            synchronized(stateLock) {
                attempt.active.set(false)
                activeAttempts.remove(attemptId)
                if (slot != null && retiredSlotsPendingDelete.containsKey(slot)) {
                    val stillPinned = activeAttempts.values.any { it.active.get() && it.pinnedSecretSlotRef == slot }
                    if (!stillPinned) {
                        deferredDeleter = retiredSlotsPendingDelete.remove(slot)
                    }
                }
            }
            val pendingDeleter = deferredDeleter
            if (slot != null && pendingDeleter != null) {
                pendingDeleter.invoke(slot)
            }
        }
    }

    override fun cancel(requestId: String) {
        val normalized = requestId.trim()
        if (normalized.isEmpty()) return
        for (attempt in activeAttempts.values) {
            if (attempt.requestId == normalized && attempt.active.get()) {
                attempt.signal.cancel()
            }
        }
    }

    override fun release() {
        released.set(true)
        val snapshot = activeAttempts.values.toList()
        for (attempt in snapshot) {
            if (attempt.active.get()) {
                attempt.signal.cancel()
            }
        }
        activeAttempts.clear()
    }

    private fun isTransportCompliant(): Boolean =
        transport.enforcesNoRedirects &&
            transport.enforcesStreamingResponseLimit &&
            transport.enforcesSingleAttempt &&
            transport.enforcesStrictHttps

    private fun throwIfAttemptCancelled(
        callerSignal: TtsCancellationSignal,
        attemptSignal: TtsCancellationSignal,
        stage: String
    ) {
        if (released.get() || callerSignal.isCancelled || attemptSignal.isCancelled) {
            throw TtsPluginCancelledException("文件 TTS 请求在$stage 已取消")
        }
    }

    private fun resolveSpeaker(snapshot: FileTtsPluginSnapshot, rawSpeakerCode: String): FileTtsSpeakerSpec {
        val code = rawSpeakerCode.trim()
        if (code.isEmpty()) {
            throw FileTtsPluginException("请求缺少音色 ID，禁止默认音色回退")
        }
        val parsed = FileTtsIdentity.parseSpeakerCode(code)
            ?: throw FileTtsPluginException("音色 ID '$code' 格式非法，必须使用稳定规范 ID")
        if (parsed.engine != snapshot.engineId) {
            throw FileTtsPluginException(
                "音色 '$code' 不属于当前引擎 '${snapshot.engineId.canonicalEngineCode}'"
            )
        }
        return snapshot.manifest.speakers.firstOrNull { it.id == parsed.speakerLocalId }
            ?: throw FileTtsPluginException(
                "当前插件版本中不存在音色 '${parsed.speakerLocalId}'"
            )
    }

    private fun readDeclaredSecretsSafe(
        snapshot: FileTtsPluginSnapshot,
        slotRef: String?
    ): Map<String, String> {
        val store = secretStore ?: return emptyMap()
        if (slotRef.isNullOrBlank()) return emptyMap()
        val declaredSecretKeys = snapshot.manifest.configFields
            .filter { it.type == TtsConfigInputType.SECRET }
            .mapTo(HashSet()) { it.key }
        if (declaredSecretKeys.isEmpty()) return emptyMap()
        val raw = try {
            store.readSlot(slotRef)
        } catch (t: Throwable) {
            throw FileTtsPluginException(
                "读取插件凭据失败（${t.javaClass.simpleName}）",
                cause = null,
                retryable = false
            )
        }
        val filtered = LinkedHashMap<String, String>()
        for ((k, v) in raw) {
            if (k in declaredSecretKeys && v.isNotBlank()) {
                filtered[k] = v
            }
        }
        return filtered
    }

    private fun mergeConfigStrict(
        manifest: FileTtsPluginManifest,
        saved: Map<String, String>,
        storedSecrets: Map<String, String>,
        requestConfig: Map<String, String>
    ): Map<String, String> {
        val declaredKeys = manifest.configFields.mapTo(HashSet()) { it.key }
        val merged = LinkedHashMap<String, String>()
        for (field in manifest.configFields) {
            if (field.defaultValue.isNotEmpty()) {
                merged[field.key] = field.defaultValue
            }
        }
        for ((k, v) in saved) {
            if (k in declaredKeys) {
                merged[k] = v
            }
        }
        for ((k, v) in storedSecrets) {
            if (k in declaredKeys) {
                merged[k] = v
            }
        }
        for ((k, v) in requestConfig) {
            if (k !in declaredKeys) {
                throw FileTtsPluginException("请求包含未声明的配置项 '$k'，已拒绝发送")
            }
            merged[k] = v
        }
        return merged
    }

    private fun mergeKnownConfig(
        manifest: FileTtsPluginManifest,
        saved: Map<String, String>,
        storedSecrets: Map<String, String>,
        requestConfig: Map<String, String>
    ): Map<String, String> {
        val declaredKeys = manifest.configFields.mapTo(HashSet()) { it.key }
        val merged = LinkedHashMap<String, String>()
        for (field in manifest.configFields) {
            if (field.defaultValue.isNotEmpty()) {
                merged[field.key] = field.defaultValue
            }
        }
        for ((k, v) in saved) {
            if (k in declaredKeys) merged[k] = v
        }
        for ((k, v) in storedSecrets) {
            if (k in declaredKeys) merged[k] = v
        }
        for ((k, v) in requestConfig) {
            if (k in declaredKeys) merged[k] = v
        }
        return merged
    }

    private data class ProviderState(
        val snapshot: FileTtsPluginSnapshot,
        val securityGrant: FileTtsSecurityGrant,
        val savedConfig: Map<String, String>,
        val retiredConfigKeys: Set<String>,
        val disabled: Boolean,
        val disabledReason: String?,
        val authInstanceId: String,
        val secretSlotRef: String?
    )

    private class ActiveAttempt(
        val attemptId: Long,
        val requestId: String,
        val authInstanceId: String,
        val pinnedSecretSlotRef: String?,
        val signal: TtsCancellationSignal,
        val active: AtomicBoolean = AtomicBoolean(true)
    )
}
