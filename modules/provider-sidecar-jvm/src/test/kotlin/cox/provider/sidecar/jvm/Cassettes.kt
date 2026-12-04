package cox.provider.sidecar.jvm

import cox.protocol.CallId
import cox.protocol.CoxJson
import cox.protocol.Effort
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.ProviderEvent
import cox.protocol.ProviderSection
import cox.protocol.Request
import cox.protocol.Thinking
import cox.protocol.Tier
import cox.provider.sidecar.OpenParams
import cox.provider.sidecar.SidecarWire
import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

/** The recorded fixtures of the repository, which the build passes in. */
internal val fixtures: File = File(System.getProperty("cox.fixtures"))

internal fun fixture(path: String): String = fixtures.resolve(path).readText()

/**
 * An OpenAI cassette with the members the archive trimmed and every OpenAI server sends: Koog's models require
 * them (`created` as a number, a response's `created_at`, `parallel_tool_calls`, `text`) where the native wires
 * read none. Anthropic cassettes pass unchanged.
 */
internal fun complete(sse: String): String =
    sse.lines().joinToString("\n") { line ->
        val frame =
            line
                .removePrefix("data: ")
                .takeIf {
                    it != line
                }?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() }
        if (frame is JsonObject) "data: ${completed(frame)}" else line
    }

private fun completed(frame: JsonObject): JsonObject {
    val created = if (frame["created"] is JsonPrimitive) mapOf("created" to JsonPrimitive(0)) else emptyMap()
    val response =
        (frame["response"] as? JsonObject)
            ?.let {
                mapOf("response" to JsonObject(RESPONSE_DEFAULTS + it))
            }.orEmpty()
    return JsonObject(frame + created + response)
}

private val RESPONSE_DEFAULTS =
    mapOf(
        "created_at" to JsonPrimitive(0),
        "parallel_tool_calls" to JsonPrimitive(true),
        "text" to Json.parseToJsonElement("""{"format":{"type":"text"}}"""),
    )

/** The events an archived snapshot holds: the JSON after its header. */
internal fun snapshot(path: String): List<ProviderEvent> =
    CoxJson.decodeFromString(ListSerializer(ProviderEvent.serializer()), fixture(path).substringAfter("\n---\n").trim())

internal fun request(
    model: String,
    build: Request.() -> Request = { this },
): Request =
    Request(
        tier = Tier.CODE,
        job = Job.Main,
        model = ModelId(model),
        system = emptyList(),
        tools = emptyList(),
        messages = emptyList(),
        effort = Effort.HIGH,
        maxTokens = MAX_TOKENS,
        thinking = Thinking.OFF,
        cacheBreakpoints = emptyList(),
        stopSequences = emptyList(),
    ).build()

/** What one call through a recorded stream sent and got back. */
internal class Recorded(
    val events: List<ProviderEvent>,
    val body: JsonObject,
    val headers: Map<String, String>,
    val path: String,
)

/**
 * Makes [request] on [wire] against a vendor that answers [status] with [answer]. The Anthropic section's base URL
 * has no version, as cox's own has none; the OpenAI ones end in `/v1`.
 */
internal suspend fun record(
    wire: SidecarWire,
    request: Request,
    answer: String,
    status: Int = HTTP_OK,
    section: (String) -> ProviderSection = { ProviderSection(baseUrl = it) },
): Recorded =
    Vendor(answer, status).use { vendor ->
        val base = vendor.baseUrl(if (wire == SidecarWire.ANTHROPIC) "" else "/v1")
        val events =
            HttpClient(Java).use { http ->
                OpenedSection(OpenParams(wire, section(base), "sk-test"), http).stream(request).toList()
            }
        Recorded(events, vendor.body, vendor.headers, vendor.path)
    }

/**
 * The events in the form a snapshot compares: consecutive text and input deltas joined (Koog and the native wire
 * split a chunk differently), call ids counted from zero, latency zero.
 */
internal fun comparable(events: List<ProviderEvent>): List<ProviderEvent> {
    var next = 0
    val joined = mutableListOf<ProviderEvent>()
    for (event in events) {
        val last = joined.lastOrNull()
        when {
            event is ProviderEvent.TextDelta && last is ProviderEvent.TextDelta -> {
                joined[joined.lastIndex] = ProviderEvent.TextDelta(last.text + event.text)
            }

            event is ProviderEvent.ToolUseInputDelta && last is ProviderEvent.ToolUseInputDelta -> {
                joined[joined.lastIndex] = ProviderEvent.ToolUseInputDelta(last.text + event.text)
            }

            event is ProviderEvent.ToolUseStart -> {
                joined += event.copy(id = CallId(next++.toString().padStart(CALL_ID_LENGTH, '0')))
            }

            event is ProviderEvent.Usage -> {
                joined += ProviderEvent.Usage(event.usage.copy(latencyMs = 0))
            }

            else -> {
                joined += event
            }
        }
    }
    return joined
}

private const val CALL_ID_LENGTH = 26
private const val MAX_TOKENS = 1024
private const val HTTP_OK = 200
