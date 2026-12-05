package cox.cli

import cox.mcp.ChildLauncher
import cox.mcp.DisabledKeyring
import cox.mcp.Implementation
import cox.mcp.Keyring
import cox.mcp.LoopbackRedirects
import cox.mcp.McpPlatform
import cox.mcp.Opener
import cox.mcp.ToolServer
import cox.mcp.serveStdio
import cox.pluginhost.PluginLoader
import cox.provider.KitTransport

/**
 * What the command line reaches beyond its streams. Every default is what a test may touch: the keyring is off and
 * no browser opens; the binary's `main` wires the real ones.
 */
internal class Devices(
    /** What `cox mcp` and the MCP client reach. */
    val mcp: McpDevices = McpDevices(),
    /** Starts `--on`'s launcher; the binary's starts the real ssh, docker, limactl or colima. */
    val targets: TargetRunner = NO_TARGETS,
    /** The terminal `doctor` asks and the plain surface reads. */
    val terminal: TerminalDevices = TerminalDevices(),
    /** Whether plugins run here; a test says no to see what Windows prints until kwa builds there. */
    val plugins: Boolean = PluginLoader().available,
    /** What installing a plugin from git or a URL fetches with; a test supplies fakes, so nothing reaches the net. */
    val fetch: PluginFetchers = PluginFetchers(),
)

/** The MCP side of [Devices]: the client's tokens, servers and login browser, and the server's streams. */
internal class McpDevices(
    /** Where MCP tokens live. */
    val keyring: Keyring = DisabledKeyring("the keyring is off in this process"),
    /** How MCP servers are started and reached, given the environment of the line. */
    val platform: (Map<String, String>) -> McpPlatform = ::childPlatform,
    /** Opens a login URL a person asked for. */
    val opener: Opener = Opener { false },
    /** Serves `cox mcp` until the client hangs up; the binary serves on its own stdin and stdout. */
    val serve: suspend (ToolServer) -> Unit = { it.serveStdio() },
)

/** cox as an MCP client and server names itself with the build's version. */
internal val IMPLEMENTATION = Implementation(BIN, COX_VERSION)

private fun childPlatform(environment: Map<String, String>): McpPlatform =
    McpPlatform(ChildLauncher(), KitTransport.platform(), LoopbackRedirects(), environment, IMPLEMENTATION)
