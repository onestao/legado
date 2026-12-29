package io.legado.app.ui.book.read

/**
 * First-observed uptime timestamps in ms, not exclusive CPU intervals.
 * Only fixed numeric fields; omit missing detail instead of guessing a time.
 * Mount finish is recorded by the owner after mount() returns, separately
 * from attachEnd (return from addView). Commit may precede or follow either.
 */
internal fun readerMenuOpeningStageSummary(
    epoch: Long,
    currentEpoch: Long,
    presentationActive: Boolean,
    closing: Boolean,
    legacySolid: Boolean,
    startedMs: Long,
    mountStartMs: Long?,
    mountFinishedMs: Long?,
    firstComposeCommitMs: Long?,
    mountDetail: Map<String, Long>,
    alreadyLogged: Boolean
): String? {
    if (!presentationActive || epoch != currentEpoch || closing || legacySolid ||
        alreadyLogged || mountStartMs == null || mountFinishedMs == null ||
        firstComposeCommitMs == null) return null
    return buildString {
        append("epoch=").append(epoch)
        append(" start=").append(startedMs)
        append(" mount=").append(mountStartMs)
        append(" mountFinished=").append(mountFinishedMs)
        append(" firstComposeCommit=").append(firstComposeCommitMs)
        // Never serialize arbitrary map keys or any theme/reader information.
        for (key in listOf("constructStart", "constructEnd", "setContentStart", "setContentEnd",
            "attachStart", "attachEnd", "themeEnter", "contentEnter", "styleInputsReady",
            "appearanceReady", "fontStart", "fontsReady")) {
            mountDetail[key]?.let { append(' ').append(key).append('=').append(it) }
        }
    }
}
