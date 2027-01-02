package cox.core

import cox.protocol.ArchiveId

/** How much of one tool result a request carries: `context.tool_output_*`. */
internal data class VisibleLimits(
    val maxBytes: Int,
    val headLines: Int,
    val tailLines: Int,
)

/**
 * The part of a tool result the model sees. Only whole lines are left out, and a marker in their place names the
 * archive row that holds them, so `expand` reaches everything a cut removed.
 */
internal object VisibleText {
    // Two equal lines cost about as much as the count that would replace them.
    private const val MIN_RUN = 3
    private const val LINES_FOLDED = "repeated lines folded"
    private const val JSON_FOLDED = "JSON folded"
    private val DIAGNOSTIC_WORDS = listOf("error", "panicked", "failed", "warning:")
    private val DIGITS = Regex("[0-9]+")

    /**
     * [text], or its first and last lines around the marker when it is over the limit. Lines go from the tail first,
     * then from the head, until the rest fits. A text with no line short enough to show stays whole: what `expand`
     * answers is cut the same way, so nothing could bring such a line back.
     */
    fun of(
        text: String,
        id: ArchiveId,
        limits: VisibleLimits,
    ): String {
        val bytes = utf8Bytes(text)
        if (bytes <= limits.maxBytes) return text
        return Cut(lines(text), bytes, id, folded = null).within(limits) ?: text
    }

    /**
     * [of] after every run of equal lines became one line with a count, for command output. The archive keeps the
     * raw text, so a folded result names its row even when nothing else was cut.
     */
    fun folded(
        text: String,
        id: ArchiveId,
        limits: VisibleLimits,
    ): String {
        val raw = lines(text)
        val folded = fold(raw)
        if (folded.size == raw.size) return of(text, id, limits)
        val cut = Cut(folded, utf8Bytes(text), id, LINES_FOLDED)
        val whole = cut.compose(folded.size, 0)
        return if (utf8Bytes(whole) <= limits.maxBytes) whole else cut.within(limits) ?: text
    }

    /**
     * The JSON value [text] folded by [JsonFold] and then cut like any other lines, or null when it is not one or
     * the fold and the marker together are no shorter than it. With no line short enough to show, the fold stays whole.
     */
    fun json(
        text: String,
        id: ArchiveId,
        limits: VisibleLimits,
    ): String? {
        val folded = JsonFold.lines(text) ?: return null
        val bytes = utf8Bytes(text)
        val cut = Cut(folded, bytes, id, JSON_FOLDED)
        val whole = cut.compose(folded.size, 0)
        val size = utf8Bytes(whole)
        return when {
            size >= bytes -> null
            size <= limits.maxBytes -> whole
            else -> cut.within(limits) ?: whole
        }
    }

    /**
     * [lines] with each run of [MIN_RUN] or more that differ only in their digits folded into its first line and a
     * count. A diagnostic folds only with its exact repeats: its digits are what tells two of them apart.
     */
    fun fold(lines: List<String>): List<String> {
        val keys = lines.map(::foldKey)
        val out = ArrayList<String>()
        var at = 0
        while (at < lines.size) {
            var end = at + 1
            while (end < lines.size && keys[end] == keys[at]) end += 1
            val run = end - at
            if (run >= MIN_RUN) out += "${lines[at]} (×$run)" else out += lines.subList(at, end)
            at = end
        }
        return out
    }

    private fun foldKey(line: String): String {
        val diagnostic = DIAGNOSTIC_WORDS.any { line.contains(it, ignoreCase = true) }
        return if (diagnostic) line else line.replace(DIGITS, "#")
    }

    /** The lines of [text] as `expand` numbers them: a final newline starts no line, a `\r` before one is dropped. */
    fun lines(text: String): List<String> {
        val pieces = text.split('\n')
        val last = pieces.last()
        return pieces.dropLast(1).map { it.removeSuffix("\r") } + if (last.isEmpty()) emptyList() else listOf(last)
    }

    /** Cuts [lines] of a text of [bytes] bytes. [folded] says how they differ from the archive's, if they do. */
    private class Cut(
        private val lines: List<String>,
        private val bytes: Int,
        private val id: ArchiveId,
        private val folded: String?,
    ) {
        fun within(limits: VisibleLimits): String? {
            var head = limits.headLines.coerceAtMost(lines.size)
            var tail = limits.tailLines.coerceAtMost(lines.size - head)
            var out = compose(head, tail)
            while (utf8Bytes(out) > limits.maxBytes && head + tail > 0) {
                if (tail > 0) tail -= 1 else head -= 1
                out = compose(head, tail)
            }
            return out.takeIf { head + tail > 0 }
        }

        fun compose(
            head: Int,
            tail: Int,
        ): String = (lines.take(head) + marker(head, tail) + lines.takeLast(tail)).joinToString("\n")

        private fun marker(
            head: Int,
            tail: Int,
        ): String {
            val where =
                if (folded == null) "expand #$id lines ${head + 1}–${lines.size - tail}" else "$folded; expand #$id"
            return "[… ${kib(bytes.toLong())} KiB archived; $where]"
        }
    }
}
