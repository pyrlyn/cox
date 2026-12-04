package cox.acp

import cox.protocol.TaskId
import cox.protocol.formatDecimal
import cox.sanitize.sanitize
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put

// A background task's lifecycle and a delivered follow-up, each as its own `session/update` instead of being
// dropped: a task shows as a tool call so the client's task list picks it up, labelled the way a relayed approval
// is, and a message from a task is an agent message prefixed with its sender's label.

private const val COST_DIGITS = 4

/** `TaskCreated` as a `tool_call` named by the task's sanitized label, which [labels] remembers for its messages. */
internal fun taskCreatedUpdate(
    labels: MutableMap<TaskId, String>,
    task: TaskId,
    label: String,
): JsonObject {
    val title = sanitize(label)
    labels[task] = title
    return update(Updates.TOOL_CALL) {
        put("toolCallId", task.toString())
        put("title", "task: $title")
        put("kind", "other")
        put("status", ToolStatus.IN_PROGRESS)
    }
}

/** `TaskCompleted` as the matching `tool_call_update`, same id as [taskCreatedUpdate] gave it, now completed. */
internal fun taskCompletedUpdate(
    task: TaskId,
    costUsd: Double,
    exitCode: Int?,
): JsonObject {
    val cost = formatDecimal(costUsd, COST_DIGITS)
    val summary = if (exitCode != null) "finished (\$$cost), exit $exitCode" else "finished (\$$cost)"
    return update(Updates.TOOL_CALL_UPDATE) {
        put("toolCallId", task.toString())
        put("status", ToolStatus.COMPLETED)
        put("content", textContent(summary))
    }
}

/**
 * `TaskMessage` as an agent message chunk, prefixed with the sender's label; `from` `null` (the parent or the user)
 * gets no prefix, and a sender this connection never saw created falls back to its bare id.
 */
internal fun taskMessageUpdate(
    labels: Map<TaskId, String>,
    from: TaskId?,
    text: String,
): JsonObject {
    val clean = sanitize(text)
    val rendered = if (from == null) clean else "${labels[from] ?: from.toString()}: $clean"
    return update(Updates.AGENT_MESSAGE) { put("content", textBlock(rendered)) }
}
