package io.legado.app.help.readaloud.plugin

import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.tts.plugin.api.TtsPluginException

data class PluginEngineReferences(
    val characters: Int,
    val books: Int,
    val groupMembers: Int,
    val globalDefault: Boolean,
    val currentBook: Boolean,
    val activePlayback: Boolean
) {
    val hasReferences: Boolean
        get() = characters > 0 || books > 0 || groupMembers > 0 ||
            globalDefault || currentBook || activePlayback

    internal fun blockers(): String = buildList {
        if (characters > 0) add("${characters} 个角色")
        if (books > 0) add("${books} 本书")
        if (groupMembers > 0) add("${groupMembers} 条配音分组成员")
        if (globalDefault) add("全局默认朗读")
        if (currentBook) add("当前书籍")
        if (activePlayback) add("正在朗读")
    }.joinToString("、")
}

class PluginEngineInUseException(val references: PluginEngineReferences) : TtsPluginException(
    "音源仍被${references.blockers()}使用，未删除。请先解除引用或停用插件；停用会保留原设置。"
)

internal object PluginEngineReferencePolicy {
    data class GroupMember(val type: String, val engine: String, val history: Boolean, val speakerCode: String = "")

    fun inspect(
        code: String,
        characters: Sequence<SpeechRoute>,
        books: Sequence<SpeechRoute>,
        groups: Sequence<GroupMember>,
        globalDefault: SpeechRoute,
        currentBook: SpeechRoute,
        activePlayback: SpeechRoute?,
        // null checks the whole engine. A blank bound tone is an unresolved default
        // and conservatively protects every speaker in that engine.
        speakerCode: String? = null
    ): PluginEngineReferences {
        fun matches(type: String, engine: String, speaker: String) =
            code.isNotBlank() && type == SpeechRoute.ENGINE_PLUGIN && engine.equals(code, ignoreCase = true) &&
                (speakerCode == null || speaker.isBlank() || speaker == speakerCode)
        fun matchesRoute(route: SpeechRoute) = matches(route.engineType, route.engineValue, route.toneID)
        return PluginEngineReferences(
            characters = characters.count(::matchesRoute),
            books = books.count(::matchesRoute),
            groupMembers = groups.count { !it.history && matches(it.type, it.engine, it.speakerCode) },
            globalDefault = matchesRoute(globalDefault),
            currentBook = matchesRoute(currentBook),
            activePlayback = activePlayback?.let(::matchesRoute) == true
        )
    }

    /** Call within the same write transaction as the destructive database callback. */
    inline fun <T> deleteIfUnreferenced(references: () -> PluginEngineReferences, delete: () -> T): T {
        val current = references()
        if (current.hasReferences) throw PluginEngineInUseException(current)
        return delete()
    }
}
