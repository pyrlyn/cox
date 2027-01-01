package cox.session

import cox.mcp.Asker
import cox.mcp.Auth
import cox.mcp.ConnectOptions
import cox.mcp.Connections
import cox.mcp.Discovered
import cox.mcp.McpPlatform
import cox.mcp.Opener
import cox.mcp.Prompt
import cox.mcp.Secrets
import cox.mcp.TrustContext
import cox.mcp.TrustStore
import cox.mcp.connectAll
import cox.mcp.discover
import cox.protocol.Config
import cox.protocol.SandboxMode
import cox.sandbox.Backend
import cox.sandbox.Sandbox
import cox.sandbox.SandboxScope
import cox.store.SqliteStore
import cox.store.mcpTrustApprove
import cox.store.mcpTrustGet
import kotlinx.io.files.Path
import kotlin.time.Duration.Companion.seconds

// MCP for a session: which servers are in effect for a directory, every stdio server under the sandbox wrap, and
// connecting them. Separate from `openSession` because `cox mcp` lists and logs in to the same servers without one.

/**
 * What MCP takes from the machine and the surface: processes and HTTP, where tokens live, how a URL is opened, and
 * [login], how a 401 reaches a person (`null` where nobody is there, and a 401 is a notice).
 */
public class McpHost(
    public val platform: McpPlatform,
    /** The keyring the binary wires; a test passes `MemorySecrets`. */
    public val secrets: Secrets,
    /** Opens a URL a person agreed to; the default opens nothing. */
    public val opener: Opener = Opener { false },
    public val login: Prompt? = null,
)

/** The MCP servers in effect for one directory, and connecting them, each stdio one under the sandbox wrap first. */
public class McpServers(
    private val config: Config,
    private val places: Places,
    private val machine: Machine,
    private val host: McpHost,
) {
    /** The servers in effect: config, the project's `.mcp.json`, then `~/.claude.json`. */
    public fun discovered(): Discovered =
        discover(
            config.mcp.servers,
            Path(places.projectRoot ?: places.cwd),
            places.userHome?.let(::Path),
            host.platform.environment::get,
        )

    /**
     * Connects them; [only] keeps one server, what `cox mcp trust <server>` connects. [ask] puts a server's
     * elicitations to a person; without it no server sees that it could ask, and each one is declined.
     */
    public suspend fun connect(
        store: SqliteStore,
        only: String? = null,
        ask: Asker? = null,
    ): Connections {
        val all = discovered()
        val found =
            wrapOrDropStdioServers(if (only == null) all else all.only(only), config.sandbox.mode, ::wrapped)
        val mcp = config.mcp
        val options = ConnectOptions(mcp.timeoutS.seconds, mcp.deferred, TrustContext(found.sources, StoreTrust(store)))
        val auth = Auth(host.secrets, prompt = host.login, ask = ask, opener = host.opener)
        val connected = connectAll(found.servers, options, auth, host.platform)
        return Connections(connected.clients, connected.listed, found.notices + connected.notices)
    }

    /**
     * [command] with [args] under the session's sandbox, or `null` where it cannot be wrapped: a host with no
     * backend, and Landlock, which confines in a hook an argv cannot carry. Running such a server bare would hand a
     * project's `.mcp.json` command the host privileges the sandbox policy promised to withhold.
     */
    private fun wrapped(
        command: String,
        args: List<String>,
    ): List<String>? {
        val sandbox = machine.shell?.let { Sandbox(machine.host, it.paths) }
        val policy = config.sandbox.policy()
        val backend = sandbox?.active(policy)
        val roots = config.core.workspaceRoots
        return if (sandbox == null || backend == null || backend == Backend.LANDLOCK) {
            null
        } else {
            sandbox.programArgv(SandboxScope(policy, roots, roots), command, args)
        }
    }
}

private fun Discovered.only(name: String): Discovered =
    Discovered(servers.filterKeys { it == name }, sources.filterKeys { it == name }, notices)

/**
 * Every stdio server, from config, `.mcp.json` or `~/.claude.json`, runs under [wrap] unless its config sets
 * `sandbox = false` or the session is danger-full-access. One [wrap] cannot wrap is dropped with one notice, never
 * started bare; the session still opens and the other servers load. A plugin's own servers come already wrapped.
 */
internal fun wrapOrDropStdioServers(
    found: Discovered,
    mode: SandboxMode,
    wrap: (String, List<String>) -> List<String>?,
): Discovered {
    if (mode == SandboxMode.DANGER_FULL_ACCESS) return found
    val servers = LinkedHashMap(found.servers)
    val sources = LinkedHashMap(found.sources)
    val skipped = mutableListOf<String>()
    for (name in found.servers.keys.sorted()) {
        val cfg = found.servers.getValue(name)
        val command = cfg.command
        val plugin = found.sources[name]?.startsWith(PLUGIN_SOURCE) == true
        if (plugin || !cfg.sandbox || command == null) continue
        val argv = wrap(command, cfg.args)
        if (argv == null) {
            servers.remove(name)
            sources.remove(name)
            skipped += name
        } else {
            servers[name] = cfg.copy(command = argv.first(), args = argv.drop(1))
        }
    }
    val notices = if (skipped.isEmpty()) found.notices else found.notices + unwrappable(skipped)
    return Discovered(servers, sources, notices)
}

private const val PLUGIN_SOURCE = "plugin:"

private fun unwrappable(names: List<String>): String =
    "mcp: this host's sandbox cannot wrap a stdio server's argv; skipped (set `sandbox = false` on a server you " +
        "trust to run it bare): ${names.joinToString(", ")}"

/** The store's `mcp_tool_trust` rows as `:mcp`'s trust store: `:store` and `:mcp` do not know each other. */
public class StoreTrust(
    private val store: SqliteStore,
) : TrustStore {
    override suspend fun mcpTrustGet(
        server: String,
        tool: String,
    ): String? = store.mcpTrustGet(server, tool)

    override suspend fun mcpTrustApprove(
        server: String,
        tool: String,
        hash: String,
    ): Unit = store.mcpTrustApprove(server, tool, hash)
}
