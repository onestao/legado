package io.legado.app.ui.book.read.config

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
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.widget.compose.ComposeChoiceListDialog
import io.legado.app.ui.widget.compose.ComposeConfirmDialog
import io.legado.app.ui.widget.compose.ComposeTextInputDialog
import io.legado.app.ui.widget.dialog.TextDialog
import io.legado.app.utils.showDialogFragment
import java.util.Collections
import java.util.IdentityHashMap

/** Synchronous exact-identity ledger, independent of Android callbacks. */
internal class ReaderRuleBackState {
    private fun identities() = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
    private val pendingDialogs = identities()
    private val liveDialogs = identities()
    private val preparations = identities()
    private val focusedSearches = identities()
    private var externalPending = false
    private var frameEpoch = 0
    private var rendered = false

    fun admitDialog(token: Any) { pendingDialogs.add(token) }
    fun attachDialog(token: Any) { liveDialogs.add(token); pendingDialogs.remove(token) }
    fun detachDialog(token: Any) { liveDialogs.remove(token) }
    fun prepare(token: Any) { preparations.add(token) }
    fun prepared(token: Any) { preparations.remove(token) }
    fun searchFocus(token: Any, focused: Boolean) {
        if (focused) focusedSearches.add(token) else focusedSearches.remove(token)
    }
    fun invalidateFrame(epoch: Int) { frameEpoch = epoch; rendered = false }
    fun reportFrame(epoch: Int, ready: Boolean) { if (epoch == frameEpoch) rendered = ready }
    fun externalStarted() { externalPending = true }
    fun externalCompleted() { externalPending = false }
    fun quiet(model: Boolean, windowFocus: Boolean, ime: Boolean, eInk: Boolean): Boolean =
        model && rendered && windowFocus && !ime && !eInk &&
            pendingDialogs.isEmpty() && liveDialogs.isEmpty() && preparations.isEmpty() &&
            !externalPending && focusedSearches.isEmpty()
    fun clear() {
        pendingDialogs.clear(); liveDialogs.clear(); preparations.clear(); focusedSearches.clear()
        externalPending = false; rendered = false
    }
}

/** Scope: the two rule-list Activities only. Ordinary finish remains the
 * fallback when the real list isn't quiet. Never owns an editor's Back. */
internal class ReaderRuleBackOwner(
    private val activity: BaseActivity<*>,
    private val platform: Boolean,
    private val quietModel: () -> Boolean
) : DefaultLifecycleObserver {
    private val state = ReaderRuleBackState()
    private var started = false
    private var destroyed = false
    private val callback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { activity.finish() }
    }
    private val fm = activity.supportFragmentManager
    private val lifecycle = object : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentPreAttached(fm: FragmentManager, f: Fragment, context: Context) {
            if (f is DialogFragment) { state.attachDialog(f); refresh() }
        }
        override fun onFragmentDetached(fm: FragmentManager, f: Fragment) {
            if (f is DialogFragment) { state.detachDialog(f); refresh() }
        }
    }
    private val globalLayout = ViewTreeObserver.OnGlobalLayoutListener { refresh() }

    init {
        // Activity 1.11 lifecycle registration removes/re-adds callbacks on
        // STOP/START. Register once before Compose/dialog children so their
        // Back owners retain priority even after background→foreground.
        if (platform) {
            activity.onBackPressedDispatcher.addCallback(callback)
            fm.fragments.filterIsInstance<DialogFragment>().forEach { state.attachDialog(it) }
            fm.registerFragmentLifecycleCallbacks(lifecycle, true)
            activity.window.decorView.viewTreeObserver.addOnGlobalLayoutListener(globalLayout)
            activity.lifecycle.addObserver(this)
        }
    }

    private fun main() = check(Looper.myLooper() === Looper.getMainLooper())
    fun refresh() {
        if (!platform || destroyed) return
        main()
        val imeVisible = ViewCompat.getRootWindowInsets(activity.window.decorView)
            ?.isVisible(WindowInsetsCompat.Type.ime()) == true
        val quiet = state.quiet(quietModel(), activity.hasWindowFocus(), imeVisible, AppConfig.isEInkMode || !ValueAnimator.areAnimatorsEnabled())
        callback.isEnabled = started && !quiet
    }
    fun invalidateFrame(epoch: Int) {
        if (!platform || destroyed) return
        main(); state.invalidateFrame(epoch); refresh()
    }
    fun reportFrame(epoch: Int, ready: Boolean) {
        if (!platform || destroyed) return
        main(); state.reportFrame(epoch, ready); refresh()
    }
    fun searchFocus(token: Any, focused: Boolean) {
        if (!platform || destroyed) return
        main()
        state.searchFocus(token, focused)
        refresh()
    }
    fun menuLease(token: Any, active: Boolean) {
        if (!platform || destroyed) return
        main()
        if (active) state.prepare(token) else state.prepared(token)
        refresh()
    }
    fun prepare(): Any {
        val token = Any()
        if (platform && !destroyed) { main(); state.prepare(token); refresh() }
        return token
    }
    fun prepared(token: Any) {
        if (platform && !destroyed) { main(); state.prepared(token); refresh() }
    }
    fun externalStarted() {
        if (platform && !destroyed) { main(); state.externalStarted(); refresh() }
    }
    // Called in actual result callback after synchronous admission of any
    // follow-up work/dialog; direct Activity launch clears only on resume.
    fun externalCompleted() {
        if (platform && !destroyed) { main(); state.externalCompleted(); refresh() }
    }

    override fun onStart(owner: LifecycleOwner) { started = true; refresh() }
    override fun onStop(owner: LifecycleOwner) { started = false; callback.isEnabled = false }
    override fun onDestroy(owner: LifecycleOwner) {
        destroyed = true; callback.isEnabled = false; callback.remove()
        fm.unregisterFragmentLifecycleCallbacks(lifecycle)
        activity.window.decorView.viewTreeObserver.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(globalLayout)
        activity.lifecycle.removeObserver(this)
        state.clear()
    }

    private fun show(dialog: DialogFragment) {
        if (platform && !destroyed) { main(); state.admitDialog(dialog); refresh() }
        // Use the existing DialogFragment show/dismiss API unchanged. A failed
        // async show with no detach stays guarded rather than guessing ready.
        activity.showDialogFragment(dialog)
    }

    fun showChoiceListDialog(title: CharSequence, labels: List<CharSequence>, onSelected: (Int) -> Unit) =
        show(ComposeChoiceListDialog.create(
            title = title.toString(), labels = labels.map { it.toString() },
            selectedIndex = -1, message = null, descriptions = emptyList(), iconNames = emptyList(),
            negativeText = activity.getString(R.string.cancel), onSelected = onSelected
        ))

    fun showConfirmDialog(
        title: CharSequence,
        message: CharSequence? = null,
        positiveText: CharSequence = activity.getString(android.R.string.ok),
        negativeText: CharSequence = activity.getString(android.R.string.cancel),
        showNegative: Boolean = true,
        onPositive: () -> Unit
    ) = show(ComposeConfirmDialog.create(
        title = title.toString(), message = message?.toString(), positiveText = positiveText.toString(),
        negativeText = negativeText.toString(), neutralText = null, dangerPositive = false,
        positiveRequiresCallback = true, negativeRequiresCallback = false, messageInContent = false,
        showNegative = showNegative, onPositive = onPositive, onNegative = null, onNeutral = null, onDismissAction = null
    ))

    fun showTextInputDialog(
        title: CharSequence,
        hint: CharSequence = "",
        initialValue: CharSequence = "",
        onPositive: (String) -> Unit
    ) = show(ComposeTextInputDialog.create(
        title = title.toString(), hint = hint.toString(), initialValue = initialValue.toString(),
        message = null, readOnly = false, positiveText = activity.getString(android.R.string.ok),
        negativeText = activity.getString(android.R.string.cancel), neutralText = null,
        minLines = 1, maxLines = 4, validateInput = null, onPositive = onPositive, onNeutral = null
    ))

    fun showHelp(fileName: String) {
        val text = String(activity.assets.open("web/help/md/${fileName}.md").readBytes())
        show(TextDialog(activity.getString(R.string.help), text, TextDialog.Mode.MD))
    }
}
