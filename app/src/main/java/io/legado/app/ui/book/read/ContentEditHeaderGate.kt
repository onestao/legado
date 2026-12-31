package io.legado.app.ui.book.read

/** One actual view owner; called only by its UI actions. Dismissing through
 * Android cancellation continues to use the existing onCancel callback. */
internal class ContentEditHeaderGate {
    var isOpen: Boolean = true
        private set

    fun claimSave(ownerCurrent: Boolean): Boolean {
        if (!ownerCurrent || !isOpen) return false
        isOpen = false
        return true
    }
}

/** Preserve original toolbar-title interpolation including a nullable title. */
internal fun contentEditCopyAll(title: String?, content: CharSequence?): String = "$title\n$content"
