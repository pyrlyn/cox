package cox.core

import cox.protocol.Event
import cox.protocol.Level
import cox.protocol.ToolResult
import cox.protocol.ToolSpec
import cox.protocol.field
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/**
 * The specs of [tools] a request carries: the core ones by name, then the deferred ones [found] so far, in the order
 * they were found. A new find therefore extends the list and moves nothing that was in it.
 */
public fun offeredTools(
    tools: List<ToolSpec>,
    found: List<String> = emptyList(),
): List<ToolSpec> {
    val (deferred, core) = tools.partition { it.deferred }
    return core.sortedBy { it.name } + found.mapNotNull { name -> deferred.find { it.name == name } }
}

/** What `tool_search` tells the core: the deferred tools the next request offers. */
internal object FoundTools {
    /** The tool whose answer counts; any other tool's structured output is its own data. */
    const val SEARCH = "tool_search"

    private const val FIELD = "discovered"

    /** The names in the `discovered` list of a successful search. */
    fun of(result: ToolResult): List<String> {
        val names = result.structured?.takeIf { result.ok }?.field(FIELD) as? JsonArray
        return names
            .orEmpty()
            .filterIsInstance<JsonPrimitive>()
            .filter { it.isString }
            .map { it.content }
    }

    /** Tells the user which tools joined, since the provider's prompt cache starts over once for them. */
    fun notice(added: List<String>): Event.Notice =
        Event.Notice(
            Level.INFO,
            "discovered tools ${added.joinToString(", ")}: their schemas join the next request, which re-caches the " +
                "prefix once",
        )
}
