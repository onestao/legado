package io.legado.app.ui.widget.compose

import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.LifecycleOwner

/**
 * Compose back interception on the actual attached host window. The project uses
 * Activity 1.11 without activity-compose: use its existing dispatcher contract.
 * Do not route Back to an Activity behind a separate ComponentDialog or popup.
 */
@Composable
internal fun AppChromeBackHandler(enabled: Boolean, onBack: () -> Unit) {
    val view = LocalView.current
    val latestBack by rememberUpdatedState(onBack)
    DisposableEffect(view, enabled) {
        var callback: OnBackPressedCallback? = null
        fun unregister() {
            callback?.remove()
            callback = null
        }
        fun register() {
            if (!enabled || callback != null) return
            val owner = view.findViewTreeOnBackPressedDispatcherOwner() ?: return
            val next = object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = latestBack()
            }
            val dispatcher = owner.onBackPressedDispatcher
            if (owner is LifecycleOwner) dispatcher.addCallback(owner, next)
            else dispatcher.addCallback(next)
            callback = next
        }
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = register()
            override fun onViewDetachedFromWindow(v: View) = unregister()
        }
        view.addOnAttachStateChangeListener(listener)
        if (view.isAttachedToWindow) register()
        onDispose {
            view.removeOnAttachStateChangeListener(listener)
            unregister()
        }
    }
}
