package cox.core

import cox.protocol.Attachment
import cox.protocol.CallId
import cox.protocol.Caps
import cox.protocol.Concurrency
import cox.protocol.Config
import cox.protocol.Content
import cox.protocol.CoreConfig
import cox.protocol.CoxJson
import cox.protocol.Event
import cox.protocol.Message
import cox.protocol.ModelId
import cox.protocol.Provider
import cox.protocol.ProviderEvent
import cox.protocol.ProviderId
import cox.protocol.ProviderModel
import cox.protocol.ProviderSection
import cox.protocol.Providers
import cox.protocol.Request
import cox.protocol.Risk
import cox.protocol.Role
import cox.protocol.StopReason
import cox.protocol.Submission
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import cox.protocol.Usage
import cox.provider.testkit.Scenario
import cox.provider.testkit.Scripted
import cox.tokens.estimate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

internal const val CWD = "/tmp/cox-turn"
internal const val CODE_MODEL = "claude-sonnet-5"
internal const val CODE_WINDOW = 1_000_000

private val OBJECT_SCHEMA = buildJsonObject { put("type", "object") }

private fun JsonElement.string(key: String): String =
    ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

internal fun stubSpec(
    name: String,
    description: String,
    risk: Risk,
    concurrency: Concurrency,
): ToolSpec = ToolSpec(name, description, OBJECT_SCHEMA, deferred = false, risk, concurrency)

/** Read-only, parallel; answers with `input.text`. */
internal object Echo : Tool {
    override val spec = stubSpec("echo", "echo input text", Risk.READ_ONLY, Concurrency.PARALLEL)

    override fun subject(input: JsonElement): String = input.string("text")

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput = ToolOutput(subject(input), isError = false)
}

/** A write that names its path; exclusive. */
internal object Touch : Tool {
    override val spec = stubSpec("touch", "exclusive write stub", Risk.WRITE, Concurrency.EXCLUSIVE)

    override fun subject(input: JsonElement): String = input.string("path")

    override fun touches(input: JsonElement): List<String> = listOf(subject(input))

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput = ToolOutput("touched", isError = false)
}

/** An exec that names no path; exclusive. */
internal object Shell : Tool {
    override val spec = stubSpec("shell", "exec stub", Risk.EXEC, Concurrency.EXCLUSIVE)

    override fun subject(input: JsonElement): String = input.string("cmd")

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput = ToolOutput("ran", isError = false)
}

/** Read-only; never returns until it is cancelled. */
internal object Slow : Tool {
    override val spec = stubSpec("slow", "waits for cancel", Risk.READ_ONLY, Concurrency.PARALLEL)

    override fun subject(input: JsonElement): String = "slow"

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput = awaitCancellation()
}

internal val STUB_TOOLS: List<Tool> = listOf(Echo, Touch, Slow, Shell)

/** The default config plus what the archive's catalog knew about the code model: its window. */
internal fun testConfig(): Config =
    Config(
        core = CoreConfig(workspaceRoots = listOf(CWD)),
        providers =
            Providers(
                sections =
                    mapOf(
                        Providers.ANTHROPIC to
                            ProviderSection(models = listOf(ProviderModel(CODE_MODEL, contextWindow = CODE_WINDOW))),
                    ),
            ),
    )

internal fun scenario(name: String): Scripted = Scripted(Scenario.parse(ScenarioFixtures.files.getValue("$name.json")))

internal fun scripted(json: String): Scripted = Scripted(Scenario.parse(json))

internal class Opened(
    val session: Session,
    val store: MemoryStore,
    val setup: SessionSetup,
)

internal suspend fun open(
    provider: Provider,
    config: Config = testConfig(),
    tools: List<Tool> = STUB_TOOLS,
    store: MemoryStore = MemoryStore(),
    tweak: SessionSetup.() -> SessionSetup = { this },
): Opened {
    val setup = SessionSetup(config, provider, tools, store, store, CWD).tweak()
    return Opened(Session.open(setup), store, setup)
}

internal fun userTurn(
    text: String,
    confirmThink: Boolean = false,
    attachments: List<Attachment> = emptyList(),
): Submission.UserTurn = Submission.UserTurn(text = text, attachments = attachments, confirmThink = confirmThink)

/** Starts a user turn beside the test, which reads the events and answers while it runs. */
internal fun CoroutineScope.turn(
    session: Session,
    text: String,
    confirmThink: Boolean = false,
): Job = launch { session.submit(userTurn(text, confirmThink)) }

// Virtual time: when everything waits and the event never comes, this fails at once instead of hanging.
private val EVENT_WAIT = 5.seconds

/** The events up to and including the first one [last] accepts. */
internal suspend fun ReceiveChannel<Event>.until(last: (Event) -> Boolean): List<Event> {
    val seen = ArrayList<Event>()
    withTimeout(EVENT_WAIT) {
        do {
            val event = receive()
            seen += event
        } while (!last(event))
    }
    return seen
}

/** The events up to and including the end of the turn. */
internal suspend fun ReceiveChannel<Event>.drain(): List<Event> = until { it is Event.TurnDone }

/** One whole user turn: its events, start of the session included. */
internal suspend fun CoroutineScope.runTurn(
    opened: Opened,
    text: String,
    confirmThink: Boolean = false,
): List<Event> {
    val running = turn(opened.session, text, confirmThink)
    val events = opened.session.events.drain()
    running.join()
    return events
}

internal fun toolResults(events: List<Event>): List<Pair<Boolean, String>> =
    events.filterIsInstance<Event.ToolCallDone>().map { it.result.ok to it.result.visible }

internal fun stopOf(events: List<Event>): StopReason = (events.last() as Event.TurnDone).stop

/**
 * The calls a wire would refuse [messages] for: a `tool_use` whose result is not in the message right after the
 * assistant message that asked for it.
 */
internal fun unansweredToolUses(messages: List<Message>): List<CallId> =
    messages.flatMapIndexed { index, message ->
        val asked = message.content.filterIsInstance<Content.ToolUse>().map { it.id }
        val next = messages.getOrNull(index + 1)?.takeIf { it.role == Role.USER }
        val answered =
            next
                ?.content
                .orEmpty()
                .filterIsInstance<Content.ToolResult>()
                .map { it.callId }
        asked - answered.toSet()
    }

/** Every tool result in [messages], as "is an error" and its text. */
internal fun toolResultsIn(messages: List<Message>): List<Pair<Boolean, String>> =
    messages.flatMap { it.content }.filterIsInstance<Content.ToolResult>().map { it.isError to it.content }

internal inline fun <reified T : Event> List<Event>.count(): Int = filterIsInstance<T>().size

/** A provider that plays what the test wrote, one answer per call. */
internal class Staged(
    vararg answers: suspend FlowCollector<ProviderEvent>.(Request) -> Unit,
) : Provider {
    private val left = ArrayDeque(answers.toList())
    val requests = ArrayList<Request>()

    override val id: ProviderId = ProviderId.Local
    override val capabilities: Caps =
        Caps(cache = false, thinking = true, serverTools = false, countTokens = true, maxContext = 0)

    override fun stream(request: Request): Flow<ProviderEvent> =
        flow {
            requests += request
            left.removeFirst().invoke(this, request)
        }

    override suspend fun countTokens(request: Request): Int = estimate(request).tokens
}

internal fun usage(costUsd: Double = 0.0): ProviderEvent.Usage =
    ProviderEvent.Usage(
        Usage(
            inputTokens = 1,
            outputTokens = 1,
            cacheReadTokens = 0,
            cacheWriteTokens = 0,
            estimated = false,
            costUsd = costUsd,
            latencyMs = 0,
        ),
    )

/** A whole text answer. */
internal suspend fun FlowCollector<ProviderEvent>.say(
    text: String,
    costUsd: Double = 0.0,
) {
    emit(ProviderEvent.MessageStart(ModelId(CODE_MODEL)))
    emit(ProviderEvent.TextDelta(text))
    emit(ProviderEvent.Stop(StopReason.EndTurn))
    emit(usage(costUsd))
}

private const val ULID_LENGTH = 26
private const val ULID_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
private const val SNAPSHOT_HEADER_END = "---\n"
private val ZEROED =
    setOf("duration_ms", "input_tokens", "output_tokens", "cache_read_tokens", "cache_write_tokens", "latency_ms")

private fun isUlid(text: String): Boolean = text.length == ULID_LENGTH && text.all { it in ULID_ALPHABET }

// What differs from run to run, replaced the way the archive's snapshot test replaced it: ids, timings and token
// counts. The context split is a byte heuristic over the prompt, so any wording change would move it; its
// numbers have a test of their own.
private fun redact(element: JsonElement): JsonElement =
    when (element) {
        is JsonPrimitive -> {
            if (element.isString && isUlid(element.content)) JsonPrimitive("<id>") else element
        }

        is JsonArray -> {
            JsonArray(element.map(::redact))
        }

        is JsonObject -> {
            JsonObject(
                element.mapValues { (key, value) ->
                    when {
                        key in ZEROED -> {
                            JsonPrimitive(0)
                        }

                        key == "cost_usd" -> {
                            JsonPrimitive(0.0)
                        }

                        key == "breakdown" && value is JsonObject -> {
                            JsonObject(value.mapValues { (part, n) -> if (part == "window") n else JsonPrimitive(0) })
                        }

                        else -> {
                            redact(value)
                        }
                    }
                },
            )
        }
    }

/** Compares [events] with the event stream the archive recorded for scenario [name]. */
internal fun assertMatchesArchive(
    name: String,
    events: List<Event>,
) {
    val snapshot = ScenarioFixtures.files.getValue("$name.events.snap")
    // An insta snapshot opens with a header between two `---` lines.
    val body = snapshot.substringAfter(SNAPSHOT_HEADER_END).substringAfter(SNAPSHOT_HEADER_END)
    val expected = CoxJson.parseToJsonElement(body)
    val actual = redact(CoxJson.encodeToJsonElement(ListSerializer(Event.serializer()), events))
    assertEquals(expected, actual, "scenario $name")
}
