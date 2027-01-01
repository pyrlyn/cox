package cox.tools.web

import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.denied
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val FIRST_SUCCESS = 200
private const val LAST_SUCCESS = 299
private const val MOVED_PERMANENTLY = 301
private const val FOUND = 302
private const val SEE_OTHER = 303
private const val TEMPORARY_REDIRECT = 307
private const val PERMANENT_REDIRECT = 308
private const val TIMEOUT_S = 10
private val SUCCESS = FIRST_SUCCESS..LAST_SUCCESS
private val REDIRECTS = setOf(MOVED_PERMANENTLY, FOUND, SEE_OTHER, TEMPORARY_REDIRECT, PERMANENT_REDIRECT)

/** What a fetch came to. */
internal sealed interface Fetched {
    /** The page at [url], whose body is [bytes]; [cut] when there was more of it than asked for. */
    class Page(
        val url: WebUrl,
        val bytes: ByteArray,
        val html: Boolean,
        val cut: Boolean,
    ) : Fetched

    /** The site sends the caller on to [url], which the approval of this call does not cover. */
    class Elsewhere(
        val url: WebUrl,
    ) : Fetched
}

/** One GET over [client]: every hop goes only to public addresses, and the whole of it is over within [TIMEOUT]. */
internal class PageFetch(
    private val client: WebClient,
) {
    /** The page at [start], at most [maxBytes] of it. */
    suspend fun fetch(
        start: WebUrl,
        maxBytes: Int,
    ): Fetched = withTimeoutOrNull(TIMEOUT) { followed(start, maxBytes) } ?: throw ToolException(ToolError.Timeout)

    private suspend fun followed(
        start: WebUrl,
        maxBytes: Int,
    ): Fetched {
        var url = start
        repeat(MAX_REDIRECTS + 1) {
            val answer = hop(url, maxBytes)
            if (answer !is Fetched.Elsewhere || !url.covers(answer.url)) return answer
            url = answer.url
        }
        throw denied("${start.text} redirected more than $MAX_REDIRECTS times")
    }

    private suspend fun hop(
        url: WebUrl,
        maxBytes: Int,
    ): Fetched =
        client.get(WebRequest(url.text, url.host, publicAddresses(url), HEADERS)) { reply ->
            val location = reply.headers["location"]
            when (reply.status) {
                in SUCCESS -> {
                    page(url, reply, maxBytes)
                }

                in REDIRECTS -> {
                    Fetched.Elsewhere(url.resolve(location ?: throw denied("${url.text} redirects to nowhere")))
                }

                else -> {
                    throw denied("${url.text} answered HTTP ${reply.status}")
                }
            }
        }

    // One address that is not public refuses the host: a name that mixes both is how a private one is smuggled in.
    private suspend fun publicAddresses(url: WebUrl): List<IpAddress> {
        val addresses = url.literal?.let(::listOf) ?: client.resolve(url.host)
        if (addresses.isEmpty()) throw denied("${url.host} has no address")
        if (!addresses.all { it.isPublic }) {
            throw denied("${url.host} is not on the public internet; web_fetch refuses private and local addresses")
        }
        return addresses
    }

    private suspend fun page(
        url: WebUrl,
        reply: WebReply,
        maxBytes: Int,
    ): Fetched {
        val (bytes, cut) = reply.body.first(maxBytes)
        // No text has a NUL byte; an image or an archive has one early on.
        if (bytes.any { it == 0.toByte() }) throw ToolException(ToolError.Binary)
        val html = reply.headers["content-type"].orEmpty().contains("html", ignoreCase = true)
        return Fetched.Page(url, bytes, html, cut)
    }

    // The first [limit] bytes, and whether there were more. Nothing past the chunk that reaches the limit is read.
    private suspend fun Flow<ByteArray>.first(limit: Int): Pair<ByteArray, Boolean> {
        val chunks = ArrayList<ByteArray>()
        var size = 0
        var cut = false
        takeWhile { chunk ->
            val kept = chunk.copyOf(minOf(chunk.size, limit - size))
            chunks += kept
            size += kept.size
            cut = kept.size < chunk.size
            !cut
        }.collect {}
        val all = ByteArray(size)
        var at = 0
        for (chunk in chunks) {
            chunk.copyInto(all, at)
            at += chunk.size
        }
        return all to cut
    }

    private companion object {
        const val MAX_REDIRECTS = 5
        val TIMEOUT: Duration = TIMEOUT_S.seconds
        val HEADERS =
            mapOf(
                "accept" to "text/html, text/plain, text/*;q=0.9, */*;q=0.5",
                "user-agent" to "cox (+https://github.com/pyrlyn/cox)",
            )
    }
}
