package io.legado.app.ui.book.character

import io.legado.app.ui.book.character.compose.CharacterEditDraft
import io.legado.app.data.entities.BookCharacter

/** Pure exit decision for the outer role form, not for card/picker windows. */
internal enum class CharacterEditPhase { LOADING, READY, SAVING, LOAD_FAILED }
internal enum class CharacterEditBackAction { IGNORE, HIDE_IME, WAIT, CONFIRM_DISCARD, EXIT }

internal data class CharacterEditBackState(
    val phase: CharacterEditPhase,
    val dirty: Boolean,
    val modal: Boolean,
    val imeVisible: Boolean?,
    val windowReady: Boolean,
    val inTaskParent: Boolean,
    val nativePlatform: Boolean
) {
    /** Only a proven quiet, loaded form can relinquish Android's native
     * in-task Back preview. A load failure is also a clean read-only error page. */
    fun allowsPlatformExit(): Boolean = nativePlatform && inTaskParent && windowReady &&
        !modal && imeVisible == false && !dirty &&
        phase in setOf(CharacterEditPhase.READY, CharacterEditPhase.LOAD_FAILED)

    fun terminalAction(): CharacterEditBackAction = when {
        !windowReady || modal -> CharacterEditBackAction.IGNORE
        imeVisible == true -> CharacterEditBackAction.HIDE_IME
        // Loading has no editable draft. A stuck local catalog must not trap
        // the user; terminal Back cancels the Activity without a native preview,
        // even if the loading page has not received its IME insets yet.
        phase == CharacterEditPhase.LOADING && !dirty -> CharacterEditBackAction.EXIT
        phase == CharacterEditPhase.SAVING || phase == CharacterEditPhase.LOADING -> CharacterEditBackAction.WAIT
        imeVisible == null && nativePlatform -> CharacterEditBackAction.IGNORE
        dirty -> CharacterEditBackAction.CONFIRM_DISCARD
        else -> CharacterEditBackAction.EXIT
    }
}

/** Compare actual opening form (including explicit voice/default and role
 * source choices) rather than only text or the rendered summary. */
internal fun characterEditDraftChanged(opening: CharacterEditDraft?, current: CharacterEditDraft): Boolean =
    opening != null && opening != current

internal fun characterEditMayDiscard(
    opening: CharacterEditDraft?, current: CharacterEditDraft,
    prompted: CharacterEditDraft?, phase: CharacterEditPhase
): Boolean = phase == CharacterEditPhase.READY && prompted != null && prompted == current &&
    characterEditDraftChanged(opening, current)

/** UI edits/save can only start from the live, unprompted ready form.
 * The Activity changes phase to SAVING synchronously before launching I/O. */
internal fun characterEditAllowsMutation(
    phase: CharacterEditPhase, promptVisible: Boolean, live: Boolean
): Boolean = phase == CharacterEditPhase.READY && !promptVisible && live

/** Immutable entry proof. An existing role must carry the UUID observed by
 * the caller, not a UUID resolved from a potentially reused numeric id. */
internal data class CharacterEditEntryIdentity(
    val requestedId: Long,
    val uuidExtraPresent: Boolean,
    val expectedUuid: String?
) {
    fun validRequest(): Boolean = when {
        requestedId == 0L -> !uuidExtraPresent && expectedUuid == null
        requestedId > 0L -> uuidExtraPresent && BookCharacter.validEntityUuid(expectedUuid)
        else -> false
    }

    fun matches(actualId: Long?, actualUuid: String?): Boolean = validRequest() &&
        (if (requestedId == 0L) actualId == null && actualUuid == null
        else actualId == requestedId && actualUuid == expectedUuid)
}
