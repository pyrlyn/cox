package cox.provider

import cox.protocol.ProviderError
import cox.protocol.ProviderException
import kotlinx.coroutines.flow.Flow

/** One request header. */
public class Header(
    public val name: String,
    public val value: String,
    /** A credential: an engine must keep it out of logs and traces. */
    public val sensitive: Boolean = false,
) {
    override fun toString(): String = "$name: ${if (sensitive) REDACTED else value}"

    private companion object {
        const val REDACTED = "«redacted»"
    }
}

/** One HTTP request a wire makes. */
public class HttpCall(
    public val url: String,
    public val headers: List<Header> = emptyList(),
    /** The JSON body of a POST; `null` makes the call a GET. */
    public val body: String? = null,
    /** The longest silence on the open connection, in seconds. */
    public val timeoutS: Int,
) {
    public val method: String get() = if (body == null) GET else POST

    public companion object {
        public const val GET: String = "GET"
        public const val POST: String = "POST"
    }
}

/** The answer to an [HttpCall], while its connection is open. */
public class HttpReply(
    public val status: Int,
    /** Response headers, names in lower case. */
    public val headers: Map<String, String>,
    /** The body as it arrives. Cold, and collected at most once. */
    public val body: Flow<ByteArray>,
) {
    public val ok: Boolean get() = status in SUCCESS

    private companion object {
        const val FIRST_SUCCESS = 200
        const val LAST_SUCCESS = 299
        val SUCCESS = FIRST_SUCCESS..LAST_SUCCESS
    }
}

/**
 * The network, as far as a wire sees it. The one seam between the wires and an HTTP engine: tests script it, and
 * the engine behind it can change without a wire noticing.
 */
public interface HttpTransport {
    /**
     * Sends [call] and gives the answer to [read] while the connection is open. The connection closes when [read]
     * returns, throws or is cancelled, so cancelling the caller drops the call. A connection that cannot be made
     * or breaks is a [ProviderException] with [ProviderError.Network]; one that goes silent for longer than the
     * call allows is [ProviderError.Timeout].
     */
    public suspend fun <T> exchange(
        call: HttpCall,
        read: suspend (HttpReply) -> T,
    ): T
}

/** The whole body as text. For error bodies and small JSON answers, never for a stream. */
public suspend fun HttpReply.text(): String {
    val chunks = mutableListOf<ByteArray>()
    body.collect { chunks += it }
    val all = ByteArray(chunks.sumOf { it.size })
    var at = 0
    for (chunk in chunks) {
        chunk.copyInto(all, at)
        at += chunk.size
    }
    return all.decodeToString()
}

/** The failure a reply that is not a success stands for. Reads the body. */
public suspend fun HttpReply.failure(): ProviderError {
    val retryAfter = headers[RETRY_AFTER]?.trim()?.toLongOrNull()
    return HttpErrors.map(status, text(), retryAfter)
}

private const val RETRY_AFTER = "retry-after"
