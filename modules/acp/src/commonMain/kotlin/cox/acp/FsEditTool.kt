package cox.acp

import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import cox.protocol.denied
import cox.protocol.stringOrNull
import kotlinx.serialization.json.JsonElement

/**
 * `edit` through `fs/read_text_file` and `fs/write_text_file`: an exact string replacement made here, on the text
 * the editor holds. There is no `apply_patch` beside it, because the client offers no patch call.
 */
internal class FsEditTool(
    private val link: ClientLink,
) : Tool {
    override val spec: ToolSpec =
        ToolSpec(
            name = "edit",
            description = "Exact string replacement in the editor buffer.",
            inputSchema =
                objectSchema(
                    listOf("path" to "string", "old" to "string", "new" to "string", "replace_all" to "boolean"),
                    listOf("path", "old", "new"),
                ),
            deferred = false,
            risk = Risk.WRITE,
            concurrency = Concurrency.EXCLUSIVE,
        )

    override fun subject(input: JsonElement): String = pathOf(input)

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        val (path, old) = checked(input)
        val new = input.stringOrNull("new").orEmpty()
        val all = input.flagField("replace_all")
        val abs = absolute(link.cwd, path)
        val content = readViaClient(link, abs).getOrElse { throw denied("edit read $abs failed: ${it.message}") }
        val matches = occurrences(content, old)
        val refusal =
            when {
                matches == 0 -> "edit $abs: old string not found"
                matches > 1 && !all -> "edit $abs: old string matches $matches times, pass replace_all"
                else -> null
            }
        if (refusal != null) return ToolOutput(refusal, isError = true)
        val updated = if (all) content.replace(old, new) else content.replaceFirst(old, new)
        val written = writeViaClient(link, abs, updated).exceptionOrNull()
        return if (written != null) {
            failed("edit write $abs", written)
        } else {
            val count = if (all) matches else 1
            ToolOutput("edited $abs ($count replacement${if (matches == 1 && !all) "" else "s"})", isError = false)
        }
    }

    private companion object {
        /** The path and the non-empty old string an edit needs. */
        fun checked(input: JsonElement): Pair<String, String> {
            val path = input.stringOrNull("path") ?: throw denied("edit needs a path")
            val old = input.stringOrNull("old").orEmpty()
            if (old.isEmpty()) throw denied("edit needs a non-empty old string")
            return path to old
        }

        /** How often [needle] occurs in [text] without overlapping, as the replacement counts them. */
        fun occurrences(
            text: String,
            needle: String,
        ): Int {
            var count = 0
            var at = text.indexOf(needle)
            while (at >= 0) {
                count++
                at = text.indexOf(needle, at + needle.length)
            }
            return count
        }
    }
}
