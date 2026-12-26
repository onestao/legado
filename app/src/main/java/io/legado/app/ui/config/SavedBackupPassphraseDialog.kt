package io.legado.app.ui.config

import android.app.Dialog
import android.content.DialogInterface
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import io.legado.app.R
import io.legado.app.ui.widget.compose.*
import kotlinx.coroutines.delay

/** Owns only a short-lived, local, OS-authenticated reveal. No arguments, saved
 * state, selection, clipboard, autofill, screenshot or plaintext accessibility node. */
internal class SavedBackupPassphraseDialog : ComposeDialogFragment() {
    override val dialogSize=AppDialogSize.Form
    private var secret:CharArray?=null

    internal fun clearSecret(){secret?.fill('\u0000');secret=null}
    private fun takeText():String{
        val chars=secret?:return ""
        secret=null
        return try{String(chars)}finally{chars.fill('\u0000')}
    }

    override fun onCreateDialog(savedInstanceState:Bundle?):Dialog =
        super.onCreateDialog(savedInstanceState).also{
            it.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }

    override fun onStart(){
        super.onStart()
        dialog?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    override fun onCreateView(inflater:LayoutInflater,container:ViewGroup?,savedInstanceState:Bundle?):View {
        // A recreated fragment has no secret and is never allowed to reveal.
        if(secret==null)return View(requireContext()).apply{post{dismissAllowingStateLoss()}}
        return ComposeView(requireContext()).apply{
            if(Build.VERSION.SDK_INT>=26)importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            isSaveFromParentEnabled=false
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent{
                LegadoComposeTheme {
                    var visibleText by remember{mutableStateOf(takeText())}
                    DisposableEffect(Unit){onDispose{visibleText="";clearSecret()}}
                    LaunchedEffect(Unit){delay(30_000L);visibleText="";dismissAllowingStateLoss()}
                    val style=rememberAppDialogStyle()
                    val accessibilityLabel=stringResource(R.string.backup_reveal_hidden_accessibility)
                    AppDialogFrame(
                        title=stringResource(R.string.backup_reveal_title),
                        message=stringResource(R.string.backup_reveal_notice),
                        content={
                            Text(visibleText,color=style.primaryText,modifier=Modifier.clearAndSetSemantics{
                                contentDescription=accessibilityLabel
                            })
                        },
                        actions={
                            LegadoMiuixActionButton(stringResource(R.string.ok),style.toMiuixPalette(),primary=true,
                                onClick={visibleText="";dismissAllowingStateLoss()})
                        })
                }
            }
        }
    }

    override fun onStop(){
        clearSecret()
        dismissAllowingStateLoss()
        super.onStop()
    }

    override fun onDismiss(dialog:DialogInterface){
        clearSecret()
        super.onDismiss(dialog)
    }

    override fun onDestroyView(){
        clearSecret()
        super.onDestroyView()
    }

    companion object{
        /** Transfer ownership; caller must clear on failed presentation. */
        fun create(password:CharArray)=SavedBackupPassphraseDialog().apply{secret=password}
    }
}
