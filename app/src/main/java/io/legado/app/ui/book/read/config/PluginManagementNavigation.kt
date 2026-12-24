package io.legado.app.ui.book.read.config

internal enum class PluginManagerBackAction { STAY, CLOSE_PLUGIN_DETAIL, CLOSE_PACK_DETAIL, CLOSE_MANAGER }
internal enum class PluginEditBackAction { STAY, CONFIRM_DISCARD, CLOSE }

internal fun pluginManagerBackAction(busy: Boolean, pluginDetail: Boolean, packDetail: Boolean): PluginManagerBackAction = when {
    busy -> PluginManagerBackAction.STAY
    pluginDetail -> PluginManagerBackAction.CLOSE_PLUGIN_DETAIL
    packDetail -> PluginManagerBackAction.CLOSE_PACK_DETAIL
    else -> PluginManagerBackAction.CLOSE_MANAGER
}

internal fun pluginEditBackAction(saving: Boolean, hasUnsavedEdits: Boolean): PluginEditBackAction = when {
    saving -> PluginEditBackAction.STAY
    hasUnsavedEdits -> PluginEditBackAction.CONFIRM_DISCARD
    else -> PluginEditBackAction.CLOSE
}
