package cox.store

import cox.protocol.SessionId
import cox.protocol.TaskId
import migrations.Cloud_runs

// Hosted cloud-agent runs. The table lets a run outlive the session that started it: a resumed session lists the
// runs it still owes something, and the usage claim decides which caller writes a run's ledger row, exactly once.

/** One hosted run. [status] is the backend's own word; [terminal] is the host's verdict on it. */
public data class CloudRun(
    val backend: String,
    val runId: String,
    val session: SessionId,
    val task: TaskId,
    val agentId: String,
    val repository: String,
    /** `null` when the backend picked its default. */
    val model: String?,
    val status: String,
    val terminal: Boolean,
    val usageRecorded: Boolean = false,
)

/** The cloud runs of a store, as the session's cloud drivers record and settle them. */
public interface CloudRunStore {
    /** Records a new run; the same run twice is a [cox.protocol.StoreException], never an overwrite. */
    public suspend fun insert(run: CloudRun)

    /** Sets a run's status and whether it ended. */
    public suspend fun setStatus(
        backend: String,
        runId: String,
        status: String,
        terminal: Boolean,
    )

    /** One run, or `null` when the id is unknown. */
    public suspend fun get(
        backend: String,
        runId: String,
    ): CloudRun?

    /** The runs [session] started that it still owes something, oldest first: not ended, or with no ledger row. */
    public suspend fun unsettled(session: SessionId): List<CloudRun>

    /** Claims the right to write this run's ledger row: true for exactly one caller, false after and when unknown. */
    public suspend fun markUsageRecorded(
        backend: String,
        runId: String,
    ): Boolean
}

/** This store's cloud runs. */
public fun SqliteStore.cloudRuns(): CloudRunStore = SqliteCloudRuns(this)

private class SqliteCloudRuns(
    private val store: SqliteStore,
) : CloudRunStore {
    private val connection get() = store.connection

    override suspend fun insert(run: CloudRun) {
        val now = store.timestamp()
        connection.immediate { db ->
            db.cloudRunsQueries.insert(
                run.backend,
                run.runId,
                run.session.value,
                run.task.value,
                run.agentId,
                run.repository,
                run.model,
                run.status,
                flag(run.terminal),
                now,
                now,
            )
        }
    }

    override suspend fun setStatus(
        backend: String,
        runId: String,
        status: String,
        terminal: Boolean,
    ) {
        connection.immediate { db ->
            db.cloudRunsQueries.setStatus(status, flag(terminal), store.timestamp(), backend, runId)
        }
    }

    override suspend fun get(
        backend: String,
        runId: String,
    ): CloudRun? = connection.use { db -> db.cloudRunsQueries.get(backend, runId).executeAsOneOrNull() }?.let(::run)

    override suspend fun unsettled(session: SessionId): List<CloudRun> =
        connection.use { db -> db.cloudRunsQueries.unsettled(session.value).executeAsList() }.map(::run)

    override suspend fun markUsageRecorded(
        backend: String,
        runId: String,
    ): Boolean =
        connection.immediate { db ->
            val queries = db.cloudRunsQueries
            val open = queries.get(backend, runId).executeAsOneOrNull()?.usage_recorded == 0L
            if (open) queries.markUsageRecorded(store.timestamp(), backend, runId)
            open
        }

    private fun flag(value: Boolean): Long = if (value) 1L else 0L

    private fun run(row: Cloud_runs): CloudRun =
        CloudRun(
            backend = row.backend,
            runId = row.run_id,
            session = SessionId(row.session_id),
            task = TaskId(row.task_id),
            agentId = row.agent_id,
            repository = row.repository,
            model = row.model,
            status = row.status,
            terminal = row.terminal != 0L,
            usageRecorded = row.usage_recorded != 0L,
        )
}
