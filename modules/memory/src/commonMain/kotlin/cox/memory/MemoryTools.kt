package cox.memory

import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.StoreException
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
import cox.store.MemoryEntry
import cox.store.SqliteStore
import cox.store.memorySearchTouching
import cox.store.memorySetFiles
import cox.store.memoryUpsert
import kotlinx.io.IOException
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

private const val DEFAULT_KIND = "fact"
private const val DEFAULT_LIMIT = 5L
private const val MAX_LIMIT = 10L

// A description taken from the body is its first words, short enough for one index line.
private const val DESCRIPTION_CHARS = 160

private fun schema(
    required: List<String>,
    properties: Map<String, Pair<String, String>>,
): JsonElement =
    buildJsonObject {
        put("type", "object")
        putJsonArray("required") { required.forEach { add(it) } }
        putJsonObject("properties") {
            properties.forEach { (name, shape) ->
                putJsonObject(name) {
                    put("type", shape.first)
                    put("description", shape.second)
                }
            }
        }
    }

private val NAME_PROPERTY = "name" to ("string" to "Fact slug ([a-z0-9-]), the file stem.")

private fun validName(input: JsonElement): String {
    val name = input.strField("name")
    if (!isValidName(name)) throw denied("invalid memory name \"$name\": use [a-z0-9-]")
    return name
}

/** `memory_save`: keeps one durable project fact as a file, an index line and the store's search row. */
public class MemorySaveTool(
    private val store: SqliteStore,
    private val home: MemoryHome,
    private val files: ConfinedFiles,
) : Tool {
    override val spec: ToolSpec =
        ToolSpec(
            name = "memory_save",
            description =
                "Saves one durable project fact (a decision, convention or gotcha worth keeping across sessions) " +
                    "under its slug name with a one-line description. Later turns find it through `memory_search`.",
            inputSchema =
                schema(
                    listOf("name", "body"),
                    mapOf(
                        NAME_PROPERTY,
                        "body" to ("string" to "The fact body in full."),
                        "description" to ("string" to "One-line description; defaults to the body's first line."),
                        "type" to ("string" to "Fact kind; defaults to `fact`."),
                    ),
                ),
            deferred = true,
            risk = Risk.WRITE,
            concurrency = Concurrency.EXCLUSIVE,
        )

    override fun subject(input: JsonElement): String = input.stringOrNull("name").orEmpty()

    // The fact lives under the cox home, not in the workspace: there is no workspace file to checkpoint.
    override fun touches(input: JsonElement): List<String> = emptyList()

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        val name = validName(input)
        val body = input.strField("body").trim()
        if (body.isEmpty()) throw denied("memory body is empty")
        val description =
            input.stringOrNull("description")?.let(::oneLine)?.ifEmpty { null } ?: oneLine(body).take(DESCRIPTION_CHARS)
        val kind = input.stringOrNull("type")?.let(::oneLine)?.ifEmpty { null } ?: DEFAULT_KIND
        val file =
            try {
                saveFact(home.dir, name, description, kind, body)
            } catch (_: IOException) {
                throw ToolException(ToolError.Io)
            }
        try {
            store.memoryUpsert(MemoryEntry(home.project, name, file, kind, body))
        } catch (_: StoreException) {
            throw ToolException(ToolError.Io)
        }
        // The fact is saved: a link that fails to record only costs it the ranking lift.
        try {
            store.memorySetFiles(home.project, name, linkedFiles(files, body, cx))
        } catch (_: StoreException) {
            // Best effort, as above.
        }
        return ToolOutput(
            text = "saved memory `$name`",
            isError = false,
            structured =
                buildJsonObject {
                    put("name", name)
                    put("path", file)
                },
        )
    }
}

/** `memory_search`: the store's ranked hits first, then the fact files for whatever the index missed. */
public class MemorySearchTool(
    private val store: SqliteStore,
    private val home: MemoryHome,
    private val files: ConfinedFiles,
) : Tool {
    override val spec: ToolSpec =
        ToolSpec(
            name = "memory_search",
            description =
                "Searches saved project facts by query terms and returns up to five hits with short excerpts. Use " +
                    "it when past decisions, conventions or gotchas might already answer the current question.",
            inputSchema =
                schema(
                    listOf("query"),
                    mapOf(
                        "query" to ("string" to "Space-separated terms; every term must occur."),
                        "limit" to ("integer" to "Max hits (default 5, at most 10)."),
                    ),
                ),
            deferred = true,
            risk = Risk.READ_ONLY,
            concurrency = Concurrency.PARALLEL,
        )

    override fun subject(input: JsonElement): String = input.stringOrNull("query").orEmpty()

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        val query = input.strField("query")
        if (query.isBlank()) throw denied("memory_search query is empty")
        val given = (input.field("limit") as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
        val limit = (given ?: DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT).toInt()
        val indexed =
            try {
                store.memorySearchTouching(query, limit, touchedFiles(store, files, cx))
            } catch (_: StoreException) {
                emptyList()
            }.map { Hit(it.name, it.snippet.take(EXCERPT_CHARS)) }
        val hits = indexed + scanFacts(home.dir, query, limit - indexed.size, indexed.map { it.name }.toSet())
        val names = buildJsonObject { put("hits", buildJsonArray { hits.forEach { add(it.name) } }) }
        val text =
            if (hits.isEmpty()) {
                "no memories match \"$query\""
            } else {
                hits.joinToString("\n\n") { "## ${it.name}\n${it.excerpt}" }
            }
        return ToolOutput(text = text, isError = false, structured = names)
    }
}

/** `memory_get`: one fact's body, front matter left out, so the index line is not mistaken for the whole fact. */
public class MemoryGetTool(
    private val home: MemoryHome,
) : Tool {
    override val spec: ToolSpec =
        ToolSpec(
            name = "memory_get",
            description =
                "Reads one saved project fact by its slug and returns the body, without the frontmatter. Use it " +
                    "when the memory index or `memory_search` names a fact whose details you need; the index line " +
                    "is only the description.",
            inputSchema = schema(listOf("name"), mapOf(NAME_PROPERTY)),
            deferred = true,
            risk = Risk.READ_ONLY,
            concurrency = Concurrency.PARALLEL,
        )

    override fun subject(input: JsonElement): String = input.stringOrNull("name").orEmpty()

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        val name = validName(input)
        val path = Path(home.dir, factFile(name))
        if (!SystemFileSystem.exists(path)) return ToolOutput("no memory `$name`", isError = false)
        val text = readTextOrNull(path) ?: throw ToolException(ToolError.Io)
        return ToolOutput(splitFact(text).body, isError = false, structured = buildJsonObject { put("name", name) })
    }
}
