package cox.core

import cox.protocol.TurnId

/**
 * Where main turn [seq] starts: the index of its first message in the conversation, and how many files the turn
 * checkpointed, which a surface's rewind timeline shows beside it.
 */
public data class TurnMark(
    val seq: Int,
    val index: Int,
    val files: Int = 0,
)

/** The start of every main turn still in the conversation, oldest first. */
internal class TurnMarks {
    private val marks = ArrayList<TurnMark>()

    // A checkpoint names its turn by id, a mark by seq.
    private val seqs = HashMap<TurnId, Int>()

    val all: List<TurnMark> get() = marks.toList()

    fun start(
        turn: TurnId,
        seq: Int,
        index: Int,
    ) {
        seqs[turn] = seq
        marks += TurnMark(seq, index)
    }

    /** [files] more files checkpointed in [turn]; a turn that is not a main one, or was cut, has no mark to count. */
    fun checkpoint(
        turn: TurnId,
        files: Int,
    ) {
        val at = marks.indexOfFirst { it.seq == seqs[turn] }
        if (at >= 0) marks[at] = marks[at].copy(files = marks[at].files + files)
    }

    /**
     * Forgets the turns from [toTurn] on and returns where their messages begin; null when no such turn is left,
     * as after a compaction that already took them.
     */
    fun cut(toTurn: Int): Int? {
        val at = marks.indexOfFirst { it.seq >= toTurn }
        if (at < 0) return null
        val start = marks[at].index
        marks.subList(at, marks.size).clear()
        return start
    }
}

/**
 * Where each main turn still in the conversation starts, oldest first, with the files it checkpointed: what a
 * resumed surface lists for rewind, since [Session.history]'s messages carry no turn boundaries.
 */
public suspend fun Session.turnMarks(): List<TurnMark> = live.read { turnMarks }
