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
import androidx.compose.foundation.lazy.items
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
import io.legado.app.help.storage.Restore
import io.legado.app.help.crypto.CompatibleProtectedBackupZip
import io.legado.app.help.storage.RestoreSourceApproval
import io.legado.app.ui.widget.compose.*

/** Actual restore consent. Raw credentials, rules and input URLs are never stored in arguments. */
internal class BackupRestorePreviewDialog : ComposeDialogFragment() {
    override val dialogSize=AppDialogSize.Management
    private var value:Restore.PreparedRestore?=null
    private var onConfirm:((Set<String>)->Unit)?=null
    private var onDiscard:(()->Unit)?=null
    private var consumed=false

    override fun onCreateView(inflater:LayoutInflater,container:ViewGroup?,savedInstanceState:Bundle?):View {
        val prepared=value ?: return View(requireContext()).apply{post{dismissAllowingStateLoss()}}
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                LegadoComposeTheme {
                    val style=rememberAppDialogStyle()
                    val palette=style.toMiuixPalette()
                    if(prepared.format==CompatibleProtectedBackupZip.Format.BasicOnly) {
                        val applicable=prepared.basicProjection.keys.filter(io.legado.app.help.storage.BackupConfig::keyIsNotIgnore)
                        AppDialogFrame(title=stringResource(R.string.backup_protection_restore_basic),
                            message=stringResource(R.string.backup_protection_restore_basic_help),
                            content={
                                Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
                                    if(prepared.playbackActive)Text(stringResource(R.string.restore_preview_playing),color=style.primaryText)
                                    if(applicable.isEmpty())Text(stringResource(R.string.backup_protection_basic_empty),color=style.secondaryText)
                                    applicable.forEach{key->
                                        val label=when(key){
                                            "themeMode"->R.string.backup_protection_basic_theme
                                            "bookshelfLayout"->R.string.backup_protection_basic_layout
                                            "bookshelfSort"->R.string.backup_protection_basic_sort
                                            "hideStatusBar"->R.string.backup_protection_basic_status
                                            "hideNavigationBar"->R.string.backup_protection_basic_navigation
                                            "shareLayout"->R.string.backup_protection_basic_shared_layout
                                            else->null
                                        }
                                        label?.let{Text(stringResource(it),color=style.primaryText)}
                                    }
                                }
                            },actions={
                                LegadoMiuixActionButton(stringResource(R.string.cancel),palette,onClick={dismissAllowingStateLoss()},
                                    modifier=Modifier.testTag("restore-cancel"),minHeight=48.dp)
                                if(!prepared.playbackActive&&applicable.isNotEmpty()) LegadoMiuixActionButton(stringResource(R.string.backup_protection_restore_basic),palette,
                                    primary=true,minHeight=48.dp,modifier=Modifier.testTag("restore-approve-basic"),onClick={
                                        val callback=onConfirm ?: return@LegadoMiuixActionButton
                                        if(consumed)return@LegadoMiuixActionButton
                                        consumed=true;onConfirm=null;onDiscard=null
                                        dismissAllowingStateLoss();callback(emptySet())
                                    })
                            })
                        return@LegadoComposeTheme
                    }
                    val rows=prepared.preview.rows
                    val sourceEligible=remember(rows){rows.filter{it.state==RestoreSourceApproval.State.APPROVAL}.map{it.token}.toSet()}
                    val aiEligible=prepared.aiPrivate.present && prepared.aiPrivate.valid
                    val execEligible=prepared.executable.executablePresent&&prepared.executable.executableValid
                    val continuation=prepared.isContinuation
                    // Exact backend dependency, never a guessed/automatic selection.
                    val runtimeNeedsDefinitions=continuation&&prepared.runtimeNeedsExecutableSelection
                    val runtimeEligible=prepared.executable.runtimePresent&&prepared.executable.runtimeValid&&
                        (!runtimeNeedsDefinitions||execEligible)
                    val extraSections=if(continuation)prepared.pendingSections else emptyList()
                    val extraEligible=extraSections.filter{it.available&&pendingSectionLabel(it.kind)!=null&&(!isPendingTypography(it.kind)||it.fieldName?.let(::pendingFieldLabel)!=null)}.map{it.token}.toSet()
                    val eligible=sourceEligible+(if(aiEligible)setOf(prepared.aiPrivate.token)else emptySet())+
                        (if(execEligible)setOf(prepared.executable.executableToken)else emptySet())+
                        (if(runtimeEligible)setOf(prepared.executable.runtimeToken)else emptySet())+extraEligible
                    val fontTokens=extraSections.filter{isPendingFont(it.kind)}.map{it.token}.toSet()
                    val typographyTokens=extraSections.filter{isPendingTypography(it.kind)}.map{it.token}.toSet()
                    val blockedByActivity=prepared.playbackActive||prepared.aiBusy
                    var selected by remember { mutableStateOf(emptySet<String>()) }
                    var expanded by remember { mutableStateOf(RestoreSourceApproval.Kind.entries.toSet()) }
                    val blocked=rows.count{it.state==RestoreSourceApproval.State.BLOCKED}
                    val matched=rows.count{it.state==RestoreSourceApproval.State.MATCHED}
                    AppDialogFrame(
                        title=stringResource(if(continuation)R.string.backup_pending_review_title else R.string.restore_preview_title),
                        scrollContent=false,
                        content={
                            // One bounded, genuinely scrollable body, including long explanations
                            // and source controls. The shared frame reserves its fixed actions.
                            LazyColumn(Modifier.fillMaxWidth().heightIn(max=520.dp).testTag("restore-preview-list"),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                                item("preview-explanation") {
                                    Text(stringResource(if(continuation)R.string.backup_pending_review_help else R.string.restore_preview_message),
                                        color=style.secondaryText,fontSize=14.sp)
                                }
                                item("preview-counts") {
                                    Text(if(continuation) stringResource(R.string.backup_pending_available,eligible.size)
                                        else stringResource(R.string.restore_preview_counts,matched,eligible.size,blocked),
                                        color=style.secondaryText,fontSize=13.sp)
                                }
                                if(continuation&&eligible.isEmpty()) item("preview-empty") {
                                    Text(stringResource(R.string.backup_pending_no_available),color=style.secondaryText,fontSize=13.sp)
                                }
                                if(prepared.pendingReview.isNotEmpty()) item("preview-pending") {
                                    Text(stringResource(R.string.backup_protection_pending_review,prepared.pendingReview.joinToString("、")),
                                        color=style.secondaryText,fontSize=13.sp)
                                }
                                if(prepared.preview.invalidSections.isNotEmpty()) item("preview-invalid") {
                                    Text(stringResource(R.string.restore_preview_invalid),color=style.secondaryText,fontSize=13.sp)
                                }
                                if(prepared.playbackActive) item("preview-playing") {
                                    Text(stringResource(R.string.restore_preview_playing),color=style.primaryText,fontSize=14.sp)
                                }
                                if(prepared.aiBusy) item("preview-ai-busy") {
                                    Text(stringResource(R.string.restore_preview_ai_busy),color=style.primaryText,fontSize=14.sp)
                                }
                                if(sourceEligible.isNotEmpty() && !blockedByActivity) item("source-controls") {
                                    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                                        LegadoMiuixActionButton(stringResource(if(selected.containsAll(sourceEligible))R.string.restore_preview_clear else R.string.restore_preview_select_all),
                                            palette,onClick={selected=if(selected.containsAll(sourceEligible)) selected-sourceEligible else selected+sourceEligible},
                                            modifier=Modifier.testTag("restore-select-all"),minHeight=48.dp)
                                        Text(stringResource(R.string.restore_preview_selected,selected.size),color=style.secondaryText,fontSize=13.sp)
                                    }
                                }
                                if(prepared.aiPrivate.present) item("private-ai") {
                                    if(aiEligible) {
                                        LegadoMiuixChoiceRow(stringResource(R.string.restore_preview_ai_private),
                                            prepared.aiPrivate.token in selected,palette,
                                            onClick={val token=prepared.aiPrivate.token
                                                selected=if(token in selected)selected-token else selected+token},
                                            description=stringResource(if(prepared.aiPrivate.legacy)
                                                R.string.restore_preview_ai_legacy else R.string.restore_preview_ai_private_details),
                                            minHeight=48.dp,textAlign=TextAlign.Start,
                                            modifier=Modifier.testTag("restore-ai-private"),enabled=!blockedByActivity)
                                    } else Text(stringResource(R.string.restore_preview_ai_invalid),
                                        color=style.secondaryText,fontSize=13.sp)
                                }
                                if(prepared.executable.executablePresent) item("executable-rules"){
                                    if(execEligible) LegadoMiuixChoiceRow(stringResource(R.string.restore_preview_executable),
                                        prepared.executable.executableToken in selected,palette,
                                        onClick={val token=prepared.executable.executableToken
                                            selected=if(token in selected){
                                                if(runtimeNeedsDefinitions)selected-token-prepared.executable.runtimeToken else selected-token
                                            }else selected+token},
                                        description=stringResource(if(prepared.executable.executableLegacy)
                                            R.string.restore_preview_executable_legacy else R.string.restore_preview_executable_details),
                                        minHeight=48.dp,textAlign=TextAlign.Start,
                                        modifier=Modifier.testTag("restore-executable"),enabled=!blockedByActivity)
                                    else Text(stringResource(R.string.restore_preview_executable_invalid),color=style.secondaryText,fontSize=13.sp)
                                }
                                if(prepared.executable.runtimePresent) item("source-runtime"){
                                    if(runtimeEligible) LegadoMiuixChoiceRow(stringResource(R.string.restore_preview_runtime),
                                        prepared.executable.runtimeToken in selected,palette,
                                        onClick={val token=prepared.executable.runtimeToken
                                            selected=if(token in selected)selected-token else selected+token},
                                        description=stringResource(when{
                                            runtimeNeedsDefinitions&&prepared.executable.executableToken !in selected->R.string.backup_pending_runtime_requires_definitions
                                            prepared.executable.runtimeLegacy->R.string.restore_preview_runtime_legacy
                                            else->R.string.restore_preview_runtime_details
                                        }),
                                        minHeight=48.dp,textAlign=TextAlign.Start,
                                        modifier=Modifier.testTag("restore-runtime"),enabled=!blockedByActivity&&
                                            (!runtimeNeedsDefinitions||prepared.executable.executableToken in selected))
                                    else Text(stringResource(R.string.restore_preview_runtime_invalid),color=style.secondaryText,fontSize=13.sp)
                                }
                                if(continuation&&extraSections.isNotEmpty())item("pending-more-heading"){
                                    Text(stringResource(R.string.backup_pending_independent_sections),
                                        color=style.primaryText,fontSize=14.sp)
                                    if(fontTokens.isNotEmpty()&&typographyTokens.isNotEmpty())
                                        Text(stringResource(R.string.backup_pending_font_style_separate),
                                            color=style.secondaryText,fontSize=13.sp)
                                }
                                if(continuation)items(extraSections,key={it.token}){section->
                                    val label=pendingSectionLabel(section.kind)
                                    val conflictsWithSelection=when{
                                        section.token in fontTokens->selected.any{it in typographyTokens}
                                        section.token in typographyTokens->selected.any{it in fontTokens}
                                        else->false
                                    }
                                    val canChoose=section.token in extraEligible&&!blockedByActivity&&!conflictsWithSelection
                                    val groupTitle=stringResource(label?:R.string.backup_pending_section_unknown)
                                    // Cloud account labels are emitted only by the helper's
                                    // safeLabel (bounded characters/no credential matches).
                                    val fieldTitle=if(isPendingCloudAccount(section.kind))section.fieldName
                                        else section.fieldName?.let{pendingFieldLabel(it)?.let{res->stringResource(res)}}
                                    // Multi-row entries retain one distinct semantic target per field.
                                    // Unknown field names are not exposed as arbitrary archive text.
                                    val title=if(fieldTitle!=null)stringResource(R.string.backup_pending_field_title,groupTitle,fieldTitle) else groupTitle
                                    val explicitTitle=if(section.requiresOverwrite)stringResource(R.string.backup_pending_overwrite_field,title) else title
                                    val hasField=fieldTitle!=null
                                    val status=stringResource(when{
                                        conflictsWithSelection->R.string.backup_pending_font_style_separate
                                        section.token !in extraEligible->R.string.backup_pending_section_unavailable
                                        section.requiresOverwrite->R.string.backup_pending_overwrite_explicit
                                        else->R.string.backup_pending_section_explicit
                                    })
                                    val fieldSuffix=if(section.fieldName!=null) "-"+extraSections.indexOf(section) else ""
                                    Column(Modifier.fillMaxWidth()){
                                        LegadoMiuixChoiceRow(explicitTitle,section.token in selected,palette,
                                            onClick={
                                                if(canChoose)selected=if(section.token in selected)selected-section.token else selected+section.token
                                            },
                                            description=if(hasField||!canChoose)null else status,
                                            minHeight=48.dp,textAlign=TextAlign.Start,enabled=canChoose,
                                            modifier=Modifier.testTag("restore-pending-"+section.kind.name+fieldSuffix))
                                        if(hasField){
                                            // Native ChoiceRow truncates description to one line;
                                            // old/new values and overwrite consequence must remain readable at narrow widths.
                                            Text(stringResource(R.string.backup_pending_field_values,
                                                section.currentValue?:stringResource(R.string.backup_pending_value_unknown),
                                                section.sourceValue?:stringResource(R.string.backup_pending_value_unknown)),
                                                color=style.secondaryText,fontSize=13.sp,
                                                modifier=Modifier.padding(horizontal=13.dp,vertical=3.dp))
                                        }
                                        if(section.kind==Restore.PendingSectionKind.ROLE_CACHE){
                                            Text(stringResource(R.string.backup_pending_role_cache_queue),
                                                color=style.secondaryText,fontSize=13.sp,
                                                modifier=Modifier.padding(horizontal=13.dp,vertical=3.dp))
                                            section.sourceValue?.let{Text(it,color=style.secondaryText,fontSize=12.sp,
                                                modifier=Modifier.padding(horizontal=13.dp,vertical=2.dp))}
                                            section.currentValue?.let{Text(it,color=style.secondaryText,fontSize=12.sp,
                                                modifier=Modifier.padding(horizontal=13.dp,vertical=2.dp))}
                                        }
                                        if(isPendingCloudAccount(section.kind)){
                                            Text(stringResource(R.string.backup_pending_cloud_account_help),
                                                color=style.secondaryText,fontSize=13.sp,
                                                modifier=Modifier.padding(horizontal=13.dp,vertical=3.dp))
                                        }
                                        if(section.kind==Restore.PendingSectionKind.BGM_ASSETS){
                                            Text(stringResource(R.string.backup_pending_bgm_assets_help),
                                                color=style.secondaryText,fontSize=13.sp,
                                                modifier=Modifier.padding(horizontal=13.dp,vertical=3.dp))
                                            section.sourceValue?.let{Text(it,color=style.secondaryText,fontSize=12.sp,
                                                modifier=Modifier.padding(horizontal=13.dp,vertical=2.dp))}
                                            section.currentValue?.let{Text(it,color=style.secondaryText,fontSize=12.sp,
                                                modifier=Modifier.padding(horizontal=13.dp,vertical=2.dp))}
                                        }
                                        if(hasField||!canChoose)Text(status,color=style.secondaryText,fontSize=12.sp,
                                            modifier=Modifier.padding(horizontal=13.dp,vertical=2.dp))
                                    }
                                }
                                RestoreSourceApproval.Kind.entries.forEach { kind ->
                                    val group=rows.filter{it.kind==kind}
                                    if(group.isEmpty()) return@forEach
                                    item("header-${kind.name}") {
                                        val title=stringResource(when(kind){
                                            RestoreSourceApproval.Kind.HTTP->R.string.restore_preview_http
                                            RestoreSourceApproval.Kind.BOOK->R.string.restore_preview_book
                                            RestoreSourceApproval.Kind.RSS->R.string.restore_preview_rss
                                        })
                                        LegadoMiuixChoiceRow(
                                            text=stringResource(R.string.restore_preview_group,title,group.size),
                                            selected=kind in expanded,palette=palette,
                                            onClick={expanded=if(kind in expanded) expanded-kind else expanded+kind},
                                            textAlign=TextAlign.Start,minHeight=48.dp,
                                            showSelectedMark=true
                                        )
                                    }
                                    if(kind in expanded) items(group,key={it.token}) { row ->
                                        val status=stringResource(when(row.state){
                                            RestoreSourceApproval.State.MATCHED->R.string.restore_preview_matched
                                            RestoreSourceApproval.State.BLOCKED->R.string.restore_preview_blocked
                                            RestoreSourceApproval.State.APPROVAL->if(row.collision) R.string.restore_preview_collision else R.string.restore_preview_new
                                        })
                                        val description=listOfNotNull(row.host.takeIf{it.isNotBlank()},row.oldHttpId?.let{"ID $it"},status).joinToString(" · ")
                                        if(row.state==RestoreSourceApproval.State.APPROVAL) {
                                            LegadoMiuixChoiceRow(row.title,row.token in selected,palette,
                                                onClick={selected=if(row.token in selected) selected-row.token else selected+row.token},
                                                description=description,minHeight=48.dp,textAlign=TextAlign.Start,
                                                modifier=Modifier.testTag("restore-source-${row.token}"),enabled=!blockedByActivity)
                                        } else {
                                            // Readable noninteractive status, not a faded selectable control.
                                            Column(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=6.dp)) {
                                                Text(row.title,color=style.primaryText,fontSize=14.sp)
                                                Text(description,color=style.secondaryText,fontSize=12.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        },
                        actions={
                            LegadoMiuixActionButton(stringResource(R.string.cancel),palette,onClick={dismissAllowingStateLoss()},modifier=Modifier.testTag("restore-cancel"),minHeight=48.dp)
                            if(!blockedByActivity&&(!continuation||selected.any{it in eligible})) {
                                LegadoMiuixActionButton(
                                    stringResource(if(continuation)R.string.backup_pending_apply_selected
                                        else if(selected.isEmpty()) R.string.restore_preview_safe_only else R.string.restore_preview_apply_selected),
                                    palette,primary=true,minHeight=48.dp,
                                    modifier=Modifier.testTag(if(continuation)"restore-approve-pending" else "restore-approve"),onClick={
                                        val callback=onConfirm ?: return@LegadoMiuixActionButton
                                        if(consumed) return@LegadoMiuixActionButton
                                        val approved=selected.intersect(eligible)
                                        if(continuation&&approved.isEmpty())return@LegadoMiuixActionButton
                                        if(approved.any{it in fontTokens}&&approved.any{it in typographyTokens})return@LegadoMiuixActionButton
                                        consumed=true; onConfirm=null;onDiscard=null
                                        dismissAllowingStateLoss()
                                        callback(approved)
                                    })
                            }
                        }
                    )
                }
            }
        }
    }

    override fun onDismiss(dialog:DialogInterface) {
        if(!consumed){consumed=true;onDiscard?.invoke()}
        onDiscard=null;onConfirm=null
        super.onDismiss(dialog)
    }

    companion object {
        fun create(value:Restore.PreparedRestore,confirm:(Set<String>)->Unit,discard:()->Unit)=
            BackupRestorePreviewDialog().apply {
                this.value=value;onConfirm=confirm;onDiscard=discard
            }
    }
}

/** Only known actual A sections receive an enabled user-facing action. */
private fun pendingSectionLabel(kind:Restore.PendingSectionKind):Int?=when(kind){
    Restore.PendingSectionKind.AI_CATALOGUE->R.string.backup_pending_ai_catalogue
    Restore.PendingSectionKind.AI_ROUTES->R.string.backup_pending_ai_routes
    Restore.PendingSectionKind.KNOWLEDGE_REFERENCES->R.string.backup_pending_knowledge
    Restore.PendingSectionKind.ROLE_CACHE->R.string.backup_pending_role_cache
    Restore.PendingSectionKind.BGM_ASSETS->R.string.backup_pending_bgm_assets
    Restore.PendingSectionKind.CLOUD_S3_ACCOUNT->R.string.backup_pending_cloud_s3_account
    Restore.PendingSectionKind.CLOUD_LIBRARY_ACCOUNT->R.string.backup_pending_cloud_library_account
    Restore.PendingSectionKind.SAFE_READER_LAYOUT->R.string.backup_pending_reader
    Restore.PendingSectionKind.APPEARANCE_SHARED_TEXT->R.string.backup_pending_appearance_text
    Restore.PendingSectionKind.APPEARANCE_SHARED_EPUB->R.string.backup_pending_appearance_epub
    Restore.PendingSectionKind.TYPOGRAPHY_SHARED_TEXT->R.string.backup_pending_typography_text
    Restore.PendingSectionKind.TYPOGRAPHY_SHARED_EPUB->R.string.backup_pending_typography_epub
    else->null
}

private fun isPendingCloudAccount(kind:Restore.PendingSectionKind)=
    kind==Restore.PendingSectionKind.CLOUD_S3_ACCOUNT||kind==Restore.PendingSectionKind.CLOUD_LIBRARY_ACCOUNT

private fun isPendingFont(kind:Restore.PendingSectionKind)=
    kind==Restore.PendingSectionKind.APPEARANCE_SHARED_TEXT||kind==Restore.PendingSectionKind.APPEARANCE_SHARED_EPUB

private fun isPendingTypography(kind:Restore.PendingSectionKind)=
    kind==Restore.PendingSectionKind.TYPOGRAPHY_SHARED_TEXT||kind==Restore.PendingSectionKind.TYPOGRAPHY_SHARED_EPUB

/** Only the positive fields emitted by ProtectedSharedStyle; no paths or unknown archive keys. */
private fun pendingFieldLabel(name:String):Int?=when(name){
    "textSize"->R.string.backup_pending_field_text_size
    "lineSpacingExtra"->R.string.backup_pending_field_line_spacing_extra
    "paragraphSpacing"->R.string.backup_pending_field_paragraph_spacing
    "paperInkStrength"->R.string.backup_pending_field_paper_ink_strength
    "titleMode"->R.string.backup_pending_field_title_mode
    "titleSize"->R.string.backup_pending_field_title_size
    "titleTopSpacing"->R.string.backup_pending_field_title_top_spacing
    "titleBottomSpacing"->R.string.backup_pending_field_title_bottom_spacing
    "underlineMode"->R.string.backup_pending_field_underline_mode
    "paddingTop"->R.string.backup_pending_field_padding_top
    "paddingBottom"->R.string.backup_pending_field_padding_bottom
    "paddingLeft"->R.string.backup_pending_field_padding_left
    "paddingRight"->R.string.backup_pending_field_padding_right
    "headerPaddingTop"->R.string.backup_pending_field_header_padding_top
    "headerPaddingBottom"->R.string.backup_pending_field_header_padding_bottom
    "headerPaddingLeft"->R.string.backup_pending_field_header_padding_left
    "headerPaddingRight"->R.string.backup_pending_field_header_padding_right
    "footerPaddingTop"->R.string.backup_pending_field_footer_padding_top
    "footerPaddingBottom"->R.string.backup_pending_field_footer_padding_bottom
    "footerPaddingLeft"->R.string.backup_pending_field_footer_padding_left
    "footerPaddingRight"->R.string.backup_pending_field_footer_padding_right
    "tipColor"->R.string.backup_pending_field_tip_color
    "letterSpacing"->R.string.backup_pending_field_letter_spacing
    "underlineStrokeWidth"->R.string.backup_pending_field_underline_stroke_width
    "underlineDashLength"->R.string.backup_pending_field_underline_dash_length
    "paperEffect"->R.string.backup_pending_field_paper_effect
    "showHeaderLine"->R.string.backup_pending_field_show_header_line
    "showFooterLine"->R.string.backup_pending_field_show_footer_line
    "textBold"->R.string.backup_pending_field_text_bold
    "paragraphIndent"->R.string.backup_pending_field_paragraph_indent
    else->null
}
