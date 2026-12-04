package cox.core

/**
 * The text operations rules are matched with. They follow Rust's definitions rather than Kotlin's, because a rule
 * file written for the archive must keep meaning what it meant: whitespace is Unicode `White_Space` (NEL included,
 * which Kotlin's `isWhitespace` leaves out), and case folding touches ASCII letters only, so a look-alike such as
 * the Kelvin sign never folds into a name an allow rule trusts.
 */
internal object RuleText {
    private const val WHITE_SPACE =
        "\t\n\u000B\u000C\r \u0085             " +
            "    　"
    private const val SCHEME = "://"
    private const val AUTHORITY_ENDS = "/?#"
    private const val USER_INFO_END = '@'
    private const val PORT_MARK = ':'
    private const val WILDCARD = '*'

    fun isWhiteSpace(char: Char): Boolean = char in WHITE_SPACE

    fun trim(text: String): String = text.trim(::isWhiteSpace)

    /** The non-empty runs of [text] between whitespace. */
    fun words(text: String): List<String> {
        val words = ArrayList<String>()
        var start = 0
        for (end in 0..text.length) {
            if (end == text.length || isWhiteSpace(text[end])) {
                if (end > start) words += text.substring(start, end)
                start = end + 1
            }
        }
        return words
    }

    fun asciiLowercase(text: String): String = text.map(::asciiLower).joinToString("")

    private fun asciiLower(char: Char): Char = if (char in 'A'..'Z') char.lowercaseChar() else char

    /**
     * `subject` is `prefix` alone or `prefix` followed by whitespace, so `npm run test` covers
     * `npm run test -- --watch` and not `npm run tests`, and an empty prefix covers nothing but an empty subject.
     */
    fun wordPrefix(
        prefix: String,
        subject: String,
    ): Boolean = subject.startsWith(prefix) && subject.getOrNull(prefix.length)?.let(::isWhiteSpace) != false

    /** `mcp__server__*` matches by prefix; everything else by canonical name. */
    fun toolMatches(
        ruleTool: String,
        callTool: String,
    ): Boolean {
        val call = Permission.canonicalTool(callTool)
        return if (ruleTool.endsWith(WILDCARD)) call.startsWith(ruleTool.dropLast(1)) else ruleTool == call
    }

    /** The lower-cased host of [url], without user info or port; `null` when there is none. */
    fun host(url: String): String? {
        val rest = if (SCHEME in url) url.substringAfter(SCHEME) else url
        val authority = rest.takeWhile { it !in AUTHORITY_ENDS }
        val host = authority.substringAfterLast(USER_INFO_END).substringBefore(PORT_MARK)
        return host.takeIf { it.isNotEmpty() }?.let(::asciiLowercase)
    }
}
