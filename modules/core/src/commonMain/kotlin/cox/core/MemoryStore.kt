package cox.core

import cox.protocol.Archive
import cox.protocol.ArchiveId
import cox.protocol.ArchivePut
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

    override suspend fun put(put: ArchivePut): ArchiveId =
        lock.withLock {
            val id = ArchiveId.new()
            archived[id] = put.bytes.copyOf()
            id
        }

    override suspend fun get(id: ArchiveId): ByteArray =
        lock.withLock { archived[id]?.copyOf() } ?: throw StoreException(StoreError.NotFound)

    /** The ledger rows written so far, oldest first. */
    public suspend fun usageRows(): List<UsageRow> = lock.withLock { usage.toList() }

    /** The session rows created so far, oldest first. */
    public suspend fun sessionRows(): List<SessionRow> = lock.withLock { sessions.toList() }

    /** The rollout of [session] as the text of its file. */
    public suspend fun rolloutText(session: SessionId): String =
        lock.withLock { rollouts[session].orEmpty().joinToString("") { it + LINE_END } }

    private companion object {
        const val LINE_END = "\n"
    }
}
