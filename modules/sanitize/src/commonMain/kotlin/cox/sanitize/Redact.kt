package cox.sanitize

/** What a secret-shaped run becomes. Redacted bytes look the same in cassettes, logs and exports. */
public const val REDACTED: String = "\u00ABredacted\u00BB"

private const val BEARER: String = "Bearer "
private const val SK: String = "sk-"
private const val AKIA: String = "AKIA"
private const val GHP: String = "ghp_"
private const val PEM_BEGIN: String = "-----BEGIN "
private const val PEM_END_LINE: String = "\n-----END "

private const val SK_MIN_BODY: Int = 8
private const val AKIA_MIN_BODY: Int = 16
private const val GHP_MIN_BODY: Int = 8

private val MARKERS: List<String> = listOf(SK, BEARER, AKIA, GHP, PEM_BEGIN)

/**
 * Replaces secret-shaped runs in [text] with [REDACTED]: `sk-...` keys, `Bearer ...` tokens, AWS `AKIA...` key ids,
 * GitHub `ghp_...` tokens and PEM blocks. This is the one scrub behind every output boundary (session records, logs,
 * headless output, exports, a plugin's context snapshot), so a secret that reached a string never leaves with it.
 * The same instance comes back when nothing matched, so clean output is copied by neither this function nor its
 * callers.
 */
public fun scrub(text: String): String {
    // Every shape starts with one of these; without one the scanner below cannot change anything.
    if (MARKERS.none { text.contains(it) }) return text
    val out = StringBuilder(text.length)
    var i = 0
    var changed = false
    while (i < text.length) {
        val len = secretSpan(text, i)
        if (len == null) {
            out.append(text[i])
            i += 1
        } else {
            out.append(REDACTED)
            i += len
            changed = true
        }
    }
    return if (changed) out.toString() else text
}

/** The length of the secret-shaped run starting at [at], if any. */
private fun secretSpan(
    s: String,
    at: Int,
): Int? =
    when {
        s.startsWith(BEARER, at) -> BEARER.length + runLength(s, at + BEARER.length) { !isUnicodeWhitespace(it.code) }

        s.startsWith(PEM_BEGIN, at) -> pemLength(s, at)

        // A key starts a word: the `sk-` of `task-scheduler` or `flask-sqlalchemy` is part of the word before it.
        !startsWord(s, at) -> null

        // Anthropic (`sk-ant-api03-...`) and OpenAI project keys carry `-` and `_` in the body.
        s.startsWith(SK, at) -> prefixed(SK, s, at, SK_MIN_BODY) { it.isAsciiAlphanumeric() || it == '-' || it == '_' }

        s.startsWith(AKIA, at) -> prefixed(AKIA, s, at, AKIA_MIN_BODY) { it.isAsciiAlphanumeric() }

        s.startsWith(GHP, at) -> prefixed(GHP, s, at, GHP_MIN_BODY) { it.isAsciiAlphanumeric() }

        else -> null
    }

/** Whether [at] is not inside an ASCII word: the start of [s], or after a character that is not a letter or digit. */
private fun startsWord(
    s: String,
    at: Int,
): Boolean = at == 0 || !s[at - 1].isAsciiAlphanumeric()

/**
 * A PEM block runs to the end of its `-----END ...-----` line; an unterminated one means the key material was pasted
 * without a tail, so everything to the end goes.
 */
private fun pemLength(
    s: String,
    at: Int,
): Int {
    val end = s.indexOf(PEM_END_LINE, at)
    if (end < 0) return s.length - at
    val newline = s.indexOf('\n', end + 1)
    return (if (newline < 0) s.length else newline) - at
}

/** The prefix plus at least [min] body characters, or no match. */
private fun prefixed(
    prefix: String,
    s: String,
    at: Int,
    min: Int,
    body: (Char) -> Boolean,
): Int? {
    val n = runLength(s, at + prefix.length, body)
    return if (n >= min) prefix.length + n else null
}

private fun runLength(
    s: String,
    from: Int,
    accept: (Char) -> Boolean,
): Int {
    var end = from
    while (end < s.length && accept(s[end])) end += 1
    return end - from
}

private fun Char.isAsciiAlphanumeric(): Boolean = this in '0'..'9' || this in 'a'..'z' || this in 'A'..'Z'
