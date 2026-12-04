package cox.cli

import cox.protocol.StoreException
import cox.store.SqliteStore
import cox.store.TreeRow
import cox.store.recentSessions
import cox.store.rolloutSearch
import cox.store.sessionInfo
import cox.store.sessionsTree
import cox.store.usageForSession
import kotlinx.io.files.Path

/** How far back a `--grep` looks for the sessions its hits belong to. */
private const val GREP_WINDOW = 1000

/** `cox sessions`: list past sessions, grep them through the rollout index, or print one session's record. */
internal suspend fun runSessions(
    args: SessionsArgs,
    console: Console,
    nowSecs: () -> Long,
    home: () -> Path,
): Int =
    try {
        val store = SqliteStore.open(home())
        try {
            sessions(store, args, SessionsOutput(console, args.json), nowSecs())
        } finally {
            store.close()
        }
        EXIT_OK
    } catch (e: StoreException) {
        fail(e.message.orEmpty(), console)
    }

private suspend fun sessions(
    store: SqliteStore,
    args: SessionsArgs,
    out: SessionsOutput,
    nowSecs: Long,
) {
    val id = args.id
    val query = args.grep
    when {
        id != null -> {
            out.detail(detailOf(store.sessionInfo(id), store.usageForSession(id)))
        }

        query != null -> {
            val hits = store.rolloutSearch(query, args.limit * GREP_HITS_PER_SESSION)
            val found = hits.map { it.session }.toSet()
            val infos = store.recentSessions(GREP_WINDOW).filter { it.id in found }.take(args.limit)
            out.sessions(listRows(infos.map { TreeRow(it, 0) }, nowSecs), hits)
        }

        else -> {
            val tree = store.sessionsTree(args.limit)
            if (tree.isEmpty()) out.line("No sessions found") else out.sessions(listRows(tree, nowSecs), null)
        }
    }
}
