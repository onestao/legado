package io.legado.app.help.readaloud.speech

import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.data.entities.ReadAloudSpeakerGroup
import io.legado.app.data.entities.ReadAloudSpeakerGroupItem
import io.legado.app.help.knowledge.KnowledgeVoiceCatalog
import java.util.concurrent.CancellationException
import java.security.MessageDigest

internal class PreparedCastingCatalog private constructor(
    private val groups: List<ManagedSpeechVoiceGroup>,
    private val sourceGroups: List<ReadAloudSpeakerGroup>,
    private val sourceItems: List<ReadAloudSpeakerGroupItem>,
    private val sourceHttp: List<HttpTTS>,
    private val pluginVersion: Long,
    private val metadataVersion: Long,
    private val guards: Map<String, () -> Unit>,
    private val routeKeys: Map<String, String>
) {
    companion object {
        // getLoginInfo() is the existing local encrypted cache reader; no
        // login JS or provider call. Keep only a process-local digest in
        // the guard, never the credential value or a persisted/logged hash.
        private fun savedLoginFingerprint(source: HttpTTS): String? =
            source.getLoginInfo()?.takeIf { it.isNotBlank() }?.let {
                MessageDigest.getInstance("SHA-256").digest(it.toByteArray(Charsets.UTF_8))
                    .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
            }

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
            val routeKeys = groups.flatMap { it.routes }.associate { SpeechVoiceAssigner.stableRouteKey(it) to SpeechVoiceGroupRepository.routeKey(it) }
            return PreparedCastingCatalog(groups, sourceGroups, sourceItems, http, pluginVersion, metadataVersion, guards, routeKeys)
        }
        /** Exact existing catalog, not a provider discovery or synthesis action.
         * No group membership is required. Keep the same established local
         * route preflight and reference guards for each available current entry. */
        fun prepareAll(
            catalog: () -> List<KnowledgeVoiceCatalog.Entry>
        ): Pair<PreparedCastingCatalog, List<KnowledgeVoiceCatalog.Entry>> {
            val dao = appDb.readAloudSpeakerGroupDao
            val sourceGroups = dao.groups().map { it.copy() }
            val sourceItems = dao.items().map { it.copy() }
            val http = appDb.httpTTSDao.all.map { it.copy() }
            val pluginVersion = TtsPluginManager.catalogVersion.value
            val metadataVersion = TtsEngineMetadataStore.version.value
            val entries = KnowledgeVoiceCatalog.canonicalEntries(catalog())
            val guards = linkedMapOf<String, () -> Unit>()
            val routeKeys = linkedMapOf<String, String>()
            for (entry in entries.filter { it.voice.available }) {
                val route = entry.route
                if (!route.isConfigured || route.engineType !in setOf(
                        SpeechRoute.ENGINE_SYSTEM, SpeechRoute.ENGINE_HTTP, SpeechRoute.ENGINE_PLUGIN)) continue
                // Distinct exact route keys can denote the same physical
                // allocation; each reference still needs its own guard.
                val stable = entry.voice.key
                try {
                    val httpSource = if (route.engineType == SpeechRoute.ENGINE_HTTP) {
                        http.singleOrNull { it.id == route.engineValue.toLongOrNull() } ?: continue
                    } else null
                    val loginRequired = httpSource != null && !httpSource.loginUrl.isNullOrBlank()
                    val loginFingerprint = if (loginRequired)
                        savedLoginFingerprint(checkNotNull(httpSource)) ?: continue else null
                    val referenceGuard = SpeechSelection.prepareCatalogMemberWrite(route)
                    guards[stable] = {
                        referenceGuard()
                        if (loginRequired) check(savedLoginFingerprint(checkNotNull(httpSource)) == loginFingerprint) {
                            "本地登录状态已变化，请重新核对。"
                        }
                    }
                    routeKeys[stable] = entry.voice.key
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Unverified candidates are unavailable, not default/fallback.
                }
            }
            val prepared = PreparedCastingCatalog(emptyList(), sourceGroups, sourceItems, http,
                pluginVersion, metadataVersion, guards, routeKeys)
            check(prepared.matchesSource()) { "本地音色目录已变化，请重新预览。" }
            return prepared to entries
        }

    }

    fun matchesSource(): Boolean {
        val dao = appDb.readAloudSpeakerGroupDao
        return sourceGroups == dao.groups() && sourceItems == dao.items() &&
            sourceHttp == appDb.httpTTSDao.all &&
            pluginVersion == TtsPluginManager.catalogVersion.value &&
            metadataVersion == TtsEngineMetadataStore.version.value
    }

    /** Exact whole-catalog guarded keys; no group prerequisite and no
     * provider call while checking a preview or while committing. */
    fun validRouteKeysAtCommit(): Set<String> {
        if (!matchesSource()) return emptySet()
        val valid = guards.filterValues { guard ->
            try { guard(); true }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { false }
        }.keys
        if (!matchesSource()) return emptySet()
        return valid.mapNotNull(routeKeys::get).toSet()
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
