package io.legado.app.ui.config

import android.app.Dialog
import android.content.DialogInterface
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.legado.app.R
import io.legado.app.help.storage.BackupProtection
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.rememberUiDesignSettings
import io.legado.app.ui.widget.compose.*
import top.yukonga.miuix.kmp.basic.TextField as MiuixTextField

/** A one-use, in-memory password prompt. Nothing secret is put in arguments,
 * saved state, autofill or logs. The recipient owns and must close the result. */
internal class BackupPasswordDialog : ComposeDialogFragment() {
    override val dialogSize=AppDialogSize.Form
    enum class Mode { NEW, MANUAL, ARCHIVE, LEGACY }
    class Input(val password:CharArray,val confirmation:CharArray?=null):java.io.Closeable {
        override fun close(){password.fill('\u0000');confirmation?.fill('\u0000')}
    }
    private var mode:Mode?=null
    private var rejected=false
    private var callback:((Input?)->Unit)?=null
    private var consumed=false

    override fun onCreateDialog(savedInstanceState:Bundle?):Dialog =
        super.onCreateDialog(savedInstanceState).also{
            it.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }

    override fun onStart(){
        super.onStart()
        dialog?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    override fun onCreateView(inflater:LayoutInflater,container:ViewGroup?,savedInstanceState:Bundle?):View {
        val actual=mode ?: return View(requireContext()).apply{post{dismissAllowingStateLoss()}}
        return ComposeView(requireContext()).apply {
            if(Build.VERSION.SDK_INT>=26) importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            isSaveFromParentEnabled=false
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                LegadoComposeTheme {
                    val style=rememberAppDialogStyle()
                    val palette=style.toMiuixPalette()
                    // Deliberately transient, not rememberSaveable or EditText view state.
                    var first by remember{mutableStateOf("")}
                    var second by remember{mutableStateOf("")}
                    var generatedVisible by remember{mutableStateOf(false)}
                    var generatedSaved by remember{mutableStateOf(false)}
                    var invalid by remember{mutableStateOf(false)}
                    var firstTooLong by remember{mutableStateOf(false)}
                    var secondTooLong by remember{mutableStateOf(false)}
                    DisposableEffect(Unit){onDispose{first="";second="";generatedVisible=false}}
                    AppDialogFrame(
                        title=stringResource(when(actual){
                            Mode.NEW->R.string.backup_protection_new
                            Mode.MANUAL->R.string.backup_protection_once
                            Mode.ARCHIVE->R.string.backup_protection_unlock
                            Mode.LEGACY->R.string.backup_protection_legacy_password
                        }),
                        message=stringResource(when{
                            actual==Mode.NEW->R.string.backup_auto_new_help
                            actual==Mode.MANUAL->R.string.backup_protection_once_help
                            actual==Mode.LEGACY->R.string.backup_protection_legacy_password_help
                            rejected->R.string.backup_protection_wrong_password
                            else->R.string.backup_protection_unlock_help
                        }),
                        content={
                            Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
                                if(actual==Mode.NEW||actual==Mode.MANUAL){
                                    LegadoMiuixActionButton(stringResource(R.string.backup_auto_generate),palette,onClick={
                                        val generated=BackupProtection.generatePassphrase()
                                        try{
                                            first=String(generated);second=first
                                            firstTooLong=false;secondTooLong=false;invalid=false;generatedVisible=true;generatedSaved=false
                                        }finally{generated.fill('\u0000')}
                                    },modifier=Modifier.testTag("backup-password-generate"))
                                    if(generatedVisible){
                                        Text(first,color=style.primaryText)
                                        Text(stringResource(R.string.backup_auto_generated_save),color=style.primaryText)
                                        if(!generatedSaved)LegadoMiuixActionButton(stringResource(R.string.backup_auto_generated_saved),palette,onClick={generatedSaved=true},modifier=Modifier.testTag("backup-password-generated-saved"))
                                    }
                                }
                                PasswordField(first,{generatedVisible=false;firstTooLong=it.length>4096;first=if(firstTooLong)"" else it;invalid=false},
                                    stringResource(R.string.backup_protection_password),"backup-password")
                                if(actual==Mode.NEW||actual==Mode.MANUAL) PasswordField(second,
                                    {generatedVisible=false;secondTooLong=it.length>4096;second=if(secondTooLong)"" else it;invalid=false},
                                    stringResource(R.string.backup_protection_confirm_password),"backup-confirm-password")
                                if(firstTooLong||secondTooLong)Text(stringResource(R.string.backup_protection_password_too_long),color=style.primaryText)
                                else if(invalid) Text(stringResource(if(actual==Mode.NEW||actual==Mode.MANUAL)R.string.backup_protection_password_invalid
                                    else R.string.backup_protection_password_required),color=style.primaryText)
                            }
                        },
                        actions={
                            LegadoMiuixActionButton(stringResource(R.string.cancel),palette,onClick={dismissAllowingStateLoss()},modifier=Modifier.testTag("backup-password-cancel"))
                            LegadoMiuixActionButton(stringResource(R.string.ok),palette,primary=true,onClick={
                                if(firstTooLong||secondTooLong||(generatedVisible&&!generatedSaved))return@LegadoMiuixActionButton
                                val input=Input(first.toCharArray(),if(actual==Mode.NEW||actual==Mode.MANUAL)second.toCharArray() else null)
                                val valid=when(actual){
                                    Mode.NEW,Mode.MANUAL->BackupProtection.eligible(input.password)&&input.password.contentEquals(checkNotNull(input.confirmation))
                                    Mode.ARCHIVE->input.password.isNotEmpty()
                                    Mode.LEGACY->true
                                }
                                if(!valid){input.close();invalid=true;return@LegadoMiuixActionButton}
                                val deliver=callback
                                if(consumed||deliver==null){input.close();return@LegadoMiuixActionButton}
                                consumed=true;callback=null;first="";second="";generatedVisible=false
                                dismissAllowingStateLoss()
                                deliver(input)
                            },modifier=Modifier.testTag("backup-password-confirm"))
                        }
                    )
                }
            }
        }
    }

    override fun onDismiss(dialog:DialogInterface) {
        if(!consumed){consumed=true;callback?.invoke(null)}
        callback=null
        super.onDismiss(dialog)
    }

    companion object {
        fun create(mode:Mode,rejected:Boolean=false,callback:(Input?)->Unit)=BackupPasswordDialog().apply {
            this.mode=mode;this.rejected=rejected;this.callback=callback
        }
    }
}

@Composable
private fun PasswordField(value:String,change:(String)->Unit,label:String,tag:String) {
    val style=rememberAppDialogStyle()
    val modifier=Modifier.fillMaxWidth().testTag(tag)
    val keyboard=KeyboardOptions(keyboardType=KeyboardType.Password)
    val transformation=PasswordVisualTransformation()
    if(rememberUiDesignSettings().engine==UiDesignEngine.MIUIX){
        MiuixTextField(value=value,onValueChange=change,modifier=modifier,label=label,
            singleLine=true,minLines=1,maxLines=1,keyboardOptions=keyboard,visualTransformation=transformation,
            backgroundColor=style.fieldSurface,labelColor=style.secondaryText,borderColor=style.accent,
            cornerRadius=style.actionRadius,textStyle=LocalTextStyle.current.copy(color=style.primaryText))
    }else{
        OutlinedTextField(value=value,onValueChange=change,modifier=modifier,label={Text(label)},
            singleLine=true,keyboardOptions=keyboard,visualTransformation=transformation,
            shape=RoundedCornerShape(style.actionRadius),colors=OutlinedTextFieldDefaults.colors(
                focusedTextColor=style.primaryText,unfocusedTextColor=style.primaryText,
                focusedContainerColor=style.fieldSurface,unfocusedContainerColor=style.fieldSurface,
                focusedBorderColor=style.accent,unfocusedBorderColor=style.stroke,
                focusedLabelColor=style.accent,unfocusedLabelColor=style.secondaryText))
    }
}
