package io.legado.app.help.knowledge

import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.BookCharacterRelation
import io.legado.app.help.character.BookCharacterProfileMeta
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechVoiceGroupRepository
import io.legado.app.utils.GSON

/** Portable export: omit raw local route JSON, endpoints, request scripts, secrets and avatars. */
object KnowledgeExporter {
    fun roles(
        book: KnowledgeBook,
        characters: List<BookCharacter>,
        relations: List<BookCharacterRelation>,
        catalog: List<KnowledgeVoiceCatalog.Entry>,
        meta: List<KnowledgeRoleMetadata> = emptyList(),
        relationMeta: List<KnowledgeRelationMetadata> = emptyList()
    ): KnowledgeDraft {
        val references = characters.mapIndexed { index, character -> character.id to "role-${index + 1}" }.toMap()
        val localVoices = catalog.associateBy { it.voice.key }
        val info = meta.groupBy { it.name }
        val relationEvidence = relationMeta.groupBy { Triple(it.fromName, it.toName, it.relation.name) }
        val localNames = characters.associate { it.id to it.name }
        val roleList = characters.map { c ->
            val route = SpeechRoute.fromJson(c.speechRouteJson)
            val hint = if (route.isConfigured) localVoices[SpeechVoiceGroupRepository.routeKey(route)]
                ?.let { KnowledgeVoiceCatalog.identity(it.option) } else null
            val recorded = info[c.name].orEmpty()
            KnowledgeRole(
                externalId = references.getValue(c.id), name = c.name,
                aliases = recorded.flatMap { it.role.aliases }.distinct(),
                gender = c.gender, age = BookCharacterProfileMeta.ageOf(c),
                group = recorded.firstNotNullOfOrNull { it.role.group.takeIf(String::isNotBlank) }.orEmpty(),
                roleType = c.roleLabel(), identity = c.identity, description = c.biography,
                voice = hint
                // Do not export paragraph evidence from locally held book text by default.
            )
        }
        val links = relations.mapNotNull { r ->
            val from = references[r.fromCharacterId] ?: return@mapNotNull null
            val to = references[r.toCharacterId] ?: return@mapNotNull null
            if (from == to) return@mapNotNull null
            val evidence = relationEvidence[Triple(localNames[r.fromCharacterId].orEmpty(),
                localNames[r.toCharacterId].orEmpty(), r.relationName)].orEmpty()
                .flatMap { it.relation.evidence }.map { it.copy(excerpt = "") }.distinct()
            KnowledgeRelation(from, to, r.relationName, r.relationType, r.description, r.strength, evidence)
        }
        return KnowledgeDraft(book = book, roles = roleList, relations = links)
    }
    fun json(draft: KnowledgeDraft): String = GSON.toJson(draft)
}
