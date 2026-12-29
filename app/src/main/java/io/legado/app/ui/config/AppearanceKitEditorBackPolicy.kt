package io.legado.app.ui.config

/** Leaf-only admission for the system's real cross-activity navigation. */
internal object AppearanceKitEditorBackPolicy {
    // No explicit manifest opt-in for the editor: targetSdk 36 default on API 36.
    fun usePlatformRoot(apiLevel: Int, eInk: Boolean): Boolean = apiLevel >= 36 && !eInk

    // Do not claim a clean native preview for an unsaved draft or active write.
    fun interceptBack(dirty: Boolean, writing: Boolean): Boolean = dirty || writing

    // A committed ordinary Back discards the draft, exactly as before.
    // While a write owns the leaf, back cannot cancel that write by finishing.
    fun canExit(writing: Boolean): Boolean = !writing
}
