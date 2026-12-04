package cox.mcp

import kotlin.time.Duration

/**
 * Connects one Streamable HTTP server. A stored token is attached and refreshed silently; a 401 on the handshake
 * runs one login when a surface can show a URL, and is [ClientError.LoginRequired] otherwise: never a silent skip.
 */
internal class HttpConnect(
    private val name: String,
    private val url: String,
    private val timeout: Duration,
    private val auth: Auth,
    private val platform: McpPlatform,
) {
    private val oauth = OAuth(platform.http, platform.clock)

    suspend fun connect(): McpClient {
        val store = usable(auth.secrets.store(name))
        val first = attempt(store)
        if (first is Attempt.Login) login(store, first)
        // One login per connect: the handshake runs again with the token the login stored.
        val connected = if (first is Attempt.Connected) first else attempt(store) as? Attempt.Connected
        return connected?.client ?: throw McpException(ClientError.LoginRequired(name, true))
    }

    private suspend fun login(
        store: CredentialStore,
        login: Attempt.Login,
    ) {
        val prompt = auth.prompt ?: throw McpException(ClientError.LoginRequired(name, login.expired))
        val failure =
            try {
                oauth.login(url, store, login.challenge, prompt, platform.redirects)
                null
            } catch (e: AuthException) {
                e.message
            } catch (e: CredentialException) {
                e.message
            }
        if (failure != null) throw McpException(ClientError.Auth(failure))
    }

    private suspend fun attempt(store: CredentialStore): Attempt {
        val bearer = oauth.bearer(url, store)
        return try {
            Attempt.Connected(
                McpClient.fromTransport(
                    name,
                    StreamableHttp(url, platform.http, bearer.token),
                    timeout,
                    auth,
                    platform.info,
                ),
            )
        } catch (e: UnauthorizedException) {
            Attempt.Login(e.challenge, bearer.had)
        }
    }

    private sealed interface Attempt {
        class Connected(
            val client: McpClient,
        ) : Attempt

        /** The server wants a token; [expired] says credentials existed, so the notice says "expired". */
        class Login(
            val challenge: String?,
            val expired: Boolean,
        ) : Attempt
    }

    private companion object {
        /**
         * A store that cannot be read (no keychain on this host, a locked secret service) must not take the server
         * down with it: the session keeps its tokens in memory, and `doctor` is where the keyring problem shows.
         */
        suspend fun usable(store: CredentialStore): CredentialStore =
            try {
                store.also { it.load() }
            } catch (_: CredentialException) {
                MemoryCredentialStore()
            }
    }
}
