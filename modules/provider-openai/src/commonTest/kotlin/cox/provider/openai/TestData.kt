package cox.provider.openai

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
import cox.protocol.Transport
import cox.provider.HttpCall
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.assertEquals

/** The request every archive test started from. */
internal fun base(model: String): Request =
    Request(
        tier = Tier.CODE,
        job = Job.Main,
        model = ModelId(model),
        system = listOf(SystemBlock("<tool specs>", cache = true), SystemBlock("You are cox.", cache = true)),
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
        thinking = Thinking.OFF,
        cacheBreakpoints = emptyList(),
        stopSequences = emptyList(),
    )

internal fun userText(text: String): Message = Message(Role.USER, listOf(Content.Text(text)))

internal fun call(n: Int): CallId = CallId("01ARZ3NDEKTSV4RRFFQ69G5FA$n")

internal fun path(file: String): JsonElement = buildJsonObject { put("path", file) }

internal fun transport(baseUrl: String = "https://example.test/v1"): Transport =
    Transport(baseUrl = baseUrl, apiKeyEnv = "", timeoutS = 120, maxRetries = 4)

internal fun HttpCall.header(name: String): String? = headers.singleOrNull { it.name == name }?.value

/** A Chat frame that opens a tool call and never finishes its batch. */
internal const val OPEN_CALL_FRAME =
    """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"c",""" +
        """"function":{"name":"read","arguments":"{}"}}]}}]}"""

/** The value of an insta snapshot: everything after its `---` header. */
internal fun snapshot(name: String): String {
    val file = SnapshotFixtures.files.getValue(name)
    return file.substringAfter("---\n").substringAfter("---\n").trimEnd()
}

@OptIn(ExperimentalSerializationApi::class)
private val Pretty =
    Json(CoxJson) {
        prettyPrint = true
        prettyPrintIndent = "  "
    }

/** [actual] equals the snapshot as a JSON tree, and byte for byte in the pretty form insta wrote. */
internal fun assertMatchesSnapshot(
    name: String,
    actual: JsonElement,
) {
    val expected = snapshot(name)
    assertEquals(CoxJson.parseToJsonElement(expected), actual, name)
    assertEquals(expected, Pretty.encodeToString(JsonElement.serializer(), actual), name)
}

internal fun eventsJson(events: List<ProviderEvent>): JsonElement =
    CoxJson.encodeToJsonElement(ListSerializer(ProviderEvent.serializer()), events)

/** Fresh call ids made stable, counting from 0, so a recorded stream compares equal on every run. */
internal fun normalized(events: List<ProviderEvent>): List<ProviderEvent> {
    var next = 0
    return events.map { event ->
        if (event is ProviderEvent.ToolUseStart) {
            event.copy(
                id = CallId((next++).toString().padStart(26, '0')),
            )
        } else {
            event
        }
    }
}

/** The tool-call and stop events as short strings, so an ordering assertion reads as the sequence it pins. */
internal fun toolShape(events: List<ProviderEvent>): List<String> =
    events.mapNotNull { event ->
        when (event) {
            is ProviderEvent.ToolUseStart -> "start ${event.name}"
            is ProviderEvent.ToolUseSignature -> "sig ${event.signature}"
            is ProviderEvent.ToolUseInputDelta -> "delta ${event.text}"
            ProviderEvent.ToolUseEnd -> "end"
            is ProviderEvent.Stop -> "stop"
            else -> null
        }
    }
