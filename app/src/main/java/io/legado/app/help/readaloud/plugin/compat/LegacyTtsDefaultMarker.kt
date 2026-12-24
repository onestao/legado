package io.legado.tts.plugin.api

// Mirrors the marker check in Kotlin's generated default-argument methods.
internal fun legacyDefaultMarker(marker: Any?, function: String) {
    if (marker != null) throw UnsupportedOperationException("Super calls with default arguments not supported in this target, function: $function")
}
