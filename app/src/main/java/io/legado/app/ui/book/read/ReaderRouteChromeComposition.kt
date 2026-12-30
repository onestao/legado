package io.legado.app.ui.book.read

import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** A route command owns chrome lifetime independently of material readiness. */
internal enum class ReaderRouteChromePhase { HIDDEN, VISIBLE, CLOSING }
internal data class ReaderRouteChromeSnapshot(
    val phase: ReaderRouteChromePhase,
    val token: Long
)

internal class ReaderRouteChromeState {
    private val epoch = ReaderPresentationEpoch()
    var snapshot by mutableStateOf(ReaderRouteChromeSnapshot(ReaderRouteChromePhase.HIDDEN, 0L))
        private set
    val closingToken: Long?
        get() = snapshot.token.takeIf { snapshot.phase == ReaderRouteChromePhase.CLOSING }
    fun open() {
        snapshot = ReaderRouteChromeSnapshot(ReaderRouteChromePhase.VISIBLE, epoch.advance())
    }
    fun beginClose(): Long {
        check(snapshot.phase == ReaderRouteChromePhase.VISIBLE)
        return epoch.advance().also {
            snapshot = ReaderRouteChromeSnapshot(ReaderRouteChromePhase.CLOSING, it)
        }
    }
    fun finishClose(token: Long): Boolean {
        if (closingToken != token || !epoch.consume(token)) return false
        snapshot = ReaderRouteChromeSnapshot(ReaderRouteChromePhase.HIDDEN, token)
        return true
    }
    fun detach() {
        snapshot = ReaderRouteChromeSnapshot(ReaderRouteChromePhase.HIDDEN, epoch.advance())
    }
}

/** One Compose tree root created on the first real open (when ViewTree owners exist); content controls
 * active presentation effects, but hiding no longer destroys the host. */
internal class ReaderRouteChromeComposition(
    private val host: FrameLayout,
    private val content: @Composable () -> Unit
) {
    private var child: ReaderTransientComposition? = null
    fun mount(onStage: ((String) -> Unit)? = null) {
        if (child != null) return
        onStage?.invoke("constructStart")
        val next = ReaderTransientComposition(host.context, host)
        onStage?.invoke("constructEnd")
        onStage?.invoke("setContentStart")
        next.view.setContent(content)
        onStage?.invoke("setContentEnd")
        child = next
        onStage?.invoke("attachStart")
        host.addView(next.view, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        onStage?.invoke("attachEnd")
    }
    fun unmount() {
        val old = child ?: return
        child = null
        old.dispose()
    }
}
