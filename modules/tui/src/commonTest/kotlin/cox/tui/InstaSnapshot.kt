package cox.tui

/**
 * An insta `.snap` file: the header between its two `---` lines (`source`, `expression`, ...) and the snapshot body.
 * insta trims the body's trailing newline when it compares, so [body] is trimmed the same way.
 */
data class InstaSnapshot(
    val header: Map<String, String>,
    val body: String,
) {
    /** Whether [body] is ratatui's `Buffer` debug form rather than plain text. */
    val isBufferDebug: Boolean get() = body.startsWith("Buffer {")

    companion object {
        private const val FENCE = "---\n"

        /** `null` when [text] does not start with an insta header. */
        fun parse(text: String): InstaSnapshot? {
            val end = text.indexOf(FENCE, FENCE.length).takeIf { text.startsWith(FENCE) && it > 0 }
            return end?.let {
                val header =
                    text
                        .substring(FENCE.length, it)
                        .lines()
                        .filter { line -> ':' in line }
                        .associate { line -> line.substringBefore(':') to line.substringAfter(':').trim() }
                InstaSnapshot(header, text.substring(it + FENCE.length).trimEnd())
            }
        }

        /** The snapshot at [path] under `fixtures/tui`; fails when there is none, since a test names a real one. */
        fun fixture(path: String): InstaSnapshot =
            requireNotNull(TuiFixtures.files[path]?.let(::parse)) { "no insta snapshot at fixtures/tui/$path" }
    }
}
