package io.legado.app.ui.book.read

import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ComposeViewContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.compose.LocalSavedStateRegistryOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import io.legado.app.BuildConfig
import kotlin.math.abs
import java.util.concurrent.CancellationException

/**
 * S1a experiment only. No call sites or automatic scheduling. The owner MUST first
 * attest the exact synthetic/private marker, installed pair, strict offline gate and
 * fresh un-restored synthetic Activity, stable first readable page, idle and no
 * pending input. The eligibility callback
 * checks only a current in-memory ticket and generation; never read files or perform IO
 * here. A failure/uncertain cleanup quarantines the entire diagnostic process;
 * the caller must stop that test process, not retry with a fresh helper.
 *
 * No menu, theme, book, renderer or actual root content is composed. A context-only
 * result measures the constructor, not lazy resolution or composition. Both modes
 * are mutually exclusive per process; this is stricter than once per generation.
 * Use a fresh process for each timed arm.
 */
internal object ReaderColdComposeProbe {
    enum class Mode(val code: Int) { CONTEXT_ONLY(1), EMPTY_COMPOSITION(2) }
    enum class Status(val code: Int) {
        NOT_ADMITTED(0), CONTEXT_CREATED(1), EMPTY_COMMITTED(2), CANCELLED(3),
        FAILED(4), INCOMPLETE(5), CLEANUP_UNCERTAIN(6), QUARANTINED(7)
    }

    /** Numeric-only evidence. -1 = phase not executed; ownerMask is observed only in
     * SideEffect and proves local/tree identities, not a retained store or saved registry allocation.
     * cleanupMask marks successful public cleanup calls or no-ops, not proof of framework leak freedom.
     */
    data class Receipt(
        val generation: Long,
        val mode: Mode,
        val status: Status,
        val totalNs: Long = -1L,
        val contextNs: Long = -1L,
        val shellSetupNs: Long = -1L,
        val composeNs: Long = -1L,
        val cleanupNs: Long = -1L,
        val ownerMask: Int = 0,
        val commits: Int = 0,
        val hostChildrenBefore: Int = -1,
        val hostChildrenAfter: Int = -1,
        val shellChildrenAfter: Int = -1,
        val cleanupMask: Int = 0,
        val quarantine: Boolean = false,
        val failureStage: Int = 0
    )

    private val admission = ReaderColdProbeAdmission()
    // Ephemeral, never stored on the process-level singleton.
    private data class HostProof(
        val lifecycleOwner: LifecycleOwner,
        val savedOwner: SavedStateRegistryOwner,
        val vmOwner: ViewModelStoreOwner,
        val window: IBinder
    )

    private fun hostProof(host: ViewGroup): HostProof? {
        val uid = host.context.applicationInfo.uid
        if (Build.VERSION.SDK_INT != 35 || host.context.packageName != "io.legado.app.tts.test" ||
            host.resources.displayMetrics.densityDpi != 280 || uid != Process.myUid() ||
            uid !in 10000..19999) return null
        return HostProof(
            host.findViewTreeLifecycleOwner() ?: return null,
            host.findViewTreeSavedStateRegistryOwner() ?: return null,
            host.findViewTreeViewModelStoreOwner() ?: return null,
            host.windowToken ?: return null
        )
    }

    /**
     * Run synchronously only from the admitted synthetic idle callback. Never await
     * a composition/commit; incomplete means failure, not permission to post a retry.
     * The regular menu must not depend on receipt status or timing.
     */
    fun run(
        host: ViewGroup,
        generation: Long,
        mode: Mode,
        currentGeneration: () -> Long,
        ticketStillEligible: () -> Boolean
    ): Receipt {
        val skipped = Receipt(generation, mode, Status.NOT_ADMITTED)
        if (!BuildConfig.DEBUG || Looper.myLooper() !== Looper.getMainLooper()) return skipped
        if (admission.quarantined) return skipped.copy(status = Status.QUARANTINED, quarantine = true)
        val lease = admission.reserve(generation) ?: return skipped
        val totalStart = SystemClock.elapsedRealtimeNanos()
        var admitted = false
        var preflightFailure = true
        fun eligible(proof: HostProof): Boolean = currentGeneration() == generation &&
            ticketStillEligible() && host.isAttachedToWindow && host.hasWindowFocus() &&
            host.windowToken === proof.window &&
            host.findViewTreeLifecycleOwner() === proof.lifecycleOwner &&
            host.findViewTreeSavedStateRegistryOwner() === proof.savedOwner &&
            host.findViewTreeViewModelStoreOwner() === proof.vmOwner &&
            proof.lifecycleOwner.lifecycle.currentState == Lifecycle.State.RESUMED
        val proof = try {
            val current = hostProof(host)
            admitted = current != null && admission.admit(lease, currentGeneration(), eligible(current))
            preflightFailure = false
            current
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            return skipped.copy(status = Status.FAILED,
                totalNs = SystemClock.elapsedRealtimeNanos() - totalStart,
                failureStage = 1, quarantine = true)
        } finally {
            if (!admitted) admission.finish(lease, preflightFailure)
        }
        if (!admitted || proof == null)
            return skipped.copy(totalNs = SystemClock.elapsedRealtimeNanos() - totalStart)
        val lifecycleOwner = proof.lifecycleOwner
        val savedOwner = proof.savedOwner
        val hostVMOwner = proof.vmOwner

        var childOwner: ViewModelStoreOwner? = null
        var shell: ComposeView? = null
        var status = Status.FAILED
        var contextNs = -1L
        var shellSetupNs = -1L
        var composeNs = -1L
        var cleanupNs = -1L
        var hostBefore = -1
        var hostAfter = -1
        var shellAfter = -1
        var ownerMask = 0
        var commits = 0
        var cleanupMask = 0
        var failureStage = 0
        var unsafe = true
        var cleanupFinished = false
        try {
            try {
                hostBefore = host.childCount
                if (!eligible(proof)) {
                    status = Status.CANCELLED
                    unsafe = false
                } else {
                    failureStage = 2
                    val localOwner = object : ViewModelStoreOwner {
                        override val viewModelStore = ViewModelStore()
                    }.also { childOwner = it }
                    val childLifecycle = object : LifecycleOwner {
                        override val lifecycle: Lifecycle = lifecycleOwner.lifecycle
                    }
                    check(localOwner !== hostVMOwner && childLifecycle !== lifecycleOwner)
                    val expectedDensity = host.resources.displayMetrics.density
                    val expectedScale = host.resources.configuration.fontScale
                    val contextStart = SystemClock.elapsedRealtimeNanos()
                    val context = try {
                        ComposeViewContext(
                            view = host,
                            lifecycleOwner = childLifecycle,
                            savedStateRegistryOwner = savedOwner,
                            viewModelStoreOwner = localOwner
                        )
                    } finally {
                        contextNs = SystemClock.elapsedRealtimeNanos() - contextStart
                    }
                    if (!eligible(proof)) {
                        status = Status.CANCELLED
                        unsafe = false
                    } else if (mode == Mode.CONTEXT_ONLY) {
                        status = Status.CONTEXT_CREATED
                        unsafe = false  // No composition created; owner inputs not observed.
                    } else {
                        failureStage = 3
                        val setupStart = SystemClock.elapsedRealtimeNanos()
                        val view = try {
                            val view = ComposeView(host.context).also { shell = it }
                            view.id = View.generateViewId()
                            check(host.rootView.findViewById<View>(view.id) == null)
                            view.setViewTreeLifecycleOwner(childLifecycle)
                            view.setViewTreeSavedStateRegistryOwner(savedOwner)
                            view.setViewTreeViewModelStoreOwner(localOwner)
                            view.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                            view.setContent {
                                // No node or themed content, only proof returned by the actual composition.
                                val currentView = LocalView.current
                                val localDensity = LocalDensity.current
                                val mask =
                                    (if (LocalLifecycleOwner.current === childLifecycle) 1 else 0) or
                                    (if (LocalSavedStateRegistryOwner.current === savedOwner) 2 else 0) or
                                    (if (currentView.findViewTreeViewModelStoreOwner() === localOwner) 4 else 0) or
                                    (if (currentView.parent === view && !currentView.isAttachedToWindow) 8 else 0) or
                                    (if (abs(localDensity.density - expectedDensity) < .001f &&
                                        abs(localDensity.fontScale - expectedScale) < .001f) 16 else 0) or
                                    (if (currentView.findViewTreeLifecycleOwner() === childLifecycle &&
                                        currentView.findViewTreeSavedStateRegistryOwner() === savedOwner) 32 else 0)
                                SideEffect {
                                    commits++
                                    ownerMask = mask
                                }
                            }
                            view
                        } finally {
                            shellSetupNs = SystemClock.elapsedRealtimeNanos() - setupStart
                        }
                        if (!eligible(proof)) {
                            status = Status.CANCELLED
                            unsafe = false
                        } else {
                            failureStage = 4
                            // Official 1.12 API supports an unattached ComposeView with attached anchor.
                            // Never add to actual host, measure, layout, draw or attach a real child.
                            val composeStart = SystemClock.elapsedRealtimeNanos()
                            try {
                                view.createComposition(context)
                            } finally {
                                composeNs = SystemClock.elapsedRealtimeNanos() - composeStart
                            }
                            val compositionProof = view.hasComposition && commits == 1 && ownerMask == 63 &&
                                view.parent == null && !view.isAttachedToWindow
                            if (!compositionProof) {
                                status = Status.INCOMPLETE
                            } else if (!eligible(proof)) {
                                status = Status.CANCELLED
                                unsafe = false
                            } else {
                                status = Status.EMPTY_COMMITTED
                                unsafe = false
                            }
                        }
                    }
                }
                if (!unsafe) failureStage = 0
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // A partial failure in framework createComposition might occur before its
                // public composition field is assigned. Even if cleanup returns, quarantine.
                status = Status.FAILED
                unsafe = true
            } finally {
                val cleanupStart = SystemClock.elapsedRealtimeNanos()
                // Independently attempt all release stages, even if earlier cleanup throws.
                fun cleanup(bit: Int, action: () -> Unit) {
                    try {
                        action()
                        cleanupMask = cleanupMask or bit
                    } catch (cancel: CancellationException) {
                        unsafe = true
                        status = Status.CLEANUP_UNCERTAIN
                        throw cancel
                    } catch (_: Exception) {
                        unsafe = true
                        status = Status.CLEANUP_UNCERTAIN
                    }
                }
                try {
                    cleanup(1) { shell?.disposeComposition() }
                } finally {
                    try {
                        cleanup(2) {
                            shell?.let { view ->
                                // Never attach; remove only this shell if a platform invariant failed.
                                (view.parent as? ViewGroup)?.removeView(view)
                                // Drop any detached internal children retained by a partial create.
                                view.removeAllViews()
                            }
                        }
                    } finally {
                        cleanup(4) { childOwner?.viewModelStore?.clear() }
                    }
                }
                cleanup(8) {
                    hostAfter = host.childCount
                    shellAfter = shell?.childCount ?: 0
                    check(hostBefore == hostAfter && shellAfter == 0 &&
                        shell?.hasComposition != true && shell?.isAttachedToWindow != true &&
                        shell?.parent == null)
                }
                cleanupNs = SystemClock.elapsedRealtimeNanos() - cleanupStart
                if (cleanupMask != 15) {
                    status = Status.CLEANUP_UNCERTAIN
                    failureStage = 5
                    unsafe = true
                }
                cleanupFinished = cleanupMask == 15
            }
        } finally {
            admission.finish(lease, unsafe || !cleanupFinished)
        }
        return Receipt(generation, mode, status,
            SystemClock.elapsedRealtimeNanos() - totalStart, contextNs, shellSetupNs,
            composeNs, cleanupNs, ownerMask, commits, hostBefore, hostAfter,
            shellAfter, cleanupMask, admission.quarantined, failureStage)
    }
}
