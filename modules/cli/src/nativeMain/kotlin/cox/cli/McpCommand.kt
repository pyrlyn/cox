package cox.cli

import cli.CommandBuilder
import cli.Matches
import cox.config.LoadedConfig
import cox.core.PermissionConfigException
import cox.mcp.AuthException
import cox.mcp.CredentialException
import cox.mcp.ToolServer
import cox.protocol.Config
import cox.protocol.StoreException
import cox.session.READ_ONLY_SERVED
import cox.session.WRITE_SERVED
import cox.session.hostMachine
import cox.session.neverGate
import cox.session.servedCx
import cox.session.servedTools
import cox.store.SqliteStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext

internal const val MCP = "mcp"
private const val SERVER = "server"
private const val SERVER_DOC = "Server name from config, `.mcp.json` or `~/.claude.json`."

/**
 * `cox mcp`: the archive's `McpArgs`. A bare `cox mcp` serves, as the archive's did; `serve` names that, and `list`
 * shows the servers in effect, which the archive printed under `cox ext`.
 */
internal fun CommandBuilder.mcpCommand() {
    subcommand(MCP) {
        doc("Serve built-in tools over MCP stdio.")
        serveFlags()
        subcommand("serve") {
            doc("Serve built-in tools over MCP stdio (what a bare `cox mcp` does).")
            serveFlags()
        }
        subcommand("login") {
            doc("Log in to an HTTP MCP server (OAuth in the browser); the token goes to the keyring.")
            positional(SERVER) {
                required = true
                doc(SERVER_DOC)
            }
        }
        subcommand("logout") {
            doc("Forget an HTTP MCP server's token.")
            positional(SERVER) {
                required = true
                doc(SERVER_DOC)
            }
        }
        subcommand("trust") {
            doc(
                "Approve one server's current tool definitions, or list tools that\n" +
                    "are pending or whose definition changed.",
            )
            positional(SERVER) { doc("Server to approve. Omit to list pending and changed tools.") }
        }
        subcommand("list") { doc("The MCP servers in effect here: name, transport and where each is configured.") }
    }
}

private fun CommandBuilder.serveFlags() {
    flag("allow_write") { doc("Also serve `edit`, `write` and `apply_patch`.") }
    option("tools") {
        valueName = "A,B"
        doc("Serve exactly these tools (comma-separated); the only way to get `bash`.")
    }
}

/** Runs one `cox mcp` line; a refusal, a failed login, a bad rule and an unreadable store print `Error:`, exit 1. */
internal suspend fun mcpAction(
    matches: Matches,
    loaded: LoadedConfig,
    place: RunPlace,
): Int {
    val action = matches.subcommand
    val config = loaded.config
    return try {
        when (action?.name) {
            null, "serve" -> serve(action?.matches ?: matches, config, place)
            "login" -> McpAuth(config, place).login(action.matches.server())
            "logout" -> McpAuth(config, place).logout(action.matches.server())
            "trust" -> McpAuth(config, place).trust(action.matches.value(SERVER))
            else -> McpAuth(config, place).list()
        }
    } catch (e: Refused) {
        fail(e.message.orEmpty(), place.host.console)
    } catch (e: StoreException) {
        fail(e.message.orEmpty(), place.host.console)
    } catch (e: AuthException) {
        fail(e.message.orEmpty(), place.host.console)
    } catch (e: CredentialException) {
        fail(e.message.orEmpty(), place.host.console)
    } catch (e: PermissionConfigException) {
        fail(e.message.orEmpty(), place.host.console)
    }
}

private fun Matches.server(): String = checkNotNull(value(SERVER)) { "the parser requires a server" }

/**
 * The tool names the flags select: [tools] exactly when given (empty items dropped), else the read-only set, with
 * the write set after it when [allowWrite].
 */
internal fun selected(
    tools: String?,
    allowWrite: Boolean,
): List<String> =
    tools?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
        ?: (READ_ONLY_SERVED + if (allowWrite) WRITE_SERVED else emptyList())

private suspend fun serve(
    matches: Matches,
    config: Config,
    place: RunPlace,
): Int {
    val places = place.places()
    val store = SqliteStore.open(place.home)
    // Where a served `bash` keeps a detached command; serving ends it.
    val context = currentCoroutineContext()
    val detached = CoroutineScope(context + SupervisorJob(context[Job]))
    try {
        val names = selected(matches.value("tools"), matches.flag("allow_write"))
        val tools = servedTools(hostMachine(), store, places, detached, names)
        val server = ToolServer(tools, neverGate(config, places), servedCx(config, places, store), IMPLEMENTATION)
        place.host.devices.mcp
            .serve(server)
    } finally {
        detached.cancel()
        store.close()
    }
    return EXIT_OK
}
