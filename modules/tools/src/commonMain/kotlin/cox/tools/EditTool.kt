package cox.tools

import cox.patch.unifiedDiff
import cox.protocol.Concurrency
import cox.protocol.Diff
import cox.protocol.Risk
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import cox.protocol.denied
import cox.protocol.field
import cox.protocol.strField
import cox.protocol.stringOrNull
import cox.sandbox.ConfinedFiles
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

private const val NAME = "edit"
private const val PATH = "path"
private const val OLD = "old"
private const val NEW = "new"
private const val REPLACE_ALL = "replace_all"
private const val OPS = "ops"
private const val CRLF = "\r\n"

private const val DESCRIPTION =
    "Replace text in a file: finds `old` and replaces it with `new`. " +
        "`old` must match exactly once (or, if no exact match exists, once after " +
        "collapsing runs of spaces/tabs and trimming line ends on both sides) unless " +
        "`replace_all` is set, in which case every match is replaced. Errors this tool " +
        "may return: `path {path} escapes workspace root {root}` (path outside the " +
        "workspace), `not found` (the file itself does not exist), `binary file` (the " +
        "file is not valid UTF-8 text), `ambiguous match: N candidates` (with the " +
        "matching line numbers — narrow `old` to make it unique), `denied: old_string " +
        "not found. Closest lines:\n<line>: <text>` (no match even with the whitespace " +
        "fallback — the closest lines are shown for reference), `io error`. " +
        "Instead of `old`/`new` you may pass `ops`, a batch of `{op: \"replace\" | " +
        "\"insert_after\", anchor, content}` that name lines by the anchors `read` prints " +
        "with `anchors: true` (an indent-only change keeps an anchor valid). If any anchor " +
        "is stale the whole batch is rejected with `denied: stale anchor` and the fresh " +
        "anchors; otherwise the ops apply together against the line numbers you read."

private fun inputSchema(): JsonObject =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject(PATH) {
                put("type", "string")
                put("description", "File to edit, relative to the workspace root.")
            }
            putJsonObject(OLD) {
                put("type", "string")
                put("description", "Exact text to find and replace.")
            }
            putJsonObject(NEW) {
                put("type", "string")
                put("description", "Text to replace it with.")
            }
            putJsonObject(REPLACE_ALL) {
                put("type", "boolean")
                put("description", "Replace every match instead of requiring exactly one.")
                put("default", false)
            }
            putJsonObject(OPS) {
                put("type", "array")
                put(
                    "description",
                    "Anchored edits instead of `old`/`new`: each names a line by the `N:abc` anchor `read` prints " +
                        "with `anchors: true`.",
                )
                put("items", opSchema())
            }
        }
        putJsonArray("required") { add(PATH) }
    }

private fun opSchema(): JsonObject =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("op") {
                put("type", "string")
                putJsonArray("enum") {
                    add("replace")
                    add("insert_after")
                }
            }
            putJsonObject("anchor") {
                put("type", "string")
                put("description", "e.g. `12:abc`.")
            }
            putJsonObject("content") {
                put("type", "string")
                put(
                    "description",
                    "Lines to put in place of the anchored line, or after it. Empty with `replace` deletes the line.",
                )
            }
        }
        putJsonArray("required") {
            add("op")
            add("anchor")
            add("content")
        }
    }

/** One `edit` call: the text-matching form or an anchored batch. Mixing them would leave unclear which one wins. */
internal sealed interface EditMode {
    /** Find [old] and put [new] in its place. */
    data class Text(
        val old: String,
        val new: String,
        val replaceAll: Boolean,
    ) : EditMode

    /** Lines named by the anchors `read` prints. */
    data class Anchored(
        val ops: List<AnchorOp>,
    ) : EditMode

    companion object {
        fun parse(input: JsonElement): EditMode {
            val ops = input.field(OPS) ?: return Text(input.strField(OLD), input.strField(NEW), replaceAll(input))
            if (listOf(OLD, NEW, REPLACE_ALL).any { input.field(it) != null }) {
                throw denied("pass either `ops` or `old`/`new`, not both")
            }
            return Anchored(parseOps(ops))
        }

        // Lenient on purpose: anything but `true` keeps the safer single-match rule.
        private fun replaceAll(input: JsonElement): Boolean =
            (input.field(REPLACE_ALL) as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: false
    }
}

/**
 * `edit`: changes part of a file, by exact text with a whitespace-blind fallback or by line anchors. What the file
 * held is archived before it is written, and the write is atomic, so a crash never leaves half an edit.
 */
public class EditTool(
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
        val mode = EditMode.parse(input)
        val workspace = cx.workspace
        return editAt(files.confine(workspace.writableRoots, workspace.cwd, path), mode, cx)
    }

    // Everything after the path check, apart from it so a test can swap the path for a symlink between the two.
    internal suspend fun editAt(
        path: String,
        mode: EditMode,
        cx: ToolCx,
    ): ToolOutput {
        val roots = cx.workspace.writableRoots
        val raw = files.read(roots, path)
        if (raw.contains(0.toByte())) throw ToolException(ToolError.Binary)
        val original = raw.utf8OrNull() ?: throw ToolException(ToolError.Binary)
        // Matched and spliced with `\n` ends; a CRLF file gets its ends back afterwards.
        val crlf = CRLF in original
        val work = if (crlf) original.replace(CRLF, "\n") else original
        val changed =
            when (mode) {
                is EditMode.Text -> replaceText(work, mode.old, mode.new, mode.replaceAll)
                is EditMode.Anchored -> applyAnchors(work, mode.ops)
            }
        val result = if (crlf) changed.replace("\n", CRLF) else changed
        cx.archivePreImage(NAME, path, raw)
        files.write(roots, path, result.encodeToByteArray())
        return ToolOutput(
            text = "edited $path",
            isError = false,
            diff = Diff(path, unifiedDiff(original, result, path, path)),
        )
    }
}
