package cox.session

import cox.jsonrpc.ChildPipe
import cox.jsonrpc.Pipe
import cox.jsonrpc.pipedChild
import cox.pluginhost.ExternalAgentException
import process.ProcessException

/**
 * [AgentSpawner] over the kit's process API, through the one piped-child start MCP servers and the provider sidecar
 * use: its own process group, so closing it kills everything the agent started, and exactly the environment given.
 */
public object KitAgentSpawner : AgentSpawner {
    // Enough of a dying CLI's stderr to say why, not a megabyte of its log.
    private const val STDERR_TAIL = 2 * 1024

    override fun spawn(
        argv: List<String>,
        cwd: String,
        env: Map<String, String>,
    ): AgentProcess {
        val child =
            try {
                pipedChild(argv.first(), argv.drop(1), env, cwd)
            } catch (failed: ProcessException) {
                throw ExternalAgentException(failed.detail, failed)
            }
        val pipe = ChildPipe(child, STDERR_TAIL)
        return object : AgentProcess, Pipe by pipe {
            override fun stderrTail(): String = pipe.stderrTail()
        }
    }
}
