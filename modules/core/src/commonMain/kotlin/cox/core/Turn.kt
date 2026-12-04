package cox.core

import cox.protocol.CoreError
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Job
import cox.protocol.Level
import cox.protocol.ModelId
import cox.protocol.StopReason
import cox.protocol.Submission
import cox.protocol.Tier
import cox.protocol.TurnId
import cox.protocol.formatUsd
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred

/**
 * One user turn: the user's message, then provider calls and tool batches until the model stops asking for
 * tools, a limit is reached or the turn is interrupted. Whatever happens, a turn that started ends with exactly
 * one `TurnDone`, and nothing is emitted after it.
 */
internal class Turn(
    private val live: Live,
    private val interrupt: Deferred<Unit>,
) {
    private val id = TurnId.new()
    private val setup = live.setup
    private var providerCalls = 0
    private var started = false
    private var done = false

    suspend fun run(input: Submission.UserTurn) {
        // A turn that confirms the think tier runs on it, whatever tier the session is on.
        val mainTier = live.dial { overrides.mainTier } ?: setup.tier
        if (input.confirmThink && mainTier != Tier.THINK) live.dial { routed = Tier.THINK }
        try {
            when (val routed = live.route(input.confirmThink)) {
                is Routed.Refused -> {
                    refuse(routed.error)
                }

                is Routed.To -> {
                    begin(input, routed.route)
                    var stop: StopReason? = null
                    while (stop == null) stop = step()
                    finish(stop)
                }
            }
        } catch (cancelled: CancellationException) {
            // The caller went away, which is not an interrupt; the rollout still gets the end of the turn.
            if (started) finish(StopReason.Interrupted)
            throw cancelled
        } finally {
            live.dial { routed = null }
        }
    }

    private suspend fun refuse(error: RouteError) {
        when (error) {
            is RouteError.NeedsConfirm -> {
                start(error.tier, error.model)
                live.emit(Event.Notice(Level.WARN, error.notice()))
                finish(StopReason.Refusal(error.notice()))
            }

            is RouteError.UnknownProvider -> {
                start(setup.tier, ModelId(setup.config.tiers[setup.tier].model))
                finish(misrouted(error))
            }
        }
    }

    private suspend fun misrouted(error: RouteError): StopReason {
        live.emit(Event.Error(CoreError.Config(TIERS_KEY, error.notice()), fatal = false))
        return StopReason.Error
    }

    private suspend fun start(
        tier: Tier,
        model: ModelId,
    ): Int {
        started = true
        val seq = live.dial { ++turnSeq }
        live.emit(Event.TurnStarted(id, seq, Job.Main, tier, model))
        return seq
    }

    private suspend fun begin(
        input: Submission.UserTurn,
        route: Route,
    ) {
        val images = setup.provider.acceptsImages(route.model)
        val (kept, held) = Context.admit(input.attachments, route.model, images)
        val seq = start(route.tier, route.model)
        live.index(seq, input.text)
        Checkpoints(live).markTurn(seq)
        val item = ItemId.new()
        live.emit(Event.ItemStarted(item, ItemKind.UserMessage(input.text, kept)))
        live.emit(Event.ItemDone(item))
        held.forEach { live.emit(Event.Notice(Level.WARN, it)) }
    }

    private suspend fun finish(stop: StopReason) {
        if (done) return
        done = true
        live.emit(Event.TurnDone(id, stop))
    }

    /** One provider call and the tools it asked for. `null` means the model wants another call. */
    private suspend fun step(): StopReason? =
        when {
            interrupt.isCompleted -> {
                StopReason.Interrupted
            }

            providerCalls >= setup.config.core.maxTurns -> {
                StopReason.MaxTurns
            }

            else -> {
                providerCalls += 1
                when (val routed = live.route(confirmThink = true)) {
                    is Routed.Refused -> misrouted(routed.error)
                    is Routed.To -> if (overBudget()) StopReason.Budget else call(routed.route)
                }
            }
        }

    private suspend fun overBudget(): Boolean {
        val budget = setup.config.budget
        val (decision, spent) =
            live.dial {
                val decision = Budget.decide(spentUsd, budget.sessionUsd, budget.warnAt, budgetWarned)
                if (decision == Budget.Decision.WARN) budgetWarned = true
                decision to spentUsd
            }
        if (decision == Budget.Decision.WARN) {
            val text = "budget \$${formatUsd(spent)} of \$${formatUsd(budget.sessionUsd)}"
            live.emit(Event.Notice(Level.BUDGET, text))
        }
        return decision == Budget.Decision.STOP
    }

    private suspend fun call(route: Route): StopReason? = Exchange(live, id, providerCalls, interrupt).run(route)

    private companion object {
        const val TIERS_KEY = "tiers"
    }
}
