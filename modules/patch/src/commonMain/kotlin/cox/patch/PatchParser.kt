package cox.patch

import cox.protocol.ToolError
import cox.protocol.ToolException

/** A malformed patch, carrying the 1-based source line so the model is told where, not just that it failed. */
internal fun badPatch(
    line: Int,
    why: String,
): ToolException = ToolException(ToolError.Denied("invalid patch at line $line: $why"))

/** A read position over the patch's lines. */
internal class Cursor(
    val lines: List<String>,
) {
    var pos: Int = 0

    fun peek(): String? = lines.getOrNull(pos)

    fun advance() {
        pos++
    }

    /** The 1-based number of the line under the cursor, for error messages. */
    val lineNumber: Int
        get() = pos + 1
}

/**
 * Parses V4A text. Errors are `ToolError.Denied`: every one is a message the model reads and retries against.
 */
internal class PatchParser(
    src: String,
) {
    // Split on `\n` only: a content line ending in `\r` must keep it through a print and parse pass, and the
    // trailing-whitespace match level absorbs a CRLF patch against an LF file.
    private val cursor = Cursor(src.split('\n'))

    fun parse(): Patch {
        skipLeadingBlank()
        if (cursor.peek()?.trimEnd() != BEGIN) throw badPatch(cursor.lineNumber, "expected `*** Begin Patch`")
        cursor.advance()
        val ops = readOps()
        rejectTrailingText()
        return Patch(ops)
    }

    // A trailing newline in the tool argument is not a syntax error, so blank lines before the marker are too.
    private fun skipLeadingBlank() {
        while (cursor.peek()?.isBlank() == true) cursor.advance()
    }

    private fun readOps(): List<FileOp> {
        val ops = mutableListOf<FileOp>()
        while (true) {
            val line =
                cursor.peek() ?: throw badPatch(cursor.lineNumber, "unterminated patch: expected `*** End Patch`")
            if (line.trimEnd() == END) {
                cursor.advance()
                return ops
            }
            ops += readOp(line)
        }
    }

    private fun readOp(line: String): FileOp =
        when {
            line.startsWith(ADD) -> readAdd(line.removePrefix(ADD))
            line.startsWith(DELETE) -> readDelete(line.removePrefix(DELETE))
            line.startsWith(UPDATE) -> readUpdate(line.removePrefix(UPDATE))
            else -> throw badPatch(cursor.lineNumber, "expected `*** Add/Delete/Update File:`")
        }

    private fun readAdd(path: String): FileOp {
        cursor.advance()
        val body = mutableListOf<String>()
        while (cursor.peek()?.startsWith('+') == true) {
            body += cursor.peek().orEmpty().substring(1)
            cursor.advance()
        }
        return FileOp.Add(path.trim(), body)
    }

    private fun readDelete(path: String): FileOp {
        cursor.advance()
        return FileOp.Delete(path.trim())
    }

    private fun readUpdate(path: String): FileOp {
        cursor.advance()
        val moveTo =
            cursor
                .peek()
                ?.takeIf { it.startsWith(MOVE) }
                ?.removePrefix(MOVE)
                ?.trim()
        if (moveTo != null) cursor.advance()
        val hunks = HunkParser(cursor).parseAll()
        return FileOp.Update(path.trim(), moveTo, hunks)
    }

    private fun rejectTrailingText() {
        val extra = cursor.lines.drop(cursor.pos).indexOfFirst { it.isNotBlank() }
        if (extra >= 0) throw badPatch(cursor.pos + extra + 1, "trailing text after `*** End Patch`")
    }
}

/** Reads consecutive `@@` blocks starting at the cursor. */
internal class HunkParser(
    private val cursor: Cursor,
) {
    fun parseAll(): List<Hunk> {
        // Reported at the line where the hunks should have started, not where the scan stopped.
        val start = cursor.lineNumber
        val hunks = mutableListOf<Hunk>()
        while (cursor.peek()?.startsWith(HUNK_MARK) == true) hunks += parseOne()
        if (hunks.isEmpty()) throw badPatch(start, "`*** Update File` with no `@@` hunk")
        return hunks
    }

    private fun parseOne(): Hunk {
        val context = mutableListOf<String>()
        while (cursor.peek()?.startsWith(HUNK_MARK) == true) {
            context +=
                cursor
                    .peek()
                    .orEmpty()
                    .removePrefix(HUNK_MARK)
                    .removePrefix(" ")
            cursor.advance()
        }
        val body = mutableListOf<HunkLine>()
        var eof = false
        while (!eof) {
            val line = cursor.peek()
            if (line == null || endsHunk(line)) break
            eof = line.trimEnd() == EOF
            if (!eof) body += hunkLine(line)
            cursor.advance()
        }
        if (body.isEmpty()) throw badPatch(cursor.lineNumber, "empty `@@` hunk")
        return Hunk(context, body, eof)
    }

    private fun endsHunk(line: String): Boolean =
        line.trimEnd() != EOF && (line.startsWith(HUNK_MARK) || line.startsWith("*** ") || line.trimEnd() == END)

    // An entirely empty line is a context line whose emitter dropped the trailing space; treating it as a syntax
    // error would reject patches every real model produces.
    private fun hunkLine(line: String): HunkLine =
        when (line.firstOrNull()) {
            '-' -> HunkLine.Del(line.substring(1))
            '+' -> HunkLine.Add(line.substring(1))
            ' ' -> HunkLine.Keep(line.substring(1))
            null -> HunkLine.Keep("")
            else -> throw badPatch(cursor.lineNumber, "hunk line must start with ` `, `-` or `+`")
        }
}
