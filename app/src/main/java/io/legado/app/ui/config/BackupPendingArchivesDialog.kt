package io.legado.app.ui.config

import android.content.DialogInterface
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import io.legado.app.help.storage.Restore
import io.legado.app.ui.widget.compose.*

/** Safe presentation only: no ID, source URL/name, key, password or retained payload. */
internal class BackupPendingArchivesDialog : ComposeDialogFragment() {
    override val dialogSize=AppDialogSize.Management
    sealed class Choice {
        abstract val entry:Restore.PendingArchiveInfo
        class Open(override val entry:Restore.PendingArchiveInfo):Choice()
        class Discard(override val entry:Restore.PendingArchiveInfo):Choice()
    }
    private var entries:List<Restore.PendingArchiveInfo>?=null
    private var callback:((Choice?)->Unit)?=null
    private var consumed=false

    private fun deliver(choice:Choice){
        val done=callback ?: return
        if(consumed)return
        consumed=true;callback=null
        dismissAllowingStateLoss();done(choice)
    }

    override fun onCreateView(inflater:LayoutInflater,container:ViewGroup?,savedInstanceState:Bundle?):View {
        val items=entries ?: return View(requireContext()).apply{post{dismissAllowingStateLoss()}}
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                LegadoComposeTheme {
                    val style=rememberAppDialogStyle()
                    val palette=style.toMiuixPalette()
                    var chosen by remember{mutableStateOf<Restore.PendingArchiveInfo?>(null)}
                    AppDialogFrame(title=stringResource(R.string.backup_pending_title),
                        message=stringResource(R.string.backup_pending_registry_help),scrollContent=false,
                        content={
                            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                                Text(stringResource(R.string.backup_pending_count,items.size),color=style.secondaryText,fontSize=13.sp)
                                if(items.isEmpty()){
                                    Text(stringResource(R.string.backup_pending_empty),modifier=Modifier.fillMaxWidth().padding(12.dp),
                                        textAlign=TextAlign.Center,color=style.secondaryText)
                                }else LazyColumn(Modifier.fillMaxWidth().heightIn(max=320.dp),
                                    verticalArrangement=Arrangement.spacedBy(6.dp)){
                                    itemsIndexed(items){index,entry->
                                        val type=stringResource(when(entry.format){
                                            CompatibleProtectedBackupZip.Format.Protected->R.string.backup_protection_full
                                            CompatibleProtectedBackupZip.Format.LegacyZip->R.string.backup_protection_legacy
                                            else->R.string.backup_pending_unknown
                                        })
                                        val date=entry.createdAt.takeIf{it>0L}?.let{
                                            java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it))
                                        }
                                        val size=entry.bytes.takeIf{it>0L}?.let{
                                            android.text.format.Formatter.formatShortFileSize(requireContext(),it)
                                        }
                                        val state=stringResource(when(entry.state){
                                            Restore.PendingArchiveState.READY->R.string.backup_pending_ready
                                            Restore.PendingArchiveState.KEY_UNAVAILABLE->R.string.backup_pending_key_lost
                                            Restore.PendingArchiveState.INVALID->R.string.backup_pending_invalid
                                        })
                                        LegadoMiuixChoiceRow(
                                            text=stringResource(R.string.backup_pending_item,index+1,type),
                                            selected=chosen===entry,palette=palette,onClick={chosen=if(chosen===entry)null else entry},
                                            description=listOfNotNull(date,size,state).joinToString(" · "),
                                            minHeight=48.dp,textAlign=TextAlign.Start,
                                            modifier=Modifier.testTag("pending-archive-$index"))
                                    }
                                }
                                // Keep two footer controls at most even at narrow widths.
                                chosen?.takeIf{it.state==Restore.PendingArchiveState.READY}?.let{choice->
                                    LegadoMiuixActionButton(stringResource(R.string.backup_pending_discard),palette,danger=true,minHeight=48.dp,
                                        onClick={deliver(Choice.Discard(choice))},modifier=Modifier.testTag("pending-archive-discard"))
                                }
                            }
                        },
                        actions={
                            val choice=chosen
                            LegadoMiuixActionButton(stringResource(R.string.cancel),palette,onClick={dismissAllowingStateLoss()})
                            if(choice!=null){
                                if(choice.state==Restore.PendingArchiveState.READY)
                                    LegadoMiuixActionButton(stringResource(R.string.backup_pending_continue),palette,primary=true,
                                        onClick={deliver(Choice.Open(choice))},modifier=Modifier.testTag("pending-archive-open"))
                                else LegadoMiuixActionButton(stringResource(R.string.backup_pending_discard),palette,danger=true,
                                    onClick={deliver(Choice.Discard(choice))},modifier=Modifier.testTag("pending-archive-discard"))
                            }
                        })
                }
            }
        }
    }

    override fun onDismiss(dialog:DialogInterface){
        if(!consumed){consumed=true;callback?.invoke(null)}
        callback=null;entries=null
        super.onDismiss(dialog)
    }

    companion object {
        fun create(entries:List<Restore.PendingArchiveInfo>,callback:(Choice?)->Unit)=BackupPendingArchivesDialog().apply{
            this.entries=entries.toList();this.callback=callback
        }
    }
}
