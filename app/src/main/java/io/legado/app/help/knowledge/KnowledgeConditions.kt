package io.legado.app.help.knowledge

/** Saved request-specific conditions participate in the same backed-up, reversible history. */
object KnowledgeConditions {
    private val modes = setOf("ROLES", "RELATIONS", "VOICE_REVIEWS", "CASTING")

    private fun recordId(mode: String, scope: String): String {
        require(mode in modes && scope.isNotBlank())
        return KnowledgeStore.stableRecordId(KnowledgeStore.CONDITION, scope, mode)
    }

    fun read(mode: String, scope: String): String {
        val row = KnowledgeStore.instance.recordById(recordId(mode, scope)) ?: return ""
        return runCatching {
            io.legado.app.utils.GSON.fromJson(row.payload, String::class.java)
        }.getOrNull().orEmpty()
    }

    fun save(mode: String, scope: String, value: String): KnowledgeStore.Result {
        require(value.length <= 1500) { "附加要求不能超过 1500 字" }
        val store = KnowledgeStore.instance
        val id = recordId(mode, scope)
        val previous = store.recordById(id)
        val next = KnowledgeStore.record(KnowledgeStore.CONDITION, scope, id, value)
        if (previous != null && KnowledgeStore.equalSnapshot(previous.payload, next.payload)) {
            return KnowledgeStore.Result(true, 0)
        }
        if (previous == null && value.isBlank()) return KnowledgeStore.Result(true, 0)
        return store.commit(store.plan("更新 AI 附加要求", scope, listOf(store.recordChange(next, previous))))
    }
}
