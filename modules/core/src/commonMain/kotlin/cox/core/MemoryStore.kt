package cox.core

import cox.protocol.Archive
import cox.protocol.ArchiveId
import cox.protocol.ArchivePut
import cox.protocol.CheckpointRow
import cox.protocol.Event
import cox.protocol.Rollout
import cox.protocol.RolloutLine
import cox.protocol.RolloutRead
import cox.protocol.SessionId
import cox.protocol.SessionRow
import cox.protocol.Store
import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.protocol.UsageRow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock

/**
 * A store and an archive that live in memory: what a test, a dry run and a session with nothing to persist to
 * run on. A rollout is kept as the lines a file would hold, so reading it back goes through the same decoder as
 * a rollout on disk.
 */
public class MemoryStore(
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : Store,
    Archive {
    // Parallel tools archive their output at the same time.
    private val lock = Mutex()
    private val sessions = ArrayList<SessionRow>()
    private val rollouts = HashMap<SessionId, ArrayList<String>>()
    private val usage = ArrayList<UsageRow>()
    private val archived = HashMap<ArchiveId, ByteArray>()
    private val indexed = ArrayList<Indexed>()
    private val checkpoints = ArrayList<CheckpointRow>()

    override suspend fun sessionCreate(row: SessionRow) {
        lock.withLock { sessions += row }
    }

    override suspend fun rolloutAppend(
        session: SessionId,
        event: Event,
    ): Long =
        lock.withLock {
            val lines = rollouts.getOrPut(session) { ArrayList() }
            val seq = lines.size + 1L
            lines += Rollout.encode(RolloutLine(seq, Rollout.timestamp(now()), event))
            seq
        }

    override suspend fun rolloutRead(session: SessionId): RolloutRead =
        Rollout.decode(lock.withLock { rollouts[session].orEmpty().joinToString(LINE_END) })

    override suspend fun usageInsert(row: UsageRow) {
        lock.withLock { usage += row }
    }

    override suspend fun rolloutIndex(
        session: SessionId,
        turn: Int,
        text: String,
    ) {
        // As the database does: a blank text leaves no row.
        if (text.isNotBlank()) lock.withLock { indexed += Indexed(session, turn, text) }
    }

    override suspend fun checkpointInsert(row: CheckpointRow) {
        lock.withLock { checkpoints += row }
    }

    override suspend fun checkpointList(session: SessionId): List<CheckpointRow> =
        lock.withLock { checkpoints.filter { it.session == session } }

    override suspend fun put(put: ArchivePut): ArchiveId =
        lock.withLock {
            val id = ArchiveId.new()
            archived[id] = put.bytes.copyOf()
            id
        }

    override suspend fun get(id: ArchiveId): ByteArray =
        lock.withLock { archived[id]?.copyOf() } ?: throw StoreException(StoreError.NotFound)

    /** What the store holds so far, each list oldest first. */
    public suspend fun recorded(): Recorded =
        lock.withLock {
            Recorded(sessions.toList(), usage.toList(), indexed.toList())
        }

    /** A copy of what was written: session rows, ledger rows and indexed texts. */
    public data class Recorded(
        val sessions: List<SessionRow>,
        val usage: List<UsageRow>,
        val indexed: List<Indexed>,
    )

    /** One text indexed for search. */
    public data class Indexed(
        val session: SessionId,
        val turn: Int,
        val text: String,
    )

    private companion object {
        const val LINE_END = "\n"
    }
}
