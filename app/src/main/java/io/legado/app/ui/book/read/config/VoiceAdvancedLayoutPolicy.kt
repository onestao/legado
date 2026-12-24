package io.legado.app.ui.book.read.config

/** Preserve readable independent panes at larger font settings instead of compressing both lists. */
internal fun useVoicePickerDualPane(widthDp: Float, fontScale: Float): Boolean =
    widthDp >= 600f * fontScale.coerceAtLeast(1f)
