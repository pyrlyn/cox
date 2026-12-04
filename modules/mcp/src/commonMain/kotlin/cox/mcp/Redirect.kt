package cox.mcp

/** Opens the listener an OAuth login's redirect lands on. */
public fun interface Redirects {
    /** A listener that accepts only a callback carrying [state]. */
    public suspend fun open(state: String): RedirectListener
}

/** One login's redirect listener on `127.0.0.1`. */
public interface RedirectListener {
    /** `http://127.0.0.1:<port>/callback`. */
    public val redirectUri: String

    /** The query string of the first `GET /callback` that carries the login's state; everything else is turned away. */
    public suspend fun query(): String

    public fun close()
}

/** What the listener makes of one request. */
internal sealed interface Callback {
    /** `GET /callback` carrying the login's state: its query string. */
    data class Accept(
        val query: String,
    ) : Callback

    /** Anything that is not `GET /callback`. */
    data object NotFound : Callback

    /** The callback path, but a missing or different state. */
    data object BadRequest : Callback
}

/**
 * Judges a request head (`GET /callback?code=..&state=.. HTTP/1.1 ...`). Checking the state here, not after the
 * fact, is what stops a stray local request from consuming the one chance at the real redirect: any local process
 * can connect to the loopback port.
 */
internal fun judge(
    head: String,
    state: String,
): Callback {
    val parts = head.trim().split(Regex("\\s+"))
    val target = parts.getOrNull(1)
    val path = target?.substringBefore('?')
    val query = target?.substringAfter('?', "").orEmpty()
    return when {
        parts.firstOrNull() != "GET" || path != CALLBACK_PATH -> Callback.NotFound
        queryParam(query, "state") == state -> Callback.Accept(query)
        else -> Callback.BadRequest
    }
}

/** The whole HTTP answer to one request: a plain page the person can close, and nothing else is served. */
internal fun callbackPage(verdict: Callback): ByteArray {
    val (status, body) =
        when (verdict) {
            is Callback.Accept -> "200 OK" to "<!doctype html><title>cox</title><p>Signed in. You can close this tab."
            Callback.NotFound -> "404 Not Found" to "Not found."
            Callback.BadRequest -> "400 Bad Request" to "Bad request."
        }
    val bytes = body.encodeToByteArray()
    val head =
        "HTTP/1.1 $status\r\nContent-Type: text/html\r\nContent-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
    return head.encodeToByteArray() + bytes
}

internal const val CALLBACK_PATH = "/callback"

/** The first value of [key] in a query string, percent-decoded. */
internal fun queryParam(
    query: String,
    key: String,
): String? =
    query
        .split('&')
        .map { it.substringBefore('=') to it.substringAfter('=', "") }
        .firstOrNull { (name, _) -> formDecode(name) == key }
        ?.let { (_, value) -> formDecode(value) }

/** `application/x-www-form-urlencoded` decoding: `+` is a space, `%XX` a byte, the bytes UTF-8. */
internal fun formDecode(text: String): String {
    val bytes = mutableListOf<Byte>()
    var at = 0
    while (at < text.length) {
        val char = text[at]
        val digits = if (char == '%') text.substring(at + 1, minOf(at + ESCAPE_LENGTH, text.length)) else ""
        val hex = digits.takeIf { it.length == ESCAPE_LENGTH - 1 && it.all { c -> c.isHexDigit() } }?.toInt(HEX_RADIX)
        when {
            hex != null -> bytes += hex.toByte()
            char == '+' -> bytes += ' '.code.toByte()
            else -> bytes += char.toString().encodeToByteArray().toList()
        }
        at += if (hex != null) ESCAPE_LENGTH else 1
    }
    return bytes.toByteArray().decodeToString()
}

/** `application/x-www-form-urlencoded` encoding of [pairs]: everything but RFC 3986's unreserved set escaped. */
internal fun formEncode(pairs: List<Pair<String, String>>): String =
    pairs.joinToString("&") { (key, value) -> "${percentEncode(key)}=${percentEncode(value)}" }

private fun percentEncode(text: String): String =
    buildString {
        for (byte in text.encodeToByteArray()) {
            val code = byte.toInt() and BYTE_MASK
            val char = code.toChar()
            if (char in UNRESERVED) {
                append(char)
            } else {
                append('%').append(HEX_DIGITS[code shr NIBBLE]).append(HEX_DIGITS[code and NIBBLE_MASK])
            }
        }
    }

private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

private const val ESCAPE_LENGTH = 3
private const val HEX_RADIX = 16
private const val BYTE_MASK = 0xFF
private const val NIBBLE = 4
private const val NIBBLE_MASK = 0xF
private const val HEX_DIGITS = "0123456789ABCDEF"

/** RFC 3986 unreserved characters: the only ones a form value keeps as they are. */
private const val UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
