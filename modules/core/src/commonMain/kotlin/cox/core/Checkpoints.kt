package cox.core

import cox.protocol.ArchiveId
import cox.protocol.ArchivePut
import cox.protocol.Before
import cox.protocol.CallId
import cox.protocol.CheckpointFile
import cox.protocol.CheckpointKind
import cox.protocol.CheckpointRow
import cox.protocol.Event
import cox.protocol.Level
import cox.protocol.Risk
import cox.protocol.Snapshot
import cox.protocol.StoreException
import cox.protocol.Tool
import cox.protocol.ToolCall
import cox.protocol.ToolException
import cox.protocol.TurnId

/** One file a checkpoint keeps: where it is, whether the call deleted it, and what it held before. */
internal data class Touched(
    val path: String,
    val deleted: Boolean,
    val before: Before,
)

/** What [Checkpoints.before] leaves for [Checkpoints.after] to finish. */
internal sealed interface Pending {
    /** Nothing more to do: no checkpointer, a read-only call, or the named paths were already read. */
    data object Done : Pending

    /** The workspace before the call; the later snapshot is compared with it. */
    class Taken(
        val snapshot: Snapshot,
    ) : Pending
}

/**
 * When the loop takes a checkpoint: before a call whose tool names its paths, and around every other call that can
 * change the workspace, by comparing two snapshots. Two rules hold here. The archived pre-image and its row exist
 * before the call runs and before the event says so. And a missing checkpointer, a failing one or a failing store
 * means no checkpoint, said once per session, never a failed turn. Reading files is the [cox.protocol.Checkpointer]'s
 * job; this only decides when.
 */
internal class Checkpoints(
    private val live: Live,
) {
    private val checkpointer = live.setup.checkpointer

    /** Runs right before [call]: a named path is read now, so its pre-image is archived before the write. */
    suspend fun before(
        turn: TurnId,
        tool: Tool,
        call: ToolCall,
    ): Pending {
        if (checkpointer == null || call.risk == Risk.READ_ONLY) return Pending.Done
        val paths = tool.touches(call.input)
        return failSoft(Pending.Done) {
            if (paths != null) {
                val read = checkpointer.preimages(live.roots, live.setup.cwd, paths)
                record(turn, call.id, read.map { Touched(it.path, deleted = false, before = it.before) })
                Pending.Done
            } else {
                Pending.Taken(checkpointer.snapshot(live.roots))
            }
        }
    }

    /** Runs after [call] returned: what it changed that no path named gets its pre-image from the earlier snapshot. */
    suspend fun after(
        turn: TurnId,
        call: CallId,
        pending: Pending,
    ) {
        if (pending !is Pending.Taken || checkpointer == null) return
        failSoft(Unit) {
            val later = checkpointer.snapshot(live.roots)
            val changes = checkpointer.changes(pending.snapshot, later)
            record(turn, call, changes.map { Touched(it.path, it.deleted, it.before) })
        }
    }

    /** One marker row per turn, so a rewind has a timeline even for turns that changed nothing. */
    suspend fun markTurn(seq: Int) {
        try {
            live.setup.store.checkpointInsert(
                CheckpointRow(live.id, seq, call = null, path = "", kind = CheckpointKind.TURN, archive = null),
            )
        } catch (_: StoreException) {
            // Best effort, like every index write: the turn goes on without its marker.
        }
    }

    /**
     * The archive entries and rows for [files] under turn [seq]; what comes back is what exists. A rewind's own
     * writes come through here too, with no call and no event.
     */
    suspend fun storeRows(
        seq: Int,
        call: CallId?,
        files: List<Touched>,
    ): List<CheckpointFile> {
        val stored = ArrayList<CheckpointFile>()
        for (file in files) {
            val kind =
                when {
                    file.deleted -> CheckpointKind.DELETED
                    file.before == Before.Absent -> CheckpointKind.CREATED
                    else -> CheckpointKind.PRE
                }
            val kept =
                failSoft(null) {
                    val archive = (file.before as? Before.Bytes)?.let { archived(call, file.path, it.bytes) }
                    live.setup.store.checkpointInsert(CheckpointRow(live.id, seq, call, file.path, kind, archive))
                    CheckpointFile(file.path, kind)
                }
            if (kept != null) stored += kept
        }
        return stored
    }

    // A rewind has no call; its rows are found by turn, so its archived bytes go under a call id of their own.
    private suspend fun archived(
        call: CallId?,
        path: String,
        bytes: ByteArray,
    ): ArchiveId = live.setup.archive.put(ArchivePut(live.id, call ?: CallId.new(), TOOL, path, bytes))

    // Rows first, then the event: a file whose row failed is left out of the event rather than promised.
    private suspend fun record(
        turn: TurnId,
        call: CallId,
        files: List<Touched>,
    ) {
        if (files.isEmpty()) return
        val stored = storeRows(live.dial { turnSeq }, call, files)
        if (stored.isNotEmpty()) live.emit(Event.Checkpoint(turn, call, stored))
    }

    private suspend fun <T> failSoft(
        fallback: T,
        block: suspend () -> T,
    ): T =
        try {
            block()
        } catch (e: ToolException) {
            warnOnce(e.error.describe())
            fallback
        } catch (e: StoreException) {
            warnOnce(e.error.describe())
            fallback
        }

    // The first failure is loud, the rest are silent: a missing git would otherwise repeat on every call.
    private suspend fun warnOnce(detail: String) {
        val warned = live.dial { checkpointWarned.also { checkpointWarned = true } }
        if (warned) return
        live.emit(
            Event.Notice(
                Level.WARN,
                "checkpoints off for this session ($detail); /rewind cannot restore files — is git installed?",
            ),
        )
    }

    private companion object {
        /** The tool name the archive keeps a pre-image under. */
        const val TOOL = "checkpoint"
    }
}
