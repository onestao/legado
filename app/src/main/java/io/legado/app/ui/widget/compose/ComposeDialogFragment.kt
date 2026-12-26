package io.legado.app.ui.widget.compose

import android.animation.ValueAnimator
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.app.Dialog
import androidx.activity.BackEventCompat
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.DialogFragment
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.utils.dpToPx
import io.legado.app.utils.LogUtils
import io.legado.app.utils.setBackgroundKeepPadding
import io.legado.app.utils.setLayout
import io.legado.app.utils.windowSize
import splitties.systemservices.windowManager

abstract class ComposeDialogFragment : DialogFragment() {

    protected open val dialogTheme: Int = R.style.Theme_Legado_ComposeDialog_Center
    protected open val dialogWidth: Int = ViewGroup.LayoutParams.MATCH_PARENT
    protected open val dialogHeight: Int = ViewGroup.LayoutParams.WRAP_CONTENT
    protected open val dialogSize: AppDialogSize? = null
    protected open val widthFraction: Float? get() = dialogSize?.widthFraction
    protected open val maxWidthDp: Int? get() = dialogSize?.maxWidthDp
    protected open val dialogGravity: Int = Gravity.CENTER
    protected open val dialogWindowAnimations: Int = R.style.AnimDialogCenter

    // Opt in only for a simple cancelable modal without nested navigation or
    // unsaved work. Existing dialogs retain exactly their terminal policy.
    protected open val predictiveDismissPreview: Boolean = false
    private var dismissPreview: DialogDismissPreview? = null
    private var dismissGesture: PredictiveBackGestureSession? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, if (AppConfig.isEInkMode) 0 else dialogTheme)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        return super.onCreateDialog(savedInstanceState).apply {
            val owner = this
            val session = PredictiveBackGestureSession()
            dismissGesture = session
            fun eligible() = dialog === owner && dismissGesture === session && owner.isShowing && isCancelable
            fun motionAllowed() = predictiveDismissPreview && Build.VERSION.SDK_INT >= 34 &&
                !AppConfig.isEInkMode && ValueAnimator.areAnimatorsEnabled()
            fun publish() {
                if (dialog !== owner || dismissGesture !== session) return
                val preview = session.preview
                if (!preview.active) {
                    dismissPreview?.restore()
                    dismissPreview = null
                    return
                }
                if (dismissPreview == null) {
                    val content = view?.takeIf { it.isAttachedToWindow && it.isShown } ?: return
                    val window = owner.window ?: return
                    dismissPreview = DialogDismissPreview(content, window)
                }
                dismissPreview?.apply(preview.progress)
            }
            fun edge(event: BackEventCompat) = when (event.swipeEdge) {
                BackEventCompat.EDGE_LEFT -> PredictiveBackEdge.LEFT
                BackEventCompat.EDGE_RIGHT -> PredictiveBackEdge.RIGHT
                else -> PredictiveBackEdge.NONE
            }
            (this as? ComponentDialog)?.onBackPressedDispatcher?.addCallback(
                this@ComposeDialogFragment,
                object : OnBackPressedCallback(true) {
                    override fun handleOnBackStarted(backEvent: BackEventCompat) {
                        if (!predictiveDismissPreview || Build.VERSION.SDK_INT < 34) return
                        session.started(owner, eligible(), motionAllowed(), backEvent.progress, edge(backEvent))
                        publish()
                    }
                    override fun handleOnBackProgressed(backEvent: BackEventCompat) {
                        if (!predictiveDismissPreview || Build.VERSION.SDK_INT < 34) return
                        session.progressed(owner, eligible(), motionAllowed(), backEvent.progress, edge(backEvent))
                        publish()
                    }
                    override fun handleOnBackCancelled() {
                        if (!predictiveDismissPreview) return
                        session.cancelled()
                        publish()
                    }
                    override fun handleOnBackPressed() {
                        if (!predictiveDismissPreview) {
                            handleDialogBack()
                            return
                        }
                        val commit = session.pressed(owner, eligible())
                        if (!commit) {
                            publish()
                            return
                        }
                        // A committed dismissal removes this exact window.
                        // Do not republish its full alpha/dim before removal.
                        // Transfer the held preview out of lifecycle cleanup
                        // during the synchronous dismissal; restore only if
                        // the existing terminal action leaves it showing.
                        val heldPreview = dismissPreview
                        dismissPreview = null
                        try {
                            handleDialogBack()
                        } finally {
                            if (owner.isShowing) heldPreview?.restore()
                        }
                    }
                }
            )
            setOnKeyListener { _, keyCode, event ->
                keyCode == KeyEvent.KEYCODE_BACK &&
                        event.action == KeyEvent.ACTION_UP &&
                        (!predictiveDismissPreview || dialog === owner) &&
                        handleDialogBack()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.let { window ->
            val attr = window.attributes
            attr.gravity = dialogGravity
            if (AppConfig.isEInkMode) {
                attr.dimAmount = 0f
                attr.windowAnimations = 0
                window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            } else {
                attr.windowAnimations = dialogWindowAnimations
            }
            window.attributes = attr
            window.setBackgroundDrawableResource(R.color.transparent)
            window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS)
            if (AppConfig.isEInkMode) {
                window.decorView.setBackgroundKeepPadding(R.color.transparent)
            }
        }
        if (AppConfig.isEInkMode) {
            applyEInkDialogBorder()
        }
        val fraction = widthFraction
        val maxDp = maxWidthDp
        if (fraction != null || maxDp != null) {
            val dm = requireContext().windowManager.windowSize
            val target = (dm.widthPixels * (fraction ?: 1f)).toInt()
            val maxWidth = maxDp?.dpToPx() ?: target
            dialog?.window?.setLayout(minOf(target, maxWidth), dialogHeight)
        } else {
            setLayout(dialogWidth, dialogHeight)
        }
    }

    override fun onStop() {
        dismissGesture?.invalidate()
        dismissPreview?.restore()
        dismissPreview = null
        super.onStop()
    }

    override fun onDestroyView() {
        dismissGesture?.invalidate()
        dismissGesture = null
        dismissPreview?.restore()
        dismissPreview = null
        super.onDestroyView()
    }

    private class DialogDismissPreview(private val content: View, private val window: Window) {
        private val alpha = content.alpha
        private val scaleX = content.scaleX
        private val scaleY = content.scaleY
        private val dim = window.attributes.dimAmount
        private val dims = (window.attributes.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0

        fun apply(progress: Float) {
            content.alpha = alpha * (1f - progress)
            content.scaleX = scaleX * (1f - .08f * progress)
            content.scaleY = scaleY * (1f - .08f * progress)
            if (dims) window.setDimAmount(dim * (1f - progress))
        }

        fun restore() {
            content.alpha = alpha
            content.scaleX = scaleX
            content.scaleY = scaleY
            if (dims) window.setDimAmount(dim)
        }
    }

    private fun handleDialogBack(): Boolean {
        if (isCancelable) {
            dismissAllowingStateLoss()
        }
        return true
    }

    private fun applyEInkDialogBorder() {
        val contentView = view ?: return
        when (dialogGravity) {
            Gravity.TOP -> contentView.setBackgroundResource(R.drawable.bg_eink_border_bottom)
            Gravity.BOTTOM -> contentView.setBackgroundResource(R.drawable.bg_eink_border_top)
            else -> {
                val padding = 2.dpToPx()
                contentView.setPadding(padding, padding, padding, padding)
                contentView.setBackgroundResource(R.drawable.bg_eink_border_dialog)
            }
        }
    }

    override fun show(manager: androidx.fragment.app.FragmentManager, tag: String?) {
        kotlin.runCatching {
            manager.beginTransaction().remove(this).commit()
            super.show(manager, tag)
        }.onFailure {
            LogUtils.e("ComposeDialogFragment", "show failed: ${it.stackTraceToString()}")
        }
    }
}
