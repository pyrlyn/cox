package cox.mcp

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.serialization.json.JsonObject

/**
 * Two transports joined back to back, the client's end first: a server and a client in one process, with no bytes
 * and no framing in between. What the tests of every module that speaks MCP run their peers over.
 */
public fun memoryPair(): Pair<McpTransport, McpTransport> {
    val toServer = Channel<JsonObject>(Channel.UNLIMITED)
    val toClient = Channel<JsonObject>(Channel.UNLIMITED)
    return ChannelTransport(toClient, toServer) to ChannelTransport(toServer, toClient)
}

private class ChannelTransport(
    private val inbox: Channel<JsonObject>,
    private val outbox: Channel<JsonObject>,
) : McpTransport {
    override suspend fun send(message: JsonObject) {
        try {
            outbox.send(message)
        } catch (e: ClosedSendChannelException) {
            throw ClosedException(e.message.orEmpty(), e)
        }
    }

    override suspend fun receive(): JsonObject? = inbox.receiveCatching().getOrNull()

    override suspend fun close() {
        inbox.close()
        outbox.close()
    }
}
