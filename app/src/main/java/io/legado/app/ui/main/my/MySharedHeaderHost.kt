package io.legado.app.ui.main.my

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy

/** Exactly one child of the actual authored header anchor; its composition is
 * a child of the *real body* parent context, never a duplicate theme/recomposer.
 * A changed parent context is not safe to reuse and must fail readiness. */
internal class MySharedHeaderHost<T : Any>(
    private val anchor: FrameLayout,
    private val viewId: Int,
    private val content: @Composable (T, Boolean) -> Unit,
    private val firstCommit: (ComposeView) -> Unit
) {
    private var parent: CompositionContext? = null
    private val frame = mutableStateOf<T?>(null)
    private val materialOwned = mutableStateOf(false)
    var view: ComposeView? = null
        private set
    var committed = false
        private set
    private var rejected = false
    private var retired = false

    /** Invoked only from the real body's successful SideEffect. */
    fun publish(context: CompositionContext, value: T): Boolean {
        if (retired || rejected) return false
        if (parent != null && parent !== context) {
            rejected = true
            return false
        }
        frame.value = value
        if (view != null) return true
        parent = context
        check(anchor.childCount == 0)
        val actual = ComposeView(anchor.context).apply {
            id = viewId
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setParentCompositionContext(context)
        }
        view = actual
        anchor.addView(actual)
        // The actual parent context was set before first content.
        actual.setContent {
            val current = frame.value ?: return@setContent
            content(current, materialOwned.value)
            SideEffect {
                if (view === actual && !retired && !rejected && !committed) {
                    committed = true
                    firstCommit(actual)
                }
            }
        }
        return true
    }

    fun setMaterialOwned(owned: Boolean) {
        if (!retired) materialOwned.value = owned
    }

    /** First-draw proof is for the original authored anchor. D2 may adopt only
     * after this succeeds; its transferred geometry has separate proofs. */
    fun isMeasured(): Boolean {
        val actual = view ?: return false
        return committed && !rejected && actual.parent === anchor && anchor.childCount == 1 &&
            anchor.isLaidOut && !anchor.isLayoutRequested && actual.isLaidOut && !actual.isLayoutRequested &&
            anchor.width > 0 && anchor.height > 0 && actual.left == 0 && actual.top == 0 &&
            actual.width == anchor.width && actual.height == anchor.height
    }

    /** The caller closes D2 registration first to synchronously restore
     * adopted ownership; then retire child before disposing the parent body. */
    fun retire() {
        if (retired) return
        retired = true
        val actual = view
        view = null
        committed = false
        if (actual != null) {
            (actual.parent as? ViewGroup)?.removeView(actual)
            actual.disposeComposition()
            actual.setParentCompositionContext(null)
        }
        parent = null
        frame.value = null
        materialOwned.value = false
    }
}

/** The centralized native draw owner supplies remaining actual deferrals.
 * Choose fallback early enough to leave one real traversal for C2 measure.
 * There is no fabricated readiness or indefinitely blocking callback. */
internal enum class MyFirstDrawDecision { READY, DEFER_SPLIT, FALLBACK_TO_COMBINED, DEFER_COMBINED, EXHAUSTED }

internal fun myFirstDrawDecision(
    split: Boolean, actualReady: Boolean, remainingDeferrals: Int
): MyFirstDrawDecision = when {
    actualReady -> MyFirstDrawDecision.READY
    split && remainingDeferrals <= 1 -> MyFirstDrawDecision.FALLBACK_TO_COMBINED
    split -> MyFirstDrawDecision.DEFER_SPLIT
    remainingDeferrals > 0 -> MyFirstDrawDecision.DEFER_COMBINED
    else -> MyFirstDrawDecision.EXHAUSTED
}
