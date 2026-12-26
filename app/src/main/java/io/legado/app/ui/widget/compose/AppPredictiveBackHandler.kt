package io.legado.app.ui.widget.compose

import android.animation.ValueAnimator
import android.os.Build
import android.view.View
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.annotation.MainThread
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import io.legado.app.help.config.AppConfig

internal data class PredictiveBackTarget(
    val enabled: Boolean,
    val destinationKey: Any,
    val motionAllowed: Boolean
)

/**
 * An additive adapter for a screen that genuinely intercepts Back. For a
 * normal top-level activity/back-stack pop, do not install an enabled handler;
 * let Android animate and execute its native navigation.
 *
 * destinationKey must be the stable identity of the actual current navigation
 * destination/instance (not UI labels or transient progress). A destination
 * replacement invalidates an in-flight gesture instead of backing out of the
 * new destination. Consume preview only for visual transforms; all navigation,
 * confirmation and persistence stay in the existing onBack terminal action.
 *
 * Callers should choose one handler per logical interception level, with
 * enabled state derived from actual app-owned back-stack/overlay state.
 */
@Composable
internal fun AppPredictiveBackHandler(
    enabled: Boolean,
    destinationKey: Any,
    motionEnabled: Boolean = true,
    onBack: () -> Unit
): PredictiveBackPreview {
    val view = LocalView.current
    val latestEnabled by rememberUpdatedState(enabled)
    val latestDestination by rememberUpdatedState(destinationKey)
    val latestMotion by rememberUpdatedState(motionEnabled)
    val latestBack by rememberUpdatedState(onBack)
    val visual = remember(view) { mutableStateOf(PredictiveBackPreview.Idle) }
    val binding = remember(view) {
        AttachedPredictiveBackBinding(
            view = view,
            target = {
                PredictiveBackTarget(latestEnabled, latestDestination,
                    latestMotion && Build.VERSION.SDK_INT >= 34 &&
                        !AppConfig.isEInkMode && ValueAnimator.areAnimatorsEnabled())
            },
            onPreview = { visual.value = it },
            onCommit = { latestBack() }
        )
    }
    DisposableEffect(binding) {
        binding.attach()
        onDispose { binding.dispose() }
    }
    // Update eligibility without removing/re-adding the callback on every
    // recomposition: AndroidX dispatch ordering stays stable.
    SideEffect { binding.refresh() }
    return visual.value
}

/**
 * Native AndroidX Activity 1.11 bridge for the ACTUAL attached window owner.
 * No Activity/context cast or fallback behind a dialog/popup. With no owning
 * dispatcher the binding registers nothing. API34+ receives native progress;
 * legacy/button navigation uses handleOnBackPressed alone.
 */
internal class AttachedPredictiveBackBinding(
    private val view: View,
    private val target: () -> PredictiveBackTarget,
    private val onPreview: (PredictiveBackPreview) -> Unit,
    private val onCommit: () -> Unit
) {
    private var attachedListener = false
    private var disposed = false
    private var registeredOwner: OnBackPressedDispatcherOwner? = null
    private var registeredCallback: OnBackPressedCallback? = null
    private var lifecycleObserver: DefaultLifecycleObserver? = null
    private var gesture: PredictiveBackGestureSession? = null
    private var delivering = false

    private val listener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = refresh()
        override fun onViewDetachedFromWindow(v: View) = unregister()
    }

    @MainThread
    fun attach() {
        if (disposed || attachedListener) return
        attachedListener = true
        view.addOnAttachStateChangeListener(listener)
        refresh()
    }

    @MainThread
    fun refresh() {
        if (disposed || !attachedListener) return
        val owner = if (view.isAttachedToWindow) view.findViewTreeOnBackPressedDispatcherOwner() else null
        if (owner == null || owner.lifecycle.currentState == Lifecycle.State.DESTROYED) {
            unregister()
            return
        }
        if (registeredOwner === owner && registeredCallback != null) {
            refreshTarget(owner)
            return
        }
        unregister()
        val session = PredictiveBackGestureSession()
        val callback = object : OnBackPressedCallback(false) {
            override fun handleOnBackStarted(backEvent: BackEventCompat) {
                if (Build.VERSION.SDK_INT < 34 || !isCurrent(owner, this)) return
                val current = target()
                session.started(current.destinationKey, eligible(owner, current),
                    current.motionAllowed, backEvent.progress, edge(backEvent))
                publish(session)
            }

            override fun handleOnBackProgressed(backEvent: BackEventCompat) {
                if (Build.VERSION.SDK_INT < 34 || !isCurrent(owner, this)) return
                val current = target()
                session.progressed(current.destinationKey, eligible(owner, current),
                    current.motionAllowed, backEvent.progress, edge(backEvent))
                publish(session)
            }

            override fun handleOnBackCancelled() {
                // Cancellation can arrive while the lifecycle is stopping.
                // It is safe to clear only this still-registered session.
                if (!isRegistrationCurrent(owner, this)) return
                session.cancelled()
                publish(session)
            }

            override fun handleOnBackPressed() {
                if (!isCurrent(owner, this) || delivering) return
                val current = target()
                val commit = session.pressed(current.destinationKey, eligible(owner, current))
                // Reset all outgoing visual state BEFORE the existing back action.
                // Guard even a synchronous reentrant state observer.
                if (!commit) {
                    publish(session)
                    return
                }
                delivering = true
                try {
                    publish(session)
                    // Publishing a visual snapshot must never cause navigation
                    // itself. If it did invalidate the target, fail closed.
                    val latest = target()
                    if (isCurrent(owner, this) && eligible(owner, latest) &&
                        latest.destinationKey == current.destinationKey) onCommit()
                } finally {
                    delivering = false
                }
            }
        }
        registeredOwner = owner
        registeredCallback = callback
        gesture = session
        val observer = object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                if (registeredOwner === owner) refresh()
            }

            override fun onStop(owner: LifecycleOwner) {
                if (registeredOwner !== owner) return
                session.invalidate()
                publish(session)
                callback.isEnabled = false
            }

            override fun onDestroy(owner: LifecycleOwner) {
                if (registeredOwner === owner) unregister()
            }
        }
        lifecycleObserver = observer
        // OnBackPressedDispatcherOwner extends LifecycleOwner; never attach to
        // an unrelated activity lifecycle or use a context-based fallback.
        owner.onBackPressedDispatcher.addCallback(owner, callback)
        owner.lifecycle.addObserver(observer)
        refreshTarget(owner)
    }

    private fun eligible(owner: OnBackPressedDispatcherOwner, current: PredictiveBackTarget): Boolean =
        current.enabled && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    private fun isRegistrationCurrent(owner: OnBackPressedDispatcherOwner, callback: OnBackPressedCallback): Boolean =
        !disposed && view.isAttachedToWindow && registeredOwner === owner &&
            registeredCallback === callback && view.findViewTreeOnBackPressedDispatcherOwner() === owner

    private fun isCurrent(owner: OnBackPressedDispatcherOwner, callback: OnBackPressedCallback): Boolean =
        isRegistrationCurrent(owner, callback) && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    private fun refreshTarget(owner: OnBackPressedDispatcherOwner) {
        val current = target()
        val enabled = eligible(owner, current)
        gesture?.let {
            it.updateTarget(current.destinationKey, enabled,
                current.motionAllowed && Build.VERSION.SDK_INT >= 34)
            publish(it)
        }
        registeredCallback?.isEnabled = enabled
    }

    private fun publish(session: PredictiveBackGestureSession) = onPreview(session.preview)

    private fun unregister() {
        val owner = registeredOwner
        val callback = registeredCallback
        val observer = lifecycleObserver
        // Invalidate this registration before removal: AndroidX may send a
        // cancellation while removing the old in-progress callback.
        registeredOwner = null
        registeredCallback = null
        lifecycleObserver = null
        gesture?.cancelled()
        gesture = null
        if (observer != null) owner?.lifecycle?.removeObserver(observer)
        callback?.remove()
        onPreview(PredictiveBackPreview.Idle)
    }

    @MainThread
    fun dispose() {
        if (disposed) return
        disposed = true
        if (attachedListener) view.removeOnAttachStateChangeListener(listener)
        attachedListener = false
        unregister()
    }

    private fun edge(backEvent: BackEventCompat): PredictiveBackEdge = when (backEvent.swipeEdge) {
        BackEventCompat.EDGE_LEFT -> PredictiveBackEdge.LEFT
        BackEventCompat.EDGE_RIGHT -> PredictiveBackEdge.RIGHT
        else -> PredictiveBackEdge.NONE
    }
}
