package io.legado.app.ui.config

/** Only clean, idle configuration roots may delegate to the real system Back. */
internal object AiProviderEditorBackPolicy {
    fun usePlatformRoot(apiLevel: Int, eInk: Boolean): Boolean = apiLevel >= 36 && !eInk

    fun interceptBack(
        opening: List<Any>?,
        current: List<Any>,
        configTab: Boolean,
        fetching: Boolean
    ): Boolean = !configTab || fetching || opening == null || opening != current
}
