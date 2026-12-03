package cox.patch

internal const val BEGIN: String = "*** Begin Patch"
internal const val END: String = "*** End Patch"
internal const val ADD: String = "*** Add File: "
internal const val DELETE: String = "*** Delete File: "
internal const val UPDATE: String = "*** Update File: "
internal const val MOVE: String = "*** Move to: "
internal const val EOF: String = "*** End of File"
internal const val HUNK_MARK: String = "@@"

/** No trailing newline after `*** End Patch`, so the text compares equal to what a model writes in a tool argument. */
internal fun renderPatch(patch: Patch): String {
    val out = mutableListOf(BEGIN)
    for (op in patch.ops) {
        when (op) {
            is FileOp.Add -> {
                out += ADD + op.path
                op.lines.mapTo(out) { "+$it" }
            }

            is FileOp.Delete -> {
                out += DELETE + op.path
            }

            is FileOp.Update -> {
                renderUpdate(op, out)
            }
        }
    }
    out += END
    return out.joinToString("\n")
}

private fun renderUpdate(
    op: FileOp.Update,
    out: MutableList<String>,
) {
    out += UPDATE + op.path
    op.moveTo?.let { out += MOVE + it }
    for (hunk in op.hunks) {
        hunk.context.mapTo(out) { if (it.isEmpty()) HUNK_MARK else "$HUNK_MARK $it" }
        hunk.lines.mapTo(out) { line ->
            when (line) {
                is HunkLine.Keep -> " ${line.text}"
                is HunkLine.Del -> "-${line.text}"
                is HunkLine.Add -> "+${line.text}"
            }
        }
        if (hunk.eof) out += EOF
    }
}
