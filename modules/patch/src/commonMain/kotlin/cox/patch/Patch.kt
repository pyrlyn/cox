package cox.patch

/** One line inside an update hunk. */
public sealed interface HunkLine {
    /** The line's text without its one-character prefix. */
    public val text: String

    /** Context: present before and after, printed with a leading space. */
    public data class Keep(
        override val text: String,
    ) : HunkLine

    /** Removed by the patch. */
    public data class Del(
        override val text: String,
    ) : HunkLine

    /** Added by the patch. */
    public data class Add(
        override val text: String,
    ) : HunkLine
}

/**
 * One `@@` block: the context path that locates it, then its lines.
 *
 * [context] holds the `@@` headers, outermost first. A bare `@@` is the empty string, so the list is never empty:
 * a hunk cannot exist without its marker. [eof] is set when the hunk ended with `*** End of File`, which anchors
 * it to the end of the file rather than to the first context match.
 */
public data class Hunk(
    val context: List<String>,
    val lines: List<HunkLine>,
    val eof: Boolean,
)

/** One file operation of a patch. */
public sealed interface FileOp {
    /** The file this operation reads from, which is also the key it is staged under. */
    public val path: String

    /** Create [path] with exactly [lines] (without the `+` prefix). */
    public data class Add(
        override val path: String,
        val lines: List<String>,
    ) : FileOp

    /** Remove [path]. */
    public data class Delete(
        override val path: String,
    ) : FileOp

    /** Rewrite [path] hunk by hunk, optionally renaming it to [moveTo]. */
    public data class Update(
        override val path: String,
        val moveTo: String?,
        val hunks: List<Hunk>,
    ) : FileOp
}

/** A whole `*** Begin Patch` ... `*** End Patch` document. */
public data class Patch(
    val ops: List<FileOp>,
) {
    /** How many files the patch removes; a caller escalates its risk past a threshold. */
    public val deletes: Int
        get() = ops.count { it is FileOp.Delete }

    /** Every path the patch writes: each op's path plus a move's target. */
    public val touchedPaths: List<String>
        get() = ops.flatMap { op -> listOfNotNull(op.path, (op as? FileOp.Update)?.moveTo) }

    /**
     * Prints the patch back to V4A text, the inverse of [V4a.parse]. Keeping the two halves a round trip is what
     * stops an echoed patch (a replay, a retry) from changing what gets applied.
     */
    public fun toText(): String = renderPatch(this)
}
