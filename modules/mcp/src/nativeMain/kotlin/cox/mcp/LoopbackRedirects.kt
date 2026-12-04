package cox.mcp

import kotlinx.coroutines.CompletableDeferred
import loopback.LoopbackServer

/**
 * The login redirect on `127.0.0.1:<free port>`, one connection at a time. A request that is not the callback with the
 * login's state gets a short 404 or 400 and the wait goes on; a client that sends nothing is given up on after a
 * moment, so a silent local process cannot hold up the browser's redirect behind it.
 */
public class LoopbackRedirects : Redirects {
    override suspend fun open(state: String): RedirectListener = LoopbackListener(state)
}

private class LoopbackListener(
    state: String,
) : RedirectListener {
    private val accepted = CompletableDeferred<String>()
    private val server =
        LoopbackServer { request ->
            val verdict = judge(request.decodeToString(), state)
            if (verdict is Callback.Accept) accepted.complete(verdict.query)
            callbackPage(verdict)
        }

    override val redirectUri: String = "${server.url}$CALLBACK_PATH"

    override suspend fun query(): String = accepted.await()

    override fun close() {
        server.close()
    }
}
