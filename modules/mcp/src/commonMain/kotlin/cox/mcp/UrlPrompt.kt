package cox.mcp

/** The consent question for a URL elicitation, and the URL to open on consent: exactly the one the question shows. */
public data class UrlPrompt(
    public val target: String,
    public val question: Question,
)

/** Why a URL is declined without asking. */
public class DeclinedUrl(
    why: String,
) : Exception(why)

/**
 * The URL a server wants opened, normalized: lower-case scheme and host, a non-ASCII host as `xn--` labels, a path
 * of at least `/`, everything else percent-encoded to ASCII. [DeclinedUrl] when it is not `http(s)`, names no host, or
 * holds characters that could hide where it leads (whitespace, controls, a backslash, user info). [windows] also
 * declines what `cmd /C start`, the Windows opener's ancestor, would read as syntax.
 */
public fun urlPrompt(
    message: String,
    url: String,
    windows: Boolean = onWindows,
): UrlPrompt {
    val web = WebUrl.parse(url)
    if (windows && web.shown.any { it in CMD_SYNTAX }) refuse("the URL has characters the Windows opener would run")
    val question =
        buildString {
            append("$message · open ${web.shown} · host: ${web.host}")
            if (web.host.split('.').any {
                    it.startsWith(ACE_PREFIX)
                }
            ) {
                append(" · warning: punycode host, it may imitate another name")
            }
            if (web.scheme == HTTP) append(" · warning: not https")
        }
    return UrlPrompt(web.shown, Question(question, listOf(OPEN, DECLINE)))
}

private fun refuse(why: String): Nothing = throw DeclinedUrl(why)

/** Whether this process runs on Windows, where the URL opener is `rundll32`. */
internal expect val onWindows: Boolean

private const val CMD_SYNTAX = "&|^<>\"%"
internal const val ACE_PREFIX = "xn--"
internal const val HTTP = "http"
internal const val HTTPS = "https"
internal const val OPEN = "open"

/** A parsed `http(s)` URL; [shown] is the normalized text, [host] its host as shown. */
internal class WebUrl private constructor(
    val scheme: String,
    val host: String,
    val shown: String,
) {
    companion object {
        private const val HTTP_PORT = 80
        private const val HTTPS_PORT = 443
        private const val MAX_PORT = 65_535
        private const val ASCII_END = 0x80
        private const val HIDES = "the URL has characters that could hide where it leads"

        // Characters a browser percent-encodes in a path or query; kept out of the shown text the same way.
        private const val ENCODED = "\"<>`{}"
        private val HOST_CHARS = ('a'..'z') + ('0'..'9') + listOf('.', '-', '_')
        private val IPV6_CHARS = ('a'..'f') + ('0'..'9') + listOf(':', '.')

        fun parse(url: String): WebUrl {
            if (url.any { it.code <= ' '.code || it.code == ASCII_END - 1 || it == '\\' }) refuse(HIDES)
            val scheme = scheme(url)
            val rest = url.substringAfter(':').removePrefix("//")
            val authorityEnd = rest.indexOfFirst { it in "/?#" }.let { if (it < 0) rest.length else it }
            val (host, port) = authority(rest.take(authorityEnd), scheme)
            val tail = encoded(rest.substring(authorityEnd)).let { if (it.startsWith('/')) it else "/$it" }
            return WebUrl(scheme, host, "$scheme://$host$port$tail")
        }

        private fun scheme(url: String): String {
            val scheme = url.substringBefore(':', "").lowercase()
            val wellFormed =
                scheme.firstOrNull()?.let { it in 'a'..'z' } == true &&
                    scheme.all { it in 'a'..'z' || it in '0'..'9' || it in "+-." }
            if (!wellFormed) refuse("not a URL")
            if (scheme != HTTP && scheme != HTTPS) refuse("a `$scheme:` URL is never opened")
            return scheme
        }

        /** The host as shown and the port suffix, empty for the scheme's default port. */
        private fun authority(
            text: String,
            scheme: String,
        ): Pair<String, String> {
            if ('@' in text) refuse(HIDES)
            val bracketed = text.startsWith('[')
            val (hostText, suffix) = splitAuthority(text, bracketed)
            val host = if (bracketed) ipv6(hostText) else ascii(hostText)
            if (host.isEmpty()) refuse("the URL names no host")
            val port = parsePort(suffix)
            val default = if (scheme == HTTPS) HTTPS_PORT else HTTP_PORT
            return host to if (port == null || port == default) "" else ":$port"
        }

        private fun splitAuthority(
            text: String,
            bracketed: Boolean,
        ): Pair<String, String> {
            if (!bracketed) {
                val hostText = text.substringBefore(':')
                return hostText to text.substring(hostText.length)
            }
            val close = text.indexOf(']')
            if (close < 0) refuse("not a URL")
            return text.substring(0, close + 1) to text.substring(close + 1)
        }

        private fun ipv6(hostText: String): String {
            val lowered = hostText.lowercase()
            val body = lowered.drop(1).dropLast(1)
            if (body.isEmpty()) refuse("the URL names no host")
            if (body.any { it !in IPV6_CHARS }) refuse(HIDES)
            return lowered
        }

        private fun parsePort(suffix: String): Int? {
            if (suffix.isNotEmpty() && !suffix.startsWith(':')) refuse("not a URL")
            val portText = suffix.removePrefix(":")
            return if (portText.isEmpty()) {
                null
            } else {
                portText.takeIf { it.all { c -> c in '0'..'9' } }?.toIntOrNull()?.takeIf { it in 0..MAX_PORT }
                    ?: refuse("not a URL")
            }
        }

        /** The host in ASCII: lower case, each non-ASCII label as punycode. */
        private fun ascii(host: String): String {
            val shown =
                host.lowercase().split('.').joinToString(".") { label ->
                    if (label.all { it.code < ASCII_END }) label else ACE_PREFIX + punycode(label)
                }
            if (shown.any { it !in HOST_CHARS }) refuse(HIDES)
            return shown
        }

        /** Non-ASCII as UTF-8 `%XX`, plus the few ASCII characters a browser encodes too. */
        private fun encoded(text: String): String =
            buildString {
                for (byte in text.encodeToByteArray()) {
                    val char = (byte.toInt() and BYTE_MASK).toChar()
                    if (byte < 0 || char in ENCODED) appendEscaped(byte.toInt() and BYTE_MASK) else append(char)
                }
            }

        private fun StringBuilder.appendEscaped(byte: Int) {
            append('%').append(HEX[byte shr NIBBLE]).append(HEX[byte and NIBBLE_MASK])
        }

        private const val HEX = "0123456789ABCDEF"
        private const val BYTE_MASK = 0xFF
        private const val NIBBLE = 4
        private const val NIBBLE_MASK = 0xF
    }
}
