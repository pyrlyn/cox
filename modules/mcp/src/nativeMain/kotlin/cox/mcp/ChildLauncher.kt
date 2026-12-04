package cox.mcp

import cox.jsonrpc.ChildPipe
import cox.jsonrpc.LineTransport
import cox.jsonrpc.RpcTransport
import cox.jsonrpc.pipedChild
import process.ProcessException

/**
 * Starts stdio servers as children with piped stdin, stdout and stderr, each in a process group of its own so that
 * closing the transport stops the server and everything it started.
 */
public class ChildLauncher : Launcher {
    override fun launch(
        command: String,
        args: List<String>,
        env: Map<String, String>,
    ): RpcTransport {
        val child =
            try {
                pipedChild(command, args, env)
            } catch (e: ProcessException) {
                throw McpException(ClientError.Spawn(command, e.detail), e)
            }
        return LineTransport(ChildPipe(child))
    }
}
