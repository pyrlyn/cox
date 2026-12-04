package cox.glob

/**
 * One piece of a parsed pattern. A pattern character is kept as the text of one Unicode code point, because the
 * matcher works on UTF-8 bytes and the order of code points is the order of their UTF-8 encodings.
 */
internal sealed interface Token {
    /** The character itself. */
    data class Literal(
        val char: String,
    ) : Token

    /** `?`: any one byte, `/` included. */
    data object One : Token

    /** `*`: any run of bytes, `/` included. */
    data object Star : Token

    // The three spellings of a recursive component. In comments they would open nested comments, so in words:
    // a leading double star matches nothing, a lone slash, or anything ending in a slash; a trailing one is a
    // slash and then anything; one between two slashes is a slash, or a slash, anything and a slash.

    /** A leading recursive component. */
    data object RecursivePrefix : Token

    /** A trailing recursive component. */
    data object RecursiveSuffix : Token

    /** A recursive component between two slashes. */
    data object RecursiveMiddle : Token

    /** `[...]`: one character from (or, when [negated], not from) the inclusive [ranges]. */
    data class Class(
        val negated: Boolean,
        val ranges: List<Pair<String, String>>,
    ) : Token

    /** `{a,b}`: any one of [branches]. */
    data class Alternates(
        val branches: List<List<Token>>,
    ) : Token
}
