package cox.provider.sidecar.jvm

import cox.models.Api
import cox.models.Capabilities
import cox.models.effortFor
import cox.models.supportsAdaptiveThinking
import cox.protocol.ProviderSection
import cox.protocol.Request
import cox.protocol.Thinking
import cox.provider.anthropic.Breakpoints
import cox.provider.anthropic.CacheTtl
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * What cox puts in a body that Koog does not: the tool schemas as cox wrote them (Koog's typed parameters cannot
 * carry every schema keyword), the effort, adaptive thinking, the stop sequences, the cache marks. Koog writes the
 * messages; these only add or replace top-level members, never a message.
 */
internal object Patches {
    fun anthropic(
        body: JsonObject,
        request: Request,
        section: ProviderSection,
    ): JsonObject {
        val sent =
            effortFor(
                Api.ANTHROPIC,
                request.effort,
                Capabilities(adaptiveThinking = supportsAdaptiveThinking(request.model.value)),
            )
        val out = body.toMutableMap()
        // Koog writes the singular `stop_sequence`, which the API ignores.
        out.remove("stop_sequence")
        if (request.stopSequences.isNotEmpty()) out["stop_sequences"] = strings(request.stopSequences)
        if (request.tools.isNotEmpty()) {
            out["tools"] = schemas(out["tools"], request) { it }
            out["tool_choice"] = buildJsonObject { put("type", "auto") }
        }
        sent?.let { out["output_config"] = buildJsonObject { put("effort", it.effort.wireName) } }
        if (request.thinking == Thinking.ADAPTIVE && sent?.adaptiveThinking == true) {
            out["thinking"] = buildJsonObject { put("type", "adaptive") }
        }
        if (section.fallbacks) out["fallbacks"] = JsonPrimitive("default")
        return cached(JsonObject(out), request, CacheTtl.parse(section.cacheTtl) ?: CacheTtl.FIVE_MINUTES)
    }

    fun responses(
        body: JsonObject,
        request: Request,
    ): JsonObject {
        val out = body.toMutableMap()
        if (request.tools.isNotEmpty()) out["tools"] = schemas(out["tools"], request, "parameters") { it }
        effortFor(Api.RESPONSES, request.effort, Capabilities())?.let { wire ->
            out["reasoning"] = buildJsonObject { put("effort", wire.effort.wireName) }
        }
        return JsonObject(out)
    }

    fun chat(
        body: JsonObject,
        request: Request,
        caps: Capabilities,
    ): JsonObject {
        val out = body.toMutableMap()
        if (request.tools.isNotEmpty()) {
            out["tools"] =
                schemas(out["tools"], request, "parameters") { it["function"] as? JsonObject }
        }
        if (request.stopSequences.isNotEmpty()) out["stop"] = strings(request.stopSequences)
        effortFor(Api.CHAT, request.effort, caps)?.let { out["reasoning_effort"] = JsonPrimitive(it.effort.wireName) }
        // Without it a Chat stream carries no usage at all.
        out["stream_options"] = buildJsonObject { put("include_usage", true) }
        return JsonObject(out)
    }

    /**
     * Each tool's schema, found by name, replaces the one Koog wrote under [key]. [definition] finds the object that
     * holds the name and the schema: the tool itself, or Chat's `function`.
     */
    private fun schemas(
        tools: JsonElement?,
        request: Request,
        key: String = "input_schema",
        definition: (JsonObject) -> JsonObject?,
    ): JsonElement {
        val specs = request.tools.associateBy { it.name }
        val list = tools as? JsonArray ?: return tools ?: JsonNull
        return JsonArray(
            list.map { tool ->
                val holder = (tool as? JsonObject)?.let(definition)
                val spec = (holder?.get("name") as? JsonPrimitive)?.content?.let(specs::get)
                if (holder == null || spec == null) {
                    tool
                } else {
                    replaced(tool, holder, JsonObject(holder + (key to spec.inputSchema)))
                }
            },
        )
    }

    private fun replaced(
        tool: JsonObject,
        holder: JsonObject,
        patched: JsonObject,
    ): JsonObject = if (holder === tool) patched else JsonObject(tool + ("function" to patched))

    /** The cache marks the native wire puts, on the blocks Koog wrote; skipped when the two disagree on the layout. */
    private fun cached(
        body: JsonObject,
        request: Request,
        ttl: CacheTtl,
    ): JsonObject {
        val messages = (body["messages"] as? JsonArray)?.map { blocks((it as JsonObject)["content"]) }
        val system = (body["system"] as? JsonArray)?.toList().orEmpty()
        if (messages == null || messages.size != request.messages.size ||
            system.size != request.system.size
        ) {
            return body
        }
        val marks = Breakpoints.place(request, messages.map { it.size })
        val mark =
            buildJsonObject {
                put("type", "ephemeral")
                put("ttl", ttl.wire)
            }
        val marked =
            messages.mapIndexed { index, blocks ->
                val content = if (index in marks.messages) blocks.dropLast(1) + mark(blocks.last(), mark) else blocks
                JsonObject((body["messages"] as JsonArray)[index] as JsonObject + ("content" to JsonArray(content)))
            }
        val systemMarked = system.mapIndexed { index, block -> if (index in marks.system) mark(block, mark) else block }
        return JsonObject(body + ("messages" to JsonArray(marked)) + ("system" to JsonArray(systemMarked)))
    }

    // A message written as a bare string is one text block.
    private fun blocks(content: JsonElement?): List<JsonElement> =
        when (content) {
            is JsonArray -> {
                content.toList()
            }

            is JsonPrimitive -> {
                listOf(
                    buildJsonObject {
                        put("type", "text")
                        put("text", content.content)
                    },
                )
            }

            else -> {
                emptyList()
            }
        }

    private fun mark(
        block: JsonElement,
        mark: JsonObject,
    ): JsonElement = (block as? JsonObject)?.let { JsonObject(it + ("cache_control" to mark)) } ?: block

    private fun strings(values: List<String>): JsonArray = JsonArray(values.map(::JsonPrimitive))
}
