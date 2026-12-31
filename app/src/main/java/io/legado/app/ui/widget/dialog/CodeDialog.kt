package io.legado.app.ui.widget.dialog

import android.os.Bundle
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.ui.platform.ViewCompositionStrategy
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import android.view.View
import android.view.ViewGroup
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.databinding.DialogCodeViewBinding
import io.legado.app.help.IntentData
import io.legado.app.ui.widget.code.addJsPattern
import io.legado.app.ui.widget.code.addJsonPattern
import io.legado.app.ui.widget.code.addLegadoPattern
import io.legado.app.utils.disableEdit
import io.legado.app.utils.setLayout
import io.legado.app.utils.viewbindingdelegate.viewBinding

class CodeDialog() : BaseDialogFragment(R.layout.dialog_code_view) {

    constructor(code: String, disableEdit: Boolean = true, requestId: String? = null) : this() {
        arguments = Bundle().apply {
            putBoolean("disableEdit", disableEdit)
            putString("code", IntentData.put(code))
            putString("requestId", requestId)
        }
    }

    val binding by viewBinding(DialogCodeViewBinding::bind)

    override fun onStart() {
        super.onStart()
        setLayout(1f, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        val readOnly = arguments?.getBoolean("disableEdit") == true
        if (readOnly) binding.codeView.disableEdit()
        binding.composeHeader.consumeWindowInsets = false
        binding.composeHeader.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.composeHeader.setContent {
            LegadoComposeTheme {
                InlineOwnerHeader(
                    title = if (readOnly) "code view" else "code edit",
                    actions = codeDialogActions(readOnly),
                    onAction = ::onHeaderAction,
                    dialog = true,
                    onBack = { dismiss() },
                )
            }
        }
        binding.codeView.addLegadoPattern()
        binding.codeView.addJsonPattern()
        binding.codeView.addJsPattern()
        arguments?.getString("code")?.let {
            binding.codeView.text = IntentData.get(it)
        }
    }

    private fun onHeaderAction(id: Int) {
        if (id != R.id.menu_save || arguments?.getBoolean("disableEdit") == true) return
        binding.codeView.text?.toString()?.let { code ->
            val requestId = arguments?.getString("requestId")
            (parentFragment as? Callback)?.onCodeSave(code, requestId)
                ?: (activity as? Callback)?.onCodeSave(code, requestId)
        }
        dismiss()
    }

    interface Callback {

        fun onCodeSave(code: String, requestId: String?)

    }

}