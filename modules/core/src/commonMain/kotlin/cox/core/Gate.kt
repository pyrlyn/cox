package cox.core

import cox.protocol.DecidedBy
import cox.protocol.Decision
import cox.protocol.Event
import cox.protocol.SandboxMode
import cox.protocol.Source
import cox.protocol.Tool
import cox.protocol.ToolCall
import cox.protocol.Why
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.selects.select
import kotlinx.serialization.json.JsonElement

/** What the gate concluded for a call. */
internal sealed interface Gated {
    /** Run [call]; an edit may have changed its input. */
    class Run(
        val call: ToolCall,
    ) : Gated

    /** Do not run it; the model reads [reason]. */
    class Refused(
        val reason: String,
    ) : Gated
}

/**
 * Takes one call through the permission decision, asking the user when the decision says so. Calls go through
 * one at a time, so the user answers one question at a time and a grant given for the session covers the calls
 * behind it in the same batch.
 */
internal class Gate(
    private val live: Live,
    private val interrupt: Deferred<Unit>,
    // Who asked for the calls when it is not the model: a plugin's `cox_invoke_tool`, named on the approval.
    private val origin: String? = null,
) {
    suspend fun pass(
        tool: Tool,
        requested: ToolCall,
    ): Gated {
        var call = requested
        var verdict: Gated? = null
        while (verdict == null) {
            when (val outcome = live.verdict(call)) {
                is Outcome.Allow -> {
                    verdict = Gated.Run(call)
                }

                is Outcome.Deny -> {
                    live.emit(Event.ApprovalDecided(call.id, Decision.Deny(outcome.reason), outcome.by))
                    verdict = Gated.Refused(outcome.reason)
                }

                is Outcome.Ask -> {
                    when (val answer = ask(call, outcome.why)) {
                        // A grant for the session is recorded by the fold, from the answer just emitted.
                        Decision.Allow, Decision.AllowForSession -> verdict = Gated.Run(call)

                        is Decision.Deny -> verdict = Gated.Refused(answer.reason)

                        // A rewritten input is a new call as far as the decision goes: it is judged again.
                        is Decision.Edit -> call = rate(call, tool, answer.input)
                    }
                }
            }
        }
        return verdict
    }

    private fun rate(
        call: ToolCall,
        tool: Tool,
        input: JsonElement,
    ): ToolCall =
        call.copy(
            input = input,
            risk = tool.risk(input),
            subject = tool.subject(input),
            segments = tool.segments(input),
        )

    // Parks the call until an approval answers it; an interrupted turn answers no.
    private suspend fun ask(
        call: ToolCall,
        why: Why,
    ): Decision {
        val answer = CompletableDeferred<Decision>()
        live.dial { waiting[call.id] = answer }
        live.emit(Event.ApprovalRequired(call, why, Source(live.id, agent = origin)))
        val decision =
            try {
                select<Decision> {
                    interrupt.onAwait { Decision.Deny(INTERRUPTED) }
                    answer.onAwait { it }
                }
            } finally {
                live.dial { waiting.remove(call.id) }
            }
        live.emit(Event.ApprovalDecided(call.id, decision, DecidedBy.USER))
        return decision
    }

    private companion object {
        const val INTERRUPTED = "interrupted"
    }
}

/** The permission engine's verdict on [call] now, with the session's mode, policy, sandbox and grants. */
internal suspend fun Live.verdict(call: ToolCall): Outcome = judge()(call)

/** [verdict] for many calls at once: the mode and the grants are read now and hold for all of them. */
internal suspend fun Live.judge(): (ToolCall) -> Outcome {
    val config = setup.config
    // The mode in effect, not the configured one: a sandbox nobody applies confines nothing.
    val sandbox = if (setup.confines) config.sandbox.mode else SandboxMode.DANGER_FULL_ACCESS
    val mode = mode()
    val grants = read { grants }
    return { call -> permission.decide(call, mode, config.permissions.approval, sandbox, grants) }
}
