package io.legado.app.help.storage

import android.content.Context
import android.os.Build
import io.legado.app.constant.PreferKey
import io.legado.app.lib.cloud.CloudStorageType
import io.legado.app.lib.cloud.S3ContainerManager
import io.legado.app.lib.webdav.DefaultWebDavAuthority
import io.legado.app.utils.defaultSharedPreferences
import splitties.init.appCtx
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** One scheduled foreground-triggered coroutine, never persisted. It cannot
 * silently inherit a new account, output directory or protection mode. */
internal class AutomaticBackupIntent private constructor(
    internal val ticket:BackupProtectionState.AutomaticTicket,
    internal val path:String?,
    internal val deviceName:String?,
    internal val onlyLatest:Boolean,
    internal val backend:CloudStorageType,
    private val generation:Long,
    private val keys:List<String>,
    private val witness:ScheduledBackupWitness<DefaultWebDavAuthority.Snapshot?>,
    private val nonAccountingWitness:ScheduledBackupWitness<DefaultWebDavAuthority.Snapshot?>
):AbstractCoroutineContextElement(Key) {
    override fun toString()="AutomaticBackupIntent"
    // Assigned only by the successful MAIN S3 transport, inside the writer
    // lock which excludes known account/selection/restore edits.
    @Volatile private var accounted:ScheduledBackupWitness<DefaultWebDavAuthority.Snapshot?>?=null

    fun isCurrent(context:Context):Boolean = BackupConfigurationOwner.withLock {
        generation==BackupConfigurationOwner.current() &&
            BackupProtectionState.isCurrent(context,ticket)&&
            witness.matches(appCtx.defaultSharedPreferences.all,
                if(backend==CloudStorageType.WEBDAV)DefaultWebDavAuthority.current()else null)
    }

    /** Filesystem rename only, not bulk copies or provider requests. */
    fun <T> publishIfCurrent(context:Context,block:()->T):T = BackupConfigurationOwner.withLock {
        BackupProtectionState.withCurrentTicket(context,ticket){
            requireCurrent(context);block()
        }
    }

    fun requireCurrent(context:Context){
        check(isCurrent(context)){"自动备份目标或设置已变化，请重新开始"}
    }

    fun recordS3Accounting(context:Context)=BackupConfigurationOwner.withLock {
        check(backend==CloudStorageType.S3&&accounted==null)
        val raw=appCtx.defaultSharedPreferences.all
        check(generation==BackupConfigurationOwner.current()&&BackupProtectionState.isCurrent(context,ticket)&&nonAccountingWitness.matches(raw,null)){
            "自动备份目标或设置已变化，请重新开始"
        }
        accounted=ScheduledBackupWitness(keys,raw,null)
    }

    /** Only local clock mutation: mode and known account/settings writers
     * share one reentrant monitor. Never hold it across network/bulk copies.
     * An acknowledged write cannot be undone after a late settings edit. */
    fun markClockIfCurrent(context:Context,block:()->Unit){
        fun guarded(){
            BackupProtectionState.withCurrentTicket(context,ticket){
                check(generation==BackupConfigurationOwner.current()) {"自动备份目标或设置已变化，请重新开始"}
                if(backend==CloudStorageType.WEBDAV)requireCurrent(context)
                else check(accounted?.matches(appCtx.defaultSharedPreferences.all,null)==true){
                    "自动备份目标或设置已变化，请重新开始"
                }
                block()
            }
        }
        if(backend==CloudStorageType.WEBDAV)DefaultWebDavAuthority.withAccountWriteLock(::guarded)
        else S3ContainerManager.withRestoreWriteLock(::guarded)
    }

    companion object Key:CoroutineContext.Key<AutomaticBackupIntent>{
        private val common=listOf(PreferKey.cloudStorageType,PreferKey.backupPath,
            PreferKey.webDavDeviceName,PreferKey.onlyLatestBackup)
        private val davKeys=listOf(PreferKey.webDavUrl,PreferKey.webDavDir,
            PreferKey.webDavAccount,PreferKey.webDavPassword)
        private val s3Keys=listOf(PreferKey.s3Endpoint,PreferKey.s3Region,PreferKey.s3Bucket,
            PreferKey.s3Prefix,PreferKey.s3AccessKey,PreferKey.s3SecretKey,PreferKey.s3SessionToken,
            PreferKey.s3PathStyle,PreferKey.s3Containers,PreferKey.s3ContainerSelections,
            PreferKey.autoSwitchS3Container,PreferKey.libraryS3Containers,PreferKey.libraryS3ContainerSelections)

        /** Only typed reads; malformed settings fail closed and are never rewritten. */
        fun capture(context:Context):AutomaticBackupIntent = BackupConfigurationOwner.withLock {
            val ticket=BackupProtectionState.automaticTicket(context)
            var raw=appCtx.defaultSharedPreferences.all
            fun string(key:String,default:String?=null):String? =
                if(raw.containsKey(key))raw[key] as String else default
            val rawBackend=string(PreferKey.cloudStorageType)
            val backend=if(rawBackend==null&&!raw.containsKey(PreferKey.cloudStorageType))CloudStorageType.WEBDAV
                else requireNotNull(CloudStorageType.entries.firstOrNull{it.name.equals(rawBackend,ignoreCase=true)}) {
                    "自动备份存储类型无效"
                }
            val authority=if(backend==CloudStorageType.WEBDAV)DefaultWebDavAuthority.current()else null
            val keys=common+(if(backend==CloudStorageType.WEBDAV)davKeys else s3Keys)
            val booleans=setOf(PreferKey.onlyLatestBackup,PreferKey.s3PathStyle,PreferKey.autoSwitchS3Container)
            require(keys.all{key->!raw.containsKey(key)||(if(key in booleans)raw[key] is Boolean else raw[key] is String)}){
                "自动备份设置类型无效"
            }
            // Known legacy-only S3 configurations materialize the same existing
            // route before capturing the witness; no generation or new account.
            if(backend==CloudStorageType.S3&&ticket.mode!=BackupProtectionState.AutomaticMode.PAUSED){
                S3ContainerManager.prepareAutomaticSnapshot()
                raw=appCtx.defaultSharedPreferences.all
            }
            val generation=BackupConfigurationOwner.current()
            val latest=if(raw.containsKey(PreferKey.onlyLatestBackup))raw[PreferKey.onlyLatestBackup] as Boolean else true
            val intent=AutomaticBackupIntent(ticket,string(PreferKey.backupPath),
                string(PreferKey.webDavDeviceName,Build.MODEL),latest,backend,generation,keys,
                ScheduledBackupWitness(keys,raw,authority),
                ScheduledBackupWitness(keys.filterNot{it==PreferKey.s3Containers||it==PreferKey.s3ContainerSelections},
                    raw,authority))
            intent.also{it.requireCurrent(context)}
        }
    }
}
