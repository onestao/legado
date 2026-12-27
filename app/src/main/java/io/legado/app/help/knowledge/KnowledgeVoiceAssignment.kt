package io.legado.app.help.knowledge

import io.legado.app.help.readaloud.speech.SpeakerCastingGender

data class KnowledgeCastingRole(
    val roleKey: String,
    val role: KnowledgeRole,
    val existingVoiceKey: String? = null,
    val locked: Boolean = false,
    /** Explicit selection from the current catalog, not an external ID or AI-invented key. */
    val requestedVoiceKey: String? = null,
    val lockReason: String = "保留锁定配音",
    /** Known exact configured identity, even when the old route is absent from the current catalog. */
    val existingAllocationId: String? = null
)

data class KnowledgeCastingOptions(
    val allowReuse: Boolean = false,
    val replaceExisting: Boolean = false,
    val selectedGroupIds: Set<String> = emptySet(),
    val preferredTags: List<String> = emptyList(),
    val mode: KnowledgeCastingMode = if (replaceExisting) KnowledgeCastingMode.REASSIGN_EXPLICIT else KnowledgeCastingMode.FILL_BLANKS,
    val autoRoleIds: Set<Long> = emptySet(),
    val catalogScope: KnowledgeCastingCatalogScope = KnowledgeCastingCatalogScope.LEGACY_SELECTED_GROUPS,
    val preferSelectedGroups: Boolean = false,
    val excludedAllocationIds: Set<String> = emptySet()
)

enum class KnowledgeCastingCatalogScope { LEGACY_SELECTED_GROUPS, ALL_VERIFIED, SELECTED_GROUPS_ONLY }

enum class KnowledgeCastingMode { FILL_BLANKS, REASSIGN_AUTO, REASSIGN_EXPLICIT }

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
        if (options.mode == KnowledgeCastingMode.REASSIGN_AUTO) {
            require(options.replaceExisting)
            val eligibleIds = roles.filter { !it.locked && !it.existingVoiceKey.isNullOrBlank() }
                .mapNotNull { it.roleKey.toLongOrNull() }.toSet()
            require(options.autoRoleIds.all { it > 0 && it in eligibleIds })
        }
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
        fun occupy(key: String?, configuredIdentity: String? = null) {
            if (key.isNullOrBlank()) return
            val identity = configuredIdentity?.takeIf { it.isNotBlank() }
                ?: byKey[key]?.let(::allocationIdentity) ?: "key:$key"
            occupied[identity] = (occupied[identity] ?: 0) + 1
        }
        // Reserve old routes during a preview, including those eligible for replacement.
        // If any replacement fails, the original must stay usable and not be given away.
        pending.forEach { occupy(it.existingVoiceKey, it.existingAllocationId) }

        // All locked / existing mappings occupy seats before new roles, including unknown old routes.
        for (role in pending) {
            val outsideAutoScope = options.mode == KnowledgeCastingMode.REASSIGN_AUTO &&
                (role.existingVoiceKey.isNullOrBlank() || role.roleKey.toLongOrNull()?.let { it in options.autoRoleIds } != true)
            if (role.locked || outsideAutoScope ||
                (!options.replaceExisting && !role.existingVoiceKey.isNullOrBlank())) {
                result[role.roleKey] = entry(role, role.existingVoiceKey, KnowledgeCastingStatus.PRESERVED,
                    if (role.locked) role.lockReason else if (outsideAutoScope) "未选入本次自动配音重配" else "保留现有配音")
            } else {
                val eligible = catalog.filter { isEligible(role.role, it, options) }
                val hint = role.role.voice ?: KnowledgeVoiceHint()
                val exact = KnowledgeVoiceMatcher.match(hint, eligible, role.role.gender, role.role.age).exactVoiceKey
                val ranked = eligible.sortedWith(compareByDescending<KnowledgeLocalVoice> {
                        options.catalogScope == KnowledgeCastingCatalogScope.ALL_VERIFIED &&
                            options.preferSelectedGroups &&
                            it.enabledGroups.any { group -> group.id in options.selectedGroupIds }
                    }.thenByDescending { it.key == exact }
                    .thenByDescending { agePreference(role.role.age, it) }
                    .thenByDescending {
                        KnowledgeVoiceMatcher.similarity(hint, it, role.role.gender, role.role.age, options.preferredTags)
                    }.thenBy { it.key })
                // Existing seats remain reserved throughout preview. A bulk
                // replacement must not propose its own unchanged binding.
                val replacements = if (options.mode == KnowledgeCastingMode.REASSIGN_AUTO) {
                    val ownIdentity = role.existingAllocationId?.takeIf { it.isNotBlank() }
                        ?: role.existingVoiceKey?.let(byKey::get)?.let(::allocationIdentity)
                    ranked.filter { it.key != role.existingVoiceKey && allocationIdentity(it) != ownIdentity }
                } else ranked
                candidates[role.roleKey] = if (role.requestedVoiceKey.isNullOrBlank()) replacements
                    else replacements.filter { it.key == role.requestedVoiceKey }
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
        if (!voice.available || voice.key.isBlank() || allocationIdentity(voice) in options.excludedAllocationIds) return false
        val gender = KnowledgeVoiceMatcher.voiceGender(role.gender)
        // In the new whole-catalog policy, undeclared/unknown is not a
        // fabricated neutral classification (the historical matcher treated
        // those labels alike). Known opposite gender remains ineligible.
        val vg = if (options.catalogScope == KnowledgeCastingCatalogScope.LEGACY_SELECTED_GROUPS)
            KnowledgeVoiceMatcher.voiceGender(voice.gender)
        else KnowledgeVoiceGroupRules.declaredGender(voice.gender).orEmpty()
        if (gender in setOf("male", "female") && vg.isNotBlank() && vg != gender) return false
        val age = KnowledgeVoiceMatcher.ageBand(role.age)
        val va = KnowledgeVoiceMatcher.ageBand(voice.age)
        if (age.isNotBlank() && va.isNotBlank() && age != va &&
            !(va == "adult" && age in setOf("young", "middle"))) return false
        if (role.voice?.language?.isNotBlank() == true && voice.hint.language.isNotBlank() &&
            KnowledgeVoiceMatcher.normalized(role.voice.language) != KnowledgeVoiceMatcher.normalized(voice.hint.language)) return false
        if (options.catalogScope == KnowledgeCastingCatalogScope.ALL_VERIFIED) return true
        if (options.catalogScope == KnowledgeCastingCatalogScope.SELECTED_GROUPS_ONLY &&
            options.selectedGroupIds.isEmpty()) return false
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

    internal fun allocationIdentity(v: KnowledgeLocalVoice): String =
        if (v.physicalAllocationId.isNotBlank()) v.physicalAllocationId
        else if (v.hint.engine.isNotBlank() && v.hint.voiceId.isNotBlank()) {
                "identity:" + listOf(v.hint.engine.trim().lowercase(), v.hint.voiceId.trim(), v.hint.mode.trim(),
                    v.hint.modelVersion.trim()).joinToString("|") { "${it.length}:$it" }
            } else "key:${v.key}"
}
