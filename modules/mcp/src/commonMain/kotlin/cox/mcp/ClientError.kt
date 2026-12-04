package cox.mcp

/** Why a server could not be connected or listed. Each reads as the notice a session shows. */
public sealed interface ClientError {
    public fun describe(): String

    public data class NoTransport(
        public val name: String,
    ) : ClientError {
        override fun describe(): String = "server `$name` has neither `command` nor `url`"
    }

    public data class Spawn(
        public val command: String,
        public val why: String,
    ) : ClientError {
        override fun describe(): String = "spawn $command: $why"
    }

    public data class Handshake(
        public val why: String,
    ) : ClientError {
        override fun describe(): String = "handshake: $why"
    }

    public data class Listing(
        public val why: String,
    ) : ClientError {
        override fun describe(): String = "tools/list: $why"
    }

    /** The server wants a token this surface cannot obtain right now. */
    public data class LoginRequired(
        public val name: String,
        public val expired: Boolean,
    ) : ClientError {
        override fun describe(): String =
            "${if (expired) "token expired," else "login required,"} run `cox mcp login $name`"
    }

    public data class Auth(
        public val why: String,
    ) : ClientError {
        override fun describe(): String = "login: $why"
    }
}

/** A [ClientError] in flight. */
public class McpException(
    public val error: ClientError,
    cause: Throwable? = null,
) : Exception(error.describe(), cause)

/** An HTTP server answered 401 or 403; [challenge] is its `WWW-Authenticate` value, which seeds a login. */
public class UnauthorizedException(
    public val challenge: String?,
) : Exception("unauthorized")
