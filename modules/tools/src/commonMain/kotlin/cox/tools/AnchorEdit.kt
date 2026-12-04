package cox.tools

import cox.protocol.denied

// Lines of context around a stale line: the one before it and the two after.
private const val NEIGHBOURS_BEFORE = 1
private const val NEIGHBOURS_AFTER = 2

private class Resolved(
    val index: Int,
    val op: AnchorOp,
) {
    // At one line `replace` goes first, so it cannot shift the position `insert_after` targets.
    val rank: Int get() = if (op is AnchorOp.Replace) 0 else 1
}

/**
 * Applies [ops] to [content], whose line ends are already `\n`. Every anchor is checked against the original lines
 * first, so one stale anchor refuses the whole batch; the edits then run bottom-up, so each keeps the line numbers
 * the model read.
 */
internal fun applyAnchors(
    content: String,
    ops: List<AnchorOp>,
): String {
    if (ops.isEmpty()) throw denied("`ops` is empty; pass at least one {op, anchor, content}")
    val lines = contentLines(content).toMutableList()
    val resolved = resolve(lines, ops).sortedWith(compareBy({ it.index }, { it.rank }))
    resolved.zipWithNext().firstOrNull { (a, b) -> a.index == b.index && a.rank == b.rank }?.let { (a, _) ->
        val op = if (a.op is AnchorOp.Replace) "replace" else "insert_after"
        throw denied("two `$op` ops target line ${a.index + 1}; merge them into one")
    }
    for (one in resolved.asReversed()) {
        val at = if (one.op is AnchorOp.Replace) one.index else one.index + 1
        if (one.op is AnchorOp.Replace) lines.removeAt(one.index)
        lines.addAll(at, contentLines(one.op.content))
    }
    val out = lines.joinToString("\n")
    return if (content.endsWith('\n') && lines.isNotEmpty()) "$out\n" else out
}

private fun resolve(
    lines: List<String>,
    ops: List<AnchorOp>,
): List<Resolved> {
    val stale = ArrayList<String>()
    val resolved = ArrayList<Resolved>()
    for (op in ops) {
        val (n, hash) = parseAnchor(op.anchor)
        val line = lines.getOrNull(n - 1)
        if (line != null && lineHash(line) == hash) {
            resolved += Resolved(n - 1, op)
        } else {
            stale += describeStale(lines, n, op.anchor)
        }
    }
    if (stale.isNotEmpty()) {
        throw denied(
            "stale anchor, nothing was changed; re-anchor from the fresh lines below:\n" + stale.joinToString("\n\n"),
        )
    }
    return resolved
}

/** The lines an op's content puts in: none for an empty content, and a final newline does not add an empty one. */
private fun contentLines(content: String): List<String> =
    if (content.isEmpty()) emptyList() else content.removeSuffix("\n").split('\n')

/** What the model needs to re-anchor a refused line: its fresh anchor and its neighbours, or the file's length. */
private fun describeStale(
    lines: List<String>,
    n: Int,
    anchor: String,
): String {
    val line = lines.getOrNull(n - 1) ?: return "$anchor: line $n is past the end of the file (${lines.size} lines)"
    val from = (n - 1 - NEIGHBOURS_BEFORE).coerceAtLeast(0)
    val to = minOf(n + NEIGHBOURS_AFTER, lines.size)
    val nearby = (from until to).filter { it != n - 1 }.map { renderAnchor(it + 1, lines[it]) }
    return "$anchor: line $n is now ${renderAnchor(n, line)}\nnearby:\n${nearby.joinToString("\n")}"
}
