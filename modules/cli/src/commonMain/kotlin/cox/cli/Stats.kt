package cox.cli

import cox.protocol.Event
import cox.protocol.Job
import cox.protocol.SessionId
import cox.protocol.StoreException
import cox.protocol.Tier
import cox.protocol.UsageRow
import cox.store.Period
import cox.store.ProjectTotals
import cox.store.SqliteStore
import cox.store.projectSlugs
import cox.store.projectTotals
import cox.store.tag
import cox.store.topTools
import cox.store.usageByPeriod
import cox.store.usageForSession
import kotlinx.io.files.Path

/** How many tools the top-tools list shows. */
private const val TOP_TOOLS = 10

/** `cox stats`: usage and cost from the ledger, for one session, by period or by project. */
internal suspend fun runStats(
    arguments: List<String>,
    console: Console,
    home: () -> Path,
): Int {
    val args = StatsArgs.parse(arguments).getOrElse { return usageError(it.message.orEmpty(), console) }
    return try {
        val store = SqliteStore.open(home())
        try {
            stats(store, args, StatsOutput(console, args))
        } finally {
            store.close()
        }
        EXIT_OK
    } catch (e: StoreException) {
        console.err("cox: ${e.message}")
        EXIT_FAILURE
    }
}

private suspend fun stats(
    store: SqliteStore,
    args: StatsArgs,
    out: StatsOutput,
) {
    val session = args.session
    when {
        args.byProject -> {
            projects(store, args.project, out)
        }

        session != null -> {
            session(store, session, args.cache, out)
        }

        else -> {
            val period = period(args)
            // The whole-ledger view also shows where the archived bytes went; a per-day list would repeat it.
            val tools = if (period == Period.ALL) store.topTools(null, TOP_TOOLS) else emptyList()
            out.periods(store.usageByPeriod(period), tools)
        }
    }
}

private fun period(args: StatsArgs): Period =
    when {
        args.day -> Period.DAY
        args.month -> Period.MONTH
        else -> Period.ALL
    }

private suspend fun session(
    store: SqliteStore,
    session: SessionId,
    cache: Boolean,
    out: StatsOutput,
) {
    val rows = store.usageForSession(session)
    when {
        rows.isEmpty() -> out.line("No usage records found for this session")
        cache -> out.cache(rows, cacheMisses(store, session))
        else -> out.session(summarize(session, rows), rows, store.topTools(session, TOP_TOOLS))
    }
}

/** The cache-miss notices the core wrote into the rollout; a rollout that cannot be read says why instead. */
private suspend fun cacheMisses(
    store: SqliteStore,
    session: SessionId,
): Result<List<String>> =
    try {
        Result.success(
            store
                .rolloutRead(session)
                .events
                .filterIsInstance<Event.Notice>()
                .map { it.text }
                .filter { it.startsWith("cache miss") },
        )
    } catch (e: StoreException) {
        Result.failure(e)
    }

private suspend fun projects(
    store: SqliteStore,
    slug: String?,
    out: StatsOutput,
) {
    val slugs = slug?.let(::listOf) ?: store.projectSlugs()
    val totals: List<Pair<String, ProjectTotals>> =
        slugs.map { it to store.projectTotals(it) }.filter {
            it.second.turns >
                0
        }
    if (totals.isEmpty()) out.line("No usage records found") else out.projects(totals)
}

/** One (tier, job) total of a session. */
internal data class TierJobTotal(
    val tier: String,
    val job: String,
    val calls: Long,
    val inputTokens: Long,
    val outputTokens: Long,
    val cacheReadTokens: Long,
    val cacheWriteTokens: Long,
    val contextTokens: Long,
    val costUsd: Double,
)

/** A session in numbers: its calls grouped by tier and job, and what the models saw over all of them. */
internal data class SessionSummary(
    val session: String,
    val turns: Int,
    val contextTokenTurns: Long,
    val costUsd: Double,
    val byTierJob: List<TierJobTotal>,
)

/** Groups [rows] by tier and job, in tag order. */
internal fun summarize(
    session: SessionId,
    rows: List<UsageRow>,
): SessionSummary {
    val groups =
        rows
            .groupBy { tag(Tier.serializer(), it.tier) to tag(Job.serializer(), it.job) }
            .entries
            .sortedWith(compareBy({ it.key.first }, { it.key.second }))
            .map { (key, calls) ->
                TierJobTotal(
                    tier = key.first,
                    job = key.second,
                    calls = calls.size.toLong(),
                    inputTokens = calls.sumOf { it.usage.inputTokens.toLong() },
                    outputTokens = calls.sumOf { it.usage.outputTokens.toLong() },
                    cacheReadTokens = calls.sumOf { it.usage.cacheReadTokens.toLong() },
                    cacheWriteTokens = calls.sumOf { it.usage.cacheWriteTokens.toLong() },
                    contextTokens = calls.sumOf { it.usage.contextTokens().toLong() },
                    costUsd = calls.sumOf { it.usage.costUsd },
                )
            }
    return SessionSummary(
        session.value,
        rows.size,
        groups.sumOf { it.contextTokens },
        groups.sumOf { it.costUsd },
        groups,
    )
}
