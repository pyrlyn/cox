package cox.mcp

import cox.jsonrpc.LineTransport
import cox.jsonrpc.ProcessStdio
import cox.provider.KitTransport
import process.envVars

/** The platform a binary connects through: child processes, the platform HTTP engine, the loopback redirect. */
public fun nativePlatform(info: Implementation): McpPlatform =
    McpPlatform(ChildLauncher(), KitTransport.platform(), LoopbackRedirects(), envVars().toMap(), info)

/** Serves on this process's own stdin and stdout until the client hangs up: what `cox mcp serve` runs. */
public suspend fun ToolServer.serveStdio(): Unit = serve(LineTransport(ProcessStdio()))
