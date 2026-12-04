package cox.render

/** Added and removed line counts of a unified diff, the `+n −m` of its header; file markers do not count. */
public fun diffCounts(unified: String): Pair<Int, Int> {
    val lines = rustLines(unified).filterNot { it.startsWith("+++") || it.startsWith("---") }
    return lines.count { it.startsWith('+') } to lines.count { it.startsWith('-') }
}
