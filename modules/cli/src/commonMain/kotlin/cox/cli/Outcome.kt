package cox.cli

import cox.protocol.CoxJson
import cox.protocol.Decision
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.SessionId
import cox.protocol.StopReason
import cox.protocol.jsonNumber
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A user turn asked for something nobody approved: a denied call, or a refusal. */
internal const val EXIT_DENIED = 2

/** A budget cap stopped the turn. */
internal const val EXIT_BUDGET = 3

/** An interrupt cancelled the turn. */
internal const val EXIT_INTERRUPTED = 4

/** The shapes `cox run --output-format` prints. */
internal enum class OutputFormat(
    val wire: String,
) {
    TEXT("text"),
    JSON("json"),
    STREAM_JSON("stream-json"),
    ;

    companion object {
        fun of(wire: String): OutputFormat? = entries.firstOrNull { it.wire == wire }
    }
}

/** What one headless turn produced, folded from its event stream. */
internal class Outcome {
    var session: SessionId? = null
        private set
    var result: String = ""
        private set
    private val texts = mutableMapOf<ItemId, StringBuilder>()

    // Summed over provider calls; a long run can pass what an Int holds.
    private var inputTokens = 0L
    private var outputTokens = 0L
    private var cacheReadTokens = 0L
    private var cacheWriteTokens = 0L
    private var costUsd = 0.0
    var turns: Int = 0
        private set
    var denied: Int = 0
        private set
    var stop: StopReason? = null
        private set
    var failed: Boolean = false
        private set

    private val said = mutableListOf<String>()

    /** What went wrong on the way, in order, as the core worded it; not every one of them failed the run. */
    val errors: List<String> get() = said

    /** What `--json-schema` still found wrong with the answer after its retry; any makes the run fail. */
    var schemaErrors: List<String> = emptyList()

    /** The process exit code: what the turn's stop says, except that a denied call is never a clean exit. */
    fun exitCode(): Int {
        val stop = stop
        return when {
            failed || schemaErrors.isNotEmpty() || stop == null || stop is StopReason.Error -> EXIT_FAILURE
            stop is StopReason.Refusal -> EXIT_DENIED
            stop == StopReason.Budget -> EXIT_BUDGET
            stop == StopReason.Interrupted -> EXIT_INTERRUPTED
            denied > 0 -> EXIT_DENIED
            else -> EXIT_OK
        }
    }

    /** Why [exitCode] is not [EXIT_OK], in one line; `null` for a clean end. */
    fun failure(): String? {
        val stop = stop
        return when {
            exitCode() == EXIT_OK -> null
            schemaErrors.isNotEmpty() -> "the answer does not match --json-schema after one retry:"
            failed || stop == null || stop is StopReason.Error -> said.lastOrNull() ?: "the run ended without a result"
            stop == StopReason.EndTurn || stop == StopReason.MaxTurns -> denials()
            else -> PlainText.stopText(stop)
        }
    }

    private fun denials(): String = if (denied == 1) "1 tool call denied" else "$denied tool calls denied"

    /** The `json` shape, which the `stream-json` `result` line extends: the keys in the archive's order. */
    fun summary(): JsonObject =
        JsonObject(
            linkedMapOf(
                "session" to (session?.let { JsonPrimitive(it.value) } ?: JsonNull),
                "result" to JsonPrimitive(result),
                "usage" to
                    JsonObject(
                        linkedMapOf(
                            "input_tokens" to JsonPrimitive(inputTokens),
                            "output_tokens" to JsonPrimitive(outputTokens),
                            "cache_read_tokens" to JsonPrimitive(cacheReadTokens),
                            "cache_write_tokens" to JsonPrimitive(cacheWriteTokens),
                        ),
                    ),
                "cost_usd" to jsonNumber(costUsd),
                "turns" to JsonPrimitive(turns),
                "stop" to (stop?.let { CoxJson.encodeToJsonElement(StopReason.serializer(), it) } ?: JsonNull),
                "denied" to JsonPrimitive(denied),
                "exit_code" to JsonPrimitive(exitCode()),
            ),
        )

    /** The last line of `stream-json`: the summary as Claude Code's `result` message. */
    fun resultLine(): JsonObject =
        JsonObject(
            summary() +
                linkedMapOf<String, JsonElement>(
                    "type" to JsonPrimitive("result"),
                    "is_error" to JsonPrimitive(exitCode() != EXIT_OK),
                ),
        )

    /** Folds [event] in; returns the Claude-compatible `assistant` line `stream-json` prints after it, if any. */
    fun fold(event: Event): JsonObject? {
        when (event) {
            is Event.SessionStarted -> {
                session = event.session
            }

            is Event.ItemStarted -> {
                (event.kind as? ItemKind.AssistantMessage)?.let { texts[event.item] = StringBuilder(it.text) }
            }

            is Event.TextDelta -> {
                texts[event.item]?.append(event.text)
            }

            is Event.ItemDone -> {
                return texts.remove(event.item)?.toString()?.let(::finished)
            }

            is Event.Usage -> {
                add(event.usage)
            }

            is Event.ApprovalDecided -> {
                if (event.decision is Decision.Deny) denied += 1
            }

            is Event.TurnDone -> {
                stop = event.stop
            }

            is Event.Error -> {
                said += event.error.describe()
                if (event.fatal) failed = true
            }

            else -> {}
        }
        return null
    }

    private fun add(usage: cox.protocol.Usage) {
        turns += 1
        inputTokens += usage.inputTokens
        outputTokens += usage.outputTokens
        cacheReadTokens += usage.cacheReadTokens
        cacheWriteTokens += usage.cacheWriteTokens
        costUsd += usage.costUsd
    }

    private fun finished(text: String): JsonObject {
        result = text
        val content = JsonObject(linkedMapOf("type" to JsonPrimitive("text"), "text" to JsonPrimitive(text)))
        val message =
            JsonObject(linkedMapOf("role" to JsonPrimitive("assistant"), "content" to JsonArray(listOf(content))))
        return JsonObject(
            linkedMapOf(
                "type" to JsonPrimitive("assistant"),
                "message" to message,
                "session_id" to (session?.let { JsonPrimitive(it.value) } ?: JsonNull),
            ),
        )
    }
}
