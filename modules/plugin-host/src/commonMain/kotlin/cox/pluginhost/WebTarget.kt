package cox.pluginhost

import cox.pluginapi.AbiError

/** A host function refused its call: the plugin gets [error] as `{"Err": ...}`, never a trap. */
internal class Refused(
    val error: AbiError,
) : Exception(error.display)

/** Refuses the call with `AbiError::Failed`. */
internal fun failed(message: String): Nothing = refuse(AbiError.Failed(message))

/** Refuses the call with [error]. */
internal fun refuse(error: AbiError): Nothing = throw Refused(error)

/**
 * A URL a plugin asked `cox_http` for, read the way the allow-list must read it: [host] is what the request reaches,
 * and [sent] is the URL rebuilt from its parts, so the HTTP engine cannot parse a different host out of the text.
 *
 * The archive parsed with the WHATWG rules (the `url` crate). This parser keeps their answer for the host, the user
 * info and the port, and refuses what it does not read the same way instead of guessing: a backslash, a space or a
 * control character anywhere, a host that is not plain ASCII (percent escapes, IDNA), and an authority without `//`.
 */
internal class WebTarget private constructor(
    /** `http` or `https`. */
    val scheme: String,
    /** The host in lower case; an IPv6 address keeps its brackets, as the `url` crate's `host_str` gave it. */
    val host: String,
    /** The URL the transport is given: no user info and no fragment. */
    val sent: String,
) {
    companion object {
        private const val HTTP = "http"
        private const val HTTPS = "https"
        private const val MAX_PORT = 65_535
        private const val DEL = 0x7f
        private const val AUTHORITY_ENDS = "/?#"
        private const val SLASHES = "//"
        private val HOST_CHARS = ('a'..'z') + ('0'..'9') + listOf('-', '.', '_')
        private val IPV6_CHARS = ('a'..'f') + ('0'..'9') + listOf(':', '.')

        /** [url] as a target, or a refusal with the archive's message where it had one. */
        fun parse(url: String): WebTarget {
            val scheme = scheme(url)
            if (scheme != HTTP && scheme != HTTPS) failed("only http and https urls")
            if (url.any { it.code <= ' '.code || it.code == DEL || it == '\\' }) {
                bad("the url has characters that could hide where it leads")
            }
            val rest = url.substring(scheme.length + 1)
            if (!rest.startsWith(SLASHES)) bad("an http url needs `//` before its host")
            val afterSlashes = rest.removePrefix(SLASHES)
            val end = afterSlashes.indexOfFirst { it in AUTHORITY_ENDS }.let { if (it < 0) afterSlashes.length else it }
            // The last `@` ends the user info, as WHATWG reads it: `https://api.github.com@evil.example/` goes to
            // evil.example.
            val hostAndPort = afterSlashes.take(end).substringAfterLast('@')
            val (host, port) = hostAndPort(hostAndPort)
            val tail = afterSlashes.substring(end).substringBefore('#')
            val path = if (tail.startsWith('/')) tail else "/$tail"
            return WebTarget(scheme, host, "$scheme://$host${port?.let { ":$it" }.orEmpty()}$path")
        }

        private fun scheme(url: String): String {
            val scheme = url.substringBefore(':', "")
            val wellFormed =
                scheme.firstOrNull()?.isLetter() == true &&
                    scheme.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "+-." }
            if (!wellFormed) bad("relative URL without a base")
            return scheme.lowercase()
        }

        private fun hostAndPort(text: String): Pair<String, Int?> {
            val bracketed = text.startsWith('[')
            val written =
                if (bracketed) {
                    text.substringBefore(']', "").takeIf { it.isNotEmpty() }?.plus("]") ?: bad("invalid IPv6 address")
                } else {
                    text.substringBefore(':')
                }
            val host = written.lowercase()
            if (host.isEmpty() || host == "[]") bad("empty host")
            val plain =
                if (bracketed) {
                    host.drop(1).dropLast(1).all { it in IPV6_CHARS }
                } else {
                    host.all {
                        it in
                            HOST_CHARS
                    }
                }
            if (!plain) bad("the host is not plain ASCII")
            val suffix = text.substring(written.length)
            if (suffix.isNotEmpty() && !suffix.startsWith(':')) bad("invalid port number")
            val portText = suffix.removePrefix(":")
            val port =
                portText.takeIf { it.isNotEmpty() }?.let { digits ->
                    digits.takeIf { it.all { c -> c in '0'..'9' } }?.toIntOrNull()?.takeIf {
                        it in
                            0..MAX_PORT
                    }
                }
            if (portText.isNotEmpty() && port == null) bad("invalid port number")
            return host to port
        }

        private fun bad(reason: String): Nothing = failed("bad url: $reason")
    }
}
