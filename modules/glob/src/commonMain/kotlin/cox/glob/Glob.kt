package cox.glob

/** A pattern that does not parse; [message] names the pattern and what is wrong with it. */
public class GlobException(
    /** The pattern as written. */
    public val pattern: String,
    /** What is wrong, without the pattern. */
    public val reason: String,
) : IllegalArgumentException("error parsing glob '$pattern': $reason")

/**
 * A compiled glob pattern, matched against a whole path.
 *
 * The syntax and meaning are those of the `globset` crate at its default options, so a rule written for the
 * archive matches the same paths:
 * - `?` is any one character and `*` any run of characters, `/` included;
 * - `**` as a whole path component (the whole pattern, or set off by a slash at the start, the end, or on both
 *   sides) spans zero or more directories; anywhere else it is two `*`;
 * - `[abc]`, `[a-z]`, `[!a-z]` (or `[^a-z]`) are character classes; `]` and `-` are literal first;
 * - `{a,b}` is any one alternative, alternatives nest, and an empty alternative matches nothing;
 * - `\` escapes the next character; matching is case sensitive and works on the UTF-8 bytes of the path.
 */
public class Glob private constructor(
    /** The pattern as written. */
    public val pattern: String,
    private val program: Program,
) {
    /** Whether the whole of [path] matches. */
    public fun matches(path: String): Boolean = program.matches(path.encodeToByteArray())

    override fun toString(): String = pattern

    public companion object {
        /** Compiles [pattern]; a malformed one throws [GlobException]. */
        public fun compile(pattern: String): Glob = Glob(pattern, Program.of(Parser(pattern).parse()))
    }
}
