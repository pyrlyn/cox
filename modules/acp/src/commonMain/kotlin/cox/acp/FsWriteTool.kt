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

/** `write` through `fs/write_text_file`. */
internal class FsWriteTool(
    private val link: ClientLink,
) : Tool {
    override val spec: ToolSpec =
        ToolSpec(
            name = "write",
            description = "Writes a file through the editor buffer.",
            inputSchema = objectSchema(listOf("path" to "string", "content" to "string"), listOf("path", "content")),
            deferred = false,
            risk = Risk.WRITE,
            concurrency = Concurrency.EXCLUSIVE,
        )

    override fun subject(input: JsonElement): String = pathOf(input)

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        val path = input.stringOrNull("path") ?: throw denied("write needs a path")
        val content = input.stringOrNull("content").orEmpty()
        val abs = absolute(link.cwd, path)
        val written = writeViaClient(link, abs, content).exceptionOrNull()
        return if (written != null) {
            failed("write $abs", written)
        } else {
            ToolOutput("wrote $abs (${content.encodeToByteArray().size} bytes)", isError = false)
        }
    }
}
