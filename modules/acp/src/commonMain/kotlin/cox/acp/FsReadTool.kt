package cox.acp

import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import cox.protocol.denied
import cox.protocol.stringOrNull
import cox.tools.textLines
import kotlinx.serialization.json.JsonElement

/**
 * `read` through `fs/read_text_file`. `mode = "outline"` fetches the text and outlines it by keyword, the grade cox
 * itself falls back to where it has no grammar: the tree-sitter outline needs the machine's parser, which a tool
 * served by the editor does not have.
 */
internal class FsReadTool(
    private val link: ClientLink,
) : Tool {
    override val spec: ToolSpec =
        ToolSpec(
            name = "read",
            description = "Reads a file from the editor buffer. Same contract as the local read tool.",
            inputSchema =
                objectSchema(
                    listOf("path" to "string", "lines" to "string", "mode" to "string"),
                    listOf("path"),
                ),
            deferred = false,
            risk = Risk.READ_ONLY,
            concurrency = Concurrency.PARALLEL,
        )

    override fun subject(input: JsonElement): String = pathOf(input)

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        val path = input.stringOrNull("path") ?: throw denied("read needs a path")
        val outline = input.stringOrNull("mode") == OUTLINE
        val window = input.stringOrNull("lines")?.let(::parseLines)
        val abs = absolute(link.cwd, path)
        // An outline fetches wide (capped) and outlines here; a ranged or whole read passes the window to the client.
        val (line, limit) = if (outline) 1 to OUTLINE_CAP else (window?.first to window?.second)
        val content =
            readViaClient(link, abs, line, limit).getOrElse { throw denied("read $abs failed: ${it.message}") }
        if (outline) {
            return ToolOutput(
                "${keywordOutline(abs, content)}\n[outline of $abs via the editor buffer]",
                isError = false,
            )
        }
        val first = line ?: 1
        val numbered = textLines(content).withIndex().joinToString("") { (i, text) -> "${first + i}\t$text\n" }
        return ToolOutput(numbered, isError = false)
    }

    private companion object {
        const val OUTLINE = "outline"
        const val OUTLINE_CAP = 5000
        val KEYWORDS = listOf("fn ", "def ", "class ", "func ", "pub ", "export ", "#")

        /** The first line and the line count `lines = "a-b"` names. */
        fun parseLines(range: String): Pair<Int, Int> {
            val bad = denied("bad lines range \"$range\", want \"a-b\"")
            val start =
                range
                    .substringBefore('-')
                    .trim()
                    .toIntOrNull()
                    ?.takeIf { it > 0 }
            val end = range.substringAfter('-', "").trim().toIntOrNull()
            if (start == null || end == null || end < start) throw bad
            return start to end - start + 1
        }

        /** Every line that starts like a definition, numbered; the fallback outline where no grammar is shipped. */
        fun keywordOutline(
            path: String,
            content: String,
        ): String {
            val items =
                textLines(content).withIndex().mapNotNull { (n, line) ->
                    val trimmed = line.trimStart()
                    if (KEYWORDS.any { trimmed.startsWith(it) }) "${n + 1}: $trimmed" else null
                }
            return if (items.isEmpty()) "$path: (no outline items found)" else items.joinToString("\n")
        }
    }
}
