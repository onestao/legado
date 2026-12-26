package io.legado.app.ui.book.character

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.annotation.MainThread
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Keep the role host's existing terminal owner enabled only during a
 * real pending operation. No mutation on gesture progress. Overlapping
 * operations cannot release one another's lease. The inline relation editor
 * and separate dialog window owners remain above this callback. */
internal enum class CharacterRoleBackReason {
    IDENTITY_MIGRATION, CASTING, DELETE, SPEECH_WRITE, RELATION_WRITE,
    QUICK_PICKER_PENDING, PICKER_VISIBLE, RELATION_EDITOR
}

internal class CharacterRoleBackState(private val changed: (Boolean) -> Unit = {}) {
    internal class Lease internal constructor(val reason: CharacterRoleBackReason)
    private val pending = linkedSetOf<Lease>()
    val guarded: Boolean get() = pending.isNotEmpty()

    @MainThread fun begin(reason: CharacterRoleBackReason): Lease {
        val wasGuarded = guarded
        val lease = Lease(reason)
        pending.add(lease)
        if (!wasGuarded) changed(true)
        return lease
    }

    @MainThread fun end(lease: Lease?) {
        if (lease == null || !pending.remove(lease)) return
        if (!guarded) changed(false)
    }
}

internal class CharacterRoleBackOwner(activity: ComponentActivity, platformRoot: Boolean) {
    private val nativeRoot = platformRoot && Build.VERSION.SDK_INT >= 34
    private var started = false
    private val callback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            // The same terminal decision as the existing BaseActivity owner.
            // Do not add a different discard, cancel or save policy.
            activity.finish()
        }
    }
    private val state = CharacterRoleBackState { updateEnabled() }

    private fun updateEnabled() {
        callback.isEnabled = nativeRoot && started && state.guarded
    }

    init {
        // BaseActivity already owns older API / eInk terminal Back. AndroidX
        // Activity 1.11 can reorder lifecycle-bound callbacks on STOP/START.
        // Add this native-only guard exactly once BEFORE Compose, then gate
        // enablement explicitly. Later inline dirty-editor callbacks stay
        // above it even when the Activity goes to background and returns.
        if (nativeRoot) {
            activity.onBackPressedDispatcher.addCallback(callback)
            activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    started = true
                    updateEnabled()
                }

                override fun onStop(owner: LifecycleOwner) {
                    started = false
                    updateEnabled()
                }

                override fun onDestroy(owner: LifecycleOwner) {
                    started = false
                    updateEnabled()
                    callback.remove()
                    owner.lifecycle.removeObserver(this)
                }
            })
        }
    }

    @MainThread fun begin(reason: CharacterRoleBackReason) = state.begin(reason)
    @MainThread fun end(lease: CharacterRoleBackState.Lease?) = state.end(lease)

    @MainThread fun launch(scope: CoroutineScope, reason: CharacterRoleBackReason,
        block: suspend CoroutineScope.() -> Unit) {
        val lease = begin(reason)
        // Callers use lifecycleScope on Main; its lifecycle removes the
        // callback even if the coroutine is canceled before execution.
        scope.launch {
            try { block() } finally { end(lease) }
        }
    }
}
