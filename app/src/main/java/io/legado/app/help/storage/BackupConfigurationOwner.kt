package io.legado.app.help.storage

import io.legado.app.constant.PreferKey

/** In-process authority for scheduled backup configuration. All known account
 * and relevant shared preference writers use this monitor. Never hold it
 * through HTTP or a bulk archive copy. Generation is not persisted or exported. */
internal object BackupConfigurationOwner {
    internal val lock = Any()
    private var generation = 0L
    // Default reading-progress sessions must also see selection changes caused
    // by container accounting and sync-toggle ABA; backup tickets deliberately
    // keep their existing accounting semantics.
    private var progressGeneration = 0L
    fun current():Long = synchronized(lock){generation}
    fun invalidate() = synchronized(lock){generation++; progressGeneration++; Unit}
    fun currentProgressGeneration():Long = synchronized(lock){progressGeneration}
    fun invalidateProgress() = synchronized(lock){progressGeneration++; Unit}
    fun <T> withLock(block:()->T):T = synchronized(lock){block()}
    fun <T> userEdit(block:()->T):T = synchronized(lock){
        generation++ // even an edit reverted later revokes a previously queued owner
        progressGeneration++
        block()
    }

    /** Narrow common setting writer. Other preference UI is unchanged. */
    fun <T> editSetting(key:String,block:()->T):T =
        when {
            key in settings -> userEdit(block)
            key in progressOnlySettings -> synchronized(lock) { progressGeneration++; block() }
            else -> block()
        }

    private val progressOnlySettings=setOf(PreferKey.syncBookProgress,PreferKey.syncBookProgressPlus)

    private val settings=setOf(PreferKey.cloudStorageType,PreferKey.backupPath,
        PreferKey.webDavDeviceName,PreferKey.onlyLatestBackup,PreferKey.autoSwitchS3Container,
        PreferKey.s3PathStyle,PreferKey.s3Endpoint,PreferKey.s3Region,PreferKey.s3Bucket,
        PreferKey.s3Prefix,PreferKey.s3AccessKey,PreferKey.s3SecretKey,PreferKey.s3SessionToken,
        PreferKey.s3Containers,PreferKey.s3ContainerSelections,PreferKey.libraryS3Containers,
        PreferKey.libraryS3ContainerSelections,PreferKey.webDavUrl,PreferKey.webDavDir,
        PreferKey.webDavAccount,PreferKey.webDavPassword)
}
