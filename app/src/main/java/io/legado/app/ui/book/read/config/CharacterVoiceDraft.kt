package io.legado.app.ui.book.read.config

/** Pure local one-shot selection; no storage, provider or preview dependency. */
internal data class CharacterVoiceDraft<T : Any>(
    val candidate: T? = null,
    val closed: Boolean = false
) {
    val needsDiscardConfirmation: Boolean get() = !closed && candidate != null
    fun choose(value: T): CharacterVoiceDraft<T> = if (closed) this else copy(candidate = value)
    fun discard(): CharacterVoiceDraft<T> = copy(candidate = null, closed = true)
    fun confirm(): Pair<CharacterVoiceDraft<T>, T>? =
        candidate?.takeUnless { closed }?.let { copy(closed = true) to it }
}
