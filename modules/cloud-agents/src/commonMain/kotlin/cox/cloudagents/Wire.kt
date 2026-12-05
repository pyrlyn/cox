package cox.cloudagents

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.jvm.JvmInline

// The Cloud Agents endpoints cox uses, written from https://cursor.com/docs/cloud-agent/api/endpoints (checked
// 2026-10-03 by the archive), never generated from Cursor's OpenAPI file, which carries no licence. The API is a
// public beta: every status keeps a value it does not know, and a field the docs do not promise is optional, so a
// field Cursor adds or drops cannot break a run that is already paid for.
//
// A request carries the prompt, the GitHub URL, the starting ref and the model, and nothing that names the user:
// there is no field for a name, an email or a git identity, so none can be sent by mistake.

/** A run's lifecycle state: Cursor's own word, kept as it is when this version does not know it. */
@Serializable
@JvmInline
public value class RunStatus(
    public val wire: String,
) {
    /** Whether the run can no longer change. An unknown status is live: reading it as ended could drop a run. */
    public val isTerminal: Boolean get() = this in TERMINAL

    override fun toString(): String = wire

    public companion object {
        public val CREATING: RunStatus = RunStatus("CREATING")
        public val RUNNING: RunStatus = RunStatus("RUNNING")
        public val FINISHED: RunStatus = RunStatus("FINISHED")
        public val ERROR: RunStatus = RunStatus("ERROR")
        public val CANCELLED: RunStatus = RunStatus("CANCELLED")
        public val EXPIRED: RunStatus = RunStatus("EXPIRED")
        private val TERMINAL = setOf(FINISHED, ERROR, CANCELLED, EXPIRED)
    }
}

/** A `tool_call` event's state, kept as it is when this version does not know it. */
@Serializable
@JvmInline
public value class ToolCallStatus(
    public val wire: String,
) {
    public companion object {
        public val RUNNING: ToolCallStatus = ToolCallStatus("running")
        public val COMPLETED: ToolCallStatus = ToolCallStatus("completed")
    }
}

/** The prompt envelope Cursor expects instead of a bare string. */
@Serializable
public data class Prompt(
    val text: String,
)

/** The model an agent runs, by Cursor's model id. */
@Serializable
public data class ModelSelection(
    val id: String,
)

/** A GitHub repository the agent clones, from [startingRef] when given. */
@Serializable
public data class Repo(
    val url: String,
    val startingRef: String? = null,
)

/** `POST /v1/agents`. */
@Serializable
public data class CreateAgentRequest(
    val prompt: Prompt,
    val model: ModelSelection? = null,
    val repos: List<Repo>,
    /**
     * Always sent, and false unless the caller opts in: an agent that opens a pull request on its own is an
     * off-machine action the user must ask for.
     */
    @SerialName("autoCreatePR") val autoCreatePr: Boolean = false,
) {
    public companion object {
        /** One repository, the backend's default model, no pull request. */
        public fun of(
            prompt: String,
            repo: Repo,
            model: String? = null,
        ): CreateAgentRequest = CreateAgentRequest(Prompt(prompt), model?.let(::ModelSelection), listOf(repo))
    }
}

/** `POST /v1/agents/{id}/runs`: a follow-up prompt into an existing agent. */
@Serializable
public data class CreateRunRequest(
    val prompt: Prompt,
)

/** The agent fields cox reads from a create answer. */
@Serializable
public data class Agent(
    val id: String,
    val latestRunId: String? = null,
    val url: String? = null,
)

/** A branch the run pushed, and its pull request when it opened one. */
@Serializable
public data class Branch(
    val repoUrl: String,
    val branch: String? = null,
    val prUrl: String? = null,
)

@Serializable
public data class GitInfo(
    val branches: List<Branch> = emptyList(),
)

/** A run as `GET .../runs/{runId}` and the create answers give it; [result] and [durationMs] come once it ended. */
@Serializable
public data class Run(
    val id: String,
    val agentId: String? = null,
    val status: RunStatus,
    val durationMs: Long? = null,
    val result: String? = null,
    val git: GitInfo? = null,
)

/** The answer to `POST /v1/agents`. */
@Serializable
public data class CreateAgentResponse(
    val agent: Agent,
    val run: Run,
)

/** The answer to `POST /v1/agents/{id}/runs`. */
@Serializable
public data class CreateRunResponse(
    val run: Run,
)

/** The answer to `POST .../cancel`. */
@Serializable
public data class CancelResponse(
    val id: String,
)

/** Token counts of one run. Cursor reports no cost and no model, so the ledger row is billed elsewhere. */
@Serializable
public data class RunUsage(
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val cacheWriteTokens: Long = 0,
    val cacheReadTokens: Long = 0,
    val totalTokens: Long = 0,
)

@Serializable
public data class RunUsageEntry(
    val id: String,
    val usageUuid: String? = null,
    val usage: RunUsage,
)

/** The answer to `GET /v1/agents/{id}/usage`. */
@Serializable
public data class UsageResponse(
    val totalUsage: RunUsage = RunUsage(),
    val runs: List<RunUsageEntry> = emptyList(),
)

/** Which parts of a tool call Cursor cut for size. */
@Serializable
public data class Truncated(
    val args: Boolean = false,
    val result: Boolean = false,
)

@Serializable
public data class ToolCall(
    val callId: String,
    val name: String,
    val status: ToolCallStatus,
    val args: JsonElement? = null,
    val result: JsonElement? = null,
    val truncated: Truncated? = null,
)

/** The final `result` event. */
@Serializable
public data class RunResult(
    val runId: String,
    val status: RunStatus,
    val text: String? = null,
    val durationMs: Long? = null,
    val git: GitInfo? = null,
)

@Serializable
private data class StatusPayload(
    val status: RunStatus,
)

@Serializable
private data class TextPayload(
    val text: String = "",
)

@Serializable
private data class ErrorPayload(
    val code: JsonElement = JsonNull,
    val message: String = "",
)

/**
 * One server-sent event of a run's stream. The name travels in the SSE `event:` field and the payload in `data:`,
 * so [parse] takes both. Every string inside is untrusted until it passes the sanitizer.
 */
public sealed interface StreamEvent {
    public data class Status(
        val status: RunStatus,
    ) : StreamEvent

    public data class Assistant(
        val text: String,
    ) : StreamEvent

    public data class Thinking(
        val text: String,
    ) : StreamEvent

    public data class Tool(
        val call: ToolCall,
    ) : StreamEvent

    /** An SDK-shaped object cox does not interpret. */
    public data class InteractionUpdate(
        val value: JsonElement,
    ) : StreamEvent

    public data object Heartbeat : StreamEvent

    public data class Result(
        val result: RunResult,
    ) : StreamEvent

    public data class Failure(
        val code: String,
        val message: String,
    ) : StreamEvent

    public data object Done : StreamEvent

    /** An event name this version does not know, kept so a reader can skip it without losing the stream. */
    public data class Unknown(
        val event: String,
        val data: String,
    ) : StreamEvent

    public companion object {
        /**
         * One frame. A documented event whose payload does not fit its type throws [SerializationException]; an
         * undocumented name is [Unknown].
         */
        public fun parse(
            event: String,
            data: String,
        ): StreamEvent =
            when (event) {
                "status" -> Status(WireJson.decodeFromString<StatusPayload>(data).status)
                "assistant" -> Assistant(WireJson.decodeFromString<TextPayload>(data).text)
                "thinking" -> Thinking(WireJson.decodeFromString<TextPayload>(data).text)
                "tool_call" -> Tool(WireJson.decodeFromString(data))
                "interaction_update" -> InteractionUpdate(WireJson.parseToJsonElement(data))
                "heartbeat" -> Heartbeat
                "result" -> Result(WireJson.decodeFromString(data))
                "error" -> failure(WireJson.decodeFromString(data))
                "done" -> Done
                else -> Unknown(event, data)
            }

        private fun failure(payload: ErrorPayload): Failure {
            val code =
                when (val raw = payload.code) {
                    JsonNull -> ""
                    is JsonPrimitive -> if (raw.isString) raw.content else raw.toString()
                    else -> raw.toString()
                }
            return Failure(code, payload.message)
        }
    }
}

/**
 * The JSON of the wire: unknown fields are ignored, an absent optional field is sent as nothing rather than `null`,
 * and a string field never takes a bare number, so a payload that does not fit its type is an error.
 */
internal val WireJson: Json =
    Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }
