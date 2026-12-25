package io.legado.app.help.readaloud.speech

import io.legado.app.data.appDb
import io.legado.app.data.entities.BookCharacter
import io.legado.app.help.readaloud.ReadAloudConfigChangeNotifier
import java.security.MessageDigest
import java.util.concurrent.Callable

/** A batch fills blanks only. All existing routes (including unknown legacy data) are kept. */
internal object CharacterCastingBatch {
    data class Entry(val character: BookCharacter, val route: SpeechRoute)

    data class Plan(
        val entries: List<Entry>,
        val preserved: Int,
        val unmatched: Int,
        val remaining: Int,
        val token: String
    )

    data class Result(val plan: Plan, val applied: Boolean)

    fun plan(
        bookKey: String,
        characters: List<BookCharacter>,
        limit: Int,
        catalogRevision: String = "",
        onSelected: (BookCharacter, SpeechRoute) -> Unit = { _, _ -> },
        assign: (BookCharacter) -> SpeechRoute
    ): Plan {
        val eligible = characters.filter(BookCharacter::mayAutoAssignVoice)
        val entries = ArrayList<Entry>()
        var unmatched = 0
        var remaining = 0
        eligible.forEach { character ->
            val route = assign(character)
            when {
                !route.isConfigured -> unmatched++
                entries.size >= limit -> remaining++
                else -> {
                    entries += Entry(character, route)
                    onSelected(character, route)
                }
            }
        }
        // Length-prefix fields so field contents cannot change the framing of the preview.
        val identity = buildString {
            fun field(value: String) { append(value.length).append(':').append(value) }
            field(bookKey)
            field(catalogRevision)
            field(limit.toString())
            field(eligible.size.toString())
            field((characters.size - eligible.size).toString())
            field(unmatched.toString())
            field(remaining.toString())
            entries.forEach { (character, route) ->
                field(character.id.toString())
                field(character.updatedAt.toString())
                field(character.name)
                field(character.gender)
                field(character.speechRouteJson)
                field(character.voiceBindingPolicy.toString())
                field(route.engineType)
                field(route.engineValue)
                field(route.speakerName)
                field(route.toneID)
                field(route.emotionName)
                field(route.emotionTag)
                field(route.groupId)
                field(route.groupName)
                field(route.source)
            }
        }
        val token = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return Plan(entries, characters.size - eligible.size, unmatched, remaining, token)
    }

    // Include every bound role in the preview token, even if autoCreatedOnly excludes it.
    internal fun occupancyFingerprint(characters: List<BookCharacter>): String {
        val raw = buildString {
            fun field(value: String) { append(value.length).append(':').append(value) }
            characters.sortedBy { it.id }.forEach {
                field(it.id.toString()); field(it.speechRouteJson); field(it.voiceBindingPolicy.toString())
            }
        }
        return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    /** Call on the IO dispatcher. Rebuild the proposed changes and apply atomically. */
    fun execute(
        bookKey: String,
        limit: Int = 200,
        autoCreatedOnly: Boolean = false,
        previewToken: String? = null
    ): Result {
        require(bookKey.isNotBlank())
        val prepared = PreparedCastingCatalog.prepare()
        val result = appDb.runInTransaction(Callable {
            val allCharacters = appDb.bookCharacterDao.characters(bookKey)
            val characters = allCharacters.filter { !autoCreatedOnly || it.autoCreated }
            val occupied = allCharacters.toMutableList()
            val eligibleGroups = prepared.validGroupsAtCommit()
            val engines = appDb.httpTTSDao.all
            val revision = engines.sortedBy { it.id }.joinToString(",") { "${it.id}:${it.lastUpdateTime}" } +
                "|plugin:${io.legado.app.help.readaloud.plugin.TtsPluginManager.catalogVersion.value}" +
                "|meta:${TtsEngineMetadataStore.version.value}" +
                "|occupied:" + occupancyFingerprint(allCharacters)
            val plan = plan(
                bookKey, characters, limit.coerceIn(1, 500), revision,
                onSelected = { character, route ->
                    occupied.removeAll { it.id == character.id }
                    occupied += character.copy(speechRouteJson = route.toJson())
                }
            ) { character ->
                SpeechVoiceAssigner.selectRoute(character, eligibleGroups, occupied)
            }
            val apply = previewToken != null && previewToken == plan.token
            if (apply) {
                val now = System.currentTimeMillis()
                plan.entries.forEach { (character, route) ->
                    appDb.bookCharacterDao.updateCharacter(
                        character.copy(speechRouteJson = route.toJson(), updatedAt = now)
                    )
                }
            }
            Result(plan, apply)
        })
        if (result.applied && result.plan.entries.isNotEmpty()) {
            ReadAloudConfigChangeNotifier.notifySpeech()
        }
        return result
    }
}
