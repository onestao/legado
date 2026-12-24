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
    val chapter: String = "",
    /** Offsets in the original chapter text (UTF-16, end exclusive). */
    val startOffset: Int? = null,
    val endOffset: Int? = null,
    val spanId: String = "",
    val chapterIndex: Int? = null
)

@Keep data class KnowledgeAttributeAssertion(
    val field: String = "",
    val value: String = "",
    val factuality: String = "",
    val evidence: List<KnowledgeEvidence> = emptyList(),
    val revealChapter: Int? = null,
    val effectiveFromChapter: Int? = null
)

@Keep data class KnowledgeIdentityLink(
    val from: String = "",
    val to: String = "",
    val kind: String = "",
    val evidence: List<KnowledgeEvidence> = emptyList(),
    /** Set by independent validation, not by untrusted model output. */
    val verified: Boolean = false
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
    val evidence: List<KnowledgeEvidence> = emptyList(),
    val assertions: List<KnowledgeAttributeAssertion> = emptyList(),
    val canonicalName: String = ""
)

@Keep data class KnowledgeRelation(
    val from: String = "",
    val to: String = "",
    val name: String = "",
    val type: String = "",
    val description: String = "",
    val strength: Int? = null,
    val evidence: List<KnowledgeEvidence> = emptyList(),
    val factuality: String = "",
    val revealChapter: Int? = null,
    val effectiveFromChapter: Int? = null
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
    val additionalConditions: String = "",
    val identityLinks: List<KnowledgeIdentityLink> = emptyList(),
    /** Unverified edges are preview-only and must never create relationship mutations. */
    val unconfirmedRelations: List<KnowledgeRelation> = emptyList(),
    val analysisKind: String = "",
    val identityResolved: Boolean = false
) {
    val itemCount: Int get() = roles.size + relations.size + voiceReviews.size + unconfirmedRelations.orEmpty().size
}
