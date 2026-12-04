package cox.tools

import cox.protocol.ArchivePut
import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.StoreException
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import cox.protocol.strField
import cox.protocol.stringOrNull
import cox.sandbox.ConfinedFiles
import cox.search.Grep
import cox.search.GrepLine
import cox.search.GrepQuery
import cox.search.SearchPatternException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

private const val NAME = "grep"
private const val PATTERN = "pattern"
private const val PATH = "path"
private const val GLOB = "glob"
private const val CONTEXT = "context"
private const val MAX_RESULTS = "max_results"
private const val MATCHES = "matches"

/** A runaway pattern on a big tree hands the model a pointer instead of an unbounded reply. */
private const val DEFAULT_MAX_RESULTS = 200

private const val DESCRIPTION =
    "Search file contents with a regular expression (ripgrep semantics: " +
        ".gitignore is honoured, hidden files are included). Returns `path:line:text` " +
        "per match, `path-line-text` for `context` lines, and a bare `--` between " +
        "non-contiguous groups. `glob` filters which files are searched (matched against " +
        "the basename or the full path). Past `max_results` matches the rest is archived " +
        "and a trailer line names the archive id."

private fun inputSchema(): JsonObject =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject(PATTERN) {
                put("type", "string")
                put("description", "Regular expression to search for; each line is matched on its own.")
            }
            putJsonObject(PATH) {
                put("type", "string")
                put(
                    "description",
                    "Directory or file to search, relative to a workspace root. Defaults to the root itself.",
                )
            }
            putJsonObject(GLOB) {
                put("type", "string")
                put("description", "Only search files whose name or path matches this glob (e.g. `*.rs`).")
            }
            putJsonObject(CONTEXT) {
                put("type", "integer")
                put("minimum", 0)
                put("description", "Lines of context to show before and after each match.")
            }
            putJsonObject(MAX_RESULTS) {
                put("type", "integer")
                put("minimum", 0)
                put(
                    "description",
                    "Stop after this many matches and archive the rest. Defaults to $DEFAULT_MAX_RESULTS.",
                )
            }
        }
        putJsonArray("required") { add(PATTERN) }
    }

private fun matches(count: Int): JsonObject = buildJsonObject { put(MATCHES, count) }

/**
 * `grep`: content search over the ignore-aware walk of `:search`. Past `max_results` matches the whole result is
 * archived before the model sees the shortened text, so the pointer it reads always leads somewhere.
 */
public class GrepTool(
    private val files: ConfinedFiles,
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

    override fun subject(input: JsonElement): String = input.stringOrNull(PATH) ?: "."

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        val pattern = input.strField(PATTERN)
        val path = input.optionalString(PATH) ?: "."
        val glob = input.optionalString(GLOB)
        val context = input.optionalCount(CONTEXT)
        val cap = input.optionalCount(MAX_RESULTS) ?: DEFAULT_MAX_RESULTS
        val roots = cx.workspace.roots
        val root = files.confine(roots, cx.workspace.cwd, path)
        val start = files.searchRoot(roots, root)
        val query =
            try {
                GrepQuery.compile(pattern, glob, context)
            } catch (failure: SearchPatternException) {
                return ToolOutput(text = failure.message.orEmpty(), isError = true)
            }
        val lines = Grep(SearchConfined(files, roots, root)).search(start, query)
        return report(lines, cap, root, cx)
    }

    private suspend fun report(
        lines: List<GrepLine>,
        cap: Int,
        root: String,
        cx: ToolCx,
    ): ToolOutput {
        val total = lines.count { it.isMatch }
        val text =
            when {
                total == 0 -> "no matches"
                total <= cap -> lines.joinToString("\n") { it.text }
                else -> truncated(lines, cap, total, archive(lines, root, cx))
            }
        return ToolOutput(text = text, isError = false, structured = matches(total))
    }

    private suspend fun archive(
        lines: List<GrepLine>,
        root: String,
        cx: ToolCx,
    ): String {
        val bytes = lines.joinToString("\n") { it.text }.encodeToByteArray()
        return try {
            cx.archive.put(ArchivePut(cx.session, cx.call, NAME, subject = root, bytes = bytes)).toString()
        } catch (_: StoreException) {
            throw ToolException(ToolError.Io)
        }
    }

    /** The first [cap] matches with the context and breaks that lead up to them, then the pointer to the rest. */
    private fun truncated(
        lines: List<GrepLine>,
        cap: Int,
        total: Int,
        archiveId: String,
    ): String {
        var shown = 0
        val kept =
            lines.takeWhile { line ->
                (shown < cap).also { if (it && line.isMatch) shown++ }
            }
        return kept.joinToString("\n") { it.text } + "\n… ${total - cap} more matches; archived as $archiveId"
    }
}
