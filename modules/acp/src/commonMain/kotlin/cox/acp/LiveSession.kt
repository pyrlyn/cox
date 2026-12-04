package cox.acp

import cox.jsonrpc.RpcError
import cox.jsonrpc.RpcException
import cox.protocol.Event
import cox.protocol.StopReason
import cox.protocol.Submission
import cox.protocol.TaskId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * One ACP session over one cox session. Its forwarder reads the session's events for the session's whole life and
 * sends each as `session/update`s; the prompt that is running gets every event too, to answer approvals and to see
 * the turn end. Prompts run one at a time, as ACP has one in flight.
 */
internal class LiveSession(
    private val hosted: Hosted,
    private val link: ClientLink,
    /** The working directory `session/new` named; `session/load` must name the same one. */
    val cwd: String,
) {
    private val prompts = Mutex()
    private val watch = Mutex()
    private var driver: SendChannel<Event>? = null
    private var forwarder: Job? = null

    fun start(scope: CoroutineScope) {
        forwarder = scope.launch { forward() }
    }

    /** `session/cancel`: stops the turn that is running, if one is. */
    suspend fun cancel() {
        hosted.session.interrupt()
    }

    suspend fun close() {
        forwarder?.cancel()
        hosted.close()
    }

    private suspend fun forward() {
        val calls = CallTable()
        try {
            for (event in hosted.session.events) {
                // The prompt sees the event before its updates are sent; a turn's last update goes out before
                // the event after it is read, so the prompt's answer never overtakes an update of its turn.
                watch.withLock { driver }?.send(event)
                val sent = updatesFor(calls, event, cwd).all { link.send(it) }
                if (!sent) break
            }
        } finally {
            watch.withLock { driver }?.close()
        }
    }

    /** Runs one user turn for `session/prompt` and answers with its stop reason. */
    suspend fun prompt(blocks: List<JsonElement>): JsonObject =
        prompts.withLock {
            val events = Channel<Event>(Channel.UNLIMITED)
            watch.withLock { driver = events }
            try {
                coroutineScope {
                    val parts = promptParts(blocks)
                    val turn =
                        launch { hosted.session.submit(Submission.UserTurn(parts.text, parts.attachments, false)) }
                    val stop = follow(events)
                    turn.join()
                    stop ?: throw RpcException(RpcError.INTERNAL)
                    stopDetail(stop)?.let { link.send(update(Updates.AGENT_MESSAGE) { put("content", textBlock(it)) }) }
                    buildJsonObject { put("stopReason", mapStop(stop)) }
                }
            } finally {
                watch.withLock { driver = null }
            }
        }

    /** Follows the turn to its end, answering its approvals; `null` when the session closed first. */
    private suspend fun follow(events: Channel<Event>): StopReason? {
        // Labels of tasks created during this prompt, so a message from a sibling is shown by name.
        val labels = HashMap<TaskId, String>()
        while (true) {
            val event = events.receiveCatching().getOrNull() ?: return null
            if (event is Event.TurnDone) return event.stop
            react(event, labels)
        }
    }

    private suspend fun react(
        event: Event,
        labels: MutableMap<TaskId, String>,
    ) {
        when (event) {
            is Event.ApprovalRequired -> {
                val decision = askPermission(link, event.call, event.source?.agent)
                hosted.session.submit(Submission.Approve(event.call.id, decision))
            }

            is Event.TaskCreated -> {
                link.send(taskCreatedUpdate(labels, event.task, event.label))
            }

            is Event.TaskCompleted -> {
                link.send(taskCompletedUpdate(event.task, event.costUsd, event.exitCode))
            }

            is Event.TaskMessage -> {
                link.send(taskMessageUpdate(labels, event.from, event.text))
            }

            // Every other event reaches the client through the forwarder alone.
            else -> {}
        }
    }
}
