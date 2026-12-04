package cox.store

import cox.protocol.SessionId
import cox.protocol.StoreError
import cox.protocol.StoreException

/** One full-text hit in the rollouts: the session and turn that matched, with an excerpt. */
public data class RolloutHit(
    val session: String,
    val turn: Long,
    val snippet: String,
)

/** A prompt the user typed, with the session it was typed in. */
public data class UserPrompt(
    val session: String,
    val text: String,
)

/** One row of `cox sessions`: the session's ledger columns. */
public data class SessionInfo(
    val id: String,
    val title: String?,
    val cwd: String,
    /** RFC 3339. */
    val createdAt: String,
    /** RFC 3339; the last write, which orders the list. */
    val updatedAt: String,
    /** Finished turns. */
    val turns: Long,
    val costUsd: Double,
    val parentId: String?,
)

/** Indexes one model-visible text under its turn. A blank text leaves no row: markers have nothing to find. */
public suspend fun SqliteStore.rolloutIndex(
    session: SessionId,
    turn: Int,
    text: String,
) {
    if (text.isBlank()) return
    connection.use { it.searchQueries.indexRollout(session.value, turn.toString(), text) }
}

/** Full-text search over the indexed rollout text, in the order indexed. */
public suspend fun SqliteStore.rolloutSearch(
    query: String,
    limit: Int,
): List<RolloutHit> {
    val match = sanitizeMatch(query)
    if (match.isEmpty()) return emptyList()
    return connection.use { db ->
        db.searchQueries
            .searchRollout(match, limit.toLong()) { session, turn, snippet ->
                RolloutHit(session.orEmpty(), turn ?: 0, snippet.orEmpty())
            }.executeAsList()
    }
}

/** The user's own prompts across every session, newest first. */
public suspend fun SqliteStore.userPrompts(limit: Int): List<UserPrompt> =
    connection.use { db ->
        db.searchQueries
            .userPrompts(limit.toLong()) { session, text -> UserPrompt(session.orEmpty(), text.orEmpty()) }
            .executeAsList()
    }

/** One session's row, for `cox sessions <id>`; [StoreError.NotFound] for an unknown id. */
public suspend fun SqliteStore.sessionInfo(id: SessionId): SessionInfo =
    connection.use { it.sessionsQueries.info(id.value, ::SessionInfo).executeAsOneOrNull() }
        ?: throw StoreException(StoreError.NotFound)

/** The [limit] most recently written sessions, newest first. */
public suspend fun SqliteStore.recentSessions(limit: Int): List<SessionInfo> =
    connection.use { it.sessionsQueries.recent(limit.toLong(), ::SessionInfo).executeAsList() }

/** The forks, handoffs and subagents started from [parent], oldest first. */
public suspend fun SqliteStore.children(parent: SessionId): List<SessionId> =
    connection.use { it.sessionsQueries.children(parent.value).executeAsList() }.map { sessionId(it, this) }

private const val QUOTE = "\""

/**
 * Quotes every whitespace-separated term as an FTS5 phrase, so user input (`no-such-term`, `column:term`, a stray
 * quote) searches literally instead of parsing as query syntax or failing the whole search.
 */
internal fun sanitizeMatch(query: String): String =
    query
        .split(Regex("\\s+"))
        .filter { it.isNotEmpty() }
        .joinToString(" ") { QUOTE + it.replace(QUOTE, QUOTE + QUOTE) + QUOTE }
