package io.legado.app.lib.cloud

import java.io.File
import java.time.LocalDate

/**
 * Process-local selection, not a persisted credential or a shareable URL.
 * The internal fetch closure pins the actual route; selecting a second entry
 * with the same display name never changes this object's destination.
 * ETag and version are opaque validators, not content digests.
 */
enum class CloudBackupPurpose { FULL, BASIC }

class CloudBackupEntry internal constructor(
    val backend: CloudStorageType,
    val containerId: String?,
    val objectPath: String,
    val displayName: String,
    val size: Long,
    val lastModify: Long,
    val eTag: String?,
    val versionId: String?,
    val storageLabel: String = backend.name,
    val purpose: CloudBackupPurpose = CloudBackupPurpose.FULL,
    internal val fetch: suspend (File) -> Unit
) {
    override fun toString() = "CloudBackupEntry"
}

internal fun uniqueBackupEntry(entries: List<CloudBackupEntry>, name: String): CloudBackupEntry? {
    val matches = entries.filter { it.purpose == CloudBackupPurpose.FULL && it.displayName == name }
    require(matches.size <= 1) { "多个云备份同名，请重新选择具体存储位置" }
    return matches.singleOrNull()
}

/** Historic backup.zip and backup<date>[-device].zip; only actual ZIP names. */
internal fun isBackupZipName(name: String): Boolean =
    name.startsWith("backup") && name.endsWith(".zip", ignoreCase = true) &&
        !name.contains('/') && !name.contains('\\')


/** Distinct opt-in Basic namespace; a name is only a listing hint, not content proof. */
private val basicBackupName = Regex("basic-backup-([0-9]{4}-[0-9]{2}-[0-9]{2})-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.zip")

internal fun isBasicBackupZipName(name:String):Boolean {
    val match=basicBackupName.matchEntire(name) ?: return false
    return runCatching { LocalDate.parse(match.groupValues[1]).year in 1..9999 }.getOrDefault(false)
}

internal fun backupPurposeForName(name:String):CloudBackupPurpose? = when {
    isBackupZipName(name) -> CloudBackupPurpose.FULL
    isBasicBackupZipName(name) -> CloudBackupPurpose.BASIC
    else -> null
}

/** A label is presentation only; entry fetch authority stays in its captured route.
 * Never compose display labels from endpoint URLs, account or credentials. */
internal fun safeBackupStorageLabel(name: String?, bucket: String?, id: String?): String =
    listOf(name,bucket,id).firstNotNullOfOrNull { value ->
        value?.trim()?.takeIf { it.isNotBlank() && !it.contains("://") &&
            it.none { c -> c.isISOControl() } }?.take(120)
    } ?: "S3"

/** No raw provider message, URL or account is retained in a scan outcome. */
enum class CloudBackupScanFailure {
    NOT_CONFIGURED, NETWORK, AUTHORIZATION, REDIRECT, RATE_LIMIT, HTTP, INVALID_RESPONSE, POSSIBLY_TRUNCATED
}

sealed class CloudBackupTargetOutcome {
    abstract val storageLabel: String
    abstract val knownEntries: List<CloudBackupEntry>

    data class Listed(
        override val storageLabel: String,
        override val knownEntries: List<CloudBackupEntry>
    ) : CloudBackupTargetOutcome()

    data class Protected(override val storageLabel: String) : CloudBackupTargetOutcome() {
        override val knownEntries: List<CloudBackupEntry> = emptyList()
    }

    data class Failed(
        override val storageLabel: String,
        val reason: CloudBackupScanFailure
    ) : CloudBackupTargetOutcome() {
        override val knownEntries: List<CloudBackupEntry> = emptyList()
    }

    data class Unverifiable(
        override val storageLabel: String,
        val reason: CloudBackupScanFailure,
        override val knownEntries: List<CloudBackupEntry> = emptyList()
    ) : CloudBackupTargetOutcome()
}

class CloudBackupListing internal constructor(
    val backend: CloudStorageType,
    outcomes: List<CloudBackupTargetOutcome>
) {
    val outcomes: List<CloudBackupTargetOutcome> = outcomes.toList()
    val knownEntries: List<CloudBackupEntry> = this.outcomes.flatMap { it.knownEntries }
    val knownFullEntries: List<CloudBackupEntry> = knownEntries.filter { it.purpose == CloudBackupPurpose.FULL }
    val knownBasicEntries: List<CloudBackupEntry> = knownEntries.filter { it.purpose == CloudBackupPurpose.BASIC }
    val complete: Boolean = this.outcomes.isNotEmpty() &&
        this.outcomes.all { it is CloudBackupTargetOutcome.Listed }

    internal fun requireComplete(): List<CloudBackupEntry> {
        require(complete) { "云备份目录不完整，请检查不可用的存储位置后重新选择" }
        return knownFullEntries
    }

    /** An unknown time or tied newest timestamps are not a provable newest entry. */
    internal fun uniqueLatest(): CloudBackupEntry? {
        val entries = requireComplete()
        if (entries.isEmpty()) return null
        require(entries.all { it.lastModify > 0 }) { "云备份时间无法确认，请手动选择" }
        val latest = entries.maxOf { it.lastModify }
        return entries.filter { it.lastModify == latest }.singleOrNull()
            ?: throw IllegalArgumentException("多个云备份时间相同，请手动选择")
    }
}

internal class PrivateBackupProtectedTarget : Exception("Private backup target protected")
internal class PrivateBackupUnverifiableTarget : Exception("Private backup target cannot be verified")

internal class PrivateBackupHttpException(val status: Int) :
    java.io.IOException("云备份请求失败 (HTTP $status)")

internal fun backupScanFailure(error: Exception): CloudBackupScanFailure = when (error) {
    is PrivateBackupHttpException -> when(error.status) {
        401,403 -> CloudBackupScanFailure.AUTHORIZATION
        in 300..399 -> CloudBackupScanFailure.REDIRECT
        429 -> CloudBackupScanFailure.RATE_LIMIT
        else -> CloudBackupScanFailure.HTTP
    }
    is java.io.IOException -> CloudBackupScanFailure.NETWORK
    else -> CloudBackupScanFailure.INVALID_RESPONSE
}
