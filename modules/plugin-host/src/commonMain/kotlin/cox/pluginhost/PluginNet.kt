package cox.pluginhost

import cox.pluginapi.AbiError
import cox.pluginapi.Capabilities
import cox.pluginapi.CapabilityLines
import cox.pluginapi.HttpReq
import cox.pluginapi.HttpResp
import cox.protocol.ProviderError
import cox.protocol.ProviderException
import cox.protocol.debugQuote
import cox.provider.Header
import cox.provider.HttpCall
import cox.provider.HttpReply
import cox.provider.HttpTransport
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * `cox_http`'s network rule for one plugin (the archive's `net.rs`): the hosts its granted `net:<pattern>` lines
 * allow, and the hosts of its own `[[provider]]` sections, reachable only from inside their `cox_provider_stream`
 * and with the auth header the host adds. The request goes out through the session's [HttpTransport].
 */
internal class PluginNet(
    granted: Set<String>,
) {
    /** One bound provider section: its host, the auth header the host adds and its own timeout. */
    private class Bound(
        val host: String,
        val auth: Header?,
        val timeout: Duration?,
    )

    private val allow = Capabilities(net = CapabilityLines.items(CapabilityLines.NET, granted))
    private val sections = Shared(mapOf<String, Bound>())
    private val active = Shared<String?>(null)

    /**
     * Remembers the section [name] at [baseUrl]. [header] goes on every request to that host and never to the
     * guest; [timeout] replaces the default. False when the URL or the header cannot be used.
     */
    fun bindSection(
        name: String,
        baseUrl: String,
        header: Pair<String, String>?,
        timeout: Duration?,
    ): Boolean {
        val host = parsedOrNull(baseUrl)?.host
        val usableHeader = header == null || (isToken(header.first) && isHeaderValue(header.second))
        if (host == null || !usableHeader) return false
        val auth = header?.let { Header(it.first.lowercase(), it.second, sensitive = true) }
        sections.modify { (it + (name to Bound(host, auth, timeout))) to Unit }
        return true
    }

    fun hasSection(name: String): Boolean = name in sections.value

    fun activate(name: String) = active.modify { name to Unit }

    fun deactivate() = active.modify { null to Unit }

    /**
     * Where [url] may go. A provider host is allowed only from inside `cox_provider_stream` ([inStream]) while its
     * section is the active one; from anywhere else it is `NotInThisContext`, ahead of the `net` grant, because the
     * section is activated before its call is queued and another export may still be running.
     */
    fun target(
        url: String,
        inStream: Boolean,
    ): WebTarget {
        val target = WebTarget.parse(url)
        val host = target.host
        if (inStream && activeSection(host) != null) return target
        if (sections.value.values.any { it.host.equals(host, ignoreCase = true) }) refuse(AbiError.NotInThisContext)
        if (allow.net.isEmpty()) refuse(AbiError.NotGranted(CapabilityLines.NET))
        if (!allow.netAllows(host)) refuse(AbiError.NotGranted(CapabilityLines.entry(CapabilityLines.NET, host)))
        return target
    }

    /** Sends [request] to [target] (already through [target]) over [transport]. */
    suspend fun send(
        transport: HttpTransport,
        request: HttpReq,
        target: WebTarget,
    ): HttpResp {
        val section = activeSection(target.host)
        val call =
            HttpCall(
                url = target.sent,
                headers = headers(request, section?.auth),
                body = body(request),
                timeoutS = seconds(section?.timeout ?: TIMEOUT),
            )
        return try {
            transport.exchange(call, ::reply)
        } catch (failure: ProviderException) {
            throw Refused(abiError(failure))
        }
    }

    private fun activeSection(host: String): Bound? {
        val name = active.value ?: return null
        return sections.value[name]?.takeIf { it.host.equals(host, ignoreCase = true) }
    }

    private fun headers(
        request: HttpReq,
        auth: Header?,
    ): List<Header> {
        val headers = ArrayList<Header>()
        for ((name, value) in request.headers.entries.sortedBy { it.key }) {
            if (!isToken(name)) failed("bad header name ${debugQuote(name)}")
            // The allow-list checks the URL's host; a Host header naming another site on the same server would not.
            if (name.equals(HOST, ignoreCase = true)) failed("the Host header comes from the url")
            // The guest never supplies the key: the host's value replaces a header of the same name.
            if (auth != null && name.equals(auth.name, ignoreCase = true)) continue
            if (!isHeaderValue(value)) failed("bad header value")
            headers += Header(name.lowercase(), value)
        }
        auth?.let { headers += it }
        return headers
    }

    // The session's HTTP client sends a GET for a call without a body and a POST for one with a body, which is the
    // only pairing it has; every other method, and a GET with a body, is refused rather than sent as something else.
    private fun body(request: HttpReq): String? {
        if (!isToken(request.method)) failed("bad http method")
        return when (request.method) {
            HttpCall.GET -> if (request.body == null) null else failed("a GET with a body is not available in this cox")
            HttpCall.POST -> request.body.orEmpty()
            else -> failed("http method `${request.method}` is not available in this cox")
        }
    }

    private suspend fun reply(reply: HttpReply): HttpResp {
        val tooLarge = AbiError.TooLarge(MAX_HTTP_RESPONSE_BYTES.toULong())
        val declared = reply.headers[CONTENT_LENGTH]?.trim()?.toLongOrNull()
        if (declared != null && declared > MAX_HTTP_RESPONSE_BYTES) throw Refused(tooLarge)
        val body = ByteArrayBuilder()
        reply.body.collect { chunk ->
            if (body.size + chunk.size > MAX_HTTP_RESPONSE_BYTES) throw Refused(tooLarge)
            body.append(chunk)
        }
        return HttpResp(reply.status.toUShort(), reply.headers, body.bytes().decodeToString())
    }

    companion object {
        /** `max_http_response_bytes`: a larger body is refused, not cut, so a plugin never takes part of it for all. */
        const val MAX_HTTP_RESPONSE_BYTES: Int = 1 shl 20

        /** A host function runs outside the call's gas, so the request carries its own limit. */
        val TIMEOUT: Duration = TIMEOUT_S.seconds

        private const val HOST = "host"
        private const val CONTENT_LENGTH = "content-length"
        private const val TCHARS = "!#$%&'*+-.^_`|~"
        private const val TAB = '\t'
        private const val DEL = 0x7f

        // RFC 9110's token: what `http::HeaderName` and `http::Method` accept.
        fun isToken(text: String): Boolean =
            text.isNotEmpty() && text.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in TCHARS }

        // What `http::HeaderValue::from_str` accepts, byte by byte of the UTF-8.
        fun isHeaderValue(text: String): Boolean =
            text.encodeToByteArray().all { byte ->
                val code = byte.toInt() and BYTE_MASK
                (code >= ' '.code && code != DEL) || code == TAB.code
            }

        private const val BYTE_MASK = 0xff

        // The transport counts whole seconds of silence; a part of one rounds up so no limit gets shorter.
        private fun seconds(timeout: Duration): Int {
            val whole = timeout.inWholeSeconds
            val rounded = if (timeout > whole.seconds) whole + 1 else whole
            return rounded.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
        }
    }
}

private const val TIMEOUT_S = 30

private fun abiError(failure: ProviderException): AbiError =
    when (failure.error) {
        ProviderError.Timeout -> AbiError.Timeout
        ProviderError.Network -> AbiError.Transient(failure.message ?: failure.error.describe())
        else -> AbiError.Failed(failure.message ?: failure.error.describe())
    }

private fun parsedOrNull(url: String): WebTarget? =
    try {
        WebTarget.parse(url)
    } catch (_: Refused) {
        null
    }

/** Bytes gathered chunk by chunk without copying each chunk twice. */
private class ByteArrayBuilder {
    private val chunks = ArrayList<ByteArray>()

    var size: Int = 0
        private set

    fun append(chunk: ByteArray) {
        chunks += chunk
        size += chunk.size
    }

    fun bytes(): ByteArray {
        val all = ByteArray(size)
        var at = 0
        for (chunk in chunks) {
            chunk.copyInto(all, at)
            at += chunk.size
        }
        return all
    }
}
