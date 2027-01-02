package cox.store

import cox.protocol.Archive
import cox.protocol.ArchiveId
import cox.protocol.ArchivePut
import cox.protocol.CheckpointRow
import cox.protocol.Effort
import cox.protocol.Event
import cox.protocol.Job
import cox.protocol.ProviderId
import cox.protocol.Rollout
import cox.protocol.RolloutFormatException
import cox.protocol.RolloutLine
import cox.protocol.RolloutRead
import cox.protocol.SessionId
import cox.protocol.SessionRow
import cox.protocol.Store
import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.protocol.Tier
import cox.protocol.UsageRow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.files.Path
import kotlin.time.Clock

/** Where session [id]'s rollout lives, whether or not it exists yet. */
public fun SqliteStore.rolloutPath(id: SessionId): Path = rollouts.path(id)

/** Now, as the rows record time. */
internal fun SqliteStore.timestamp(): String = Rollout.timestamp(now())

/**
 * The store on disk: `cox.db` beside the rollouts (`sessions/<id>.jsonl`) and the archived outputs too large to
 * keep inline (`archive/<id>`), all under [home].
 */
public class SqliteStore private constructor(
    /** The store's folder, `~/.cox` unless `COX_HOME` says otherwise. */
    public val home: Path,
    internal val connection: Connection,
    internal val now: () -> Long,
) : Store,
    Archive,
    AutoCloseable {
    internal val rollouts = RolloutFiles(Path(home, SESSIONS))

    internal val dbFile: Path get() = Path(home, DB_FILE)

    override suspend fun sessionCreate(row: SessionRow) {
        val created = timestamp()
        connection.use {
            it.sessionsQueries.insert(
                row.id.value,
                created,
                created,
                row.cwd,
                row.projectSlug,
                row.title,
                row.parentId?.value,
                row.rolloutPath,
                row.subagent,
            )
        }
    }

    override suspend fun rolloutAppend(
        session: SessionId,
        event: Event,
    ): Long {
        val seq = rollouts.append(session) { RolloutLine(it, timestamp(), event) }
        // The rows the session list reads follow the rollout, which stays the record.
        if (event is Event.TurnDone) connection.use { it.sessionsQueries.finishTurn(timestamp(), session.value) }
        if (event is Event.TitleSet) {
            setTitle(session, event.title, if (event.byUser) TitleSource.USER else TitleSource.AUTO)
        }
        return seq
    }

    override suspend fun rolloutRead(session: SessionId): RolloutRead = rollouts.read(session)

    override suspend fun usageInsert(row: UsageRow) {
        val usage = row.usage
        connection.use {
            it.usageQueries.insert(
                row.session.value,
                row.turn.toLong(),
                tag(Job.serializer(), row.job),
                tag(Tier.serializer(), row.tier),
                tag(ProviderId.serializer(), row.provider),
                row.model.value,
                usage.inputTokens.toLong(),
                usage.outputTokens.toLong(),
                usage.cacheReadTokens.toLong(),
                usage.cacheWriteTokens.toLong(),
                if (usage.estimated) 1L else 0L,
                usage.costUsd,
                usage.latencyMs,
                usage.contextTokens().toLong(),
                timestamp(),
                row.effort?.let { effort -> tag(Effort.serializer(), effort) },
            )
        }
    }

    /** A blank text leaves no row: markers have nothing to find. */
    override suspend fun rolloutIndex(
        session: SessionId,
        turn: Int,
        text: String,
    ) {
        if (text.isBlank()) return
        connection.use { it.searchQueries.indexRollout(session.value, turn.toString(), text) }
    }

    override suspend fun checkpointInsert(row: CheckpointRow): Unit = insertCheckpoint(row)

    override suspend fun checkpointList(session: SessionId): List<CheckpointRow> = checkpoints(session).map { it.row }

    override suspend fun put(put: ArchivePut): ArchiveId = ArchiveStore.put(this, put)

    override suspend fun get(id: ArchiveId): ByteArray = ArchiveStore.get(this, id)

    override fun close() {
        connection.close()
    }

    public companion object {
        internal const val DB_FILE = "cox.db"
        internal const val SESSIONS = "sessions"
        internal const val ARCHIVE = "archive"

        /** The folders a store keeps; created on open so every writer finds its own. */
        private val FOLDERS = listOf(SESSIONS, ARCHIVE, "logs", "projects", "cassettes")

        /**
         * Opens the store in [home], creating it when missing: refuses a damaged file ([StoreError.Corrupt]) and
         * one a newer cox migrated ([StoreError.SchemaNewer]), and brings an older one up to date.
         */
        public suspend fun open(
            home: Path,
            now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
            quickCheckLimitBytes: Long = Opening.QUICK_CHECK_LIMIT_BYTES,
        ): SqliteStore {
            try {
                StoreFiles.createDirs(home)
                FOLDERS.forEach { StoreFiles.createDirs(Path(home, it)) }
            } catch (e: StoreException) {
                throw StoreException(StoreError.Open, e)
            }
            val connection = Opening.open(Path(home, DB_FILE), quickCheckLimitBytes)
            return SqliteStore(home, connection, now)
        }
    }
}

/**
 * The rollout files of one store. Each session's next line number is learned from its file once and then counted,
 * so numbers keep rising across restarts.
 */
internal class RolloutFiles(
    private val dir: Path,
) {
    private val lock = Mutex()
    private val next = HashMap<SessionId, Long>()

    fun path(id: SessionId): Path = Path(dir, id.value + EXTENSION)

    suspend fun append(
        session: SessionId,
        line: (Long) -> RolloutLine,
    ): Long =
        lock.withLock {
            val file = path(session)
            val seq = next[session] ?: resume(file)
            StoreFiles.append(file, Rollout.encode(line(seq)) + LINE_END)
            next[session] = seq + 1
            seq
        }

    suspend fun read(session: SessionId): RolloutRead =
        lock.withLock {
            val file = path(session)
            val text = StoreFiles.bytesOrNull(file)?.decodeToString() ?: return@withLock RolloutRead(emptyList())
            decode(file, text)
        }

    /**
     * The next line number of an existing file. A last line a crash cut short is dropped from the file first: left
     * in place, the next line would follow it and turn a recoverable tail into damage in the middle.
     */
    private fun resume(file: Path): Long {
        val text = StoreFiles.bytesOrNull(file)?.decodeToString() ?: return 1
        val read = decode(file, text)
        if (read.truncated) {
            val kept = text.trimEnd(LINE_END_CHAR).substringBeforeLast(LINE_END_CHAR, "")
            StoreFiles.writeAtomically(file, (if (kept.isEmpty()) "" else kept + LINE_END).encodeToByteArray())
        }
        return read.events.size + 1L
    }

    private fun decode(
        file: Path,
        text: String,
    ): RolloutRead =
        try {
            Rollout.decode(text)
        } catch (e: RolloutFormatException) {
            throw StoreException(StoreError.Corrupt(file.toString()), e)
        }

    private companion object {
        const val EXTENSION = ".jsonl"
        const val LINE_END = "\n"
        const val LINE_END_CHAR = '\n'
    }
}
