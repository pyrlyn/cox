package cox.tools.web

import cox.protocol.denied
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

internal const val PUBLIC = "93.184.215.14"

internal fun address(text: String): IpAddress = checkNotNull(IpAddress.parse(text)) { text }

/** A web made of a few scripted pages. It records what it was asked, and answers nothing it was not told about. */
internal class FakeWeb(
    private val names: Map<String, List<String>> = emptyMap(),
    private val pages: Map<String, WebReply> = emptyMap(),
) : WebClient {
    val resolved = ArrayList<String>()
    val requests = ArrayList<WebRequest>()

    override suspend fun resolve(host: String): List<IpAddress> {
        resolved += host
        return (names[host] ?: throw denied("no such host $host")).map(::address)
    }

    override suspend fun <T> get(
        request: WebRequest,
        read: suspend (WebReply) -> T,
    ): T {
        requests += request
        return read(pages[request.url] ?: throw denied("nothing at ${request.url}"))
    }
}

internal fun page(
    body: String,
    type: String = "text/html; charset=utf-8",
): WebReply = reply(flowOf(body.encodeToByteArray()), type)

internal fun reply(
    body: Flow<ByteArray>,
    type: String = "text/plain",
): WebReply = WebReply(200, mapOf("content-type" to type), body)

internal fun redirect(
    location: String?,
    status: Int = 302,
): WebReply = WebReply(status, location?.let { mapOf("location" to it) }.orEmpty(), flowOf())
