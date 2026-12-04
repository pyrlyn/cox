package cox.tools

import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import cox.protocol.denied
import cox.protocol.strField
import cox.protocol.stringOrNull
import cox.sandbox.ConfinedFiles
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

private const val NAME = "write"
private const val PATH = "path"
private const val CONTENT = "content"

/** An existing file with more lines than this is a target for an edit, not for a rewrite. */
private const val MAX_REWRITE_LINES = 200

private const val DESCRIPTION =
    "Create a new file, or fully overwrite a small existing one, at `path` with `content`. " +
        "Parent directories are created as needed and the write is atomic. " +
        "Refuses to overwrite an existing file with more than $MAX_REWRITE_LINES lines: " +
        "returns `denied: file has <N> lines; use edit or apply_patch` — " +
        "use `edit` for a targeted change to a large file. " +
        "Other errors this tool may return: " +
        "`path {path} escapes workspace root {root}` (path outside the workspace), " +
        "`binary file` (the existing file at `path` is not valid UTF-8 text), `io error`."

private fun inputSchema(): JsonObject =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject(PATH) {
                put("type", "string")
                put("description", "File to write, relative to the workspace root.")
            }
            putJsonObject(CONTENT) {
                put("type", "string")
                put("description", "The full file content to write.")
            }
        }
        putJsonArray("required") {
            add(PATH)
            add(CONTENT)
        }
    }

/**
 * `write`: creates a file, or replaces a small one whole. It is not an edit tool on purpose: rewriting a long file
 * hides the change inside the rewrite, so a file over [MAX_REWRITE_LINES] lines is refused with a pointer to the
 * tools that change a part. What the file held before is archived first, so the write can be undone.
 */
public class WriteTool(
    private val files: ConfinedFiles,
) : Tool {
    override val spec: ToolSpec =
        ToolSpec(
            name = NAME,
            description = DESCRIPTION,
            inputSchema = inputSchema(),
            deferred = false,
            risk = Risk.WRITE,
            concurrency = Concurrency.PARALLEL,
        )

    override fun subject(input: JsonElement): String = input.stringOrNull(PATH).orEmpty()

    override fun touches(input: JsonElement): List<String> = listOf(subject(input))

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        val path = input.strField(PATH)
        val content = input.strField(CONTENT)
        val workspace = cx.workspace
        return writeAt(files.confine(workspace.writableRoots, workspace.cwd, path), content, cx)
    }

    // Everything after the path check, apart from it so a test can swap the path for a symlink between the two.
    internal suspend fun writeAt(
        path: String,
        content: String,
        cx: ToolCx,
    ): ToolOutput {
        val roots = cx.workspace.writableRoots
        cx.archivePreImage(NAME, path, previous(roots, path))
        val bytes = content.encodeToByteArray()
        files.write(roots, path, bytes)
        return ToolOutput(text = "wrote $path (${bytes.size} bytes)", isError = false)
    }

    private suspend fun previous(
        roots: List<String>,
        path: String,
    ): ByteArray {
        val bytes =
            try {
                files.read(roots, path)
            } catch (failure: ToolException) {
                // A file that cannot be read is treated as new and has no earlier content, but a path that now
                // leads outside the roots was swapped after the check and is refused, not written.
                if (failure.error is ToolError.Confined) throw failure
                return ByteArray(0)
            }
        refuseUnlessSmallText(bytes)
        return bytes
    }

    private fun refuseUnlessSmallText(bytes: ByteArray) {
        val text = bytes.utf8OrNull() ?: throw ToolException(ToolError.Binary)
        val lines = textLines(text).size
        if (lines > MAX_REWRITE_LINES) throw denied("file has $lines lines; use edit or apply_patch")
    }
}
