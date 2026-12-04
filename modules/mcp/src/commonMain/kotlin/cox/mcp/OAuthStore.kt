package cox.mcp

import cox.jsonrpc.text
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** How long a login waits for the browser to come back. */
public val LOGIN_TIMEOUT: Duration = LOGIN_TIMEOUT_S.seconds

private const val LOGIN_TIMEOUT_S = 120

/**
 * One server's OAuth state: the registered client, the token endpoint's last answer and when it came, under the
 * field names the archive's keyring entries used.
 */
@Serializable
public data class StoredCredentials(
    @SerialName("client_id") public val clientId: String,
    @SerialName("token_response") public val tokenResponse: JsonObject? = null,
    @SerialName("granted_scopes") public val grantedScopes: List<String> = emptyList(),
    /** Seconds since the epoch. */
    @SerialName("token_received_at") public val tokenReceivedAt: Long? = null,
) {
    internal val accessToken: String? get() = tokenResponse?.text("access_token")
    internal val refreshToken: String? get() = tokenResponse?.text("refresh_token")
    internal val expiresIn: Long? get() = (tokenResponse?.get("expires_in") as? JsonPrimitive)?.longOrNull
}

/** A credential store that cannot be read or written; the message says why. */
public class CredentialException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** Where one server's credentials live. Every failure is a [CredentialException]. */
public interface CredentialStore {
    public suspend fun load(): StoredCredentials?

    public suspend fun save(credentials: StoredCredentials)

    public suspend fun clear()
}

/** Where every server's credentials live: the keyring for the binary, memory for tests. */
public fun interface Secrets {
    public fun store(server: String): CredentialStore
}

/** In-memory stores, one per server. */
public class MemorySecrets : Secrets {
    private val stores = HashMap<String, MemoryCredentialStore>()

    override fun store(server: String): CredentialStore = stores.getOrPut(server) { MemoryCredentialStore() }
}

/** One store in memory; also what a session falls back to when the keyring cannot be read. */
public class MemoryCredentialStore : CredentialStore {
    private val lock = Mutex()
    private var stored: StoredCredentials? = null

    override suspend fun load(): StoredCredentials? = lock.withLock { stored }

    override suspend fun save(credentials: StoredCredentials): Unit = lock.withLock { stored = credentials }

    override suspend fun clear(): Unit = lock.withLock { stored = null }
}

/** What `doctor` prints for a server's credentials. */
public sealed interface Status {
    /** No entry: the server may simply not need a login. */
    public data object None : Status {
        override fun toString(): String = "none"
    }

    /** A token that will still be accepted, and for how long when known. */
    public data class Ok(
        public val expiresIn: Duration?,
    ) : Status {
        override fun toString(): String =
            if (expiresIn ==
                null
            ) {
                "ok (no expiry)"
            } else {
                "ok (expires in ${human(expiresIn)})"
            }
    }

    /** Expired and no refresh token to renew it: the next start warns. */
    public data object Expired : Status {
        override fun toString(): String = "expired"
    }
}

/** `3h`, `12m`, `40s`: how long a token has left, for `doctor` and the desktop settings. */
public fun human(duration: Duration): String {
    val seconds = duration.inWholeSeconds
    return when {
        seconds >= SECONDS_PER_HOUR -> "${seconds / SECONDS_PER_HOUR}h"
        seconds >= SECONDS_PER_MINUTE -> "${seconds / SECONDS_PER_MINUTE}m"
        else -> "${seconds}s"
    }
}

/** Classifies stored credentials at [now], seconds since the epoch. Expired but refreshable is still fine. */
public fun status(
    credentials: StoredCredentials?,
    now: Long,
): Status {
    val expiresIn = credentials?.expiresIn
    val received = credentials?.tokenReceivedAt
    return when {
        credentials?.tokenResponse == null -> {
            Status.None
        }

        expiresIn == null || received == null -> {
            Status.Ok(null)
        }

        else -> {
            val remaining = (received + expiresIn - now).coerceAtLeast(0)
            if (remaining > 0 || credentials.refreshToken != null) Status.Ok(remaining.seconds) else Status.Expired
        }
    }
}

private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3_600L
