package io.legado.app.ui.management

/** Main-thread UI request identity. IO reads may finish in any order; only the latest can publish. */
internal class SecondaryListEpoch {
    private var current = 0L
    fun begin(): Long = ++current
    fun accepts(epoch: Long): Boolean = epoch > 0L && current == epoch
}
