package io.legado.app.help.readaloud.plugin.file

import io.legado.tts.plugin.api.TtsAudioData

/**
 * Stable cache identity exposed to G4 audio cache and preload layers.
 * Contains zero secret values and changes monotonically across installs, updates, rollbacks,
 * remove+reinstall cycles, and config changes.
 */
data class FileTtsCacheIdentity(
    val pluginId: FilePluginId,
    val engineId: FileEngineId,
    val contentSha256: String,
    val generation: Long,
    val configRevision: Long
) {
    val cacheKeyPrefix: String =
        "${engineId.canonicalEngineCode}|gen=$generation|cfg=$configRevision|sha=$contentSha256"

    override fun toString(): String =
        "FileTtsCacheIdentity(engine=$engineId, gen=$generation, cfgRev=$configRevision, sha256=${contentSha256.take(12)})"
}

/**
 * Synthesis output paired with the immutable [FileTtsCacheIdentity] pinned when synthesis began.
 */
data class FileTtsSynthesisResult(
    val audio: TtsAudioData,
    val cacheIdentity: FileTtsCacheIdentity
)

enum class FileTtsPreflightKind {
    FIRST_INSTALL,
    COMPATIBLE_UPDATE,
    SAME_VERSION_CONTENT_UPDATE,
    NO_OP_SAME_CONTENT,
    CROSS_SOURCE_SAME_PLUGIN_ID,
    REAUTH_REQUIRED,
    PLUGIN_ID_MISMATCH,
    ENGINE_ID_MISMATCH
}

enum class FileTtsReauthReason {
    ALLOWED_TARGETS_EXPANDED,
    TARGET_ORIGIN_CHANGED,
    SECRET_KEYS_CHANGED,
    SECRET_HEADER_BINDING_CHANGED,
    CONFIG_FIELD_TYPE_CHANGED,
    RETIRED_CONFIG_KEY_REINTRODUCED
}

enum class FileTtsPluginRecordStatus {
    ACTIVE,
    DISABLED,
    CORRUPTED_DISABLED
}

/**
 * Hard storage and staging quotas enforced by [FileTtsPluginRepository].
 */
class FileTtsManagedPluginLimits(
    val maxPlugins: Int = DEFAULT_MAX_PLUGINS,
    val maxTotalPersistedBytes: Long = DEFAULT_MAX_TOTAL_PERSISTED_BYTES,
    val maxStagingEntries: Int = DEFAULT_MAX_STAGING_ENTRIES,
    val maxStagingBytes: Long = DEFAULT_MAX_STAGING_BYTES
) {
    init {
        require(maxPlugins > 0) { "maxPlugins must be positive" }
        require(maxTotalPersistedBytes > 0L) { "maxTotalPersistedBytes must be positive" }
        require(maxStagingEntries > 0) { "maxStagingEntries must be positive" }
        require(maxStagingBytes > 0L) { "maxStagingBytes must be positive" }
    }

    companion object {
        const val DEFAULT_MAX_PLUGINS = 64
        const val DEFAULT_MAX_TOTAL_PERSISTED_BYTES = 64L * 1024 * 1024
        const val DEFAULT_MAX_STAGING_ENTRIES = 16
        const val DEFAULT_MAX_STAGING_BYTES = 16L * 1024 * 1024
    }
}

/**
 * Deeply frozen preflight report returned before any plugin activation or disk commit occurs.
 */
class FileTtsPreflightReport(
    val token: String,
    val kind: FileTtsPreflightKind,
    val source: FilePluginSource,
    val pluginId: FilePluginId,
    val engineId: FileEngineId,
    val containerKind: PackageContainerKind,
    val fileName: String,
    val version: String,
    val packageSha256: String,
    val contentSha256: String,
    val expectedGeneration: Long,
    val currentVersion: String?,
    val currentContentSha256: String?,
    val securityGrant: FileTtsSecurityGrant,
    reauthReasons: Set<FileTtsReauthReason>,
    removedSpeakers: Set<String>,
    addedSpeakers: Set<String>,
    removedConfigKeys: Set<String>,
    addedConfigKeys: Set<String>,
    samePluginIdOtherSources: Set<FilePluginSource>,
    val hasExistingPlugin: Boolean,
    val requiresExplicitReauth: Boolean,
    val canApply: Boolean,
    val expectedIdentitySeq: Long = 0L,
    val expectedStatus: FileTtsPluginRecordStatus? = null
) {
    val reauthReasons: Set<FileTtsReauthReason> = freezeSet(reauthReasons)
    val removedSpeakers: Set<String> = freezeSet(removedSpeakers)
    val addedSpeakers: Set<String> = freezeSet(addedSpeakers)
    val removedConfigKeys: Set<String> = freezeSet(removedConfigKeys)
    val addedConfigKeys: Set<String> = freezeSet(addedConfigKeys)
    val samePluginIdOtherSources: Set<FilePluginSource> = freezeSet(samePluginIdOtherSources)

    fun createConfirmation(allowReauthorization: Boolean = false): FileTtsImportConfirmation {
        if (!canApply) {
            throw FileTtsPluginException("预检结果 '$kind' 不允许应用导入")
        }
        if (requiresExplicitReauth && !allowReauthorization) {
            throw FileTtsPluginException(
                "此次导入需要明确重新授权（原因：${reauthReasons.joinToString(", ")}）"
            )
        }
        return FileTtsImportConfirmation(
            token = token,
            source = source,
            pluginId = pluginId,
            engineId = engineId,
            packageSha256 = packageSha256,
            contentSha256 = contentSha256,
            targetOrigin = securityGrant.target,
            allowedTargetOrigins = securityGrant.allowedTargetOrigins,
            secretKeys = securityGrant.secretKeys,
            secretHeaderBindings = securityGrant.secretHeaderBindings,
            expectedGeneration = expectedGeneration,
            allowReauthorization = allowReauthorization,
            expectedIdentitySeq = expectedIdentitySeq,
            expectedStatus = expectedStatus
        )
    }

    override fun toString(): String =
        "FileTtsPreflightReport(kind=$kind, pluginId=$pluginId, version=$version, expectedGen=$expectedGeneration, expectedSeq=$expectedIdentitySeq, reauth=$requiresExplicitReauth, canApply=$canApply)"
}

/**
 * Immutable authorization binding presented to `FileTtsPluginRepository.applyImport`.
 * Every binding field must match the server-side pending preflight record and current identity state.
 */
class FileTtsImportConfirmation(
    val token: String,
    val source: FilePluginSource,
    val pluginId: FilePluginId,
    val engineId: FileEngineId,
    val packageSha256: String,
    val contentSha256: String,
    val targetOrigin: FileTtsOrigin,
    allowedTargetOrigins: Set<FileTtsOrigin>,
    secretKeys: Set<String>,
    secretHeaderBindings: Map<String, Set<String>>,
    val expectedGeneration: Long,
    val allowReauthorization: Boolean,
    val expectedIdentitySeq: Long = 0L,
    val expectedStatus: FileTtsPluginRecordStatus? = null
) {
    val allowedTargetOrigins: Set<FileTtsOrigin> = freezeSet(allowedTargetOrigins)
    val secretKeys: Set<String> = freezeSet(secretKeys)
    val secretHeaderBindings: Map<String, Set<String>> = freezeMap(
        secretHeaderBindings.mapValues { freezeSet(it.value) }
    )

    override fun toString(): String =
        "FileTtsImportConfirmation(pluginId=$pluginId, expectedGen=$expectedGeneration, expectedSeq=$expectedIdentitySeq, target=$targetOrigin, allowReauth=$allowReauthorization)"
}

/**
 * Immutable authorization binding required to replace or clear a plugin's secret slot atomically.
 * Captures the exact authorization instance and version state observed when the user opened the form
 * so a stale form can never push credentials into a re-authorized or mutated plugin.
 */
data class FileTtsSecretWriteExpectation(
    val pluginId: FilePluginId,
    val authInstanceId: String,
    val expectedGeneration: Long,
    val expectedConfigRevision: Long
) {
    init {
        require(authInstanceId.isNotBlank()) { "authInstanceId must not be blank" }
        require(expectedGeneration > 0L) { "expectedGeneration must be positive" }
        require(expectedConfigRevision >= 0L) { "expectedConfigRevision must be non-negative" }
    }

    override fun toString(): String =
        "FileTtsSecretWriteExpectation(pluginId=$pluginId, auth=${authInstanceId.take(12)}, gen=$expectedGeneration, cfgRev=$expectedConfigRevision)"
}

/**
 * Immutable lifecycle view of a managed plugin record. Contains zero secret values.
 */
class FileTtsPluginRecordState(
    val pluginId: FilePluginId,
    val engineId: FileEngineId,
    val status: FileTtsPluginRecordStatus,
    val disabledReason: String?,
    val containerKind: PackageContainerKind,
    val version: String,
    val contentSha256: String,
    val packageSha256: String,
    val generation: Long,
    val configRevision: Long,
    val hasPreviousVersion: Boolean,
    val previousVersion: String?,
    val previousContentSha256: String?,
    val securityGrant: FileTtsSecurityGrant,
    retiredConfigKeys: Set<String>,
    nonSecretConfigKeys: Set<String>,
    speakerCodes: List<String>,
    val authInstanceId: String = "",
    val hasConfiguredSecrets: Boolean = false,
    val manuallyDisabled: Boolean = false
) {
    val retiredConfigKeys: Set<String> = freezeSet(retiredConfigKeys)
    val nonSecretConfigKeys: Set<String> = freezeSet(nonSecretConfigKeys)
    val speakerCodes: List<String> = freezeList(speakerCodes)

    val cacheIdentity: FileTtsCacheIdentity = FileTtsCacheIdentity(
        pluginId = pluginId,
        engineId = engineId,
        contentSha256 = contentSha256,
        generation = generation,
        configRevision = configRevision
    )

    fun toSecretWriteExpectation(): FileTtsSecretWriteExpectation =
        FileTtsSecretWriteExpectation(
            pluginId = pluginId,
            authInstanceId = authInstanceId,
            expectedGeneration = generation,
            expectedConfigRevision = configRevision
        )

    override fun toString(): String =
        "FileTtsPluginRecordState(pluginId=$pluginId, status=$status, version=$version, gen=$generation, cfgRev=$configRevision, hasPrev=$hasPreviousVersion, hasSecrets=$hasConfiguredSecrets)"
}
