package cox.provider.anthropic

import cox.protocol.CallId
import cox.protocol.Concurrency
import cox.protocol.Content
import cox.protocol.CoxJson
import cox.protocol.Effort
import cox.protocol.Job
import cox.protocol.Message
import cox.protocol.ModelId
import cox.protocol.ProviderEvent
import cox.protocol.Request
import cox.protocol.Risk
import cox.protocol.Role
import cox.protocol.SystemBlock
import cox.protocol.Thinking
import cox.protocol.Tier
import cox.protocol.ToolSpec
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** The request every archived request test started from. */
fun base(model: String): Request =
    Request(
        tier = Tier.CODE,
        job = Job.Main,
        model = ModelId(model),
        system =
            listOf(
                SystemBlock("<tool specs>", cache = true),
                SystemBlock("You are cox.", cache = true),
                SystemBlock("date: 2026-09-02", cache = false),
            ),
        tools =
            listOf(
                ToolSpec(
                    name = "read",
                    description = "Read a file",
                    inputSchema =
                        buildJsonObject {
                            put("type", "object")
                            putJsonObject("properties") { putJsonObject("path") { put("type", "string") } }
                        },
                    deferred = false,
                    risk = Risk.READ_ONLY,
                    concurrency = Concurrency.PARALLEL,
                ),
            ),
        messages = emptyList(),
        effort = Effort.HIGH,
        maxTokens = 16384,
        thinking = Thinking.ADAPTIVE,
        cacheBreakpoints = listOf(1),
        stopSequences = emptyList(),
    )

/** The smallest request the client tests send. */
fun minimalRequest(): Request =
    base("claude-sonnet-5").copy(
        system = emptyList(),
        tools = emptyList(),
        messages = listOf(userText("read a.rs")),
        maxTokens = 1024,
        thinking = Thinking.OFF,
        cacheBreakpoints = emptyList(),
    )

fun userText(text: String): Message = Message(Role.USER, listOf(Content.Text(text)))

/** Fixed ids, so the bodies are byte-stable across runs. */
fun call(n: Int): CallId = CallId("01ARZ3NDEKTSV4RRFFQ69G5FA$n")

/** The value of an archived snapshot: the text after its header. */
fun snapshot(name: String): String =
    SnapshotFixtures.files
        .getValue("cox_provider_anthropic__$name.snap")
        .substringAfter("\n---\n")
        .trim()

fun sse(name: String): String = SseFixtures.files.getValue("$name.sse")

/** Pretty JSON the way the archive's snapshots print it: two spaces, `"key": value`. */
@OptIn(ExperimentalSerializationApi::class)
val Pretty: Json =
    Json {
        prettyPrint = true
        prettyPrintIndent = "  "
    }

fun eventsJson(events: List<ProviderEvent>): JsonElement =
    CoxJson.encodeToJsonElement(ListSerializer(ProviderEvent.serializer()), events)

/**
 * Tool-call ids are minted fresh on every run; a stable id per call, in event order, keeps two parallel calls
 * visibly distinct while making the list comparable.
 */
fun normalizeToolIds(events: List<ProviderEvent>): List<ProviderEvent> {
    var next = 0
    return events.map {
        if (it is ProviderEvent.ToolUseStart) {
            it.copy(id = CallId(next++.toString().padStart(26, '0')))
        } else {
            it
        }
    }
}

/** The usage event of a live call carries a measured latency; the recorded one says 0. */
fun withoutLatency(events: List<ProviderEvent>): List<ProviderEvent> =
    events.map { if (it is ProviderEvent.Usage) ProviderEvent.Usage(it.usage.copy(latencyMs = 0)) else it }

fun JsonElement.at(vararg path: Any): JsonElement? =
    path.fold(this as JsonElement?) { node, key ->
        when (key) {
            is String -> (node as? JsonObject)?.get(key)
            is Int -> (node as? JsonArray)?.getOrNull(key)
            else -> null
        }
    }
