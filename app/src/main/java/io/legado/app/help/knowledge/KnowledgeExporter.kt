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
        val local = characters.associateBy { it.id }
        val names = characters.groupingBy { it.bookUrl to it.name }.eachCount()
        val roleList = characters.map { c ->
            val route = SpeechRoute.fromJson(c.speechRouteJson)
            val hint = if (route.isConfigured) localVoices[SpeechVoiceGroupRepository.routeKey(route)]
                ?.let { KnowledgeVoiceCatalog.identity(it.option) } else null
            val recorded = meta.filter { item -> item.bookKey == c.bookUrl &&
                if (!item.entityUuid.isNullOrBlank()) item.entityUuid == c.entityUuid
                else item.name == c.name && names[c.bookUrl to c.name] == 1 }
            KnowledgeRole(
                externalId = references.getValue(c.id), name = c.name,
                aliases = recorded.flatMap { it.role.aliases.orEmpty() }.distinct(),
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
            val localFrom = local[r.fromCharacterId] ?: return@mapNotNull null
            val localTo = local[r.toCharacterId] ?: return@mapNotNull null
            val recorded = relationMeta.filter { item -> item.bookKey == r.bookUrl && item.relation.name == r.relationName &&
                if (!item.fromEntityUuid.isNullOrBlank() && !item.toEntityUuid.isNullOrBlank())
                    item.fromEntityUuid == localFrom.entityUuid && item.toEntityUuid == localTo.entityUuid
                else item.fromEntityUuid.isNullOrBlank() && item.toEntityUuid.isNullOrBlank() &&
                    item.fromName == localFrom.name && item.toName == localTo.name &&
                    names[r.bookUrl to localFrom.name] == 1 && names[r.bookUrl to localTo.name] == 1 }
            val evidence = recorded.flatMap { it.relation.evidence.orEmpty() }
                .map { it.copy(excerpt = "", spanId = "", startOffset = null, endOffset = null) }.distinct()
            KnowledgeRelation(from, to, r.relationName, r.relationType, r.description, r.strength, evidence)
        }
        return KnowledgeDraft(book = book, roles = roleList, relations = links)
    }
    fun json(draft: KnowledgeDraft): String = GSON.toJson(draft)
}
