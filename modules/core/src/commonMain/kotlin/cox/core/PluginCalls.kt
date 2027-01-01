package cox.core

import cox.protocol.CallId
import cox.protocol.CoreError
import cox.protocol.CoreException
import cox.protocol.Event
import cox.protocol.Job
import cox.protocol.Level
import cox.protocol.ModelId
import cox.protocol.Provider
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.ProviderId
import cox.protocol.Request
import cox.protocol.StoreException
import cox.protocol.Tier
import cox.protocol.ToolResult
import cox.protocol.TurnId
import cox.protocol.Usage
import cox.protocol.UsageRow
import cox.tokens.estimate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.JsonElement

/**
 * A plugin's ways into its session (the archive's `plugin_model.rs`). Its tool calls take the model's own path: the
 * `PreToolUse` hook, the permission engine, the sandbox and the archive, with any approval naming the plugin, so the
 * engine stays the one place a call is allowed. Its model calls go through the router, the budget gate and the usage
 * ledger, one row each, attributed to the plugin.
 */
public class PluginCalls internal constructor(
    private val live: Live,
    // Whether no turn runs now, so a signal an earlier interrupt completed may be replaced.
    private val idle: () -> Boolean,
) {
    private val setup = live.setup

    /**
     * Runs tool [name] with [input] for plugin [pluginId] as the model's call would run (`cox_invoke_tool`): hooks,
     * the permission engine with any approval naming the plugin, the sandbox and the archive. A denial or an unknown
     * tool is a result with `ok = false`.
     */
    public suspend fun invokeTool(
        pluginId: String,
        name: String,
        input: JsonElement,
    ): ToolResult {
        val signal = signal()
        // `ToolCallRequested` carries no origin, so the transcript says whose call follows.
        val origin = "plugin $pluginId"
        live.emit(Event.Notice(Level.INFO, "$origin runs $name"))
        val asked = Requested(CallId.new(), name, input, signature = null)
        val images = ToolImages(live)
        val model = (live.route(confirmThink = true) as? Routed.To)?.route?.model
        val result = ToolBatch(live, TurnId.new(), signal, images, model, origin).run(listOf(asked)).single().second
        images.report()
        return result
    }

    /**
     * One model call for plugin [pluginId] at [tier] (`cox_model_call`), through the router, the budget gate and the
     * ledger. Throws [CoreException]: a budget refusal is [CoreError.Budget].
     */
    public suspend fun modelCall(
        pluginId: String,
        tier: Tier,
        request: Request,
    ): List<ProviderEvent> {
        // The host function clamps to the grant already; this is the one seam every path back to the router takes,
        // so it refuses `think` itself rather than trust every caller to have clamped.
        if (tier ==
            Tier.THINK
        ) {
            throw CoreException(CoreError.Denied("a plugin model call may not reach the think tier"))
        }
        val job = Job.Plugin(pluginId)
        val route =
            when (val routed = Router.pick(setup.config, job, tier, Overrides(), confirmThink = true)) {
                is Routed.To -> routed.route
                is Routed.Refused -> throw CoreException(CoreError.Config(TIERS_KEY, routed.error.notice()))
            }
        return call(job, route, request)
    }

    /**
     * One call to [section], a provider section plugin [pluginId] serves, for [model] (a decision's call-out), gated
     * and ledgered as a cheap-tier call. Throws [CoreException].
     */
    public suspend fun callOwn(
        pluginId: String,
        section: String,
        model: String,
        request: Request,
    ): List<ProviderEvent> {
        // Only a section a plugin serves has a backend of its own; any other name would reach the main provider.
        if (section !in setup.pluginProviders) {
            throw CoreException(CoreError.Denied("`$section` is not a plugin provider section"))
        }
        // A decision's call-out is cheap-tier work by nature, so it is gated, ledgered and counted like one.
        val route =
            Route(
                Tier.CHEAP,
                ProviderId.Plugin(section),
                ModelId(model),
                request.effort,
                request.thinking,
                request.maxTokens,
            )
        return call(Job.Plugin(pluginId), route, request)
    }

    private suspend fun call(
        job: Job,
        route: Route,
        request: Request,
    ): List<ProviderEvent> {
        val budget = setup.config.budget
        val spent = live.dial { spentUsd }
        // A plugin call has no "warned once" of its own to flip, so a warning is just a go-ahead here.
        if (Budget.decide(spent, budget.sessionUsd, budget.warnAt, alreadyWarned = true) == Budget.Decision.STOP) {
            throw CoreException(CoreError.Budget(spent, budget.sessionUsd))
        }
        // The host sets the tier, the model and the job; the rest of the plugin's request rides unchanged.
        val sent = request.copy(tier = route.tier, job = job, model = route.model)
        val provider =
            (route.provider as? ProviderId.Plugin)?.let { setup.pluginProviders[it.section] } ?: setup.provider
        val asked = setup.timeSource.markNow()
        val events = streamed(provider, sent)
        val usage =
            events.filterIsInstance<ProviderEvent.Usage>().lastOrNull()?.usage
                ?: unreported(sent, asked.elapsedNow().inWholeMilliseconds)
        ledger(UsageRow(live.id, 0, job, route.tier, provider.id, route.model, route.effort, usage))
        if (Budget.counts(route.tier, budget.cheapCounts)) live.dial { spentUsd += usage.costUsd }
        return events
    }

    private suspend fun streamed(
        provider: Provider,
        request: Request,
    ): List<ProviderEvent> =
        try {
            interruptible(signal()) { provider.stream(request).toList() }
        } catch (failure: ProviderException) {
            throw CoreException(CoreError.Provider(failure.error), failure)
        } ?: throw CoreException(CoreError.Interrupted)

    private suspend fun ledger(row: UsageRow) {
        try {
            setup.store.usageInsert(row)
        } catch (failure: StoreException) {
            throw CoreException(CoreError.Store(failure.error), failure)
        }
    }

    // Between turns an earlier interrupt may have completed the signal, which would deny this call as interrupted.
    private suspend fun signal(): Deferred<Unit> {
        val idle = idle()
        return live.dial {
            if (idle && interrupt.isCompleted) CompletableDeferred<Unit>().also { interrupt = it } else interrupt
        }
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

    private companion object {
        const val TIERS_KEY = "tiers"
    }
}
