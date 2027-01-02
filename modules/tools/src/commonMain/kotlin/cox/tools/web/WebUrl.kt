package cox.tools.web

import cox.protocol.debugQuote
import cox.protocol.denied

private const val HTTP = "http"
private const val HTTPS = "https"
private const val HTTP_PORT = 80
private const val HTTPS_PORT = 443
private const val MAX_PORT = 65_535
private const val MAX_URL_LENGTH = 4_096
private const val MAX_HOST_LENGTH = 253
private const val NO_HOST = "the URL has no valid host"
private const val FORBIDDEN = "\\\"<>"

private val WEB_URL = Regex("^(https?)://([^/?#]*)([^#]*)(?:#.*)?$", RegexOption.IGNORE_CASE)
private val AUTHORITY = Regex("""^(\[[0-9a-f:.]+]|[^:\[\]]+)(?::([0-9]{0,5}))?$""")
private val HOST_NAME = Regex("^[a-z0-9_]([a-z0-9_-]{0,61}[a-z0-9_])?(\\.[a-z0-9_]([a-z0-9_-]{0,61}[a-z0-9_])?)*$")
private val NUMBER_AT_END = Regex("""(^|\.)([0-9]+|0x[0-9a-f]*)$""")
private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

/**
 * A URL `web_fetch` may ask for, read one way for everybody: the permission rules judge [text], the address check uses
 * [host], and the client is given [text] again, so no two of them can see a different host in it. What programs read
 * in different ways (a backslash, a host that is a number, a name that is not ASCII) is refused instead of guessed.
 */
internal class WebUrl private constructor(
    private val scheme: String,
    /** The host in lower case, without a final dot; an IPv6 address keeps its brackets. */
    val host: String,
    private val port: Int,
    /** The path and the query as written. */
    private val tail: String,
) {
    private val origin = "$scheme://$host" + if (port == defaultPort(scheme)) "" else ":$port"

    /** The whole URL, without a fragment and without the scheme's own port. */
    val text: String = origin + tail

    /** The address, when the host is one. */
    val literal: IpAddress? = IpAddress.parse(host.removeSurrounding("[", "]"))

    /**
     * Whether an approval of this URL covers a redirect to [next]: the same scheme, host and port, or the step from
     * http to https on the same host. Any other target is a new call, which the rules and the person judge again.
     */
    fun covers(next: WebUrl): Boolean =
        next.origin == origin || (next.host == host && origin == "$HTTP://$host" && next.origin == "$HTTPS://$host")

    /** Where the `Location` header [location] of this page's answer leads. */
    fun resolve(location: String): WebUrl {
        val path = tail.substringBefore('?')
        return parse(
            when {
                SCHEME.containsMatchIn(location) -> location
                location.startsWith("//") -> "$scheme:$location"
                location.startsWith('/') -> origin + withoutDots(location)
                location.isEmpty() || location.startsWith('?') || location.startsWith('#') -> origin + path + location
                else -> origin + withoutDots("${path.substringBeforeLast('/', "")}/$location")
            },
        )
    }

    companion object {
        /** [url] as a target; a URL that cannot be fetched is a failure the model reads. */
        fun parse(url: String): WebUrl {
            need(url.length <= MAX_URL_LENGTH) { "the URL is longer than $MAX_URL_LENGTH characters" }
            need(url.all { it in '!'..'~' && it !in FORBIDDEN }) {
                "the URL has characters that need percent-encoding (or punycode, in the host)"
            }
            val (scheme, authority, tail) =
                WEB_URL.matchEntire(url)?.destructured
                    ?: throw denied("only http and https URLs can be fetched, got ${debugQuote(url)}")
            need('@' !in authority) { "a URL with a user name or a password is not fetched" }
            val (written, digits) =
                AUTHORITY.matchEntire(authority.lowercase())?.destructured ?: throw denied(NO_HOST)
            val known = scheme.lowercase()
            val port = if (digits.isEmpty()) defaultPort(known) else digits.toInt()
            need(port in 1..MAX_PORT) { "the URL has no valid port" }
            return WebUrl(known, host(written), port, tail)
        }

        private fun need(
            holds: Boolean,
            why: () -> String,
        ) {
            if (!holds) throw denied(why())
        }

        private fun host(written: String): String {
            val host = written.removeSuffix(".")
            val valid =
                when {
                    host.startsWith('[') -> IpAddress.parse(host.removeSurrounding("[", "]")) != null
                    NUMBER_AT_END.containsMatchIn(host) -> IpAddress.parse(host) != null
                    else -> host.length <= MAX_HOST_LENGTH && HOST_NAME.matches(host)
                }
            need(valid) { NO_HOST }
            return host
        }

        private fun defaultPort(scheme: String): Int = if (scheme == HTTPS) HTTPS_PORT else HTTP_PORT

        // RFC 3986, 5.2.4, for the path of a relative redirect.
        private fun withoutDots(target: String): String {
            val path = target.substringBefore('?').substringBefore('#')
            val kept = ArrayList<String>()
            val segments = path.removePrefix("/").split('/')
            for (segment in segments) {
                when (segment) {
                    "." -> Unit
                    ".." -> kept.removeLastOrNull()
                    else -> kept += segment
                }
            }
            val closed = if (segments.last() == "." || segments.last() == "..") kept + "" else kept
            return closed.joinToString("/", prefix = "/") + target.substring(path.length)
        }
    }
}
