package cox.jsonrpc

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.serialization.json.JsonObject

/**
 * One end of an in-process connection: what one end sends, the other receives. Two peers in the same process (a
 * test's client and server) talk through a [pair] with no bytes and no framing in between.
 */
public class ChannelTransport private constructor(
    private val inbox: Channel<JsonObject>,
    private val outbox: Channel<JsonObject>,
) : RpcTransport {
    override suspend fun send(message: JsonObject) {
        try {
            outbox.send(message)
        } catch (e: ClosedSendChannelException) {
            throw ClosedException(cause = e)
        }
    }

    override suspend fun receive(): JsonObject? = inbox.receiveCatching().getOrNull()

    // Closing either end ends both directions, as a hung-up pipe does.
    override suspend fun close() {
        inbox.close()
        outbox.close()
    }

    public companion object {
        /** Two ends joined back to back. */
        public fun pair(): Pair<ChannelTransport, ChannelTransport> {
            val one = Channel<JsonObject>(Channel.UNLIMITED)
            val two = Channel<JsonObject>(Channel.UNLIMITED)
            return ChannelTransport(one, two) to ChannelTransport(two, one)
        }
    }
}
