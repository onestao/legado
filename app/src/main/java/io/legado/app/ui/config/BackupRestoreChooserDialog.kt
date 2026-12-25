package io.legado.app.ui.config

import android.os.Bundle
import android.content.DialogInterface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.*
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
import io.legado.app.lib.cloud.*
import io.legado.app.ui.widget.compose.*

/** An exact process-local entry is the selection, never a reconstructed name or index. */
class BackupRestoreChooserDialog : ComposeDialogFragment() {
    override val dialogSize = AppDialogSize.Management
    private var listing:CloudBackupListing?=null
    private var onSelected:((CloudBackupEntry?)->Unit)?=null
    private var consumed=false

    override fun onCreateView(inflater:LayoutInflater,container:ViewGroup?,savedInstanceState:Bundle?):View {
        val value=listing ?: return View(requireContext()).apply{post{dismissAllowingStateLoss()}}
        val entries=value.knownFullEntries.sortedByDescending{it.lastModify}+value.knownBasicEntries.sortedByDescending{it.lastModify}
        val source=if(value.backend==CloudStorageType.WEBDAV)"WebDAV" else "S3"
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                LegadoComposeTheme {
                    val style=rememberAppDialogStyle()
                    val palette=style.toMiuixPalette()
                    var query by remember{mutableStateOf("")}
                    var selected by remember{mutableStateOf<CloudBackupEntry?>(null)}
                    val filtered=entries.filter{it.displayName.contains(query.trim(),true)||it.storageLabel.contains(query.trim(),true)}
                    val choice=selected?.takeIf{it in filtered}
                    AppDialogFrame(title=stringResource(R.string.select_restore_file),
                        message=stringResource(R.string.p9b_restore_source,source),scrollContent=false,
                        content={
                            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                                AppChromeSearch(query,stringResource(R.string.p9b_backup_search),
                                    rememberAppManagementPalette(),{query=it;selected=null})
                                Text(stringResource(R.string.p9b_backup_matches,filtered.size,entries.size),
                                    color=style.secondaryText,fontSize=13.sp)
                                LazyColumn(Modifier.fillMaxWidth().heightIn(max=340.dp).testTag("cloud-entry-list"),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                                    if(!value.complete) {
                                        item("partial"){Text(stringResource(R.string.backup_protection_scan_partial),
                                            color=style.primaryText,fontSize=13.sp)}
                                        itemsIndexed(value.outcomes.filterNot{it is CloudBackupTargetOutcome.Listed}){_,outcome->
                                            Text(outcome.storageLabel+" · "+stringResource(if(outcome is CloudBackupTargetOutcome.Protected)
                                                R.string.backup_protection_scan_protected else R.string.backup_protection_scan_failed),
                                                color=style.secondaryText,fontSize=12.sp)
                                        }
                                    }
                                    if(filtered.isEmpty())item("empty"){
                                        Text(stringResource(R.string.p9b_backup_no_matches),color=style.secondaryText,
                                            textAlign=TextAlign.Center,modifier=Modifier.fillMaxWidth().padding(12.dp))
                                    }
                                    CloudBackupPurpose.entries.forEach { purpose->
                                        val group=filtered.filter{it.purpose==purpose}
                                        if(group.isNotEmpty())item("heading-"+purpose.name){
                                            Text(stringResource(if(purpose==CloudBackupPurpose.FULL)R.string.backup_protection_full
                                                else R.string.backup_protection_basic),color=style.primaryText,fontSize=14.sp)
                                        }
                                        itemsIndexed(group){_,entry->
                                            val whenText=entry.lastModify.takeIf{it>0}?.let{
                                                java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it))
                                            }
                                            val same=entries.filter{it.displayName==entry.displayName}
                                            val distinctLocation=if(same.size>1)stringResource(R.string.backup_protection_same_name_location,
                                                same.indexOf(entry)+1,same.size) else null
                                            val description=listOfNotNull(entry.storageLabel,distinctLocation,whenText,
                                                android.text.format.Formatter.formatShortFileSize(requireContext(),entry.size)).joinToString(" · ")
                                            LegadoMiuixChoiceRow(entry.displayName,choice===entry,palette,
                                                onClick={selected=entry},description=description,minHeight=48.dp,
                                                textAlign=TextAlign.Start,modifier=Modifier.testTag("cloud-entry-"+entries.indexOf(entry)))
                                        }
                                    }
                                }
                            }
                        },
                        actions={
                            LegadoMiuixActionButton(stringResource(R.string.cancel),palette,onClick={dismissAllowingStateLoss()},minHeight=48.dp)
                            if(choice!=null)LegadoMiuixActionButton(stringResource(R.string.restore),palette,primary=true,minHeight=48.dp,
                                modifier=Modifier.testTag("cloud-entry-confirm"),onClick={
                                    val callback=onSelected ?: return@LegadoMiuixActionButton
                                    if(consumed)return@LegadoMiuixActionButton
                                    consumed=true;onSelected=null
                                    dismissAllowingStateLoss()
                                    callback(choice)
                                })
                        })
                }
            }
        }
    }
    override fun onDismiss(dialog:DialogInterface){
        if(!consumed){consumed=true;onSelected?.invoke(null)}
        onSelected=null;listing=null
        super.onDismiss(dialog)
    }
    companion object {
        fun create(listing:CloudBackupListing,onSelected:(CloudBackupEntry?)->Unit)=BackupRestoreChooserDialog().apply{
            this.listing=listing;this.onSelected=onSelected
        }
    }
}
