package cox.tools

import cox.protocol.Images
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.ToolOutput
import cox.protocol.formatDecimal

/**
 * The most bytes one `read` returns. The core archives and truncates every output losslessly later; this only keeps
 * one huge file from swelling a single call before that runs, and for a caller outside a session (`cox mcp`, ACP) it
 * is the only limit. About 8,000 tokens, so one unranged read of a big file does not fill the context by itself.
 */
internal const val VISIBLE_CAP_BYTES: Int = 32 * 1024

/** How many lines the trailer of a cut read offers to go on with. */
private const val NEXT_LINES = 400

private const val KIB = 1024.0
private const val UTF8_CONTINUATION_MASK = 0xC0
private const val UTF8_CONTINUATION = 0x80

/**
 * [content] as `n<TAB>line` rows (or anchored rows) for the range [lines] names, or the whole file, with a footer that
 * always gives the file's length. Rows over the cap are left out, and the footer then names the range to go on with.
 */
internal fun renderText(
    content: String,
    total: Int,
    lines: String?,
    anchors: Boolean,
): String {
    if (total == 0) return "(empty file, 0 lines)"
    val (start, end) = lines?.let { parseRange(it, total) } ?: (1 to total)
    val body =
        textLines(content)
            .subList(start - 1, end)
            .mapIndexed { offset, line ->
                val n = start + offset
                if (anchors) renderAnchor(n, line) else "$n\t$line"
            }.joinToString("\n")
    val cut = capped(body)
    val footer =
        when {
            cut != null -> continuing(cut, start, end, total)
            start == 1 && end == total -> "[$total lines total]"
            else -> "[showing lines $start-$end of $total total]"
        }
    return "${cut?.text ?: body}\n\n$footer"
}

/** The trailer of the rows left of `start-end`: which ones they are, and the `lines` value that reads on from there. */
private fun continuing(
    cut: Cut,
    start: Int,
    end: Int,
    total: Int,
): String {
    val last = start + cut.text.count { it == '\n' }
    val shown = "[... truncated at $VISIBLE_CAP_BYTES bytes, lines $start-$last of $total shown"
    val partly = if (cut.insideLine) ", line $last in part" else ""
    return if (last == end) "$shown$partly]" else "$shown$partly; continue with `lines: \"${next(last, end)}\"`]"
}

private fun next(
    last: Int,
    end: Int,
): String = "${last + 1}-${minOf(last + NEXT_LINES, end)}"

/**
 * A 1-based inclusive `a-b` range clamped into the file. Anything else, or an inverted or zero range, is `null` and the
 * whole file is read: a malformed `lines` should not cost the model a failed round trip.
 */
private fun parseRange(
    spec: String,
    total: Int,
): Pair<Int, Int>? {
    if ('-' !in spec) return null
    val start = spec.substringBefore('-').trim().toULongOrNull()
    val end = spec.substringAfter('-').trim().toULongOrNull()
    val usable = start != null && end != null && start > 0u && end > 0u && start <= end
    return if (usable) clamp(start, total) to clamp(end, total) else null
}

private fun clamp(
    line: ULong,
    total: Int,
): Int = minOf(line, total.toULong()).toInt().coerceAtLeast(1)

/** [text] cut by [capped] with a trailer that says how to read the rest, or as it is when it fits. */
internal fun cap(text: String): String {
    val kept = capped(text)?.text ?: return text
    return "$kept\n\n[... truncated at $VISIBLE_CAP_BYTES bytes; re-read with a narrower `lines=` range for the rest]"
}

/** What is left of a text over the cap. [insideLine]: its one line is longer than the cap and ends in the middle. */
private class Cut(
    val text: String,
    val insideLine: Boolean,
)

/** [text] up to the last whole line inside [VISIBLE_CAP_BYTES], or null when all of it fits. */
private fun capped(text: String): Cut? {
    val bytes = text.encodeToByteArray()
    if (bytes.size <= VISIBLE_CAP_BYTES) return null
    var boundary = VISIBLE_CAP_BYTES
    while (boundary > 0 && bytes[boundary].toInt() and UTF8_CONTINUATION_MASK == UTF8_CONTINUATION) boundary--
    val newline = (boundary downTo 0).firstOrNull { bytes[it] == '\n'.code.toByte() }
    return Cut(bytes.decodeToString(0, newline ?: boundary), insideLine = newline == null)
}

/**
 * An image comes back as one line for the transcript and the bytes in the structured payload, which the core passes
 * to the model. The size is checked first, so an image over the cap costs no base64 copy.
 */
internal fun readImage(
    mediaType: String,
    bytes: ByteArray,
    request: ReadRequest,
): ToolOutput {
    if (bytes.size > Images.MAX_BYTES) {
        throw ToolException(ToolError.TooLarge(bytes.size.toLong(), Images.MAX_BYTES.toLong()))
    }
    val note = if (request.narrows) " (`lines`, `mode` and `symbol` do not apply to images)" else ""
    return ToolOutput(
        text = "$mediaType, ${humanSize(bytes.size)}$note",
        isError = false,
        structured = Images.toStructured(mediaType, bytes),
    )
}

/** `16 B`, `48.2 KiB`, `3.5 MiB`: short enough for the one image line. */
private fun humanSize(bytes: Int): String =
    when {
        bytes < KIB -> "$bytes B"
        bytes < KIB * KIB -> "${oneDecimal(bytes / KIB)} KiB"
        else -> "${oneDecimal(bytes / (KIB * KIB))} MiB"
    }

private fun oneDecimal(value: Double): String = formatDecimal(value, 1)
