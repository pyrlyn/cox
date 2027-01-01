package cox.core

import cox.protocol.Before
import cox.protocol.CheckpointKind
import cox.protocol.CheckpointRow
import cox.protocol.Checkpointer
import cox.protocol.Event
import cox.protocol.HunkReverter
import cox.protocol.Level
import cox.protocol.SkipReason
import cox.protocol.SkippedFile
import cox.protocol.StoreException
import cox.protocol.Submission
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.contentDigest

private const val PREFIX_REWIND = "rewind"
private const val PREFIX_FILE = "revert"
private const val PREFIX_HUNK = "revert hunk"
private const val NO_CHECKPOINTS = "no checkpoints in this session; files left as they are"

/** A rewind that cannot run: [notice] says why, and nothing was changed. */
private class Refused(
    val notice: String,
) : Exception(notice)

private fun refuse(notice: String): Nothing = throw Refused(notice)

/** A file as it is now, at its confined path. */
internal class Current(
    val path: String,
    val before: Before,
)

/** What a code rewind did: the paths written back or removed, and the ones left as they are. */
internal data class Restored(
    val restored: List<String> = emptyList(),
    val skipped: List<SkippedFile> = emptyList(),
)

/** What a failed restore means to the user. */
internal fun skipReason(error: ToolError): SkipReason =
    when (error) {
        is ToolError.Confined -> SkipReason.OutsideRoots
        is ToolError.TooLarge -> SkipReason.TooLarge
        else -> SkipReason.Failed(error.describe())
    }

/** The notice's skipped parts, one per reason in a fixed order: `2 too large to restore, 1 failed: <first error>`. */
internal fun skipCounts(skipped: List<SkippedFile>): List<String> {
    val large = skipped.count { it.reason == SkipReason.TooLarge }
    val outside = skipped.count { it.reason == SkipReason.OutsideRoots }
    val failed = skipped.mapNotNull { it.reason as? SkipReason.Failed }
    val parts = ArrayList<String>()
    if (large > 0) parts += "$large too large to restore"
    if (outside > 0) parts += "$outside outside the workspace roots"
    failed.firstOrNull()?.let { parts += "${failed.size} failed: ${it.error}" }
    return parts
}

/**
 * Rewind: the workspace, the conversation or both back to the start of an earlier turn, one file back to before a
 * turn, or one hunk of a file's net diff. Two rules hold. The rollout is append-only: a [Event.Rewound] marker is
 * recorded and the fold honours it, live and on resume. And every file a rewind writes is checkpointed first,
 * under a turn of its own, so a redo can undo it. A rewind that cannot run says why in a warning and changes nothing.
 *
 * [idle] is whether no turn runs: files and history must not move under a running turn.
 */
internal class Rewinder(
    private val live: Live,
    private val idle: Boolean,
) {
    private val restorer = Restorer(live)

    /** Handles one of the rewind submissions. */
    suspend fun handle(submission: Submission) {
        try {
            when (submission) {
                is Submission.Rewind -> rewind(submission)
                is Submission.RevertFile -> revertFile(submission)
                is Submission.RevertHunk -> revertHunk(submission)
                else -> redo()
            }
        } catch (refused: Refused) {
            live.emit(Event.Notice(Level.WARN, refused.notice))
        }
    }

    private suspend fun rewind(submission: Submission.Rewind) {
        val toTurn = submission.toTurn
        checkTurn(toTurn, PREFIX_REWIND)
        if (!submission.code && !submission.conversation) {
            refuse("$PREFIX_REWIND: nothing to rewind: pick code, conversation or both")
        }
        val (restored, skipped) = if (submission.code) restorer.restore(toTurn, only = null) else Restored()
        live.emit(Event.Rewound(toTurn, submission.code, submission.conversation, restored, skipped))
        val parts = ArrayList<String>()
        if (submission.code) {
            parts += "${restored.size} files restored"
            parts += skipCounts(skipped)
        }
        if (submission.conversation) {
            live.dial { dedup.clear() }
            parts += "conversation cut"
        }
        live.emit(Event.Notice(Level.INFO, "rewound to T$toTurn: ${parts.joinToString(", ")}"))
    }

    /**
     * A code rewind of one file. The path goes through the checkpointer's pre-image read, which confines it as a
     * tool would and yields the confined path the rows are keyed by; a path it drops is outside the roots.
     */
    private suspend fun revertFile(submission: Submission.RevertFile) {
        val path = submission.path
        val toTurn = submission.toTurn
        checkTurn(toTurn, PREFIX_FILE)
        val (restored, skipped) = restorer.restore(toTurn, only = current(path, PREFIX_FILE).path)
        if (restored.isEmpty() && skipped.isEmpty()) {
            refuse("$PREFIX_FILE: $path has no checkpoint from T$toTurn on; left as it is")
        }
        live.emit(Event.Rewound(toTurn, code = true, conversation = false, restored, skipped))
        live.emit(
            if (skipped.isEmpty()) {
                Event.Notice(Level.INFO, "reverted $path to before T$toTurn")
            } else {
                Event.Notice(Level.WARN, "$PREFIX_FILE: $path not restored: ${skipCounts(skipped).joinToString(", ")}")
            },
        )
    }

    /**
     * One hunk of the review diff of one file put back. The bytes on disk must still be the ones the review
     * diffed, and the diff starts from the file's first pre-image from the turn on, as the review's does. The
     * current bytes are checkpointed under a turn of their own before the write.
     */
    private suspend fun revertHunk(submission: Submission.RevertHunk) {
        val path = submission.path
        checkTurn(submission.toTurn, PREFIX_HUNK)
        val reverter = live.setup.hunkReverter ?: refuse("$PREFIX_HUNK: $NO_CHECKPOINTS")
        val current = current(path, PREFIX_HUNK)
        val reverted = HunkRevert(live, submission, current, reverter).reverted()
        val failure = restorer.overwrite(current, reverted.encodeToByteArray())
        val done =
            if (failure ==
                null
            ) {
                Restored(restored = listOf(current.path))
            } else {
                Restored(skipped = listOf(failure))
            }
        live.emit(Event.Rewound(submission.toTurn, code = true, conversation = false, done.restored, done.skipped))
        live.emit(
            if (failure == null) {
                Event.Notice(Level.INFO, "reverted hunk ${submission.hunk} of $path")
            } else {
                Event.Notice(
                    Level.WARN,
                    "$PREFIX_HUNK: $path not restored: ${skipCounts(done.skipped).joinToString(", ")}",
                )
            },
        )
    }

    /**
     * A rewind writes the files it is about to overwrite under a turn of its own, so rewinding code to that turn
     * puts them back. Only when that rewind is the last thing that happened (a user turn since has its own marker)
     * and was not itself a redo, so redo twice does not toggle.
     */
    private suspend fun redo() {
        val rows = live.setup.store.checkpointList(live.id)
        val last = rows.lastOrNull { it.kind == CheckpointKind.TURN }?.turn
        val lastRedo = live.dial { redone }
        val target =
            last?.takeIf { seq ->
                val own = rows.filter { it.turn == seq && it.kind != CheckpointKind.TURN }
                lastRedo != seq && own.isNotEmpty() && own.all { it.call == null }
            } ?: refuse("redo: nothing to redo; only the step right after /undo or /rewind can be")
        rewind(Submission.Rewind(target, code = true, conversation = false))
        live.dial { redone = turnSeq }
    }

    private suspend fun checkTurn(
        toTurn: Int,
        prefix: String,
    ) {
        val last = live.dial { turnSeq }
        when {
            !idle -> refuse("$prefix: a turn is running; interrupt it first")
            toTurn < 1 || toTurn > last -> refuse("$prefix: no turn T$toTurn; this session has T1..T$last")
        }
    }

    // [path] as it is now, confined, or a refusal that says why there is none.
    private suspend fun current(
        path: String,
        prefix: String,
    ): Current {
        val reader = live.setup.checkpointer ?: refuse("$prefix: $NO_CHECKPOINTS")
        return restorer.current(reader, path)
            ?: refuse("$prefix: $path is outside the workspace roots or cannot be read")
    }
}

/** The file side of a rewind: which pre-images to write back, and writing them with the current bytes kept first. */
internal class Restorer(
    private val live: Live,
) {
    private val checkpoints = Checkpoints(live)
    private val checkpointer = live.setup.checkpointer

    /**
     * Writes the earliest pre-image of every file touched since [toTurn] back, under a fresh turn number so the
     * rewind's own pre-images make it undoable; with [only], just that confined path.
     */
    suspend fun restore(
        toTurn: Int,
        only: String?,
    ): Restored {
        val reader = checkpointer
        if (reader == null) {
            live.emit(Event.Notice(Level.WARN, "$PREFIX_REWIND: $NO_CHECKPOINTS"))
            return Restored()
        }
        val targets = firstRows(toTurn).filter { only == null || it.path == only }
        return if (targets.isEmpty()) Restored() else restoreAll(reader, targets)
    }

    /** Keeps [current]'s bytes under a turn of the rewind's own, then writes [bytes] there; null when it worked. */
    suspend fun overwrite(
        current: Current,
        bytes: ByteArray,
    ): SkippedFile? {
        checkpoints.storeRows(rewindTurn(), call = null, listOf(Touched(current.path, false, current.before)))
        return write(current.path, bytes)
    }

    /** [path] as it is now, at its confined path; null when it does not confine or cannot be read. */
    suspend fun current(
        reader: Checkpointer,
        path: String,
    ): Current? =
        try {
            reader
                .preimages(
                    live.roots,
                    live.setup.cwd,
                    listOf(path),
                ).firstOrNull()
                ?.let { Current(it.path, it.before) }
        } catch (_: ToolException) {
            null
        }

    private suspend fun restoreAll(
        reader: Checkpointer,
        targets: List<CheckpointRow>,
    ): Restored {
        val seq = rewindTurn()
        val restored = ArrayList<String>()
        val skipped = ArrayList<SkippedFile>()
        for (row in targets) {
            val failure =
                when (val kept = preImage(row)) {
                    is Kept.Skip -> {
                        kept.file
                    }

                    is Kept.Write -> {
                        current(reader, row.path)?.let {
                            checkpoints.storeRows(seq, call = null, listOf(Touched(it.path, false, it.before)))
                        }
                        write(row.path, kept.bytes)
                    }
                }
            if (failure == null) restored += row.path else skipped += failure
        }
        return Restored(restored, skipped)
    }

    // Insertion order is the order things happened, so the first row of a path is its state before [toTurn].
    private suspend fun firstRows(toTurn: Int): List<CheckpointRow> =
        live.setup.store
            .checkpointList(live.id)
            .filter { it.turn >= toTurn && it.kind != CheckpointKind.TURN }
            .distinctBy { it.path }

    // What a row says to write back: bytes, nothing (the file was created), or why it cannot.
    private suspend fun preImage(row: CheckpointRow): Kept {
        val id = row.archive
        return when {
            row.kind == CheckpointKind.CREATED -> {
                Kept.Write(null)
            }

            // A pre-image over the size cap was recorded without bytes.
            id == null -> {
                Kept.Skip(SkippedFile(row.path, SkipReason.TooLarge))
            }

            else -> {
                try {
                    Kept.Write(live.setup.archive.get(id))
                } catch (e: StoreException) {
                    Kept.Skip(SkippedFile(row.path, SkipReason.Failed(e.error.describe())))
                }
            }
        }
    }

    // Null when the file is as it was; else why it is not.
    private suspend fun write(
        path: String,
        bytes: ByteArray?,
    ): SkippedFile? =
        try {
            checkpointer?.restore(live.roots, live.setup.cwd, path, bytes)
            null
        } catch (e: ToolException) {
            SkippedFile(path, skipReason(e.error))
        }

    // A fresh turn number for a rewind's own pre-images, marked so a redo finds it.
    private suspend fun rewindTurn(): Int {
        val seq = live.dial { ++turnSeq }
        checkpoints.markTurn(seq)
        return seq
    }

    private sealed interface Kept {
        class Write(
            val bytes: ByteArray?,
        ) : Kept

        class Skip(
            val file: SkippedFile,
        ) : Kept
    }
}

/**
 * The checks of a hunk revert: the bytes on disk are what the review diffed, the file has a pre-image from the turn
 * on, both are text, and the hunk is still in the diff. A failed check is a refusal.
 */
private class HunkRevert(
    private val live: Live,
    private val submission: Submission.RevertHunk,
    private val current: Current,
    private val reverter: HunkReverter,
) {
    private val path = submission.path

    /** The file's new text. */
    suspend fun reverted(): String {
        val now = nowBytes()
        if (contentDigest(now) != submission.nowDigest) {
            refuse("$PREFIX_HUNK: $path changed since Review showed it; review it again")
        }
        val beforeText = text(baseBytes())
        val nowText = text(now)
        if (beforeText == null || nowText == null) {
            refuse("$PREFIX_HUNK: $path is not text; revert the whole file instead")
        }
        return reverter.revert(beforeText, nowText, submission.hunk)
            ?: refuse("$PREFIX_HUNK: hunk ${submission.hunk} of $path is no longer in the diff; review it again")
    }

    private fun nowBytes(): ByteArray =
        when (val before = current.before) {
            Before.Absent -> ByteArray(0)
            is Before.Bytes -> before.bytes
            Before.TooLarge -> refuse("$PREFIX_HUNK: $path is too large")
        }

    private suspend fun baseBytes(): ByteArray {
        val base =
            live.setup.store
                .checkpointList(live.id)
                .firstOrNull {
                    it.turn >= submission.toTurn && it.kind != CheckpointKind.TURN && it.path == current.path
                } ?: refuse("$PREFIX_HUNK: $path has no checkpoint from T${submission.toTurn} on; left as it is")
        val id = base.archive
        return when {
            base.kind == CheckpointKind.CREATED -> {
                ByteArray(0)
            }

            id == null -> {
                refuse("$PREFIX_HUNK: $path is too large")
            }

            else -> {
                try {
                    live.setup.archive.get(id)
                } catch (e: StoreException) {
                    refuse("$PREFIX_HUNK: $path: ${e.error.describe()}")
                }
            }
        }
    }

    private fun text(bytes: ByteArray): String? =
        try {
            bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            null
        }
}
