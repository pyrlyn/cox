package cox.tools

import cox.protocol.Concurrency
import cox.protocol.CoxJson
import cox.protocol.Risk
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import cox.protocol.debugQuote
import cox.protocol.denied
import cox.protocol.field
import cox.protocol.strField
import cox.protocol.stringOrNull
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.math.ln

/** How many specs one search returns at most. */
internal const val MAX_HITS: Int = 5

// Okapi BM25 constants: term-frequency saturation and length normalisation.
private const val K1 = 1.2
private const val B = 0.75

// The smoothing that keeps a term found in every document from scoring below zero.
private const val IDF_SMOOTHING = 0.5

private const val NAME = "tool_search"
private const val DETAIL_SUMMARY = "summary"
private const val DETAIL_FULL = "full"

private const val DESCRIPTION =
    "Find tools that are not in your current tool list. Only the core tools are always present; " +
        "MCP servers, `ask_user`, `web_fetch`, `agent` and other extras are found here. " +
        "Pass a short `query` describing what you need (\"create github issue\", \"fetch a web page\"); " +
        "up to $MAX_HITS matching tools are returned and become callable on your next turn. " +
        "`detail` is `$DETAIL_SUMMARY` (name and description only; the default) or `$DETAIL_FULL`."

@OptIn(ExperimentalSerializationApi::class)
private val PRETTY: Json =
    Json {
        prettyPrint = true
        // Two spaces, as the archive printed; the hit list is read by the model, so the shape is kept.
        prettyPrintIndent = "  "
    }

private fun inputSchema() =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("query") { put("type", "string") }
            putJsonObject("detail") {
                put("type", "string")
                putJsonArray("enum") {
                    add(DETAIL_SUMMARY)
                    add(DETAIL_FULL)
                }
            }
        }
        putJsonArray("required") { add("query") }
    }

/** Lowercased alphanumeric runs; `mcp__github__create_issue` becomes `mcp github create issue`. */
internal fun tokens(text: String): List<String> =
    buildList {
        val current = StringBuilder()
        for (char in text) {
            if (char.isAlphanumeric()) {
                current.append(char)
            } else if (current.isNotEmpty()) {
                add(current.toString().lowercase())
                current.clear()
            }
        }
        if (current.isNotEmpty()) add(current.toString().lowercase())
    }

// Letters and digits plus the other numeric categories, so a token splits where it always did.
private fun Char.isAlphanumeric(): Boolean =
    isLetterOrDigit() || category == CharCategory.LETTER_NUMBER || category == CharCategory.OTHER_NUMBER

/** `summary` is the default so a hit does not carry `input_schema`. */
private fun detailFull(input: JsonElement): Boolean {
    val detail = input.field("detail")
    val mode = (detail as? JsonPrimitive)?.takeIf { it.isString }?.content
    return when {
        detail == null || detail is JsonNull -> false
        mode == DETAIL_SUMMARY -> false
        mode == DETAIL_FULL -> true
        else -> throw denied("detail must be \"$DETAIL_SUMMARY\" or \"$DETAIL_FULL\", not $detail")
    }
}

private fun termScore(
    term: String,
    doc: List<String>,
    docs: List<List<String>>,
    avgLen: Double,
): Double {
    val tf = doc.count { it == term }.toDouble()
    if (tf == 0.0) return 0.0
    val n = docs.size.toDouble()
    val df = docs.count { term in it }.toDouble()
    val idf = ln((n - df + IDF_SMOOTHING) / (df + IDF_SMOOTHING) + 1.0)
    return idf * (tf * (K1 + 1.0)) / (tf + K1 * (1.0 - B + B * doc.size / avgLen))
}

/** Okapi BM25 scores of every document for [query]. */
internal fun bm25(
    query: List<String>,
    docs: List<List<String>>,
): List<Double> {
    val avgLen = if (docs.isEmpty()) 0.0 else docs.sumOf { it.size }.toDouble() / docs.size
    return docs.map { doc -> query.sumOf { termScore(it, doc, docs, avgLen) } }
}

/**
 * `tool_search`: BM25 over the deferred tools' names and descriptions. The core keeps every non-core schema out of
 * the prompt until the model asks for it here; the names this returns in `structured.discovered` are what the core
 * appends to the request. The corpus is a few dozen short documents, so the ranking is written out here instead of
 * pulling in a search library.
 */
public class ToolSearchTool(
    specs: Iterable<ToolSpec>,
) : Tool {
    // Indexes the deferred specs; the rest are already visible.
    private val specs: List<ToolSpec> = specs.filter { it.deferred }
    private val docs: List<List<String>> = this.specs.map { tokens("${it.name} ${it.description}") }

    override val spec: ToolSpec =
        ToolSpec(
            name = NAME,
            description = DESCRIPTION,
            inputSchema = inputSchema(),
            deferred = false,
            risk = Risk.READ_ONLY,
            concurrency = Concurrency.PARALLEL,
        )

    override fun subject(input: JsonElement): String = input.stringOrNull("query").orEmpty()

    /** The best-matching deferred specs, most relevant first; ties keep the order the specs were given in. */
    public fun search(query: String): List<ToolSpec> =
        bm25(tokens(query), docs)
            .withIndex()
            .filter { it.value > 0.0 }
            .sortedWith(compareByDescending<IndexedValue<Double>> { it.value }.thenBy { it.index })
            .take(MAX_HITS)
            .map { specs[it.index] }

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        val query = input.strField("query")
        val full = detailFull(input)
        val hits = search(query)
        val text =
            when {
                hits.isEmpty() -> "no deferred tool matches ${debugQuote(query)}"
                full -> PRETTY.encodeToString(JsonElement.serializer(), JsonArray(hits.map(::wireSpec)))
                else -> PRETTY.encodeToString(JsonElement.serializer(), JsonArray(hits.map(::summaryRow)))
            }
        val discovered = buildJsonObject { putJsonArray("discovered") { hits.forEach { add(it.name) } } }
        return ToolOutput(text = text, isError = false, structured = discovered)
    }

    private fun wireSpec(spec: ToolSpec): JsonElement = CoxJson.encodeToJsonElement(ToolSpec.serializer(), spec)

    private fun summaryRow(spec: ToolSpec): JsonElement =
        buildJsonObject {
            put("name", spec.name)
            put("description", spec.description)
        }
}
