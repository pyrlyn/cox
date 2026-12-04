package cox.store

import cox.protocol.SessionId
import kotlinx.io.IOException
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

/** One project's ledger totals. */
public data class ProjectTotals(
    /** Sessions with at least one call. */
    val sessions: Long,
    /** Calls. */
    val turns: Long,
    val costUsd: Double,
    /** What the models saw: the summed context tokens. */
    val tokens: Long,
)

/** The time bucket [usageByPeriod] groups by. */
public enum class Period(
    internal val text: String,
) {
    /** `YYYY-MM-DD`. */
    DAY("day"),

    /** `YYYY-MM`. */
    MONTH("month"),

    /** One `all` bucket over the whole ledger. */
    ALL("all"),
}

/** One (period, tier, job) aggregate of the ledger. */
public data class TierJobRow(
    /** The day, the month or `all`. */
    val period: String,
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

/** One tool's archived bytes. */
public data class ToolBytes(
    val tool: String,
    val bytes: Long,
    val calls: Long,
)

/** A session in the tree: how deep it sits under its parents, `0` for a root. */
public data class TreeRow(
    val info: SessionInfo,
    val depth: Int,
)

/** What the whole ledger spent since a time, and how many sessions were written since. */
public data class Activity(
    val costUsd: Double,
    val sessions: Long,
)

/** Every project with spend, oldest spend first: the scope list for `cox stats --project`. */
public suspend fun SqliteStore.projectSlugs(): List<String> =
    connection.use {
        it.statsQueries.projectSlugs().executeAsList()
    }

/** One project's totals; a project with no spend totals zero. */
public suspend fun SqliteStore.projectTotals(slug: String): ProjectTotals =
    connection.use { db ->
        db.statsQueries
            .projectTotals(slug) { sessions, turns, cost, tokens -> ProjectTotals(sessions, turns, cost, tokens ?: 0) }
            .executeAsOne()
    }

/** The ledger grouped by [period], tier and job, oldest bucket first. */
public suspend fun SqliteStore.usageByPeriod(period: Period): List<TierJobRow> =
    connection.use { it.statsQueries.usageByPeriod(period.text, ::TierJobRow).executeAsList() }

/** Tools by archived bytes, most first; [session] scopes the totals to one session. */
public suspend fun SqliteStore.topTools(
    session: SessionId?,
    limit: Int,
): List<ToolBytes> =
    connection.use {
        it.statsQueries.topTools(session?.value, limit.toLong(), ::ToolBytes).executeAsList()
    }

/**
 * The [limit] most recently written sessions with every child under its parent, newest first at each level. A
 * child whose parent is not among them is shown as a root, so a limit never hides a session.
 */
public suspend fun SqliteStore.sessionsTree(limit: Int): List<TreeRow> {
    val rows = recentSessions(limit)
    val present = rows.mapTo(HashSet()) { it.id }
    val children = HashMap<String, MutableList<SessionInfo>>()
    val roots = ArrayList<SessionInfo>()
    for (row in rows) {
        val parent = row.parentId?.takeIf { it in present }
        if (parent == null) roots += row else children.getOrPut(parent) { ArrayList() } += row
    }
    val out = ArrayList<TreeRow>(rows.size)
    val seen = HashSet<String>()
    // Depth first; pushed in reverse so each level pops newest first.
    val stack = ArrayDeque(roots.asReversed().map { TreeRow(it, 0) })
    while (stack.isNotEmpty()) {
        val next = stack.removeLast()
        if (!seen.add(next.info.id)) continue
        children[next.info.id].orEmpty().asReversed().forEach { stack.addLast(TreeRow(it, next.depth + 1)) }
        out += next
    }
    return out
}

/**
 * What the sessions under [root] spent since [since] (RFC 3339, as the ledger writes it). A session belongs to the
 * project its folder is in, as the folder was stored or as it resolves now; a sibling folder sharing a prefix is
 * not the project.
 */
public suspend fun SqliteStore.projectSpend(
    root: Path,
    since: String,
): Double {
    val rows = connection.use { it.statsQueries.spendByCwd(since).executeAsList() }
    return rows.filter { isUnder(Path(it.cwd), root) }.sumOf { it.cost }
}

/** What the whole ledger spent since [since], and the sessions written since: the menu bar's day footer. */
public suspend fun SqliteStore.activitySince(since: String): Activity =
    connection.use { db ->
        Activity(
            costUsd = db.statsQueries.spendSince(since).executeAsOne(),
            sessions = db.sessionsQueries.writtenSince(since).executeAsOne(),
        )
    }

private fun isUnder(
    folder: Path,
    root: Path,
): Boolean = within(folder, root) || resolved(folder)?.let { within(it, root) } == true

private fun within(
    folder: Path,
    root: Path,
): Boolean = generateSequence(folder) { it.parent }.any { it == root }

/** The folder with links resolved; `null` when it no longer exists. */
private fun resolved(folder: Path): Path? =
    try {
        SystemFileSystem.resolve(folder)
    } catch (_: IOException) {
        null
    }
