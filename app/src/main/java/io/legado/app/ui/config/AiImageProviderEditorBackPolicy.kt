package io.legado.app.ui.config

/** Leaf-only root admission. Form values are held privately in memory, never logged. */
internal class AiImageProviderEditorBackPolicy(openingValues: List<Any>) {
    private val opening = openingValues.toList()

    fun interceptBack(currentValues: List<Any>): Boolean = opening != currentValues

    companion object {
        fun usePlatformRoot(apiLevel: Int, eInk: Boolean): Boolean = apiLevel >= 36 && !eInk
    }
}
