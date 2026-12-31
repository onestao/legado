package io.legado.app.help.readaloud.speech

import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.config.AppConfig
import io.legado.app.model.ReadBook

object SpeechRouteSanitizer {

    data class CleanupResult(
        val characterCount: Int = 0,
        val bookCount: Int = 0,
        val speakerGroupItemCount: Int = 0,
        val globalCleared: Boolean = false
    ) {
        val changed: Boolean
            get() = characterCount > 0 || bookCount > 0 || speakerGroupItemCount > 0 || globalCleared
    }

    fun validOrNull(
        route: SpeechRoute?,
        httpTtsList: List<HttpTTS> = appDb.httpTTSDao.all
    ): SpeechRoute? {
        if (route == null || !route.isConfigured) return route
        return if (isValid(route, httpTtsList)) route else null
    }

    fun validOrDefault(
        route: SpeechRoute?,
        httpTtsList: List<HttpTTS> = appDb.httpTTSDao.all
    ): SpeechRoute {
        return validOrNull(route, httpTtsList) ?: SpeechRoute()
    }

    fun cleanDeletedHttpTts(httpTTS: HttpTTS): CleanupResult {
        val deletedId = httpTTS.id.toString()
        var characterCount = 0
        var bookCount = 0

        appDb.bookCharacterDao.allCharacters()
            .filter { routeReferencesHttpTts(it.speechRouteJson, deletedId) }
            .forEach { character ->
                SpeechVoiceGroupRepository.markInvalidRoute(
                    SpeechRoute.fromJson(character.speechRouteJson),
                    reason = "HTTP TTS 已删除"
                )
                appDb.bookCharacterDao.updateCharacter(
                    character.copy(
                        speechRouteJson = "",
                        updatedAt = System.currentTimeMillis()
                    )
                )
                characterCount++
            }

        appDb.bookDao.all
            .filter { routeReferencesHttpTts(it.getTtsEngine(), deletedId) }
            .forEach { book ->
                SpeechVoiceGroupRepository.markInvalidRoute(
                    SpeechRoute.fromTtsEngineValue(book.getTtsEngine()),
                    reason = "HTTP TTS 已删除"
                )
                book.setTtsEngine(null)
                appDb.bookDao.update(book)
                bookCount++
            }

        val globalCleared = routeReferencesHttpTts(AppConfig.ttsEngine, deletedId)
        if (globalCleared) {
            SpeechVoiceGroupRepository.markInvalidRoute(
                SpeechRoute.fromTtsEngineValue(AppConfig.ttsEngine),
                reason = "HTTP TTS 已删除"
            )
            AppConfig.ttsEngine = null
        }
        ReadBook.book?.takeIf { routeReferencesHttpTts(it.getTtsEngine(), deletedId) }?.setTtsEngine(null)
        val groupsById = appDb.readAloudSpeakerGroupDao.groups().associateBy { it.id }
        val speakerItems = appDb.readAloudSpeakerGroupDao.items()
            .filter {
                it.engineType == SpeechRoute.ENGINE_HTTP &&
                    it.engineValue == deletedId &&
                    groupsById[it.groupId]?.let(SpeechVoiceGroupRepository::isInvalidGroup) != true
            }
        SpeechVoiceGroupRepository.markInvalidItems(speakerItems, reason = "HTTP TTS 已删除")

        return CleanupResult(
            characterCount = characterCount,
            bookCount = bookCount,
            speakerGroupItemCount = speakerItems.size,
            globalCleared = globalCleared
        )
    }

    fun cleanInvalidRoutes(): CleanupResult {
        val httpTtsList = appDb.httpTTSDao.all
        var characterCount = 0
        var bookCount = 0

        appDb.bookCharacterDao.allCharacters()
            .filter { it.speechRouteJson.isNotBlank() }
            .filter { shouldCleanStoredRoute(SpeechRoute.fromJson(it.speechRouteJson), httpTtsList) }
            .forEach { character ->
                SpeechVoiceGroupRepository.markInvalidRoute(
                    SpeechRoute.fromJson(character.speechRouteJson),
                    reason = "发言人已失效"
                )
                appDb.bookCharacterDao.updateCharacter(
                    character.copy(
                        speechRouteJson = "",
                        updatedAt = System.currentTimeMillis()
                    )
                )
                characterCount++
            }

        appDb.bookDao.all
            .filter { it.getTtsEngine().isNullOrBlank().not() }
            .filter { shouldCleanStoredRoute(SpeechRoute.fromTtsEngineValue(it.getTtsEngine()), httpTtsList) }
            .forEach { book ->
                SpeechVoiceGroupRepository.markInvalidRoute(
                    SpeechRoute.fromTtsEngineValue(book.getTtsEngine()),
                    reason = "发言人已失效"
                )
                book.setTtsEngine(null)
                appDb.bookDao.update(book)
                bookCount++
            }

        val globalCleared = AppConfig.ttsEngine?.let {
            shouldCleanStoredRoute(SpeechRoute.fromTtsEngineValue(it), httpTtsList)
        } ?: false
        if (globalCleared) {
            SpeechVoiceGroupRepository.markInvalidRoute(
                SpeechRoute.fromTtsEngineValue(AppConfig.ttsEngine),
                reason = "发言人已失效"
            )
            AppConfig.ttsEngine = null
        }
        ReadBook.book?.takeIf {
            shouldCleanStoredRoute(SpeechRoute.fromTtsEngineValue(it.getTtsEngine()), httpTtsList)
        }?.setTtsEngine(null)
        val groupsById = appDb.readAloudSpeakerGroupDao.groups().associateBy { it.id }
        val invalidSpeakerItems = appDb.readAloudSpeakerGroupDao.items()
            .filter { item ->
                groupsById[item.groupId]?.let(SpeechVoiceGroupRepository::isInvalidGroup) != true &&
                    item.engineType != SpeechRoute.ENGINE_PLUGIN &&
                    !io.legado.app.help.readaloud.plugin.TtsPluginManager.isFileEngineCode(item.engineValue) &&
                    !SpeechVoiceGroupRepository.isValidItem(item, httpTtsList)
            }
        SpeechVoiceGroupRepository.markInvalidItems(invalidSpeakerItems, reason = "发言人已失效")

        return CleanupResult(
            characterCount = characterCount,
            bookCount = bookCount,
            speakerGroupItemCount = invalidSpeakerItems.size,
            globalCleared = globalCleared
        )
    }

    private fun shouldCleanStoredRoute(route: SpeechRoute, httpTtsList: List<HttpTTS>): Boolean {
        // A refresh, disabled engine or OS uninstall can hide a plugin speaker.
        // Keep the stored choice; playback availability is evaluated separately.
        return route.engineType != SpeechRoute.ENGINE_PLUGIN && validOrNull(route, httpTtsList) == null
    }

    private fun routeReferencesHttpTts(value: String?, httpTtsId: String): Boolean {
        val raw = value?.trim().orEmpty()
        if (raw.isBlank()) return false
        val route = SpeechRoute.fromTtsEngineValue(raw)
        return route.engineType == SpeechRoute.ENGINE_HTTP && route.engineValue == httpTtsId
    }

    internal fun isStructurallyValidPluginRoute(
        route: SpeechRoute,
        dynamicCatalog: Boolean = false,
        groups: () -> List<SpeechVoiceEngineGroup>
    ): Boolean {
        // File-plugin imports/updates/removals may temporarily hide an exact speaker.
        // Stored routes remain untouched; strict playback and explicit selection use availability.
        if (io.legado.app.help.readaloud.plugin.TtsPluginManager.isFileEngineCode(route.engineValue)) return true
        // Dynamic presence is availability, not structural validity of a historical binding.
        if (dynamicCatalog) return true
        // A suppressed voice can disappear from a dynamic catalog refresh. Keep
        // the stored binding as intentionally unavailable, never rewrite it.
        if (route.toneID.isNotBlank() &&
            TtsEngineMetadataStore.pluginSpeakerStatus(route.engineValue, route.toneID) != PluginSpeakerStatus.ENABLED) {
            return true
        }
        val group = groups().firstOrNull { it.engineValue.equals(route.engineValue, ignoreCase = true) } ?: return true
        if (route.toneID.isBlank()) return true
        return group.options.isEmpty() || group.options.any { it.toneID == route.toneID }
    }

    private fun isValid(route: SpeechRoute, httpTtsList: List<HttpTTS>): Boolean {
        if (!route.isConfigured) return true
        if (route.engineType == SpeechRoute.ENGINE_PLUGIN) {
            return isStructurallyValidPluginRoute(route, dynamicCatalog =
                io.legado.app.help.readaloud.plugin.TtsPluginManager.isDynamicCatalog(route.engineValue)) {
                SpeechVoiceCatalogRepository.pluginGroups(includeDisabled = true, includeSuppressedSpeakers = true)
            }
        }
        if (route.engineType != SpeechRoute.ENGINE_HTTP) return true
        val id = route.engineValue.toLongOrNull() ?: return false
        val httpTTS = httpTtsList.firstOrNull { it.id == id } ?: return false
        if (route.toneID.isBlank()) return true
        val speakers = SpeechVoiceCatalogRepository
            .speakerGroups(httpTTS)
            .flatMap { it.items }
        return speakers.any { it.toneID == route.toneID }
    }
}
