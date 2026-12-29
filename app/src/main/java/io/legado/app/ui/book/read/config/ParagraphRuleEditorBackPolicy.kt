package io.legado.app.ui.book.read.config

/** Only this leaf's genuine navigation ownership, no synthetic preview. */
internal object ParagraphRuleEditorBackPolicy {
    fun usePlatformRoot(apiLevel: Int, eInk: Boolean): Boolean = apiLevel >= 36 && !eInk

    fun fieldsChanged(
        opening: List<String>, current: List<String>, openingCookie: Boolean, currentCookie: Boolean
    ): Boolean = opening != current || openingCookie != currentCookie

    fun interceptBack(
        dirty: Boolean, pendingChild: Boolean, parsingPaste: Boolean,
        saving: Boolean, resultPending: Boolean, debugStarted: Boolean
    ): Boolean = dirty || pendingChild || parsingPaste || saving || resultPending || debugStarted

    // A read-only load/paste or a child handoff can be left as before. Actual
    // store writes and the existing successful result retain their owner.
    fun canExit(saving: Boolean, resultPending: Boolean): Boolean = !saving && !resultPending
}
