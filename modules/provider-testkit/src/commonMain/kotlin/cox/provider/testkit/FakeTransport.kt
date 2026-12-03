package cox.provider.testkit

import cox.protocol.ProviderError
import cox.protocol.ProviderException
import cox.provider.HttpCall
import cox.provider.HttpReply
import cox.provider.HttpTransport
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow

/** One scripted HTTP answer. */
public class FakeReply(
    public val status: Int = OK,
    /** Response headers, names in lower case. */
    public val headers: Map<String, String> = emptyMap(),
    /** The body, in the pieces it arrives in. */
    public val chunks: List<ByteArray> = emptyList(),
    /** The connection fails with this instead of answering. */
    public val failure: ProviderError? = null,
    /** After the last chunk the connection stays open and silent until the call is cancelled. */
    public val hangs: Boolean = false,
) {
    public companion object {
        public const val OK: Int = 200

        /** A successful answer whose body is [body], in pieces of [chunkBytes] bytes; one piece when 0. */
        public fun body(
            body: String,
            chunkBytes: Int = 0,
        ): FakeReply {
            val bytes = body.encodeToByteArray()
            val chunks =
                if (chunkBytes <= 0) {
                    listOf(bytes)
                } else {
                    bytes.indices.step(chunkBytes).map { bytes.copyOfRange(it, minOf(it + chunkBytes, bytes.size)) }
                }
            return FakeReply(chunks = chunks)
        }

        /** A failed answer with [body] as its text. */
        public fun error(
            status: Int,
            body: String = "{}",
            headers: Map<String, String> = emptyMap(),
        ): FakeReply = FakeReply(status, headers, listOf(body.encodeToByteArray()))

        /** A connection that never answers. */
        public fun broken(failure: ProviderError = ProviderError.Network): FakeReply = FakeReply(failure = failure)
    }
}

/**
 * An [HttpTransport] that answers from a script, one [FakeReply] per call, and keeps every call it was given, so
 * a wire's HTTP behaviour (headers, body, retries, cancellation) is tested with no socket.
 */
public class FakeTransport(
    vararg replies: FakeReply,
) : HttpTransport {
    private val script = replies.toMutableList()
    private val seen = mutableListOf<HttpCall>()

    /** Every call so far, in order. */
    public val calls: List<HttpCall> get() = seen.toList()

    /** How many answers stayed open until their call was cancelled or done. */
    public var closed: Int = 0
        private set

    override suspend fun <T> exchange(
        call: HttpCall,
        read: suspend (HttpReply) -> T,
    ): T {
        seen += call
        val reply = script.removeFirstOrNull() ?: throw ProviderException(RAN_OUT)
        reply.failure?.let { throw ProviderException(it) }
        val body =
            flow {
                reply.chunks.forEach { emit(it) }
                if (reply.hangs) awaitCancellation()
            }
        try {
            return read(HttpReply(reply.status, reply.headers, body))
        } finally {
            closed += 1
        }
    }

    private companion object {
        val RAN_OUT = ProviderError.Unsupported("the scripted transport ran out of answers")
    }
}
