package io.legado.app.help.character

import io.legado.app.data.appDb
import io.legado.app.data.entities.BookCharacter
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechRouteAvailability
import io.legado.app.help.readaloud.speech.SpeechVoiceGroupRepository

/** Display data, not a casting decision or a request for audio synthesis. */
data class CharacterVoicePresentation(
    val voice: String,
    val source: String = "",
    val status: String = "",
    val attention: Boolean = false,
    val shared: Boolean = false
) {
    val needsAttention: Boolean get() = attention || shared
}

internal data class ChapterRoleOccurrence(
    val characterId: Long,
    val name: String
)

internal data class ChapterRoleRow(
    val key: String,
    val character: BookCharacter?,
    val name: String,
    val segmentCount: Int
)

/** Use actual plan/cache occurrences only when the caller confirms chapter identity.
 * Without evidence, the list is explicitly a limited book-library preview.
 * An old nonzero missing ID must never resolve by a matching name here. */
internal fun chapterRoleRows(
    characters: List<BookCharacter>,
    occurrences: List<ChapterRoleOccurrence>,
    confirmed: Boolean
): List<ChapterRoleRow> {
    val byId = characters.filter { it.id > 0L }.associateBy { it.id }
    if (!confirmed) return characters.take(8).map {
        ChapterRoleRow("character:${it.id}", it, it.displayName(), 0)
    }
    val byKey = linkedMapOf<String, ChapterRoleRow>()
    occurrences.forEach { item ->
        val character = byId[item.characterId]
        val key = if (character != null) "character:${character.id}" else
            "unmatched:${item.characterId}:${item.name}"
        val row = byKey[key]
        if (row == null) {
            byKey[key] = ChapterRoleRow(key, character,
                character?.displayName() ?: item.name.ifBlank { "未知角色" }, 1)
        } else {
            byKey[key] = row.copy(segmentCount = row.segmentCount + 1)
        }
    }
    // In narration-only chapters use no invented chapter participants.
    return byKey.values.toList()
}

internal data class VoiceRouteDisplay(val engine: String, val unavailable: String?)

/** Local, read-only route resolution, using the same availability and voice identity
 * as playback. Distinguish configured binding from inherited default and invalid JSON.
 * Sharing is counted only within the supplied scope (chapter or book). */
internal fun characterVoicePresentations(
    characters: List<BookCharacter>,
    defaultRoute: SpeechRoute? = null,
    resolve: (SpeechRoute) -> VoiceRouteDisplay
): Map<Long, CharacterVoicePresentation> {
    val routes = characters.associate { it.id to SpeechRoute.fromJson(it.speechRouteJson) }
    val resolved = mutableMapOf<String, VoiceRouteDisplay>()
    fun routeInfo(route: SpeechRoute): VoiceRouteDisplay =
        resolved.getOrPut(SpeechVoiceGroupRepository.routeKey(route)) { resolve(route) }
    val inherited = defaultRoute?.takeIf { it.isConfigured }
    val inheritedInfo by lazy { inherited?.let(::routeInfo) }
    fun inheritedVoice(manual: Boolean): CharacterVoicePresentation {
        val defaultName = inherited?.let { route -> route.speakerName.ifBlank { route.toneID }.ifBlank { "引擎默认音色" } }.orEmpty()
        val unavailable = inheritedInfo?.unavailable
        return CharacterVoicePresentation(
            voice = if (defaultName.isBlank()) "跟随默认朗读" else "默认：$defaultName",
            source = inheritedInfo?.engine.orEmpty(),
            status = listOf(if (manual) "手动保留默认" else "未单独绑定", unavailable.orEmpty())
                .filter { it.isNotBlank() }.joinToString(" · "),
            attention = !manual || unavailable != null
        )
    }
    val shareCounts = characters.mapNotNull { c ->
        val route = routes.getValue(c.id)
        if (!route.isConfigured || (route.toneID.isBlank() && route.speakerName.isBlank()) ||
            routeInfo(route).unavailable != null) null
        else SpeechVoiceGroupRepository.routeKey(route)
    }.groupingBy { it }.eachCount()
    return characters.associate { c ->
        val route = routes.getValue(c.id)
        val label = if (!route.isConfigured) {
            when {
                c.speechRouteJson.isNotBlank() -> CharacterVoicePresentation(
                    "绑定记录不可用", status = "需检查配音", attention = true)
                c.voiceBindingPolicy == BookCharacter.VOICE_BINDING_MANUAL_DEFAULT ->
                    inheritedVoice(manual = true)
                else -> inheritedVoice(manual = false)
            }
        } else {
            val info = routeInfo(route)
            val voice = route.speakerName.ifBlank { route.toneID }.ifBlank { "引擎默认音色" }
            val binding = when (route.source) {
                SpeechRoute.SOURCE_MANUAL -> "手动绑定"
                SpeechRoute.SOURCE_AUTO -> "自动分配"
                else -> "已绑定"
            }
            CharacterVoicePresentation(
                voice = voice,
                source = info.engine,
                status = info.unavailable ?: binding,
                attention = info.unavailable != null,
                shared = info.unavailable == null &&
                    (shareCounts[SpeechVoiceGroupRepository.routeKey(route)] ?: 0) > 1
            )
        }
        c.id to label
    }
}

internal fun localCharacterVoicePresentations(
    characters: List<BookCharacter>,
    defaultRoute: SpeechRoute? = null
): Map<Long, CharacterVoicePresentation> {
    val httpAll = runCatching { appDb.httpTTSDao.all.associateBy { it.id } }.getOrElse {
        return characterVoicePresentations(characters, defaultRoute) { VoiceRouteDisplay("已有音源", "音源状态待确认") }
    }
    return characterVoicePresentations(characters, defaultRoute) { route ->
        // No catalog refresh, network call, mutation or raw engineValue shown.
        val engine = when (route.engineType) {
            SpeechRoute.ENGINE_HTTP -> route.engineValue.toLongOrNull()?.let { httpAll[it]?.name } ?: "HTTP TTS"
            SpeechRoute.ENGINE_PLUGIN -> runCatching {
                TtsPluginManager.findProvider(route.engineValue, includeDisabled = true)
                    ?.descriptor?.displayName?.takeIf { it.isNotBlank() }
            }.getOrNull() ?: "插件音源"
            SpeechRoute.ENGINE_SYSTEM -> "系统 TTS"
            else -> "默认音源"
        }
        val unavailable = runCatching {
            val status = SpeechRouteAvailability.evaluate(route, httpAll)
            if (status.playable) null else status.badgeLabel.ifBlank { "音色不可用" }
        }.getOrElse { "音源状态待确认" }
        VoiceRouteDisplay(engine, unavailable)
    }
}

internal enum class CharacterListFilter { ALL, CHAPTER, VOICE, MAIN, IMPORTANT, NORMAL }

internal fun filteredCharacterRoles(
    characters: List<BookCharacter>,
    chapterCounts: Map<Long, Int>,
    voiceInfo: Map<Long, CharacterVoicePresentation>,
    filter: CharacterListFilter,
    query: String
): List<BookCharacter> {
    val matching = characters.filter { c ->
        val inScope = when (filter) {
            CharacterListFilter.ALL -> true
            CharacterListFilter.CHAPTER -> (chapterCounts[c.id] ?: 0) > 0
            CharacterListFilter.VOICE -> voiceInfo[c.id]?.needsAttention == true
            CharacterListFilter.MAIN -> c.roleLevel == BookCharacter.ROLE_MAIN
            CharacterListFilter.IMPORTANT -> c.roleLevel == BookCharacter.ROLE_IMPORTANT
            CharacterListFilter.NORMAL -> c.roleLevel !in listOf(BookCharacter.ROLE_MAIN, BookCharacter.ROLE_IMPORTANT)
        }
        inScope && (query.isBlank() || listOf(
            c.displayName(), c.identity, c.roleLabel(),
            voiceInfo[c.id]?.voice.orEmpty(), voiceInfo[c.id]?.source.orEmpty(),
            voiceInfo[c.id]?.status.orEmpty()
        ).any { it.contains(query.trim(), ignoreCase = true) })
    }
    // Keep existing book order within groups; put actual chapter participants first.
    return matching.sortedByDescending { (chapterCounts[it.id] ?: 0) > 0 }
}
