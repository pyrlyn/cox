package cox.tools

import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import cox.protocol.strField
import cox.protocol.stringOrNull
import cox.sandbox.ConfinedFiles
import cox.search.Candidate
import cox.search.FileFinder
import cox.search.SearchPatternException
import cox.search.rankByQuery
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

private const val NAME = "glob"
private const val PATTERN = "pattern"
private const val PATH = "path"
private const val QUERY = "query"
private const val LIMIT = "limit"
private const val FILES = "files"
private const val NO_FILES = "no files matched"

/** Keeps a bare `**` on a large tree from returning every file; the caller raises it deliberately. */
private const val DEFAULT_LIMIT = 100

private const val DESCRIPTION =
    "Find files by glob pattern (.gitignore honoured, hidden files " +
        "included). Returns one path per line, most recently modified first. " +
        "`query` re-ranks the matches by fuzzy relevance instead of mtime. " +
        "Past `limit` paths the list is truncated with a count of the rest."

private fun inputSchema(): JsonObject =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject(PATTERN) {
                put("type", "string")
                put("description", "Glob matched against each file's path and basename (e.g. `**/*.rs`).")
            }
            putJsonObject(PATH) {
                put("type", "string")
                put("description", "Directory to search, relative to a workspace root. Defaults to the root itself.")
            }
            putJsonObject(QUERY) {
                put("type", "string")
                put("description", "Fuzzy-rank the matched paths by this query instead of by mtime.")
            }
            putJsonObject(LIMIT) {
                put("type", "integer")
                put("minimum", 0)
                put("description", "Maximum paths to return. Defaults to $DEFAULT_LIMIT.")
            }
        }
        putJsonArray("required") { add(PATTERN) }
    }

private fun fileCount(count: Int): JsonObject = buildJsonObject { put(FILES, count) }

/** `glob`: files found by name over the ignore-aware walk of `:search`, newest first or ranked by a fuzzy query. */
public class GlobTool(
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

    override fun subject(input: JsonElement): String = input.stringOrNull(PATTERN) ?: "*"

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        val pattern = input.strField(PATTERN)
        val path = input.optionalString(PATH) ?: "."
        val query = input.optionalString(QUERY)?.takeIf { it.isNotEmpty() }
        val limit = input.optionalCount(LIMIT) ?: DEFAULT_LIMIT
        val roots = cx.workspace.roots
        val root = files.confine(roots, cx.workspace.cwd, path)
        val start = files.searchRoot(roots, root)
        val found =
            try {
                FileFinder(SearchConfined(files, roots, root)).find(start, pattern)
            } catch (failure: SearchPatternException) {
                return ToolOutput(text = failure.message.orEmpty(), isError = true)
            }
        // Ranked by the query, or newest first so the files this session has been editing lead; a sort is stable,
        // so equal times keep the walk's path order.
        val ordered = if (query == null) found.sortedByDescending { it.modifiedNanos } else rankByQuery(found, query)
        return ToolOutput(text = listing(ordered, limit), isError = false, structured = fileCount(ordered.size))
    }

    private fun listing(
        ordered: List<Candidate>,
        limit: Int,
    ): String {
        val shown = ordered.take(limit)
        val text = shown.joinToString("\n") { it.display }
        // Unlike grep, the rest are names a larger limit shows again, so a count is enough and nothing is archived.
        return when {
            ordered.isEmpty() -> NO_FILES
            ordered.size > shown.size -> "$text\n… ${ordered.size - shown.size} more (raise `limit`)"
            else -> text
        }
    }
}
