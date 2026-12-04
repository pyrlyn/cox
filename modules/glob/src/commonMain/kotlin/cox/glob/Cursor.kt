package cox.glob

/**
 * Walks a pattern one code point at a time and remembers the one before the current: whether a double star is a
 * whole component depends on the character in front of it.
 */
internal class Cursor(
    val pattern: String,
) {
    private val chars: List<String> = codePoints(pattern)
    private var next = 0

    var previous: String? = null
        private set
    var current: String? = null
        private set

    /** Moves on by one and returns the new current character, or `null` at the end. */
    fun bump(): String? {
        previous = current
        current = chars.getOrNull(next)
        if (next < chars.size) next++
        return current
    }

    fun peek(): String? = chars.getOrNull(next)

    fun fail(reason: String): Nothing = throw GlobException(pattern, reason)

    private companion object {
        // A surrogate pair is one character to the pattern, so a class range or a `?` never splits it.
        fun codePoints(text: String): List<String> {
            val out = ArrayList<String>(text.length)
            var at = 0
            while (at < text.length) {
                var end = at + 1
                if (end < text.length && text[at].isHighSurrogate() && text[end].isLowSurrogate()) end++
                out += text.substring(at, end)
                at = end
            }
            return out
        }
    }
}
