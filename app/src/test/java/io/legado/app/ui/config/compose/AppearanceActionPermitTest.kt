package io.legado.app.ui.config.compose

import org.junit.Assert.*
import org.junit.Test

class AppearanceActionPermitTest {
    @Test fun directCallbacksAndPopupActionsUseLivePermitNotCapturedBoolean() {
        var currentGeneration = 1
        var resumed = true
        var transitioning = false
        val permit = { currentGeneration == 1 && resumed && !transitioning }
        var actions = 0
        val action = SettingActionSpec("a","A", { actions++ }, { actions++ })
            .withActionPermit(permit) as SettingActionSpec
        val switch = SettingSwitchSpec("s","S",false,{ actions++ })
            .withActionPermit(permit) as SettingSwitchSpec
        val choice = SettingChoiceSpec("c","C",listOf(SettingChoiceOption("x","X")),"x",{ actions++ })
            .withActionPermit(permit) as SettingChoiceSpec
        val slider = SettingSliderSpec("v","V",0,0..100,{ actions++ },onValueChangeFinished={ actions++ })
            .withActionPermit(permit) as SettingSliderSpec
        fun invokeAll() {
            action.onClick(); action.onLongClick!!.invoke()
            switch.onCheckedChange(true); choice.onSelected("x")
            slider.onValueChange(42); slider.onValueChangeFinished!!.invoke()
        }
        invokeAll(); assertEquals(6, actions)
        transitioning = true; invokeAll(); assertEquals(6, actions)
        transitioning = false; resumed = false; invokeAll(); assertEquals(6, actions)
        resumed = true; invokeAll(); assertEquals(12, actions) // real cancellation leaves entry usable
        currentGeneration = 2; invokeAll(); assertEquals(12, actions) // popped/reopened entry invalid
        assertTrue(switch.enabled); assertFalse(switch.checked) // parent preview visual unchanged
    }
}
