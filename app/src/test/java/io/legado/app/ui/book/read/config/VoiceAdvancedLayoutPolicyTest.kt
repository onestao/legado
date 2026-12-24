package io.legado.app.ui.book.read.config
import org.junit.Assert.*
import org.junit.Test

class VoiceAdvancedLayoutPolicyTest {
    @Test fun narrowPhoneUsesSinglePane() = assertFalse(useVoicePickerDualPane(360f, 1f))
    @Test fun thresholdAllowsDesktopStylePane() = assertTrue(useVoicePickerDualPane(600f, 1f))
    @Test fun largeFontUsesSinglePaneAtOrdinaryTabletWidth() = assertFalse(useVoicePickerDualPane(800f, 1.5f))
    @Test fun largeTabletCanUseTwoPanesWithLargeFont() = assertTrue(useVoicePickerDualPane(1000f, 1.5f))
    @Test fun smallerFontDoesNotShrinkStandardThreshold() = assertFalse(useVoicePickerDualPane(550f, 0.8f))
    @Test fun accessibilityFontCanUseSinglePaneEvenWhenLandscape() = assertFalse(useVoicePickerDualPane(900f, 2f))
}
