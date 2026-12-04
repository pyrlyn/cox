package cox.mcp

import cox.jsonrpc.text
import cox.protocol.ProviderException
import cox.provider.Header
import cox.provider.HttpCall
import cox.provider.HttpTransport
import cox.provider.text
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** An OAuth step that failed; the message says which and why. */
public class AuthException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** Where an MCP server's authorization server takes a login, a token and a registration. */
internal class AuthServer(
    val authorize: String,
    val token: String,
    val register: String?,
    val scopes: List<String>,
)

/**
 * Finds the authorization server of the MCP server at [url]: the protected-resource metadata (RFC 9728) the 401
 * challenge points to, or its well-known path; then that server's metadata (RFC 8414, or OpenID's). A server that
 * publishes none gets the default endpoints under its origin, as the MCP spec's fallback says.
 */
internal suspend fun authServer(
    http: HttpTransport,
    url: String,
    challenge: String?,
): AuthServer {
    val pointer = challenge?.let { challengeParam(it, "resource_metadata") }
    val resource = pointer?.let { getJson(http, it) } ?: wellKnown(http, url, PROTECTED_RESOURCE)
    val issuer =
        ((resource?.get("authorization_servers") as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.content
            ?: origin(url)
    val meta = wellKnown(http, issuer, AUTHORIZATION_SERVER) ?: wellKnown(http, issuer, OPENID)
    val scopes =
        challenge?.let { challengeParam(it, "scope") }?.split(' ')?.filter { it.isNotEmpty() }
            ?: (
                resource?.get(
                    "scopes_supported",
                ) as? JsonArray
            ).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
    val base = issuer.trimEnd('/')
    return AuthServer(
        authorize = meta?.text("authorization_endpoint") ?: "$base/authorize",
        token = meta?.text("token_endpoint") ?: "$base/token",
        register = meta?.text("registration_endpoint") ?: "$base/register",
        scopes = scopes,
    )
}

/** The well-known document [name] for [url]: under the URL's path first, then at the origin. */
private suspend fun wellKnown(
    http: HttpTransport,
    url: String,
    name: String,
): JsonObject? {
    val origin = origin(url)
    val path = url.removePrefix(origin).substringBefore('?').trimEnd('/')
    val scoped = if (path.isEmpty()) null else getJson(http, "$origin/.well-known/$name$path")
    return scoped ?: getJson(http, "$origin/.well-known/$name")
}

/** `scheme://host[:port]` of [url]. */
internal fun origin(url: String): String {
    val start = url.indexOf("://").let { if (it < 0) 0 else it + SCHEME_SEPARATOR }
    val end = url.indexOfAny(charArrayOf('/', '?', '#'), start).let { if (it < 0) url.length else it }
    return url.take(end)
}

/** One `key="value"` (or bare `key=value`) parameter of a `WWW-Authenticate` challenge. */
internal fun challengeParam(
    challenge: String,
    key: String,
): String? {
    val match = Regex("(?:^|[\\s,])${Regex.escape(key)}=(?:\"([^\"]*)\"|([^\\s,]*))").find(challenge) ?: return null
    val (quoted, bare) = match.destructured
    return quoted.ifEmpty { bare }.ifEmpty { null }
}

/** A JSON object fetched with GET, or `null` for any failure: a probe that finds nothing is not an error. */
private suspend fun getJson(
    http: HttpTransport,
    url: String,
): JsonObject? =
    try {
        val got = fetch(http, HttpCall(url, ACCEPT_JSON, body = null, timeoutS = AUTH_TIMEOUT_S))
        if (got.ok) Json.parseToJsonElement(got.body) as? JsonObject else null
    } catch (_: AuthException) {
        null
    } catch (_: SerializationException) {
        null
    }

/** One finished HTTP answer. */
internal class Fetched(
    val ok: Boolean,
    val status: Int,
    val body: String,
)

/** The answer to [call]; a connection that fails is an [AuthException]. */
internal suspend fun fetch(
    http: HttpTransport,
    call: HttpCall,
): Fetched =
    try {
        http.exchange(call) { reply -> Fetched(reply.ok, reply.status, reply.text()) }
    } catch (e: ProviderException) {
        throw AuthException("${call.url}: ${e.message}", e)
    }

internal val ACCEPT_JSON = listOf(Header("accept", "application/json"))
internal const val AUTH_TIMEOUT_S = 30
private const val SCHEME_SEPARATOR = 3
private const val PROTECTED_RESOURCE = "oauth-protected-resource"
private const val AUTHORIZATION_SERVER = "oauth-authorization-server"
private const val OPENID = "openid-configuration"
