package io.legado.app.help.knowledge

import io.legado.app.help.readaloud.speech.SpeakerCastingGender

data class KnowledgeCastingRole(
    val roleKey: String,
    val role: KnowledgeRole,
    val existingVoiceKey: String? = null,
    val locked: Boolean = false,
    /** Explicit selection from the current catalog, not an external ID or AI-invented key. */
    val requestedVoiceKey: String? = null
)

data class KnowledgeCastingOptions(
    val allowReuse: Boolean = false,
    val replaceExisting: Boolean = false,
    val selectedGroupIds: Set<String> = emptySet(),
    val preferredTags: List<String> = emptyList()
)

enum class KnowledgeCastingStatus { PRESERVED, ASSIGNED, REUSED, UNASSIGNED, CONFLICT }

data class KnowledgeCastingEntry(
    val roleKey: String,
    val roleName: String,
    val previousVoiceKey: String?,
    val proposedVoiceKey: String?,
    val status: KnowledgeCastingStatus,
    val reason: String,
    val candidateVoiceKeys: List<String> = emptyList()
)

data class KnowledgeCastingPlan(val entries: List<KnowledgeCastingEntry>) {
    val changed: List<KnowledgeCastingEntry> get() = entries.filter {
        it.status in setOf(KnowledgeCastingStatus.ASSIGNED, KnowledgeCastingStatus.REUSED) &&
            it.previousVoiceKey != it.proposedVoiceKey
    }
}

/** Pure whole-book planner. No route setup, persistence or synthesis is performed. */
object KnowledgeVoiceAssignment {
    fun plan(
        roles: List<KnowledgeCastingRole>,
        local: List<KnowledgeLocalVoice>,
        options: KnowledgeCastingOptions = KnowledgeCastingOptions()
    ): KnowledgeCastingPlan {
        require(roles.all { it.roleKey.isNotBlank() } && roles.map { it.roleKey }.toSet().size == roles.size)
        val catalog = local.groupBy { it.key }.values.mapNotNull { it.distinct().singleOrNull() }
            .filter { it.key.isNotBlank() }
        val byKey = catalog.associateBy { it.key }
        val result = linkedMapOf<String, KnowledgeCastingEntry>()
        val occupied = hashMapOf<String, Int>()
        val candidates = linkedMapOf<String, List<KnowledgeLocalVoice>>()
        val pending = roles.sortedWith(compareByDescending<KnowledgeCastingRole> { importance(it.role.roleType) }
            .thenBy { it.roleKey })
        fun entry(role: KnowledgeCastingRole, proposed: String?, status: KnowledgeCastingStatus, reason: String,
                  keys: List<String> = emptyList()) =
            KnowledgeCastingEntry(role.roleKey, role.role.name, role.existingVoiceKey, proposed, status, reason, keys)
        fun occupy(key: String?) {
            if (key.isNullOrBlank()) return
            val identity = byKey[key]?.let(::allocationIdentity) ?: "key:$key"
            occupied[identity] = (occupied[identity] ?: 0) + 1
        }
        // Reserve old routes during a preview, including those eligible for replacement.
        // If any replacement fails, the original must stay usable and not be given away.
        pending.forEach { occupy(it.existingVoiceKey) }

        // All locked / existing mappings occupy seats before new roles, including unknown old routes.
        for (role in pending) {
            if (role.locked || (!options.replaceExisting && !role.existingVoiceKey.isNullOrBlank())) {
                result[role.roleKey] = entry(role, role.existingVoiceKey, KnowledgeCastingStatus.PRESERVED,
                    if (role.locked) "保留锁定配音" else "保留现有配音")
            } else {
                val eligible = catalog.filter { isEligible(role.role, it, options) }
                val hint = role.role.voice ?: KnowledgeVoiceHint()
                val exact = KnowledgeVoiceMatcher.match(hint, eligible, role.role.gender, role.role.age).exactVoiceKey
                val ranked = eligible.sortedWith(compareByDescending<KnowledgeLocalVoice> { it.key == exact }
                    .thenByDescending { agePreference(role.role.age, it) }
                    .thenByDescending {
                        KnowledgeVoiceMatcher.similarity(hint, it, role.role.gender, role.role.age, options.preferredTags)
                    }.thenBy { it.key })
                candidates[role.roleKey] = if (role.requestedVoiceKey.isNullOrBlank()) ranked
                    else ranked.filter { it.key == role.requestedVoiceKey }
            }
        }

        // Unique assignment with augmenting paths. Try an unused candidate before moving another
        // role; this avoids unnecessary duplication when a greedy assignment would strand a role.
        val allocated = linkedMapOf<String, KnowledgeLocalVoice>()
        val owner = hashMapOf<String, String>()
        fun augment(roleKey: String, seen: MutableSet<String>): Boolean {
            val pool = candidates[roleKey].orEmpty()
            for (v in pool) {
                val identity = allocationIdentity(v)
                if (identity in seen || (occupied[identity] ?: 0) > 0 || owner.containsKey(identity)) continue
                seen.add(identity)
                allocated[roleKey] = v
                owner[identity] = roleKey
                return true
            }
            for (v in pool) {
                val identity = allocationIdentity(v)
                if ((occupied[identity] ?: 0) > 0 || !seen.add(identity)) continue
                val old = owner[identity] ?: continue
                if (old == roleKey) continue
                if (augment(old, seen)) {
                    allocated[roleKey] = v
                    owner[identity] = roleKey
                    return true
                }
            }
            return false
        }
        for (r in pending) {
            if (r.roleKey !in result) augment(r.roleKey, hashSetOf())
        }
        allocated.values.forEach { occupy(it.key) }
        for (r in pending) {
            if (r.roleKey in result) continue
            val keys = candidates[r.roleKey].orEmpty().map { it.key }
            val v = allocated[r.roleKey]
            if (v != null) {
                result[r.roleKey] = entry(r, v.key, KnowledgeCastingStatus.ASSIGNED, "建议未占用的合格音色", keys)
                continue
            }
            if (options.allowReuse && keys.isNotEmpty()) {
                val fallback = candidates.getValue(r.roleKey).minWithOrNull(
                    compareBy<KnowledgeLocalVoice> { occupied[allocationIdentity(it)] ?: 0 }
                        .thenBy { keys.indexOf(it.key) })
                if (fallback != null) {
                    occupy(fallback.key)
                    result[r.roleKey] = entry(r, fallback.key, KnowledgeCastingStatus.REUSED, "音色不足，按已允许策略复用", keys)
                    continue
                }
            }
            result[r.roleKey] = entry(r, r.existingVoiceKey,
                if (keys.isEmpty() && !r.requestedVoiceKey.isNullOrBlank()) KnowledgeCastingStatus.CONFLICT else KnowledgeCastingStatus.UNASSIGNED,
                if (keys.isEmpty()) "无符合性别、年龄及启用分组的可用候选，保留原配置" else "合格音色不足，未允许复用，保留原配置", keys)
        }
        return KnowledgeCastingPlan(roles.map { result.getValue(it.roleKey) })
    }

    internal fun isEligible(role: KnowledgeRole, voice: KnowledgeLocalVoice, options: KnowledgeCastingOptions): Boolean {
        if (!voice.available || voice.key.isBlank()) return false
        val gender = KnowledgeVoiceMatcher.voiceGender(role.gender)
        val vg = KnowledgeVoiceMatcher.voiceGender(voice.gender)
        if (gender in setOf("male", "female") && vg.isNotBlank() && vg != gender) return false
        val age = KnowledgeVoiceMatcher.ageBand(role.age)
        val va = KnowledgeVoiceMatcher.ageBand(voice.age)
        if (age.isNotBlank() && va.isNotBlank() && age != va &&
            !(va == "adult" && age in setOf("young", "middle"))) return false
        if (role.voice?.language?.isNotBlank() == true && voice.hint.language.isNotBlank() &&
            KnowledgeVoiceMatcher.normalized(role.voice.language) != KnowledgeVoiceMatcher.normalized(voice.hint.language)) return false
        return voice.enabledGroups.any { group ->
            val ga = KnowledgeVoiceMatcher.ageBand(group.age.ifBlank { group.name })
            (options.selectedGroupIds.isEmpty() || group.id in options.selectedGroupIds) &&
                SpeakerCastingGender.accepts(group.gender, group.name, gender) &&
                (age.isBlank() || ga.isBlank() || ga == age || (ga == "adult" && age in setOf("young", "middle")))
        }
    }

    private fun agePreference(age: String, v: KnowledgeLocalVoice): Int {
        val a = KnowledgeVoiceMatcher.ageBand(age)
        if (a.isBlank()) return 0
        return if (a == KnowledgeVoiceMatcher.ageBand(v.age)) 2
        else if (v.enabledGroups.any { a == KnowledgeVoiceMatcher.ageBand(it.age.ifBlank { it.name }) }) 1 else 0
    }

    private fun importance(roleType: String): Int = when {
        roleType.contains("主角") || roleType.equals("main", true) -> 2
        roleType.contains("重要") || roleType.contains("核心") || roleType.equals("important", true) -> 1
        else -> 0
    }

    private fun allocationIdentity(v: KnowledgeLocalVoice): String =
        if (v.hint.engine.isNotBlank() && v.hint.voiceId.isNotBlank()) {
                "identity:" + listOf(v.hint.engine.trim().lowercase(), v.hint.voiceId.trim(), v.hint.mode.trim(),
                    v.hint.modelVersion.trim()).joinToString("|") { "${it.length}:$it" }
            } else "key:${v.key}"
}
