package cox.tools

import cox.protocol.Concurrency
import cox.protocol.Images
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
import cox.syntax.Outlines
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

private const val NAME = "read"
private const val PATH = "path"
private const val LINES = "lines"
private const val MODE = "mode"
private const val SYMBOL = "symbol"
private const val ANCHORS = "anchors"
private const val OUTLINE = "outline"

/** How many leading bytes are searched for a NUL to call a file binary. */
private const val BINARY_SNIFF_BYTES = 8 * 1024

private const val DESCRIPTION =
    "Reads a file as `line<TAB>content` text, or a structural outline. " +
        "Default (mode \"text\", no `lines`) returns the whole file with line-number " +
        "prefixes and always reports the file's total line count. Pass `lines: \"a-b\"` " +
        "(1-based, inclusive) to read only that range once you know what you need — from " +
        "a prior `grep` hit or an `outline` result — instead of paying for the whole " +
        "file. Pass `mode: \"outline\"` for the file's top-level " +
        "functions/types/classes/impls (tree-sitter for .rs/.ts/.tsx/.py/.go; markdown " +
        "headings or definition-keyword lines for everything else). The outline is " +
        "`start-end: signature`; pass `lines` as that `start-end`. Use outline first on " +
        "any file you have not read yet, especially a large one, then follow up with " +
        "`lines` on the range that actually matters. Pass `symbol: \"Foo::bar\"` (a " +
        "function, method, type or class name; a bare `bar` also finds methods) to get " +
        "just that definition's lines; several matches are listed with their line ranges " +
        "instead. A PNG, JPEG, GIF or WebP file (up to 3.75 MB) comes back as the " +
        "image itself, which you can see; `lines` and `mode` do not apply to it. Pass " +
        "`anchors: true` to prefix each text line with `N:abc→` instead of `N<TAB>`; " +
        "`edit` takes those anchors in `ops`. Refuses other binary files."

// The archive generated this schema from its input type (schemars, JSON Schema 2020-12); the model is shown the same.
private fun inputSchema(): JsonObject =
    buildJsonObject {
        put("\$schema", "https://json-schema.org/draft/2020-12/schema")
        putJsonObject("properties") {
            putJsonObject(ANCHORS) {
                optional(
                    "boolean",
                    "Prefix each text line with a content-hash anchor `N:abc→` that `edit` accepts in `ops`, " +
                        "instead of `N<TAB>`.",
                )
            }
            putJsonObject(LINES) {
                optional(
                    "string",
                    "Optional 1-based inclusive line range, e.g. `\"120-180\"`. Omitted reads the whole file.",
                )
            }
            putJsonObject(MODE) {
                optional(
                    "string",
                    "`\"text\"` (default) for line-numbered content, or `\"outline\"` for a short signature listing.",
                )
            }
            putJsonObject(PATH) {
                put("description", "Path to read, relative to the session `cwd` or absolute within a workspace root.")
                put("type", "string")
            }
            putJsonObject(SYMBOL) {
                optional(
                    "string",
                    "Name of one definition to read, e.g. `\"Foo::bar\"` or `\"parse\"` (`.` also separates). " +
                        "Returns just that definition's lines; overrides `lines` and `mode`. " +
                        "Needs a .rs/.ts/.tsx/.py/.go file.",
                )
            }
        }
        putJsonArray("required") { add(PATH) }
        put("title", "ReadInput")
        put("type", "object")
    }

private fun JsonObjectBuilder.optional(
    type: String,
    description: String,
) {
    put("default", JsonNull)
    put("description", description)
    putJsonArray("type") {
        add(type)
        add("null")
    }
}

/** What a `read` call asks for, past its path. */
internal data class ReadRequest(
    val lines: String? = null,
    val mode: String? = null,
    val symbol: String? = null,
    val anchors: Boolean = false,
) {
    /** Whether the call asked for a part or a shape of the file, which an image has neither of. */
    val narrows: Boolean get() = lines != null || mode != null || symbol != null

    val outline: Boolean get() = mode == OUTLINE

    companion object {
        fun parse(input: JsonElement): ReadRequest =
            ReadRequest(
                lines = optionalString(input, LINES),
                mode = optionalString(input, MODE),
                symbol = optionalString(input, SYMBOL),
                anchors = optionalBoolean(input, ANCHORS) ?: false,
            )

        // An absent member and JSON `null` both mean "not given"; any other type is refused.
        private fun optionalString(
            input: JsonElement,
            name: String,
        ): String? {
            val value = input.field(name)
            if (value == null || value is JsonNull) return null
            return input.stringOrNull(name) ?: throw denied("invalid input: \"$name\" must be a string")
        }

        private fun optionalBoolean(
            input: JsonElement,
            name: String,
        ): Boolean? {
            val value = input.field(name)
            if (value == null || value is JsonNull) return null
            val primitive = value as? JsonPrimitive
            return primitive?.takeIf { !it.isString }?.booleanOrNull
                ?: throw denied("invalid input: \"$name\" must be a boolean")
        }
    }
}

/**
 * `read`: a file inside the workspace as numbered lines, a range of them, an outline, one definition by name, or an
 * image the model can see. Outlines and definitions come from [outlines], which falls back to keyword lines where it
 * has no parser.
 */
public class ReadTool(
    private val files: ConfinedFiles,
    private val outlines: Outlines,
) : Tool {
    override val spec: ToolSpec =
        ToolSpec(
            name = NAME,
            description = DESCRIPTION,
            inputSchema = inputSchema(),
            deferred = false,
            risk = Risk.READ_ONLY,
            concurrency = Concurrency.PARALLEL,
        )

    override fun subject(input: JsonElement): String = input.stringOrNull(PATH).orEmpty()

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        val path = input.strField(PATH)
        val request = ReadRequest.parse(input)
        val workspace = cx.workspace
        return readAt(workspace.roots, files.confine(workspace.roots, workspace.cwd, path), request)
    }

    // Everything after the path check, apart from it so a test can swap the path for a symlink between the two.
    internal suspend fun readAt(
        roots: List<String>,
        path: String,
        request: ReadRequest,
    ): ToolOutput {
        val bytes = files.read(roots, path)
        // Before the NUL check: every image format carries NUL bytes.
        Images.sniff(bytes)?.let { return readImage(it, bytes, request) }
        if ((0 until minOf(bytes.size, BINARY_SNIFF_BYTES)).any { bytes[it] == 0.toByte() }) {
            throw ToolException(ToolError.Binary)
        }
        val content = bytes.decodeToString()
        val total = textLines(content).size
        val text =
            when {
                // The definition's span goes through the ordinary ranged read: the same cap and footer as `lines`.
                request.symbol != null -> {
                    renderText(content, total, symbolRange(outlines, path, content, request.symbol), request.anchors)
                }

                request.outline -> {
                    cap("${outlines.outline(path, content)}\n\n[outline of $total lines total]")
                }

                else -> {
                    renderText(content, total, request.lines, request.anchors)
                }
            }
        return ToolOutput(text = text, isError = false, structured = buildJsonObject { put(LINES, total) })
    }
}
