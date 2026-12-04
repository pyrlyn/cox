package cox.provider.sidecar

import cox.jsonrpc.ChildPipe
import cox.jsonrpc.LineTransport
import cox.jsonrpc.RpcTransport
import cox.jsonrpc.pipedChild
import cox.protocol.ProviderError
import cox.protocol.ProviderException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import process.ProcessException

/** Starts the sidecar as a child of this process, spoken to over its stdin and stdout. */
public class ProcessLauncher(
    private val command: SidecarCommand,
) : SidecarLauncher {
    // A sidecar that cannot start fails the call as an unreachable vendor would: the retry loop tries once more.
    override suspend fun launch(): RpcTransport =
        withContext(Dispatchers.IO) {
            val child =
                try {
                    pipedChild(command.java, command.args, command.env)
                } catch (e: ProcessException) {
                    throw ProviderException(ProviderError.Network, e)
                }
            LineTransport(ChildPipe(child))
        }
}
