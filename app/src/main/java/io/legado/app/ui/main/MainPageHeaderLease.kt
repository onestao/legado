package io.legado.app.ui.main

import android.view.View
import androidx.fragment.app.Fragment
import io.legado.app.ui.widget.MainTopBarView

/**
 * One subscription for the actual fragment view root, shared with its native
 * header and any adjacent real foreground. Standalone uses keep their existing
 * view lifecycle. Construct before installing header artwork, connect after
 * installing callbacks/model so a first receipt can project the latest model.
 */
internal class MainPageHeaderLease(
    private val fragment: Fragment,
    private val root: View,
    private val header: MainTopBarView,
    private val onEnter: () -> Unit,
    private val onLeave: () -> Unit = {},
    private val onReceipt: (MainPageRenderLease?) -> Unit = {}
) : AutoCloseable {
    private val host = fragment.activity as? MainActivity
    private var subscription: AutoCloseable? = null
    var receipt: MainPageRenderLease? = null
        private set
    private var closed = false

    init {
        if (host != null) {
            header.setMainPageRenderLease(null)
            onReceipt(null)
        }
    }

    fun connect() {
        if (closed || host == null || subscription != null) return
        val handle = host.observeMainPageRenderLease(root, fragment.viewLifecycleOwner) { next ->
            if (closed) return@observeMainPageRenderLease
            val previous = receipt
            receipt = next
            header.setMainPageRenderLease(next)
            onReceipt(next)
            if (previous != null && next == null) onLeave()
            if (next != null && (previous == null || previous.generation != next.generation ||
                    previous.authority !== next.authority)) onEnter()
        }
        if (closed) handle.close() else subscription = handle
    }

    fun canRender(): Boolean = isRenderCurrent(receipt)

    fun isRenderCurrent(captured: MainPageRenderLease?): Boolean =
        !closed && (host == null || (captured != null && host.isMainPageRenderLeaseCurrent(root, captured)))

    fun canInteract(): Boolean =
        !closed && (host == null || receipt?.let {
            host.isMainPageRenderLeaseCurrent(root, it, requireInteraction = true)
        } == true)

    override fun close() {
        if (closed) return
        closed = true
        subscription?.close()
        subscription = null
        val hadReceipt = receipt != null
        receipt = null
        if (host != null) {
            header.setMainPageRenderLease(null)
            onReceipt(null)
            if (hadReceipt) onLeave()
        }
    }
}
