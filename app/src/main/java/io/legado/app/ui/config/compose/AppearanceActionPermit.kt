package io.legado.app.ui.config.compose

/** Preserve rendered values/appearance, but never let inactive/outgoing entry callbacks
 * (including already-shown popup actions and direct switch/slider callbacks) write. */
internal fun SettingItemSpec.withActionPermit(permit: () -> Boolean): SettingItemSpec = when (this) {
    is SettingActionSpec -> copy(onClick = { if (permit()) onClick() },
        onLongClick = onLongClick?.let { callback -> { if (permit()) callback() } })
    is SettingChoiceSpec -> copy(onSelected = { value -> if (permit()) onSelected(value) })
    is SettingSwitchSpec -> copy(onCheckedChange = { value -> if (permit()) onCheckedChange(value) })
    is SettingSliderSpec -> copy(onValueChange = { value -> if (permit()) onValueChange(value) },
        onValueChangeFinished = onValueChangeFinished?.let { callback -> { if (permit()) callback() } })
}
