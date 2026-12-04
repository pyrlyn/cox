package cox.mcp

import cox.jsonrpc.text
import cox.provider.Header
import cox.provider.HttpCall
import cox.provider.HttpTransport
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.kotlincrypto.hash.sha2.SHA256
import kotlin.io.encoding.Base64

/** A stored access token for a connect, and whether credentials existed at all (so a notice says "expired"). */
internal class Bearer(
    val token: String?,
    val had: Boolean,
)

/**
 * OAuth for HTTP MCP servers: the authorization-code flow with PKCE, dynamic client registration and refresh. The
 * flow is the one the MCP authorization spec names; there is no device-code grant, so a headless login is the printed
 * URL plus the loopback callback.
 */
internal class OAuth(
    private val http: HttpTransport,
    private val clock: () -> Long,
) {
    /**
     * The access token stored for [url], refreshed when it has expired and can be. A refresh that fails leaves no
     * token, so the server's 401 asks for a login.
     */
    suspend fun bearer(
        url: String,
        store: CredentialStore,
    ): Bearer {
        val loaded =
            try {
                store.load()
            } catch (_: CredentialException) {
                null
            }
        val stored = loaded?.takeIf { it.tokenResponse != null } ?: return Bearer(null, false)
        val expiresIn = stored.expiresIn
        val received = stored.tokenReceivedAt
        val expired = expiresIn != null && received != null && received + expiresIn <= clock()
        return Bearer(if (expired) refreshed(url, store, stored) else stored.accessToken, true)
    }

    private suspend fun refreshed(
        url: String,
        store: CredentialStore,
        stored: StoredCredentials,
    ): String? {
        val refresh = stored.refreshToken ?: return null
        return try {
            val form =
                listOf(
                    GRANT to "refresh_token",
                    "refresh_token" to refresh,
                    CLIENT to stored.clientId,
                    RESOURCE to url,
                )
            val answer = token(authServer(http, url, null), form)
            // A refresh answer may leave the refresh token out, and the old one then stays good.
            val kept =
                if (answer.text("refresh_token") ==
                    null
                ) {
                    JsonObject(answer + ("refresh_token" to JsonPrimitive(refresh)))
                } else {
                    answer
                }
            store.save(stored.copy(tokenResponse = kept, tokenReceivedAt = clock()))
            kept.text("access_token")
        } catch (_: AuthException) {
            null
        } catch (_: CredentialException) {
            null
        }
    }

    /**
     * The authorization-code flow against [url]'s authorization server: [prompt] receives the URL to open, the
     * listener from [redirects] takes the redirect, and the token lands in [store]. [challenge] is the
     * `WWW-Authenticate` value from the server's 401, which seeds discovery.
     */
    suspend fun login(
        url: String,
        store: CredentialStore,
        challenge: String?,
        prompt: Prompt,
        redirects: Redirects,
    ) {
        // The state is the only thing that ties a redirect to this login, so the listener knows it before it listens.
        val pkce = Pkce(state = randomToken(STATE_BYTES), verifier = randomToken(VERIFIER_BYTES))
        val listener = redirects.open(pkce.state)
        try {
            val server = authServer(http, url, challenge)
            val client = register(server, listener.redirectUri)
            prompt.show(authorizationUrl(server, client, listener.redirectUri, pkce, url))
            val query =
                withTimeoutOrNull(LOGIN_TIMEOUT) { listener.query() }
                    ?: throw AuthException("no browser callback within ${LOGIN_TIMEOUT.inWholeSeconds}s")
            val code =
                queryParam(query, "code")
                    ?: throw AuthException("the callback carries no code: ${queryParam(query, "error")}")
            val form =
                listOf(
                    GRANT to "authorization_code",
                    "code" to code,
                    "redirect_uri" to listener.redirectUri,
                    CLIENT to client,
                    "code_verifier" to pkce.verifier,
                    RESOURCE to url,
                )
            store.save(StoredCredentials(client, token(server, form), server.scopes, clock()))
        } finally {
            listener.close()
        }
    }

    /** RFC 7591 registration as a public client; the answer's `client_id`. */
    private suspend fun register(
        server: AuthServer,
        redirectUri: String,
    ): String {
        val endpoint = server.register ?: throw AuthException("the authorization server offers no client registration")
        val body =
            buildJsonObject {
                put("client_name", JsonPrimitive("cox"))
                put("redirect_uris", JsonArray(listOf(JsonPrimitive(redirectUri))))
                put(
                    "grant_types",
                    JsonArray(listOf(JsonPrimitive("authorization_code"), JsonPrimitive("refresh_token"))),
                )
                put("response_types", JsonArray(listOf(JsonPrimitive("code"))))
                put("token_endpoint_auth_method", JsonPrimitive("none"))
            }
        val call =
            HttpCall(
                endpoint,
                ACCEPT_JSON + Header("content-type", "application/json"),
                body.toString(),
                AUTH_TIMEOUT_S,
            )
        return answerOf(fetch(http, call), "client registration").text("client_id")
            ?: throw AuthException("client registration: no client_id")
    }

    /** One token endpoint call; the answer must carry an access token. */
    private suspend fun token(
        server: AuthServer,
        form: List<Pair<String, String>>,
    ): JsonObject {
        val headers = ACCEPT_JSON + Header("content-type", "application/x-www-form-urlencoded")
        val answer = answerOf(fetch(http, HttpCall(server.token, headers, formEncode(form), AUTH_TIMEOUT_S)), "token")
        if (answer.text("access_token") == null) throw AuthException("token: no access_token")
        return answer
    }

    private fun authorizationUrl(
        server: AuthServer,
        client: String,
        redirectUri: String,
        pkce: Pkce,
        resource: String,
    ): String {
        val query =
            listOf(
                "response_type" to "code",
                CLIENT to client,
                "redirect_uri" to redirectUri,
                "code_challenge" to BASE64URL.encode(SHA256().digest(pkce.verifier.encodeToByteArray())),
                "code_challenge_method" to "S256",
                "state" to pkce.state,
                RESOURCE to resource,
            ) +
                server.scopes
                    .takeIf { it.isNotEmpty() }
                    ?.let { listOf("scope" to it.joinToString(" ")) }
                    .orEmpty()
        return server.authorize + (if ('?' in server.authorize) "&" else "?") + formEncode(query)
    }

    private companion object {
        const val GRANT = "grant_type"
        const val CLIENT = "client_id"
        const val RESOURCE = "resource"
        const val STATE_BYTES = 16
        const val VERIFIER_BYTES = 32
        val BASE64URL = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

        fun randomToken(bytes: Int): String = BASE64URL.encode(secureBytes(bytes))

        /** The JSON object of a successful answer; anything else is an [AuthException] naming [step]. */
        fun answerOf(
            got: Fetched,
            step: String,
        ): JsonObject {
            val json =
                try {
                    Json.parseToJsonElement(got.body) as? JsonObject
                } catch (_: SerializationException) {
                    null
                }
            if (!got.ok ||
                json == null
            ) {
                throw AuthException("$step: HTTP ${got.status} ${json?.text("error").orEmpty()}".trim())
            }
            return json
        }
    }
}

/** One login's secrets: the state that ties the redirect to it, and the PKCE verifier only the token call shows. */
private class Pkce(
    val state: String,
    val verifier: String,
)

/** [count] bytes from the platform's secure random source: PKCE verifiers and states must not be guessable. */
internal expect fun secureBytes(count: Int): ByteArray
