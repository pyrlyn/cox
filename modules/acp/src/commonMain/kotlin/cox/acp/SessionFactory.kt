package cox.acp

import cox.core.Session

/**
 * Builds the cox session behind an ACP `session/new`. The command line implements it over the config, the providers,
 * the tools and the store; the server only drives the session it gets through submissions and events.
 */
public fun interface SessionFactory {
    /** The session for [request]; a [FactoryException] answers the client's `session/new` with an error. */
    public suspend fun create(request: FactoryRequest): Hosted
}

/** What a [SessionFactory] is told about the session the client asked for. */
public class FactoryRequest(
    /** The session's working directory, from `session/new`. */
    public val cwd: String,
    /** Further workspace roots the client named. */
    public val roots: List<String>,
    /** The client offers `fs/read_text_file` and `fs/write_text_file`. */
    public val clientFs: Boolean,
    /** The client offers the `terminal` methods. */
    public val clientTerminal: Boolean,
    /** Where this session's client-backed tools call back to. */
    public val link: ClientLink,
)

/** A session the server drives and what ends it: the session alone, or the store and lock opened with it. */
public class Hosted(
    public val session: Session,
    private val release: suspend () -> Unit = { session.end() },
) {
    /** Ends the session and gives back what it holds. */
    public suspend fun close() {
        release()
    }
}

/** Why a session could not be opened, as the client's `session/new` is answered. */
public class FactoryException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
