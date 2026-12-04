package cox.cli

import cox.core.Session
import cox.protocol.CallId
import cox.protocol.CoxJson
import cox.protocol.Decision
import cox.protocol.Event
import cox.protocol.Submission
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Duration

/** Who answers the asks of a headless turn. */
internal class Approver(
    /** How long an ask waits for a driver line; `null` under `never`, where every ask is denied at once. */
    val timeout: Duration?,
    /** The driver's lines: `{"approve":"<call id>"}` or `{"deny":"<call id>","reason":"…"}`. */
    val lines: suspend () -> String?,
)

internal const val NO_APPROVER = "no approver in headless mode"

/** Where a headless run prints, and in which shape. */
internal class Output(
    val format: OutputFormat,
    val console: Console,
)

/**
 * Runs [turn] on [session] to its end, printing what [output] shows, and folds its events into [outcome], which a
 * run of more than one turn shares. The turn runs on its own coroutine, so an ask in the middle of it can be
 * answered from here.
 */
internal suspend fun drive(
    session: Session,
    turn: Submission.UserTurn,
    approver: Approver,
    output: Output,
    outcome: Outcome = Outcome(),
): Outcome =
    coroutineScope {
        val run = Run(session, output, approver, outcome, this)
        val running = launch { session.submit(turn) }
        val reader = approver.timeout?.let { launch { run.readDecisions() } }
        while (true) {
            // Biased to the events: one already waiting is printed before the end of the turn is noticed.
            val event =
                select<Event?> {
                    session.events.onReceiveCatching { it.getOrNull() }
                    running.onJoin { null }
                } ?: break
            run.handle(event)
        }
        while (true) run.handle(session.events.tryReceive().getOrNull() ?: break)
        reader?.cancel()
        run.done()
        run.outcome
    }

private class Run(
    val session: Session,
    val output: Output,
    val approver: Approver,
    val outcome: Outcome,
    val scope: CoroutineScope,
) {
    private val streaming = output.format == OutputFormat.STREAM_JSON
    private val pending = mutableMapOf<CallId, Job>()

    // This surface prints, so every event passes the one redaction first; folding the scrubbed copy keeps the result,
    // the alias and the text output scrubbed too.
    suspend fun handle(raw: Event) {
        val event = scrubEvent(raw)
        if (streaming) output.console.out(CoxJson.encodeToString(Event.serializer(), event))
        if (event is Event.ApprovalRequired) ask(event.call.id)
        val alias = outcome.fold(event)
        if (streaming && alias != null) output.console.out(alias.toString())
    }

    suspend fun readDecisions() {
        while (true) {
            val line = approver.lines() ?: return
            // A line that is no decision is ignored, so a stray log line can approve nothing.
            val (id, decision) = decisionLine(line) ?: continue
            pending.remove(id)?.cancel()
            session.submit(Submission.Approve(id, decision))
        }
    }

    fun done() {
        pending.values.forEach { it.cancel() }
    }

    private suspend fun ask(id: CallId) {
        val timeout = approver.timeout
        if (timeout == null) {
            session.submit(Submission.Approve(id, Decision.Deny(NO_APPROVER)))
            return
        }
        pending[id] =
            scope.launch {
                delay(timeout)
                pending.remove(id)
                val reason = "no decision from the driver within ${timeout.inWholeSeconds}s"
                session.submit(Submission.Approve(id, Decision.Deny(reason)))
            }
    }
}

/** One driver line as a decision; `null` for anything else. */
internal fun decisionLine(line: String): Pair<CallId, Decision>? {
    val fields =
        try {
            CoxJson.parseToJsonElement(line) as? JsonObject
        } catch (_: SerializationException) {
            null
        } ?: return null
    val approve = fields.text("approve")
    val id = callId(approve ?: fields.text("deny"))
    return when {
        id == null -> null
        approve != null -> id to Decision.Allow
        else -> id to Decision.Deny(fields.text("reason") ?: "denied by driver")
    }
}

private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun callId(text: String?): CallId? = text?.let { runCatching { CallId(it) }.getOrNull() }
