package cox.store

import cox.protocol.SessionId
import cox.protocol.StoreError
import cox.protocol.StoreException

/**
 * The external ACP agent driving a session: the entry's name, and the agent's own session id once the agent has
 * given one.
 */
public data class SessionAgent(
    val agent: String,
    val agentSession: String?,
)

/** Who set a session's title. A user's rename is kept over any title generated after it. */
public enum class TitleSource(
    internal val text: String,
) {
    AUTO("auto"),
    USER("user"),
}

/**
 * Sets the title of [session]; `false` when it was kept. A generated title never replaces a user's rename; a rename
 * replaces anything. The read and the write commit together, so a rename from another process in between is not
 * overwritten.
 */
public suspend fun SqliteStore.setTitle(
    session: SessionId,
    title: String,
    source: TitleSource,
): Boolean =
    connection.immediate { db ->
        val current =
            db.sessionsQueries
                .titleSource(session.value)
                .executeAsOneOrNull()
                ?.title_source
        val kept = source == TitleSource.AUTO && current == TitleSource.USER.text
        if (!kept) db.sessionsQueries.setTitle(title, source.text, timestamp(), session.value)
        !kept
    }

/** Records the external agent driving [session]. */
public suspend fun SqliteStore.setSessionAgent(
    session: SessionId,
    agent: SessionAgent,
) {
    connection.use { it.sessionsQueries.setAgent(agent.agent, agent.agentSession, session.value) }
}

/** The external agent driving [session]; `null` for a cox session. */
public suspend fun SqliteStore.sessionAgent(session: SessionId): SessionAgent? =
    connection.use { db ->
        val row = db.sessionsQueries.agent(session.value).executeAsOneOrNull()
        row?.agent?.let { SessionAgent(it, row.agent_session) }
    }

/** The newest session started in [cwd], for `cox run --continue`; [StoreError.NotFound] when there is none. */
public suspend fun SqliteStore.latestSessionFor(cwd: String): SessionId {
    val id = connection.use { it.sessionsQueries.latestForCwd(cwd).executeAsOneOrNull() }
    return id?.let { sessionId(it, this) } ?: throw StoreException(StoreError.NotFound)
}

/** [text] as a session id; a stored id that no longer parses is damage to the file. */
internal fun sessionId(
    text: String,
    store: SqliteStore,
): SessionId =
    try {
        SessionId(text)
    } catch (e: IllegalArgumentException) {
        throw StoreException(StoreError.Corrupt(store.dbFile.toString()), e)
    }
