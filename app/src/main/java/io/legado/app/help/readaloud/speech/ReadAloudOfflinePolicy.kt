package io.legado.app.help.readaloud.speech

import java.security.MessageDigest
import java.util.Locale

/**
 * Read-aloud-only execution policy. Persisted SpeechRoute values and role
 * locks are inputs, never modified. The host owns network observations,
 * trusted voice capability discovery, dispatch/cancellation and cache I/O.
 *
 * A Snapshot is immutable. Keep one current Snapshot per playback session.
 * Serialize replacement of that snapshot and the final publication of a
 * synthesized/cached result under the same host lock; isCurrent alone is not
 * an atomic commit. Never carry a permit across playback sessions.
 */
internal object ReadAloudOfflinePolicy {
    enum class Mode { NORMAL, AUTO, LOCAL_ONLY }
    enum class Connectivity { VALIDATED, UNAVAILABLE, UNKNOWN }
    enum class Capability { LOCAL_VERIFIED, NETWORK, UNKNOWN }

    /**
     * Host must gate its actual text, role-analysis, BGM and prefetch dispatch
     * before invoking any network-capable code. CACHED roles means the host
     * already verified the exact book/chapter content and analysis identity;
     * a stale, incomplete or merely existing cache is not an exact hit.
     */
    enum class ContentPlan {
        LEGACY,
        LOCAL_CACHED_ROLES,
        LOCAL_NARRATOR,
        PAUSE_MISSING_LOCAL_TEXT
    }

    /** Adapter supplies canonical identifiers, not display names or raw config. */
    data class RouteIdentity(
        val engineType: String,
        val engineValue: String,
        val voiceId: String
    ) {
        override fun toString(): String = "RouteIdentity(REDACTED)"
    }

    /** Immutable attribution of the desired persisted route, including a role lock. */
    data class Desired(
        val route: RouteIdentity?,
        val roleKey: String,
        val roleLocked: Boolean = false,
        val localeTag: String? = null,
        val preferredLocal: RouteIdentity? = null
    ) {
        override fun toString(): String = "Desired(REDACTED)"
    }

    /**
     * Capability is supplied by the trusted local catalog adapter, based on
     * the exact installed provider AND speaker/Voice. Unknown is never local.
     * cacheRevision is an opaque, non-secret identity of the exact engine,
     * configuration, generation and voice; never a credential or request body.
     * allowed combines user suppression and actual playback availability.
     */
    data class Candidate(
        val identity: RouteIdentity,
        val capability: Capability,
        val cacheRevision: String,
        val localeTag: String? = null,
        val allowed: Boolean = true,
        val priority: Int = 0
    ) {
        override fun toString(): String = "Candidate(capability=$capability, allowed=$allowed)"
    }

    class Snapshot internal constructor(
        val mode: Mode,
        val connectivity: Connectivity,
        val generation: Long,
        val onlineAllowed: Boolean,
        internal val epoch: Any
    ) {
        val localOnly: Boolean get() = !onlineAllowed
        override fun toString(): String =
            "Snapshot(mode=$mode, connectivity=$connectivity, generation=$generation, localOnly=$localOnly)"
    }

    /** Not a network or quota authorization; it only proves policy admission. */
    class Permit internal constructor(
        internal val epoch: Any,
        internal val candidate: Candidate
    ) {
        override fun toString(): String = "Permit(REDACTED)"
    }

    sealed interface Selection {
        val desired: Desired

        /** Do not change legacy selection/fallback or rewrite its stored route. */
        data class UseLegacy(override val desired: Desired) : Selection

        /** A temporary runtime projection. Candidate identity is the cache/actual route. */
        data class UseLocal(
            override val desired: Desired,
            val candidate: Candidate
        ) : Selection

        /** Pause at the current cue; never silently synthesize or dispatch remotely. */
        data class NoLocalVoice(override val desired: Desired) : Selection
    }

    fun start(mode: Mode, connectivity: Connectivity): Snapshot =
        Snapshot(mode, connectivity, 1L, initialOnline(mode, connectivity), Any())

    /**
     * AUTO loss/unknown is immediately restrictive. AUTO recovery waits for
     * a safe cue/chapter boundary (not an arbitrary callback). A connectivity
     * observation alone does not invalidate ongoing local work while recovery
     * is pending. NORMAL deliberately preserves existing behavior.
     */
    fun updateConnectivity(
        snapshot: Snapshot,
        connectivity: Connectivity,
        atSafeBoundary: Boolean = false
    ): Snapshot {
        val online = when (snapshot.mode) {
            Mode.NORMAL -> true
            Mode.LOCAL_ONLY -> false
            Mode.AUTO -> connectivity == Connectivity.VALIDATED &&
                (snapshot.onlineAllowed || atSafeBoundary)
        }
        if (snapshot.onlineAllowed != online) {
            return rotated(snapshot, snapshot.mode, connectivity, online)
        }
        if (snapshot.connectivity == connectivity) return snapshot
        return Snapshot(snapshot.mode, connectivity, snapshot.generation, online, snapshot.epoch)
    }

    /** An explicit user mode change supersedes every previous dispatch. */
    fun changeMode(snapshot: Snapshot, mode: Mode): Snapshot {
        if (snapshot.mode == mode) return snapshot
        return rotated(snapshot, mode, snapshot.connectivity, initialOnline(mode, snapshot.connectivity))
    }

    /**
     * Invalidate on book/cue ownership replacement, canceled work, relevant
     * catalog revision or playback stop. The caller chooses the right event
     * granularity; stop/restart uses start() for a fresh session identity.
     */
    fun invalidate(snapshot: Snapshot): Snapshot =
        rotated(snapshot, snapshot.mode, snapshot.connectivity, snapshot.onlineAllowed)

    /** No new role inference is needed to listen offline. Never invent roles. */
    fun contentPlan(
        snapshot: Snapshot,
        localTextAvailable: Boolean,
        multiRoleEnabled: Boolean,
        exactCachedRoleAnalysis: Boolean
    ): ContentPlan = when {
        snapshot.onlineAllowed -> ContentPlan.LEGACY
        !localTextAvailable -> ContentPlan.PAUSE_MISSING_LOCAL_TEXT
        multiRoleEnabled && exactCachedRoleAnalysis -> ContentPlan.LOCAL_CACHED_ROLES
        else -> ContentPlan.LOCAL_NARRATOR
    }

    fun resolve(
        snapshot: Snapshot,
        desired: Desired,
        candidates: List<Candidate>,
        exclusions: Set<RouteIdentity> = emptySet()
    ): Selection {
        if (snapshot.onlineAllowed) return Selection.UseLegacy(desired)
        // Conflicting records for one canonical identity are ambiguous, even
        // if one happens to appear earlier or advertises LOCAL_VERIFIED.
        val pool = candidates.groupBy { it.identity }.mapNotNull { (_, rows) ->
            rows.distinct().singleOrNull()
        }.filter {
            it.identity !in exclusions && eligibleLocal(it) &&
                compatibility(desired.localeTag, it.localeTag) > 0
        }
        // Precompute each expensive digest once; no catalog-size repeated sort
        // or hashing inside comparator calls. One stable minimum is sufficient.
        val selected = pool.asSequence()
            .map { RankedCandidate(it, compatibility(desired.localeTag, it.localeTag),
                rendezvous(desired.roleKey, it.identity)) }
            .minWithOrNull(
                compareByDescending<RankedCandidate> { it.candidate.identity == desired.route }
                    .thenByDescending { it.candidate.identity == desired.preferredLocal }
                    .thenByDescending { it.localeRank }
                    .thenByDescending { it.candidate.priority }
                    .thenByDescending { it.roleRank }
                    .thenBy { it.candidate.identity.engineType }
                    .thenBy { it.candidate.identity.engineValue }
                    .thenBy { it.candidate.identity.voiceId }
            )?.candidate
        return selected?.let { Selection.UseLocal(desired, it) } ?: Selection.NoLocalVoice(desired)
    }

    private data class RankedCandidate(val candidate: Candidate, val localeRank: Int, val roleRank: String)

    /**
     * Gate every actual synthesis route (including stream/fallback/prefetch).
     * A local-only route needs explicit evidence and a concrete speaker, not
     * merely an engine default. In online mode preserve legacy availability.
     */
    fun admit(snapshot: Snapshot, candidate: Candidate): Permit? {
        if (!eligibleForSnapshot(snapshot, candidate)) return null
        return Permit(snapshot.epoch, candidate)
    }

    /**
     * Gate playback/cache publication with the CURRENT capability/revision
     * from a fresh trusted catalog lookup and the actual synthesis receipt.
     * An old file-plugin request must not be accepted as a new revision.
     */
    fun isCurrent(snapshot: Snapshot, permit: Permit, actual: Candidate): Boolean =
        snapshot.epoch === permit.epoch &&
            eligibleForSnapshot(snapshot, actual) &&
            permit.candidate.identity == actual.identity &&
            permit.candidate.cacheRevision == actual.cacheRevision &&
            permit.candidate.capability == actual.capability &&
            permit.candidate.localeTag == actual.localeTag

    private fun eligibleForSnapshot(snapshot: Snapshot, candidate: Candidate): Boolean {
        if (!candidate.allowed || candidate.cacheRevision.isBlank() || candidate.identity.engineType.isBlank()) {
            return false
        }
        return snapshot.onlineAllowed || eligibleLocal(candidate)
    }

    private fun eligibleLocal(candidate: Candidate): Boolean {
        val id = candidate.identity
        if (!candidate.allowed || candidate.capability != Capability.LOCAL_VERIFIED ||
            candidate.cacheRevision.isBlank() || id.engineValue.isBlank() ||
            id.voiceId.isBlank() || parseLocale(candidate.localeTag) == null
        ) return false
        // G4-M imported file TTS is transport-backed HTTP, not an audited local
        // synthesis implementation. Do not accept even a mislabeled descriptor.
        return when (id.engineType) {
            "system" -> true
            "plugin" -> !id.engineValue.startsWith("file:", ignoreCase = true)
            else -> false
        }
    }

    private fun initialOnline(mode: Mode, connectivity: Connectivity): Boolean = when (mode) {
        Mode.NORMAL -> true
        Mode.AUTO -> connectivity == Connectivity.VALIDATED
        Mode.LOCAL_ONLY -> false
    }

    private fun rotated(
        snapshot: Snapshot,
        mode: Mode,
        connectivity: Connectivity,
        online: Boolean
    ): Snapshot {
        check(snapshot.generation != Long.MAX_VALUE) { "Read-aloud policy generation exhausted" }
        return Snapshot(mode, connectivity, snapshot.generation + 1L, online, Any())
    }

    // Locale evidence must be an explicit valid BCP-47 tag. An unspecified
    // desired locale allows a known candidate locale; an invalid explicit
    // desired locale cannot select an arbitrary language.
    private fun parseLocale(tag: String?): Locale? {
        if (tag.isNullOrBlank()) return null
        return runCatching { Locale.Builder().setLanguageTag(tag).build() }
            .getOrNull()?.takeIf { it.language.isNotBlank() && it.language != "und" }
    }

    private fun script(locale: Locale): String = locale.script.ifBlank {
        // Important for Chinese audio catalogs which commonly omit script.
        if (locale.language == "zh") when (locale.country) {
            "CN", "SG" -> "Hans"
            "TW", "HK", "MO" -> "Hant"
            else -> ""
        } else ""
    }

    private fun compatibility(requiredTag: String?, candidateTag: String?): Int {
        val actual = parseLocale(candidateTag) ?: return 0
        if (requiredTag.isNullOrBlank()) return 1
        val required = parseLocale(requiredTag) ?: return 0
        if (required.language != actual.language) return 0
        val requiredScript = script(required)
        val actualScript = script(actual)
        if (requiredScript.isNotBlank() && requiredScript != actualScript) return 0
        if (required.toLanguageTag() == actual.toLanguageTag()) return 3
        if (required.country.isNotBlank() && required.country == actual.country) return 2
        return 1
    }

    /** Rendezvous ranking makes selection deterministic and input-order independent. */
    private fun rendezvous(roleKey: String, identity: RouteIdentity): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (field in listOf(roleKey, identity.engineType, identity.engineValue, identity.voiceId)) {
            val bytes = field.toByteArray(Charsets.UTF_8)
            val size = bytes.size
            digest.update(byteArrayOf(
                (size ushr 24).toByte(), (size ushr 16).toByte(),
                (size ushr 8).toByte(), size.toByte()
            ))
            digest.update(bytes)
        }
        val bytes = digest.digest()
        val hex = "0123456789abcdef"
        return buildString(bytes.size * 2) {
            for (byte in bytes) {
                val value = byte.toInt() and 255
                append(hex[value ushr 4])
                append(hex[value and 15])
            }
        }
    }
}
