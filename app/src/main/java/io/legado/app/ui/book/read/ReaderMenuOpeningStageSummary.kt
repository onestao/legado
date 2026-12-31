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

/** Fixed first-observation slots. Values are uptime ms, except explicit
 * native CPU record timing fields in ns. Missing fields remain -1, never
 * fabricated as zero work. This formatter does not observe app state. */
internal const val READER_MENU_OPENING_DETAIL_COUNT = 16

internal data class ReaderMenuOpeningRecordDetail(
    val firstStartedNs: Long, val firstDurationNs: Long,
    val admittedStartedNs: Long, val admittedDurationNs: Long,
    val successfulCaptures: Int
)

internal fun readerMenuOpeningDetailSummary(
    epoch: Long,
    marks: LongArray,
    bottomFirstSizeMs: Long?,
    positivePlanMs: Long?,
    paletteCommittedMs: Long?,
    top: ReaderMenuOpeningRecordDetail?,
    bottom: ReaderMenuOpeningRecordDetail?
): String? {
    if (epoch < 0L || marks.size != READER_MENU_OPENING_DETAIL_COUNT) return null
    fun known(value: Long?) = value?.takeIf { it >= 0L } ?: -1L
    fun positive(value: Long?) = value?.takeIf { it > 0L } ?: -1L
    return buildString {
        append("epoch=").append(epoch)
        // Preserve the existing diagnostics' field order.
        append(" topMemoLookup=").append(known(marks[7]))
        append(" bottomMemoLookup=").append(known(marks[8]))
        append(" topSolverEnter=").append(known(marks[0]))
        append(" topSolverReturn=").append(known(marks[1]))
        append(" bottomSolverEnter=").append(known(marks[2]))
        append(" bottomSolverReturn=").append(known(marks[3]))
        append(" topViewportEnter=").append(known(marks[4]))
        append(" topHostEnter=").append(known(marks[5]))
        append(" topFirstSize=").append(known(marks[6]))
        append(" bottomPanelEnter=").append(known(marks[9]))
        append(" bottomBodyEnter=").append(known(marks[10]))
        append(" bottomGridViewport=").append(known(marks[11]))
        append(" bottomHostEnter=").append(known(marks[12]))
        append(" bottomFirstSize=").append(known(bottomFirstSizeMs))
        append(" globalLayoutFirstValid=").append(known(marks[13]))
        append(" pairedGeometryReady=").append(known(marks[14]))
        append(" pairedConfigureEnd=").append(known(marks[15]))
        append(" positivePlan=").append(known(positivePlanMs))
        append(" paletteCommitted=").append(known(paletteCommittedMs))
        fun native(prefix: String, detail: ReaderMenuOpeningRecordDetail?) {
            val first = positive(detail?.firstStartedNs)
            val admitted = positive(detail?.admittedStartedNs)
            val captures = detail?.successfulCaptures?.takeIf { it > 0 } ?: -1
            append(' ').append(prefix).append("FirstRecordStartNs=").append(first)
            append(' ').append(prefix).append("FirstRecordDurationNs=")
                .append(if (first > 0 && captures > 0) known(detail?.firstDurationNs) else -1L)
            append(' ').append(prefix).append("AdmittedRecordStartNs=").append(admitted)
            append(' ').append(prefix).append("AdmittedRecordDurationNs=")
                .append(if (admitted > 0 && captures > 0) known(detail?.admittedDurationNs) else -1L)
            append(' ').append(prefix).append("RecordCaptures=").append(captures)
        }
        native("top",top)
        native("bottom",bottom)
    }
}
