package cox.tools.web

import kotlinx.coroutines.flow.Flow

/** One GET, with everything that goes out named here. */
public class WebRequest(
    /** The URL, without user info and without a fragment. */
    public val url: String,
    /** The host of [url], for the TLS name and the `Host` header. */
    public val host: String,
    /** The checked addresses of [host]: the connection goes to one of these and to no other. */
    public val addresses: List<IpAddress>,
    /** Every header the tool sets; the client adds only what HTTP itself needs. */
    public val headers: Map<String, String>,
)

/** The answer to a [WebRequest], while its connection is open. */
public class WebReply(
    public val status: Int,
    /** Response headers, names in lower case. */
    public val headers: Map<String, String>,
    /** The body as it arrives, after any content encoding is undone. Cold, and collected at most once. */
    public val body: Flow<ByteArray>,
)

/**
 * The web as `web_fetch` reaches it. The tool decides where a request may go; a client only carries it out, and so it
 * must keep to this:
 *
 * - it connects to one of [WebRequest.addresses] and never looks the host up again, since a second lookup may answer
 *   with an address nobody checked;
 * - it hands a redirect back as the reply and does not follow it;
 * - it sends no cookies, no credentials and no header of its own beyond what HTTP needs, and keeps none for later.
 *
 * A machine whose client cannot do that has no [WebClient], and is not offered the tool.
 */
public interface WebClient {
    /** Every address of [host]. A host that has none is a [cox.protocol.ToolException]. */
    public suspend fun resolve(host: String): List<IpAddress>

    /**
     * Sends [request] and gives the answer to [read] while the connection is open. The connection closes when [read]
     * returns, throws or is cancelled. A connection that cannot be made or breaks is a [cox.protocol.ToolException].
     */
    public suspend fun <T> get(
        request: WebRequest,
        read: suspend (WebReply) -> T,
    ): T
}
