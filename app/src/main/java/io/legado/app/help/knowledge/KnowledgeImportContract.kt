package io.legado.app.help.knowledge

import androidx.annotation.Keep

/** Portable, data-only candidate model. IDs are external references, never Room primary keys. */
@Keep data class KnowledgeBook(
    val title: String = "",
    val author: String = "",
    val edition: String = "",
    val coverage: String = ""
)

@Keep data class KnowledgeEvidence(
    val source: String = "",
    val location: String = "",
    val excerpt: String = "",
    val url: String = "",
    val chapter: String = ""
)

@Keep data class KnowledgeVoiceHint(
    val engine: String = "",
    val voiceId: String = "",
    val displayName: String = "",
    val group: String = "",
    val language: String = "",
    val mode: String = "",
    val modelVersion: String = "",
    val modelFingerprint: String = ""
)

@Keep data class KnowledgeRole(
    val externalId: String = "",
    val name: String = "",
    val aliases: List<String> = emptyList(),
    val gender: String = "",
    val age: String = "",
    val group: String = "",
    val roleType: String = "",
    val identity: String = "",
    val description: String = "",
    val voice: KnowledgeVoiceHint? = null,
    val evidence: List<KnowledgeEvidence> = emptyList()
)

@Keep data class KnowledgeRelation(
    val from: String = "",
    val to: String = "",
    val name: String = "",
    val type: String = "",
    val description: String = "",
    val strength: Int? = null,
    val evidence: List<KnowledgeEvidence> = emptyList()
)

@Keep data class KnowledgeVoiceReview(
    val voice: KnowledgeVoiceHint = KnowledgeVoiceHint(),
    val gender: String = "",
    val age: String = "",
    val style: String = "",
    val quality: String = "",
    val scenes: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val confidence: String = "",
    /** Original measured fields and units. Never copied to merely similar sounds. */
    val metrics: Map<String, String> = emptyMap(),
    val evidence: List<KnowledgeEvidence> = emptyList()
)

@Keep data class KnowledgeIssue(
    val location: String = "",
    val message: String = ""
)

@Keep data class KnowledgeDraft(
    val schemaVersion: Int = 1,
    val book: KnowledgeBook = KnowledgeBook(),
    val roles: List<KnowledgeRole> = emptyList(),
    val relations: List<KnowledgeRelation> = emptyList(),
    val voiceReviews: List<KnowledgeVoiceReview> = emptyList(),
    val issues: List<KnowledgeIssue> = emptyList(),
    val sourceName: String = "",
    val additionalConditions: String = ""
) {
    val itemCount: Int get() = roles.size + relations.size + voiceReviews.size
}
