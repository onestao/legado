package io.legado.app.ui.book.read.config

/** Local admission for this editor; no synthetic animation or shared navigation. */
internal object HighlightRuleEditorBackPolicy {
    fun usePlatformRoot(apiLevel: Int, eInk: Boolean): Boolean = apiLevel >= 36 && !eInk

    fun isDirty(loaded: Boolean, restoredDirty: Boolean, ruleMatchesOpening: Boolean, sampleMatchesOpening: Boolean): Boolean =
        loaded && (restoredDirty || !ruleMatchesOpening || !sampleMatchesOpening)

    fun interceptBack(nativeRoot: Boolean, dirty: Boolean, saving: Boolean, selectingAsset: Boolean): Boolean =
        nativeRoot && (dirty || saving || selectingAsset)

    // Asset selection/preview only changes an in-memory draft. Leaving it is
    // still permitted, while the actual save retains its native route owner.
    // Older/e-ink root fallback is deliberately left as it was.
    fun canExit(nativeRoot: Boolean, saving: Boolean): Boolean = !nativeRoot || !saving
}
