package io.legado.app.ui.book.search

import android.animation.ValueAnimator
import android.content.Context
import android.os.Looper
import android.view.ViewTreeObserver
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import io.legado.app.base.BaseActivity
import io.legado.app.help.config.AppConfig
import io.legado.app.utils.showDialogFragment
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Actual overlapping asynchronous jobs, including queue admission before a
 * launch. A completion from an older operation never clears newer work. */
internal class SearchResultBackWork {
    private val pending = MutableStateFlow(0)
    val changes: StateFlow<Int> get() = pending
    val busy: Boolean get() = pending.value != 0

    fun admit(): () -> Unit {
        pending.update { it + 1 }
        val completed = AtomicBoolean(false)
        return {
            if (completed.compareAndSet(false, true)) pending.update { it - 1 }
        }
    }
}

/** Each actual publication carries its own serial, including a conflated
 * empty-list reset. Only the latest delivered publication may release Back.
 * Publish+post are serialized together so concurrent producers cannot reorder
 * serial admission relative to publication. */
internal data class SearchResultBackPublication<T>(val serial: Long, val value: T)

internal class SearchResultBackDelivery<T> {
    private var serial = 0L
    private val pending = MutableStateFlow(0L)
    val changes: StateFlow<Long> get() = pending
    val busy: Boolean get() = pending.value != 0L

    @Synchronized
    fun publish(value: T, post: (SearchResultBackPublication<T>) -> Unit) {
        val publication = SearchResultBackPublication(++serial, value)
        pending.value = publication.serial
        post(publication)
    }

    @Synchronized
    fun delivered(publication: SearchResultBackPublication<T>) {
        if (pending.value == publication.serial) pending.value = 0L
    }
}

/** Main-thread guarded exit ledger for two results Activities; identity
 * tokens prevent stale dialog, routing or preparation completions. */
internal class SearchResultBackState {
    private fun identities() = Collections.newSetFromMap(IdentityHashMap<Any,Boolean>())
    private val pendingDialogs = identities()
    private val liveDialogs = identities()
    private val preparations = identities()
    private var ready = false
    private var handoff = false
    private var lostFocus = false

    fun rootReady(value: Boolean) { ready = value }
    fun admitDialog(token: Any) { pendingDialogs.add(token) }
    fun cancelDialog(token: Any) { pendingDialogs.remove(token) }
    fun attachDialog(token: Any) { liveDialogs.add(token); pendingDialogs.remove(token) }
    fun detachDialog(token: Any) { liveDialogs.remove(token) }
    fun prepare(token: Any) { preparations.add(token) }
    fun prepared(token: Any) { preparations.remove(token) }
    // A dialog may already own focus when its action launches another
    // Activity. Do not mistake the intervening dialog-focus return for
    // evidence that the new route completed; require a new observed loss.
    fun navigationStarted() { handoff = true; lostFocus = false }
    fun focusChanged(windowFocus: Boolean) {
        if (!handoff) return
        if (!windowFocus) lostFocus = true
        else if (lostFocus) navigationCompleted()
    }
    fun navigationCompleted() { handoff = false; lostFocus = false }

    fun quiet(model: Boolean, layout: Boolean, windowFocus: Boolean, ime: Boolean, eInk: Boolean): Boolean =
        ready && model && layout && windowFocus && !ime && !eInk &&
            !handoff && pendingDialogs.isEmpty() && liveDialogs.isEmpty() && preparations.isEmpty()

    fun clear() {
        ready = false
        navigationCompleted()
        pendingDialogs.clear(); liveDialogs.clear(); preparations.clear()
    }
}

/** Search's existing finish() focuses-clearing behavior and Explore's
 * ordinary finish/lifecycle teardown remain the guarded fallback. Native
 * OS back is released only for an actually quiet results root. */
internal class SearchResultBackOwner(
    private val activity: BaseActivity<*>,
    private val platform: Boolean,
    private val quietModel: () -> Boolean
) : DefaultLifecycleObserver {
    private val state = SearchResultBackState()
    private var started = false
    private var destroyed = false
    private val callback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { activity.finish() }
    }
    private val fm = activity.supportFragmentManager
    private val fragmentObserver = object : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentPreAttached(fm: FragmentManager, f: Fragment, context: Context) {
            if (f is DialogFragment) { state.attachDialog(f); refresh() }
        }
        override fun onFragmentDetached(fm: FragmentManager, f: Fragment) {
            if (f is DialogFragment) { state.detachDialog(f); refresh() }
        }
    }
    private val globalLayout = ViewTreeObserver.OnGlobalLayoutListener { refresh() }
    private val globalFocus = ViewTreeObserver.OnGlobalFocusChangeListener { _, _ -> refresh() }

    init {
        if (platform) {
            // Register once, before children/popups; Activity 1.11 re-adds
            // lifecycle-bound callbacks on START and could steal their Back.
            activity.onBackPressedDispatcher.addCallback(callback)
            fm.fragments.filterIsInstance<DialogFragment>().forEach { state.attachDialog(it) }
            fm.registerFragmentLifecycleCallbacks(fragmentObserver, true)
            activity.window.decorView.viewTreeObserver.addOnGlobalLayoutListener(globalLayout)
            activity.window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener(globalFocus)
            activity.lifecycle.addObserver(this)
        }
    }

    private fun main() = check(Looper.myLooper() === Looper.getMainLooper())
    fun refresh() {
        if (!platform || destroyed) return
        main()
        val root = activity.window.decorView
        val ime = ViewCompat.getRootWindowInsets(root)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        val quiet = state.quiet(quietModel(),root.isLaidOut && root.isShown,
            activity.hasWindowFocus(),ime,AppConfig.isEInkMode || !ValueAnimator.areAnimatorsEnabled())
        callback.isEnabled = started && !quiet
    }
    fun rootReady(value: Boolean) {
        if (!platform || destroyed) return
        main(); state.rootReady(value); refresh()
    }
    fun windowFocusChanged(hasFocus: Boolean) {
        if (!platform || destroyed) return
        main(); state.focusChanged(hasFocus); refresh()
    }
    fun prepare(): Any {
        val token = Any()
        if (platform && !destroyed) { main(); state.prepare(token); refresh() }
        return token
    }
    fun prepared(token: Any) {
        if (platform && !destroyed) { main(); state.prepared(token); refresh() }
    }
    fun handoff(launch: () -> Unit) {
        if (!platform || destroyed) { launch(); return }
        main();state.navigationStarted();refresh()
        try { launch() } catch (t:Throwable) {
            state.navigationCompleted();refresh();throw t
        }
    }
    fun showDialog(dialog: DialogFragment) {
        if (platform && !destroyed) { main();state.admitDialog(dialog);refresh() }
        try { activity.showDialogFragment(dialog) } catch (t: Throwable) {
            if (platform && !destroyed) { state.cancelDialog(dialog); refresh() }
            throw t
        }
    }
    override fun onStart(owner: LifecycleOwner) { started = true; refresh() }
    override fun onStop(owner: LifecycleOwner) { started = false;callback.isEnabled = false;state.navigationCompleted() }
    override fun onDestroy(owner: LifecycleOwner) {
        destroyed = true;callback.isEnabled = false;callback.remove()
        fm.unregisterFragmentLifecycleCallbacks(fragmentObserver)
        activity.window.decorView.viewTreeObserver.takeIf { it.isAlive }?.let {
            it.removeOnGlobalLayoutListener(globalLayout);it.removeOnGlobalFocusChangeListener(globalFocus)
        }
        activity.lifecycle.removeObserver(this)
        state.clear()
    }
}
