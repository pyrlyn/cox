package cox.mcp

import cox.jsonrpc.RpcTransport
import cox.protocol.CHILD_ENV_ALLOWLIST
import cox.protocol.McpServerConfig
import cox.protocol.Tool
import cox.provider.HttpTransport
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock
import kotlin.time.Duration

/** How a surface hands the person the login URL to open. */
public fun interface Prompt {
    public fun show(url: String)
}

/**
 * What a surface brings: where tokens live and, when a person is present, how to reach them. [prompt] hands them a
 * login URL, [ask] puts a server's elicitation questions to them, [opener] opens a URL they agreed to. `null` for
 * [prompt] or [ask] means nobody is there: a 401 is a notice, an elicitation is declined.
 */
public class Auth(
    public val secrets: Secrets = MemorySecrets(),
    public val prompt: Prompt? = null,
    public val ask: Asker? = null,
    public val opener: Opener = Opener { false },
)

/** Starts a stdio server. */
public fun interface Launcher {
    /**
     * Starts [command] with [args] and exactly [env] as its environment, and returns the transport over its stdin and
     * stdout. A program that cannot be started is an [McpException] with [ClientError.Spawn].
     */
    public fun launch(
        command: String,
        args: List<String>,
        env: Map<String, String>,
    ): RpcTransport
}

/** How the client reaches the world: processes, HTTP, the login redirect, the clock. Tests pass fakes for each. */
public class McpPlatform(
    public val launcher: Launcher,
    public val http: HttpTransport,
    public val redirects: Redirects,
    /** cox's own environment; a stdio server inherits only [CHILD_ENV_ALLOWLIST] of it. */
    public val environment: Map<String, String>,
    public val info: Implementation = Implementation.COX,
    /** Seconds since the epoch. */
    public val clock: () -> Long = { Clock.System.now().epochSeconds },
)

/**
 * How [connectAll] connects: [timeout] bounds a handshake and each call, [deferred] keeps the tools out of the first
 * tool list, [trust] is the store and the origin of each server (without it, tool definitions pass through).
 */
public class ConnectOptions(
    public val timeout: Duration,
    public val deferred: Boolean,
    public val trust: TrustContext? = null,
)

/** The servers that connected, their tools with each verdict, and a notice for every server that did not. */
public class Connections(
    public val clients: List<McpClient>,
    public val listed: List<ListedTool>,
    public val notices: List<String>,
) {
    public val tools: List<Tool> get() = listed.map { it.tool }
}

/** Connects every server in name order; one that fails is a notice, not an error. */
public suspend fun connectAll(
    servers: Map<String, McpServerConfig>,
    options: ConnectOptions,
    auth: Auth,
    platform: McpPlatform,
): Connections {
    val timeout = options.timeout
    val clients = mutableListOf<McpClient>()
    val listed = mutableListOf<ListedTool>()
    val notices = mutableListOf<String>()
    // A login waits for a browser, so it gets its own budget on top of the handshake timeout.
    val budget = if (auth.prompt == null) timeout else timeout + LOGIN_TIMEOUT
    for (name in servers.keys.sorted()) {
        val reason =
            try {
                val client =
                    withTimeoutOrNull(budget) { connect(name, servers.getValue(name), timeout, auth, platform) }
                client?.let {
                    listed += listedOrClose(it, options.deferred, options.trust)
                    clients += it
                }
                if (client == null) "no handshake within ${timeout.inWholeSeconds}s" else null
            } catch (e: McpException) {
                e.message.orEmpty()
            }
        reason?.let { notices += skipped(name, it) }
    }
    return Connections(clients, listed, notices)
}

private suspend fun listedOrClose(
    client: McpClient,
    deferred: Boolean,
    trust: TrustContext?,
): List<ListedTool> =
    try {
        client.listed(deferred, trust?.store, userConfigLayer(trust?.sources?.get(client.name)))
    } catch (e: McpException) {
        client.close()
        throw e
    }

/** Spawns a stdio server or opens a Streamable HTTP one, and handshakes. */
public suspend fun connect(
    name: String,
    cfg: McpServerConfig,
    timeout: Duration,
    auth: Auth,
    platform: McpPlatform,
): McpClient {
    val command = cfg.command
    val url = cfg.url
    return when {
        command != null -> {
            val transport = platform.launcher.launch(command, cfg.args, childEnv(platform.environment, cfg.env))
            McpClient.fromTransport(name, transport, timeout, auth, platform.info)
        }

        url != null -> {
            HttpConnect(name, url, timeout, auth, platform).connect()
        }

        else -> {
            throw McpException(ClientError.NoTransport(name))
        }
    }
}

/** What a stdio server inherits: the allowlist of cox's own environment, then its own `env`. */
public fun childEnv(
    parent: Map<String, String>,
    extra: Map<String, String>,
): Map<String, String> = parent.filterKeys { it in CHILD_ENV_ALLOWLIST } + extra

/** The notice [connectAll] leaves for a server it could not start; [skippedServer] reads it back. */
public fun skipped(
    name: String,
    reason: String,
): String = "$SKIPPED_START$name$SKIPPED_MIDDLE$reason"

/**
 * The server and the reason in a [skipped] notice, so a surface can say which server a session could not start
 * without a second channel beside the session's warnings. `null` for any other notice.
 */
public fun skippedServer(notice: String): Pair<String, String>? {
    if (!notice.startsWith(SKIPPED_START) || SKIPPED_MIDDLE !in notice) return null
    val rest = notice.removePrefix(SKIPPED_START)
    return rest.substringBefore(SKIPPED_MIDDLE) to rest.substringAfter(SKIPPED_MIDDLE)
}

private const val SKIPPED_START = "mcp server `"
private const val SKIPPED_MIDDLE = "` skipped: "
