package cox.core

import cox.protocol.CompactReason
import cox.protocol.CoreError
import cox.protocol.Event
import cox.protocol.Request
import cox.protocol.StopReason
import cox.protocol.TurnId
import cox.protocol.Usage
import cox.protocol.UsageRow
import cox.tokens.estimate
import kotlinx.coroutines.Deferred

/**
 * One provider call of a turn and the tool batch it asked for: the request, its context breakdown, the streamed
 * answer, the ledger row.
 */
internal class Exchange(
    private val live: Live,
    private val turn: TurnId,
    // Which provider call of the turn this is, from 1.
    private val ordinal: Int,
    private val interrupt: Deferred<Unit>,
    private val images: ToolImages,
) {
    private val setup = live.setup

    /** The reason the turn stops here, or `null` when the model wants another call. */
    suspend fun run(route: Route): StopReason? {
        val request = fitted(route).copy(job = live.job)
        live.emit(Event.ContextBreakdown(turn, breakdown(route, request)))
        val reply = Reply(live)
        val asked = setup.timeSource.markNow()
        val whole = interruptible(interrupt) { reply.collect(setup.provider.stream(request)) }
        val failure = reply.error
        return when {
            whole == null -> {
                reply.close()
                StopReason.Interrupted
            }

            failure != null -> {
                live.emit(Event.Error(CoreError.Provider(failure), fatal = false))
                StopReason.Error
            }

            else -> {
                val usage = reply.usage ?: unreported(request, asked.elapsedNow().inWholeMilliseconds)
                settle(route, reply, usage)
            }
        }
    }

    // Still too long after a compaction, it is sent all the same: the estimate is rough, and the provider knows.
    private suspend fun fitted(route: Route): Request {
        val request = request(route)
        val compaction = Compaction(live, interrupt)
        val shorter = compaction.due(request, window(route)) && compaction.run(CompactReason.PRE_CALL)
        return if (shorter) request(route) else request
    }

    private suspend fun request(route: Route): Request {
        val moved = live.dial { routed != null }
        val (cleared, turnStart, found) = live.read { Triple(cleared(), turnStart, foundTools) }
        forgetCleared(cleared.turns)
        val all = cleared.messages
        // A turn moved to another tier must not replay the thinking of earlier turns: a signature binds a block
        // to the model that wrote it. Only this request leaves them out; the history keeps them.
        val sent = if (moved) Router.stripThinking(all.take(turnStart)) + all.drop(turnStart) else all
        val around = Surroundings(setup.cwd, date = "", mode = live.mode(), hookContext = live.dial { startupContext })
        val stable = setup.stable.copy(repoMap = live.dial { repoMap?.text }.orEmpty())
        return Context.assemble(sent, route, offeredTools(setup.tools.map { it.spec }, found), around, stable)
    }

    private fun History.cleared(): Microcompact.Cleared =
        Microcompact(setup.config.context).clear(messages, turnMarks.map { it.index }, archives)

    // A pointer must not send the model to a result that this request no longer carries.
    private suspend fun forgetCleared(turns: Int) {
        live.dial {
            if (turns != clearedTurns) dedup.clear()
            clearedTurns = turns
        }
    }

    private suspend fun breakdown(
        route: Route,
        request: Request,
    ): cox.protocol.ContextBreakdown =
        Context.breakdown(request, estimate(request).tokens, window(route), live.dial { lastUsage })

    // The window is the configured row of the model, else what the provider itself reports when that is a real
    // number.
    private fun window(route: Route): Int? {
        val config = setup.config
        val listed =
            config.providers
                .modelsFor(config.tiers[route.tier].provider)
                .firstOrNull { it.id == route.model.value }
                ?.contextWindow
                ?.takeIf { it > 0 }
        val reported =
            setup.provider.capabilities.maxContext
                .takeIf { it > 0 && it < Int.MAX_VALUE }
        return listed ?: reported
    }

    // A provider that reports no usage still gets a ledger row, marked as an estimate.
    private fun unreported(
        request: Request,
        latencyMs: Long,
    ): Usage =
        Usage(
            inputTokens = estimate(request).tokens,
            outputTokens = 0,
            cacheReadTokens = 0,
            cacheWriteTokens = 0,
            estimated = true,
            costUsd = 0.0,
            latencyMs = latencyMs,
        )

    private suspend fun settle(
        route: Route,
        reply: Reply,
        usage: Usage,
    ): StopReason? {
        val row = UsageRow(live.id, ordinal, live.job, route.tier, setup.provider.id, route.model, route.effort, usage)
        setup.store.usageInsert(row)
        live.dial {
            lastUsage = usage
            rounds += 1
            if (Budget.counts(route.tier, setup.config.budget.cheapCounts)) spentUsd += usage.costUsd
        }
        live.emit(Event.Usage(turn, usage))
        live.emit(Event.ItemDone(reply.assistant))
        return when {
            reply.calls.isEmpty() -> {
                live.index(reply.text)
                reply.stop as? StopReason.Refusal ?: StopReason.EndTurn
            }

            else -> {
                ToolBatch(live, turn, interrupt, images, route.model).run(reply.calls)
                if (interrupt.isCompleted) StopReason.Interrupted else null
            }
        }
    }
}
