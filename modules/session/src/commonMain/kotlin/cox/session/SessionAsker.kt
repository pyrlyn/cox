package cox.session

import cox.core.Session
import cox.core.ask
import cox.mcp.Ask
import cox.mcp.Asker
import cox.sanitize.sanitize
import kotlinx.coroutines.CompletableDeferred

/** Who a surface shows as asking, for a server's question: the prefix, then the server's name. */
private const val MCP_SOURCE = "mcp:"

/**
 * Puts an MCP server's elicitation to the person as the session's own question, so the surface that answers
 * `ask_user` answers it too. The servers connect before the session exists; a question raised that early waits for
 * [bind].
 */
internal class SessionAsker : Asker {
    private val session = CompletableDeferred<Session>()

    /** The session whose surface is asked from now on. */
    fun bind(opened: Session) {
        session.complete(opened)
    }

    // The server wrote the question, so it is cleaned before it is recorded and shown. The options go out as they
    // are: the answer is matched against them, and every surface cleans what it draws.
    override suspend fun ask(ask: Ask): String? =
        session.await().ask(MCP_SOURCE + ask.server, sanitize(ask.question), ask.options)
}
