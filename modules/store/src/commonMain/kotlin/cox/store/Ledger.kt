package cox.store

import cox.protocol.ArchiveId
import cox.protocol.CallId
import cox.protocol.CheckpointKind
import cox.protocol.CheckpointRow
import cox.protocol.Effort
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.ProviderId
import cox.protocol.SessionId
import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.protocol.Tier
import cox.protocol.Usage
import cox.protocol.UsageRow
import kotlinx.serialization.KSerializer

/** One ledger row with the time it was written. */
public data class LedgerRow(
    val usage: UsageRow,
    /** RFC 3339. */
    val createdAt: String,
)

/** One checkpoint row with the time it was written. */
public data class StoredCheckpoint(
    val row: CheckpointRow,
    /** RFC 3339: when the turn a rewind can go back to started. */
    val createdAt: String,
)

/**
 * Every ledger row of [session] in the order written: `turn` is a call's number within its turn and restarts with
 * each turn, so only the write order finds turns.
 */
public suspend fun SqliteStore.usageLedger(session: SessionId): List<LedgerRow> {
    val rows = connection.use { it.usageQueries.forSession(session.value).executeAsList() }
    return rows.map { r ->
        val usage =
            UsageRow(
                session = sessionId(r.session_id, this),
                turn = r.turn.toInt(),
                job = parsed(Job.serializer(), r.job),
                tier = parsed(Tier.serializer(), r.tier),
                provider = parsed(ProviderId.serializer(), r.provider),
                model = ModelId(r.model),
                effort = r.effort?.let { parsed(Effort.serializer(), it) },
                usage =
                    Usage(
                        inputTokens = r.input_tokens.toInt(),
                        outputTokens = r.output_tokens.toInt(),
                        cacheReadTokens = r.cache_read_tokens.toInt(),
                        cacheWriteTokens = r.cache_write_tokens.toInt(),
                        estimated = r.estimated != 0L,
                        costUsd = r.cost_usd,
                        latencyMs = r.latency_ms,
                    ),
            )
        LedgerRow(usage, r.created_at)
    }
}

/** Every usage row of [session] by turn; calls that share a number keep their write order. */
public suspend fun SqliteStore.usageForSession(session: SessionId): List<UsageRow> =
    usageLedger(session).map { it.usage }.sortedBy { it.turn }

/** Records one checkpoint row. */
public suspend fun SqliteStore.checkpointInsert(row: CheckpointRow) {
    connection.use {
        it.checkpointsQueries.insert(
            row.session.value,
            row.turn.toLong(),
            row.call?.value,
            row.path,
            tag(CheckpointKind.serializer(), row.kind),
            row.archive?.value,
            timestamp(),
        )
    }
}

/** The checkpoint rows of [session] in the order written. */
public suspend fun SqliteStore.checkpoints(session: SessionId): List<StoredCheckpoint> {
    val rows = connection.use { it.checkpointsQueries.forSession(session.value).executeAsList() }
    return rows.map { r ->
        val row =
            CheckpointRow(
                session = sessionId(r.session_id, this),
                turn = r.turn.toInt(),
                call = r.call_id?.let { id -> damagedUnless { CallId(id) } },
                path = r.path,
                kind = parsed(CheckpointKind.serializer(), r.kind),
                archive = r.archive_id?.let { id -> damagedUnless { ArchiveId(id) } },
            )
        StoredCheckpoint(row, r.created_at)
    }
}

/** A stored tag that no longer names a value is damage to the file, not a row to default. */
private fun <T> SqliteStore.parsed(
    serializer: KSerializer<T>,
    text: String,
): T = untag(serializer, text) ?: throw StoreException(StoreError.Corrupt(dbFile.toString()))

private inline fun <T> SqliteStore.damagedUnless(parse: () -> T): T =
    try {
        parse()
    } catch (e: IllegalArgumentException) {
        throw StoreException(StoreError.Corrupt(dbFile.toString()), e)
    }
