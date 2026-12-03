package cox.tools

import cox.protocol.ArchiveId
import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.StoreException
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

private const val NAME = "expand"

private const val DESCRIPTION =
    "Retrieve archived tool output by archive id; " +
        "optionally select a 1-based inclusive line range (`lines`: \"START-END\")."

private const val RANGE_SEPARATOR = '-'

private fun inputSchema() =
    buildJsonObject {
        put("type", "object")
        putJsonArray("required") { add("id") }
        putJsonObject("properties") {
            putJsonObject("id") { put("type", "string") }
            putJsonObject("lines") { put("type", "string") }
        }
    }

/** A 1-based, inclusive range of line numbers. */
public data class LineRange(
    /** The first line, at least 1. */
    public val start: Long,
    /** The last line, not before [start]. */
    public val end: Long,
)

/** Parses `"START-END"` (1-based, inclusive); `null` when malformed or empty. */
public fun parseRange(raw: String): LineRange? {
    val start = raw.substringBefore(RANGE_SEPARATOR).trim().toLongOrNull()
    val end = raw.substringAfter(RANGE_SEPARATOR, "").trim().toLongOrNull()
    // Without a separator substringBefore returns the whole text, so the empty `end` above rejects it.
    return if (start == null || end == null) null else LineRange(start, end).takeIf { start > 0 && start <= end }
}

/** The whole text, or the numbered lines inside [range], each as `N<TAB>line`. */
public fun selectLines(
    text: String,
    range: LineRange?,
): String {
    if (range == null) return text
    return textLines(text)
        .withIndex()
        .filter { (index, _) -> index + 1L in range.start..range.end }
        .joinToString("\n") { (index, line) -> "${index + 1}\t$line" }
}

// A terminating newline ends the last line instead of starting an empty one, and only a CRLF pair loses its CR.
private fun textLines(text: String): List<String> {
    val pieces = text.split('\n')
    val lastIsEmpty = pieces.last().isEmpty()
    return pieces.dropLast(1).map { it.removeSuffix("\r") } + (if (lastIsEmpty) emptyList() else listOf(pieces.last()))
}

private fun archiveId(raw: String): ArchiveId =
    try {
        // The id is printed upper-case, but the archive accepted either case.
        ArchiveId(raw.uppercase())
    } catch (_: IllegalArgumentException) {
        throw denied("invalid archive id")
    }

/**
 * `expand`: retrieves archived tool output by id, with optional line bounds. The loop archives and truncates this
 * tool's output like any other, so an unbounded `expand` still yields a pointer, never an unbounded read.
 */
public class ExpandTool : Tool {
    override val spec: ToolSpec =
        ToolSpec(
            name = NAME,
            description = DESCRIPTION,
            inputSchema = inputSchema(),
            deferred = false,
            risk = Risk.READ_ONLY,
            concurrency = Concurrency.PARALLEL,
        )

    override fun subject(input: JsonElement): String = input.stringOrNull("id").orEmpty()

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        val id = archiveId(subject(input))
        val bytes =
            try {
                cx.archive.get(id)
            } catch (_: StoreException) {
                throw ToolException(ToolError.NotFound)
            }
        val range = input.stringOrNull("lines")?.let(::parseRange)
        // Invalid bytes become U+FFFD rather than a failure: the model wants the readable part of the output.
        return ToolOutput(text = selectLines(bytes.decodeToString(), range), isError = false)
    }
}
