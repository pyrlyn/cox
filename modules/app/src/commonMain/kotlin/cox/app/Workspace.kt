package cox.app

import cox.protocol.SessionId
import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.store.SqliteStore
import cox.store.recentSessions
import cox.store.rolloutSearch
import cox.store.sessionAgent
import cox.store.sessionHolder
import cox.store.sessionInfo
import kotlinx.io.files.Path

/**
 * What a client lists before any session is open: projects with their sessions, and full-text search over every
 * past session. Read from cox.db; [projectOf] names the project a working directory belongs to (its git root on a
 * real machine), passed in so the workspace itself never walks a disk.
 */
public class Workspace(
    private val store: SqliteStore,
    private val projectOf: (cwd: String) -> String,
) {
    /** Projects of the [limit] most recent sessions, most recently active first. */
    public suspend fun projects(limit: Long): List<Project> =
        stored {
            val rows = LinkedHashMap<String, Project>()
            for (session in store.recentSessions(rowLimit(limit))) {
                val root = projectOf(session.cwd)
                val row = rows[root]
                rows[root] =
                    row?.copy(sessions = row.sessions + 1, costUsd = row.costUsd + session.costUsd)
                        ?: Project(root, nameOf(root), 1, session.costUsd, session.updatedAt)
            }
            rows.values.toList()
        }

    /** [project]'s sessions among the [limit] most recent, newest first, each with who drives it elsewhere. */
    public suspend fun sessions(
        project: String,
        limit: Long,
    ): List<SessionEntry> =
        stored {
            store.recentSessions(rowLimit(limit)).filter { projectOf(it.cwd) == project }.map { info ->
                val id = sessionIdOrNull(info.id)
                SessionEntry(
                    info = SessionSummary(info),
                    heldBy = id?.let { store.sessionHolder(it) }?.let(::HolderRow),
                    agent = id?.let { store.sessionAgent(it) }?.agent,
                )
            }
        }

    /** Full-text search over every session, best first; a hit whose session row is gone is dropped. */
    public suspend fun search(
        query: String,
        limit: Long,
    ): List<SearchHit> =
        stored {
            store.rolloutSearch(query, rowLimit(limit)).mapNotNull { hit ->
                sessionIdOrNull(hit.session)?.let { id -> infoOrNull(id) }?.let {
                    SearchHit(SessionSummary(it), hit.turn, hit.snippet)
                }
            }
        }

    private suspend fun infoOrNull(id: SessionId) =
        try {
            store.sessionInfo(id)
        } catch (e: StoreException) {
            if (e.error != StoreError.NotFound) throw e
            null
        }

    private suspend fun <T> stored(read: suspend () -> T): T =
        try {
            read()
        } catch (e: StoreException) {
            throw AppException(e.message.orEmpty(), e)
        }
}

// SQLite reads a negative limit as none, which is what the archive's i64 passed through; Int is the store's type.
private fun rowLimit(limit: Long): Int = limit.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

private fun nameOf(root: String): String = Path(root).name.ifEmpty { root }

private fun sessionIdOrNull(text: String): SessionId? =
    try {
        SessionId(text)
    } catch (_: IllegalArgumentException) {
        null
    }
