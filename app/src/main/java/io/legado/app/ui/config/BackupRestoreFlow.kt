package io.legado.app.ui.config

import android.content.Context
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import io.legado.app.help.storage.Restore
import io.legado.app.ui.widget.compose.ComposeConfirmDialog
import io.legado.app.ui.widget.dialog.WaitDialog
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import java.util.UUID

/** Lifecycle-bound one-shot dialog results. null means cancellation, never safe-only consent. */
internal class BackupDialogHost(
    val context:Context,
    private val owner:LifecycleOwner,
    private val manager:FragmentManager
) {
    suspend fun <T:Any> await(dispose:(T)->Unit={},create:((T?)->Unit)->DialogFragment):T? {
        check(owner.lifecycle.currentState!=Lifecycle.State.DESTROYED)
        yield()
        if(!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)||manager.isStateSaved)return null
        val result=CompletableDeferred<T?>()
        var accepted:T?=null
        var handedOff=false
        val dialog=create { value ->
            if(result.isCompleted){value?.let(dispose)}
            else {accepted=value;result.complete(value)}
        }
        try{
            // showNow surfaces a failed transaction instead of a swallowed show() failure
            // that would leave this session waiting forever.
            dialog.showNow(manager,"backup-"+UUID.randomUUID())
            return result.await().also{handedOff=true}
        }finally{
            result.cancel()
            if(!handedOff)accepted?.let(dispose)
            if(dialog.isAdded)dialog.dismissAllowingStateLoss()
        }
    }
    suspend fun confirm(title:Int,message:Int,positive:Int=R.string.ok,neutral:Int?=null,negative:Int=R.string.cancel):Int? =
        await { complete ->
            ComposeConfirmDialog.create(context.getString(title),context.getString(message),
                context.getString(positive),context.getString(negative),neutral?.let(context::getString),
                onPositive={complete(1)},onNegative={complete(-1)},onNeutral=neutral?.let{{complete(2)}},
                onDismissAction={complete(null)})
        }

    suspend fun notice(title:Int,message:String) {
        await<Int>{complete->
            ComposeConfirmDialog.create(context.getString(title),message,
                context.getString(R.string.ok),context.getString(R.string.cancel),
                showNegative=false,messageInContent=true,onPositive={complete(1)},onDismissAction={complete(null)})
        }
    }

    suspend fun password(mode:BackupPasswordDialog.Mode,rejected:Boolean=false):BackupPasswordDialog.Input? =
        await(dispose={it:BackupPasswordDialog.Input->it.close()}){complete->
            BackupPasswordDialog.create(mode,rejected,complete)
        }
}

/** Manual local/cloud and startup restore all use this same actual owned stage and consent.
 * No raw archive content or password is retained in an Activity/Fragment argument. */
internal object BackupRestoreFlow {
    private val session=Mutex()
    enum class PendingDiscardResult { BUSY, REMOVED, MISSING }

    /** Same owner lock as full/basic/pending preview. A local-copy discard
     * cannot invalidate another active UI restore session. */
    suspend fun discardPending(context:Context,id:String):PendingDiscardResult {
        if(!session.tryLock())return PendingDiscardResult.BUSY
        try{
            return if(Restore.discardPending(context,id))PendingDiscardResult.REMOVED else PendingDiscardResult.MISSING
        }finally{session.unlock()}
    }

    suspend fun confirmDiscardPending(host:BackupDialogHost,entry:Restore.PendingArchiveInfo):PendingDiscardResult? {
        if(host.confirm(R.string.backup_pending_discard,R.string.backup_pending_discard_confirm,
                positive=R.string.backup_pending_discard)!=1)return null
        return discardPending(host.context.applicationContext,entry.id)
    }

    fun launch(owner:LifecycleOwner,manager:FragmentManager,context:Context,pending:Boolean=false,
        fetch:suspend()->Restore.FetchedArchive):Job=owner.lifecycleScope.launch {
        if(!session.tryLock()){
            context.toastOnUi(R.string.backup_protection_busy)
            return@launch
        }
        val host=BackupDialogHost(context,owner,manager)
        var fetched:Restore.FetchedArchive?=null
        var prepared:Restore.PreparedRestore?=null
        var wait:WaitDialog?=null
        var applying=false
        val job=currentCoroutineContext()[Job]
        suspend fun <T> working(message:Int,block:suspend()->T):T {
            check(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
            val dialog=WaitDialog(context)
            wait=dialog
            try{
                dialog.setText(message);dialog.setOnCancelListener{job?.cancel()};dialog.show()
                return withContext(Dispatchers.IO){block()}
            }finally{dialog.dismiss();wait=null}
        }
        try {
            val source=working(R.string.loading){fetch().also{fetched=it}}
            require(source.isContinuation==pending)
            when(source.format){
                CompatibleProtectedBackupZip.Format.Protected -> {
                    var rejected=false
                    while(prepared==null){
                        val input=host.password(BackupPasswordDialog.Mode.ARCHIVE,rejected) ?: return@launch
                        try{
                            working(R.string.loading) {
                                Restore.prepareFetched(source,input.password).also{prepared=it}
                            }
                        }catch(error:Restore.ArchivePasswordRejected){
                            rejected=true
                        }finally{input.close()}
                    }
                }
                CompatibleProtectedBackupZip.Format.BasicOnly -> working(R.string.loading){
                    Restore.prepareFetched(source,null).also{prepared=it}
                }
                CompatibleProtectedBackupZip.Format.LegacyZip -> {
                    // The negative button cancels; neither empty input nor refusal silently chooses legacy mode.
                    val choice=host.confirm(R.string.backup_protection_legacy,R.string.backup_protection_legacy_help,
                        positive=R.string.backup_protection_legacy_device,neutral=R.string.backup_protection_legacy_enter)
                    if(choice!=1&&choice!=2)return@launch
                    val input=if(choice==2)host.password(BackupPasswordDialog.Mode.LEGACY) ?: return@launch else null
                    try{
                        working(R.string.loading){Restore.prepareFetched(source,input?.password).also{prepared=it}}
                    }finally{input?.close()}
                }
                CompatibleProtectedBackupZip.Format.InvalidOrUnsupported -> error("Unsupported backup archive")
            }
            val value=checkNotNull(prepared)
            val selected=host.await<Set<String>>{complete->
                BackupRestorePreviewDialog.create(value,{complete(it)},{complete(null)})
            } ?: return@launch
            require(value.isContinuation==pending)
            applying=true
            if(pending){
                require(selected.isNotEmpty())
                val outcome=working(R.string.restore){Restore.commitPendingSections(value,selected)}
                val completed=outcome.applied.count{it !in setOf(Restore.PendingSectionKind.APPEARANCE_SHARED_TEXT,
                    Restore.PendingSectionKind.APPEARANCE_SHARED_EPUB,Restore.PendingSectionKind.TYPOGRAPHY_SHARED_TEXT,
                    Restore.PendingSectionKind.TYPOGRAPHY_SHARED_EPUB,Restore.PendingSectionKind.CLOUD_S3_ACCOUNT,
                    Restore.PendingSectionKind.CLOUD_LIBRARY_ACCOUNT)}+outcome.appearanceFieldsApplied+outcome.cloudAccountsApplied+
                    (if(outcome.privateComplete)1 else 0)+(if(outcome.executableComplete)1 else 0)+(if(outcome.runtimeComplete)1 else 0)
                val summary=if(completed>0||outcome.sourceApplied>0||outcome.bgmTracksApplied>0||outcome.roleCachesQueued>0)context.getString(
                    R.string.backup_pending_applied_result,outcome.sourceApplied,completed,outcome.pendingReasons.size)
                    else context.getString(R.string.backup_pending_no_changes)
                val summaryWithQueue=if(outcome.roleCachesQueued>0)summary+"\n"+context.getString(
                    R.string.backup_pending_role_cache_queued_result,outcome.roleCachesQueued) else summary
                val summaryWithAudio=if(outcome.bgmTracksApplied>0)summaryWithQueue+"\n"+context.getString(
                    R.string.backup_pending_bgm_assets_result,outcome.bgmTracksApplied) else summaryWithQueue
                val summaryWithCloud=if(outcome.cloudAccountsApplied>0)summaryWithAudio+"\n"+context.getString(
                    R.string.backup_pending_cloud_accounts_result,outcome.cloudAccountsApplied) else summaryWithAudio
                // A outcome reasons are safe fixed status labels, never provider
                // response text/credentials. Show unresolved reasons rather than
                // reporting a count alone or claiming the whole archive is done.
                if(outcome.pendingReasons.isEmpty())context.toastOnUi(summaryWithCloud)
                else host.notice(R.string.backup_pending_review_title,summaryWithCloud+"\n\n"+
                    outcome.pendingReasons.joinToString("\n"))
            }else{
                val complete=working(R.string.restore){Restore.commitPrepared(value,selected)}
                context.toastOnUi(if(!complete)R.string.backup_protection_restore_partial else if(value.format==CompatibleProtectedBackupZip.Format.BasicOnly) R.string.backup_protection_basic_restore_success else R.string.restore_success)
            }
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){context.toastOnUi(when{
            pending&&applying->R.string.backup_pending_apply_failed
            pending->R.string.backup_pending_open_failed
            else->R.string.restore_preview_failed
        })}
        finally{
            wait?.dismiss()
            try{
                withContext(NonCancellable+Dispatchers.IO){
                    try{prepared?.let{Restore.discardPrepared(it)}}finally{fetched?.let{Restore.discardFetched(it)}}
                }
            }finally{session.unlock()}
        }
    }
}
