package cox.tui

import cox.protocol.Level
import cox.protocol.Submission

/** Characters of a turn's prompt a timeline row keeps, so the row stays one line. */
private const val PROMPT_CHARS = 48

/** The `RewindWhat` rows; the first word says what `Submission.Rewind` restores. */
public val REWIND_WHAT: List<String> =
    listOf(
        "both — files and conversation",
        "code — files only, keep the conversation",
        "talk — conversation only, keep the files",
    )

/** One `/rewind` row: `T7 · 3 files · "add the cache column"`, the prompt on one line and cut to 48 characters. */
public fun turnEntry(
    seq: Int,
    files: Int,
    text: String,
): String {
    val flat = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
    val points = TextLines.codePoints(flat)
    val short = points.take(PROMPT_CHARS).joinToString("") + if (points.size > PROMPT_CHARS) "…" else ""
    return "T$seq · $files files · \"$short\""
}

/** The turn a [turnEntry] row names. */
public fun turnOfEntry(row: String): Int? =
    row
        .removePrefix("T")
        .takeIf { it != row }
        ?.substringBefore(' ')
        ?.toIntOrNull()

/**
 * `/rewind` and `Esc Esc`: the timeline, newest first. Picking a turn asks what to restore; that answer becomes the
 * core's `Submission.Rewind`, which restores the checkpoints and reports `Rewound`.
 */
internal fun openRewind(state: State): List<Cmd> {
    when {
        state.status.busy -> {
            notice(state, Level.WARN, "rewind: interrupt the turn first")
        }

        state.turns.isEmpty() -> {
            notice(state, Level.INFO, "nothing to rewind yet")
        }

        else -> {
            val rows = state.turns.asReversed().map { turnEntry(it.seq, it.files, it.text) }
            state.modal = Modal.Choose(Picker(PickerKind.Rewind, rows))
        }
    }
    return emptyList()
}

/** A row chosen in one of the two rewind pickers: the turn, then what to restore. */
internal fun rewindChosen(
    state: State,
    kind: PickerKind,
    row: String,
): List<Cmd> {
    if (kind == PickerKind.RewindWhat) return restore(state, row)
    state.rewindTo = turnOfEntry(row)
    state.modal = Modal.Choose(Picker(PickerKind.RewindWhat, REWIND_WHAT))
    return emptyList()
}

/** The what-to-restore row's first word decides which half of the turn the core puts back. */
private fun restore(
    state: State,
    row: String,
): List<Cmd> {
    val toTurn = state.rewindTo ?: return emptyList()
    state.rewindTo = null
    val what = row.substringBefore(' ')
    return listOf(Cmd.Submit(Submission.Rewind(toTurn, code = what != "talk", conversation = what != "code")))
}
