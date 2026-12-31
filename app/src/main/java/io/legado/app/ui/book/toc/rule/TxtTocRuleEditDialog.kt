package io.legado.app.ui.book.toc.rule

import android.app.Application
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.viewModels
import io.legado.app.R
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import io.legado.app.ui.widget.compose.RouteHeader
import io.legado.app.ui.widget.compose.RouteHeaderAction
import io.legado.app.ui.widget.compose.RouteHeaderPlacement
import io.legado.app.ui.widget.compose.setLegadoContent
import io.legado.app.base.BaseDialogFragment
import io.legado.app.base.BaseViewModel
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.TxtTocRule
import io.legado.app.databinding.DialogTocRegexEditBinding
import io.legado.app.exception.NoStackTraceException
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.dialogSurfaceBackground
import io.legado.app.lib.theme.primaryColor
import io.legado.app.ui.widget.code.addJsPattern
import io.legado.app.ui.widget.code.addJsonPattern
import io.legado.app.utils.*
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException
import kotlin.toString

class TxtTocRuleEditDialog() : BaseDialogFragment(R.layout.dialog_toc_regex_edit, true) {

    constructor(id: Long?) : this() {
        id ?: return
        arguments = Bundle().apply {
            putLong("id", id)
        }
    }

    private val binding by viewBinding(DialogTocRegexEditBinding::bind)
    private val viewModel by viewModels<ViewModel>()
    private val callback get() = (parentFragment as? Callback) ?: activity as? Callback

    override fun onStart() {
        super.onStart()
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        binding.composeHeader.setBackgroundColor(primaryColor)
        binding.root.getChildAt(0)?.background = requireContext().dialogSurfaceBackground
        initMenu()
        viewModel.initData(arguments?.getLong("id")) {
            upRuleView(it)
        }
    }

    private fun initMenu() {
        binding.composeHeader.consumeWindowInsets = false
        binding.composeHeader.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.composeHeader.setLegadoContent {
            RouteHeader(
                title = stringResource(R.string.txt_toc_rule),
                onBack = {},
                // The old toolbar consumed its own blank title area. Keep
                // those taps inside the form, not on the outer dismiss Host.
                modifier = Modifier.pointerInput(Unit) {
                    awaitPointerEventScope { while (true) awaitPointerEvent() }
                },
                showBack = false,
                includeStatusBarInsets = false,
                backgroundOverride = Color.Transparent,
                actions = listOf(
                    RouteHeaderAction(id = R.id.menu_save, label = stringResource(R.string.action_save), icon = painterResource(R.drawable.ic_save), onClick = { dispatchHeaderAction(R.id.menu_save) }),
                    RouteHeaderAction(id = R.id.menu_copy_rule, label = stringResource(R.string.copy_rule), placement = RouteHeaderPlacement.NEVER, onClick = { dispatchHeaderAction(R.id.menu_copy_rule) }),
                    RouteHeaderAction(id = R.id.menu_paste_rule, label = stringResource(R.string.paste_rule), placement = RouteHeaderPlacement.NEVER, onClick = { dispatchHeaderAction(R.id.menu_paste_rule) }),
                ),
            )
        }
    }

    private fun dispatchHeaderAction(id: Int) {
        when (id) {
            R.id.menu_save -> {
                val tocRule = getRuleFromView()
                if (checkValid(tocRule)) {
                    callback?.saveTxtTocRule(tocRule)
                    dismissAllowingStateLoss()
                }
            }
            R.id.menu_copy_rule -> context?.sendToClip(GSON.toJson(getRuleFromView()))
            R.id.menu_paste_rule -> viewModel.pasteRule {
                upRuleView(it)
            }
        }
    }

    private fun checkValid(tocRule: TxtTocRule): Boolean {
        if (tocRule.name.isEmpty()) {
            toastOnUi("名称不能为空")
            return false
        }

        try {
            Pattern.compile(tocRule.rule, Pattern.MULTILINE)
        } catch (ex: PatternSyntaxException) {
            AppLog.put("正则语法错误或不支持(txt)：${ex.localizedMessage}", ex, true)
            return false
        }

        return true
    }

    private fun upRuleView(tocRule: TxtTocRule?) {
        binding.tvRuleName.setText(tocRule?.name)
        binding.tvRuleRegex.setText(tocRule?.rule)
        binding.tvRuleReplacement.apply{
            addJsonPattern()
            addJsPattern()
            setText(tocRule?.replacement)
        }
        binding.tvRuleExample.setText(tocRule?.example)
    }

    private fun getRuleFromView(): TxtTocRule {
        val tocRule = viewModel.tocRule ?: TxtTocRule().apply {
            viewModel.tocRule = this
        }
        binding.run {
            tocRule.name = tvRuleName.text.toString()
            tocRule.rule = tvRuleRegex.text.toString()
            tocRule.replacement = tvRuleReplacement.text.toString()
            tocRule.example = tvRuleExample.text.toString()
        }
        return tocRule
    }

    private fun isSame(): Boolean{
        val tocRule = viewModel.tocRule ?: return binding.tvRuleName.text.toString().isEmpty()
        return binding.run {
            tocRule.name == tvRuleName.text.toString() &&
            tocRule.rule == tvRuleRegex.text.toString() &&
            tocRule.replacement == tvRuleReplacement.text.toString() &&
            tocRule.example == tvRuleExample.text.toString()
        }
    }

    override fun dismiss() {
        if (!isSame()) {
            alert(R.string.exit) {
                setMessage(R.string.exit_no_save)
                positiveButton(R.string.yes)
                negativeButton(R.string.no) {
                    super.dismiss()
                }
            }
        } else {
            super.dismiss()
        }
    }

    class ViewModel(application: Application) : BaseViewModel(application) {

        var tocRule: TxtTocRule? = null

        fun initData(id: Long?, finally: (tocRule: TxtTocRule?) -> Unit) {
            if (tocRule != null) return
            execute {
                if (id == null) return@execute
                tocRule = appDb.txtTocRuleDao.get(id)
            }.onFinally {
                finally.invoke(tocRule)
            }
        }

        fun pasteRule(success: (TxtTocRule) -> Unit) {
            execute(context = Dispatchers.Main) {
                val text = context.getClipText()
                if (text.isNullOrBlank()) {
                    throw NoStackTraceException("剪贴板为空")
                }
                GSON.fromJsonObject<TxtTocRule>(text).getOrNull()
                    ?: throw NoStackTraceException("格式不对")
            }.onSuccess {
                success.invoke(it)
            }.onError {
                context.toastOnUi(it.localizedMessage ?: "Error")
                it.printOnDebug()
            }
        }

    }

    interface Callback {

        fun saveTxtTocRule(txtTocRule: TxtTocRule)

    }

}
