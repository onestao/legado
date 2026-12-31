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
                field(character.entityUuid)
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
                field(it.id.toString()); field(it.entityUuid); field(it.toString())
            }
        }
        return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun revision(pool: BookRoleCastingPlan.AuthorizedPool, request: BookRoleCastingPlan.Request,
                         roles: List<BookCharacter>, metadata: List<io.legado.app.data.entities.KnowledgeRecord>): String {
        val raw = buildString {
            fun field(value: String) { append(value.length).append(':').append(value) }
            field(pool.revision.toString())
            field(occupancyFingerprint(roles))
            field(request.allowReuse.toString()); field(request.selectedGroupsOnly.toString())
            field(request.preferSelectedGroups.toString())
            field(request.selectedGroupIds.size.toString()); request.selectedGroupIds.sorted().forEach(::field)
            field(request.excludedVoiceKeys.size.toString()); request.excludedVoiceKeys.sorted().forEach(::field)
            field(request.preferredTags.size.toString()); request.preferredTags.forEach(::field)
            metadata.sortedBy { it.id }.forEach { field(it.toString()) }
        }
        return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    /** Explicit AI single auto-assignment, always blank-only. The caller keeps
     * its existing notification. No new catalog or provider discovery. */
    fun assignOne(expected: BookCharacter, request: BookRoleCastingPlan.Request = BookRoleCastingPlan.Request()): BookCharacter {
        val bookKey = expected.bookUrl
        val pool = BookRoleCastingPlan.authorizedPool(bookKey)
        val options = BookRoleCastingPlan.options(pool.entries,request)
        return appDb.runInTransaction(Callable {
            val all = appDb.bookCharacterDao.characters(bookKey)
            val fresh = all.singleOrNull { it.id == expected.id }
            check(fresh != null && fresh == expected && fresh.mayAutoAssignVoice() &&
                BookCharacter.validEntityUuid(fresh.entityUuid)) { "角色配音已变化，请重新编辑。" }
            val metadata = BookRoleCastingPlan.readRoleMetadata(bookKey)
            pool.requireCurrent()
            val proposal = BookRoleCastingPlan.fill(bookKey,all,setOf(BookRoleCastingPlan.roleKey(fresh)),
                pool.entries,BookRoleCastingPlan.importedHints(bookKey,metadata),options)
            val assigned = proposal.assignments.singleOrNull()
                ?: error("没有符合本次策略的可用音色，未修改角色。")
            check(assigned.row == fresh && assigned.route.isConfigured)
            check(metadata == BookRoleCastingPlan.readRoleMetadata(bookKey))
            pool.whileCurrent {
                fresh.copy(speechRouteJson = assigned.route.toJson(),updatedAt = System.currentTimeMillis()).also {
                    appDb.bookCharacterDao.updateCharacter(it)
                }
            }
        })
    }

    /** Call on IO. Rebuild from this exact already verified snapshot and exact
     * full-book rows; preview never writes. A stale token cannot apply. */
    fun execute(
        bookKey: String,
        limit: Int = 200,
        autoCreatedOnly: Boolean = false,
        previewToken: String? = null,
        request: BookRoleCastingPlan.Request = BookRoleCastingPlan.Request()
    ): Result {
        require(bookKey.isNotBlank())
        val pool = BookRoleCastingPlan.authorizedPool(bookKey)
        val options = BookRoleCastingPlan.options(pool.entries,request)
        val result = appDb.runInTransaction(Callable {
            val allCharacters = appDb.bookCharacterDao.characters(bookKey)
            val characters = allCharacters.filter { !autoCreatedOnly || it.autoCreated }
            val metadata = BookRoleCastingPlan.readRoleMetadata(bookKey)
            pool.requireCurrent()
            val proposals = BookRoleCastingPlan.fill(bookKey,allCharacters,characters.map(BookRoleCastingPlan::roleKey).toSet(),
                pool.entries,BookRoleCastingPlan.importedHints(bookKey,metadata),options)
            val routes = proposals.assignments.associate { BookRoleCastingPlan.roleKey(it.row) to it.route }
            val plan = plan(bookKey,characters,limit.coerceIn(1,500),
                revision(pool,request,allCharacters,metadata)) { character ->
                routes[BookRoleCastingPlan.roleKey(character)] ?: SpeechRoute()
            }
            check(metadata == BookRoleCastingPlan.readRoleMetadata(bookKey))
            pool.requireCurrent()
            val apply = previewToken != null && previewToken == plan.token
            if (apply) pool.whileCurrent {
                val now = System.currentTimeMillis()
                plan.entries.forEach { (character, route) ->
                    check(character.mayAutoAssignVoice() && BookCharacter.validEntityUuid(character.entityUuid))
                    appDb.bookCharacterDao.updateCharacter(character.copy(speechRouteJson = route.toJson(), updatedAt = now))
                }
            }
            Result(plan, apply)
        })
        if (result.applied && result.plan.entries.isNotEmpty()) ReadAloudConfigChangeNotifier.notifySpeech()
        return result
    }
}
