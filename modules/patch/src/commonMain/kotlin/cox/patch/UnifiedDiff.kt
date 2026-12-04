package cox.patch

/**
 * A unified diff from [before] to [after] with `---`/`+++` headers [from] and [to]. Equal texts give an empty string,
 * with no headers. A file tool's diff and the approval modal's proposed edit both print it, so they read the same.
 */
public fun unifiedDiff(
    before: String,
    after: String,
    from: String,
    to: String,
): String {
    val hunks = lineHunks(before, after)
    if (hunks.isEmpty()) return ""
    return buildString {
        append("--- ").append(from).append('\n')
        append("+++ ").append(to).append('\n')
        for (hunk in hunks) append(hunk.unified())
    }
}
