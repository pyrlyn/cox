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
import cox.provider.KitTransport

/**
 * What the command line reaches beyond its streams. Every default is what a test may touch: the keyring is off and
 * no browser opens; the binary's `main` wires the real ones.
 */
internal class Devices(
    /** Where MCP tokens live. */
    val keyring: Keyring = DisabledKeyring("the keyring is off in this process"),
    /** How MCP servers are started and reached, given the environment of the line. */
    val mcp: (Map<String, String>) -> McpPlatform = ::childPlatform,
    /** Opens a login URL a person asked for. */
    val opener: Opener = Opener { false },
    /** Serves `cox mcp` until the client hangs up; the binary serves on its own stdin and stdout. */
    val serve: suspend (ToolServer) -> Unit = { it.serveStdio() },
    /** Starts `--on`'s launcher; the binary's starts the real ssh, docker, limactl or colima. */
    val targets: TargetRunner = NO_TARGETS,
    /** The terminal the plain surface reads; a test's is a pipe unless it scripts one. */
    val keyboard: Keyboard = Keyboard.PIPE,
)

/** cox as an MCP client and server names itself with the build's version. */
internal val IMPLEMENTATION = Implementation(BIN, COX_VERSION)

private fun childPlatform(environment: Map<String, String>): McpPlatform =
    McpPlatform(ChildLauncher(), KitTransport.platform(), LoopbackRedirects(), environment, IMPLEMENTATION)
