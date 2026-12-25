package io.legado.app.help.readaloud.speech

import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.data.entities.ReadAloudSpeakerGroup
import io.legado.app.data.entities.ReadAloudSpeakerGroupItem
import java.util.concurrent.CancellationException

internal class PreparedCastingCatalog private constructor(
    private val groups: List<ManagedSpeechVoiceGroup>,
    private val sourceGroups: List<ReadAloudSpeakerGroup>,
    private val sourceItems: List<ReadAloudSpeakerGroupItem>,
    private val sourceHttp: List<HttpTTS>,
    private val pluginVersion: Long,
    private val metadataVersion: Long,
    private val guards: Map<String, () -> Unit>
) {
    companion object {
        fun prepare(http: List<HttpTTS> = appDb.httpTTSDao.all): PreparedCastingCatalog {
            val dao = appDb.readAloudSpeakerGroupDao
            val sourceGroups = dao.groups()
            val sourceItems = dao.items()
            val pluginVersion = TtsPluginManager.catalogVersion.value
            val metadataVersion = TtsEngineMetadataStore.version.value
            val groups = SpeechVoiceGroupRepository.managedGroups(http)
            val guards = linkedMapOf<String, () -> Unit>()
            groups.flatMap { it.routes }.distinctBy(SpeechVoiceAssigner::stableRouteKey).forEach { route ->
                try {
                    guards[SpeechVoiceAssigner.stableRouteKey(route)] = SpeechSelection.prepareCatalogMemberWrite(route)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // An unavailable/stale candidate is not eligible. Other voices remain usable.
                }
            }
            return PreparedCastingCatalog(groups, sourceGroups, sourceItems, http, pluginVersion, metadataVersion, guards)
        }
    }

    fun matchesSource(): Boolean {
        val dao = appDb.readAloudSpeakerGroupDao
        return sourceGroups == dao.groups() && sourceItems == dao.items() &&
            sourceHttp == appDb.httpTTSDao.all &&
            pluginVersion == TtsPluginManager.catalogVersion.value &&
            metadataVersion == TtsEngineMetadataStore.version.value
    }

    /** Also safe for read-only projection outside the transaction. Revalidate inside on commit.
     * Call only inside the same Room transaction as role assignment; no SDK or network lookup. */
    fun validGroupsAtCommit(): List<ManagedSpeechVoiceGroup> {
        if (!matchesSource()) return emptyList()
        val valid = guards.filterValues { guard ->
            try { guard(); true }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { false }
        }.keys
        if (pluginVersion != TtsPluginManager.catalogVersion.value ||
            metadataVersion != TtsEngineMetadataStore.version.value) return emptyList()
        return groups.mapNotNull { group ->
            val routes = group.routes.filter { SpeechVoiceAssigner.stableRouteKey(it) in valid }
            if (routes.isEmpty()) null else group.copy(routes = routes)
        }
    }
}
