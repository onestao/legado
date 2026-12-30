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
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import android.app.Dialog
import android.content.DialogInterface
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

/** One main-thread terminal decision. No permission is granted by preview or dismissal. */
internal class DialogTerminalActionGate(private var onRevoked: (() -> Unit)?) {
    private enum class State { OPEN, ACTION, REVOKED }
    private var state = State.OPEN

    fun claimAction(exactWindowShowing: Boolean = true): Boolean {
        if (!exactWindowShowing) {
            revoke()
            return false
        }
        if (state != State.OPEN) return false
        state = State.ACTION
        onRevoked = null
        return true
    }

    fun revoke() {
        if (state != State.OPEN) return
        state = State.REVOKED
        val notify = onRevoked
        onRevoked = null
        notify?.invoke()
    }
}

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

    // Deliberately not retained or serialized: a restored instance has no
    // old action authority, and only opted-in callers change terminal policy.
    private var terminalGate: DialogTerminalActionGate? = null
    private var terminalDialog: Dialog? = null

    internal fun installTerminalActionGate(onRevoked: () -> Unit) {
        check(terminalGate == null) { "Dialog terminal gate already installed" }
        terminalGate = DialogTerminalActionGate(onRevoked)
    }

    protected fun claimTerminalAction(): Boolean {
        val gate = terminalGate ?: return true
        val owner = terminalDialog
        // Android Dialog.cancel()/dismiss() may post listener messages; the
        // exact window is already hidden before those callbacks run.
        return gate.claimAction(owner != null && dialog === owner && owner.isShowing)
    }

    // Opt-in dialogs approve only explicitly claimed positive actions.
    protected fun allowsLegacyTerminalCallback(): Boolean = terminalGate == null

    override fun dismiss() {
        terminalGate?.revoke()
        super.dismiss()
    }

    override fun dismissNow() {
        terminalGate?.revoke()
        super.dismissNow()
    }

    override fun dismissAllowingStateLoss() {
        terminalGate?.revoke()
        super.dismissAllowingStateLoss()
    }

    override fun onCancel(dialog: DialogInterface) {
        terminalGate?.revoke()
        super.onCancel(dialog)
    }

    override fun onDismiss(dialog: DialogInterface) {
        terminalGate?.revoke()
        super.onDismiss(dialog)
    }


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, if (AppConfig.isEInkMode) 0 else dialogTheme)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        return super.onCreateDialog(savedInstanceState).apply {
            val owner = this
            if (terminalGate != null) terminalDialog = owner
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
                dismissPreview?.apply(preview.progress, preview.edge)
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
                        if (motionAllowed()) {
                            dismissPreview?.animateRestore()
                        } else {
                            publish()
                        }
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
                        heldPreview?.stopAnimation()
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
        terminalGate?.revoke()
        terminalDialog = null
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
        private val translationX = content.translationX
        private val dim = window.attributes.dimAmount
        private val dims = (window.attributes.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0
        private var progress = 0f
        private var edge = PredictiveBackEdge.NONE
        private var returnAnimation: ValueAnimator? = null

        fun apply(progress: Float, edge: PredictiveBackEdge) {
            stopAnimation()
            this.edge = edge
            render(progress)
        }

        private fun render(value: Float) {
            progress = value.coerceIn(0f, 1f)
            val remaining = 1f - progress
            // Reveal the *existing* host geometrically instead of blending its
            // glyphs with the outgoing dialog's glyphs. Keep the content solid
            // until the final third; reduce the platform dim much earlier.
            val scale = 1f - .25f * progress
            content.scaleX = scaleX * scale
            content.scaleY = scaleY * scale
            val direction = when (edge) {
                PredictiveBackEdge.LEFT -> 1f
                PredictiveBackEdge.RIGHT -> -1f
                PredictiveBackEdge.NONE -> 0f
            }
            // Travel into the gesture using only the room created by shrinking
            // this view inside its own window, rather than clipping the panel
            // at the decor boundary or repositioning the window.
            val room = minOf(content.pivotX, content.width - content.pivotX)
                .coerceAtLeast(0f) * abs(scaleX) * (1f - scale)
            content.translationX = translationX + direction * room * .85f
            content.alpha = alpha * (remaining / .35f).coerceIn(0f, 1f)
            if (dims) window.setDimAmount(dim * remaining * remaining * remaining)
        }

        fun animateRestore() {
            stopAnimation()
            if (progress == 0f) {
                restore()
                return
            }
            // An interrupted return is owned by this same preview: the next
            // native gesture, lifecycle teardown or commit cancels it before
            // touching the original transforms.
            returnAnimation = ValueAnimator.ofFloat(progress, 0f).apply {
                duration = 180
                interpolator = DecelerateInterpolator()
                addUpdateListener { render(it.animatedValue as Float) }
                start()
            }
        }

        fun stopAnimation() {
            returnAnimation?.cancel()
            returnAnimation = null
        }

        fun restore() {
            stopAnimation()
            progress = 0f
            content.alpha = alpha
            content.scaleX = scaleX
            content.scaleY = scaleY
            content.translationX = translationX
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
