package cox.core

import cox.models.PriceTable
import cox.pluginapi.Advice
import cox.pluginapi.DecidePoint
import cox.pluginapi.Question
import cox.protocol.Advisor
import cox.protocol.Event
import cox.protocol.Job
import cox.protocol.Tier
import cox.sanitize.scrub
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Duration.Companion.milliseconds

/**
 * The session's side of the decision points (the archive's `advise.rs`): asks the advisor `[plugins.decide]` names,
 * applies the point's one-way rule from [Router] and records every answer as [Event.Advised]. The one place a turn
 * waits on a plugin's answer, and apart from [Router] because routing stays pure.
 */
internal class Advise(
    private val live: Live,
) {
    private val setup = live.setup
    private val decide = setup.config.plugins.decide

    /**
     * This user turn's route: `route` advice applied to the static pick [route], which stands on silence, lateness,
     * low confidence or when the point is off. A followed tier is kept as the turn's routed tier, so every provider
     * call of the turn uses it. Never asked for a `think` turn or pick, or after `/model` pinned the tier.
     */
    suspend fun routeTurn(
        route: Route,
        prompt: String,
        confirmThink: Boolean,
    ): Route {
        val asked = question(route, prompt, confirmThink)
        val budget = decide.routeMs.milliseconds
        // The core holds the budget itself, so an advisor that overruns its own deadline is late, never a slow turn.
        val given = asked?.let { withTimeoutOrNull(budget) { it.advisor.advise(it.question, budget) } }
        // A note belongs to `approve_hint`: untrusted text with no use here stays out of the rollout.
        return if (asked == null || given == null) route else follow(route, asked, given.copy(note = null))
    }

    // The question for this turn, or `null` when the point is off, the tier was asked for, or nothing but the static
    // pick is on offer.
    private suspend fun question(
        route: Route,
        prompt: String,
        confirmThink: Boolean,
    ): Asked? {
        val plugin = decide.route
        val advisor = plugin?.let { setup.advisors[it] }
        val (overrides, usage) = live.dial { overrides to lastUsage }
        val explicit = confirmThink || route.tier == Tier.THINK || overrides.mainTier != null
        if (plugin == null || advisor == null || explicit) return null
        val prefix = usage?.let { it.inputTokens.toLong() + it.cacheReadTokens + it.cacheWriteTokens } ?: 0L
        val offer = Router.routeOffer(route.tier).filter { it != Tier.CHEAP || cheapPays(route, overrides, prefix) }
        val question =
            Question(
                point = DecidePoint.Route,
                state =
                    buildJsonObject {
                        put("static", wire(route.tier))
                        // The rollout's redaction, cut to the question's size.
                        put("prompt", scrub(prompt).take(PROMPT_CHARS))
                    },
                options = offer.map { wire(it).content },
            )
        return Asked(plugin, advisor, question, offer).takeUnless { offer.all { it == route.tier } }
    }

    private suspend fun follow(
        route: Route,
        asked: Asked,
        advice: Advice,
    ): Route {
        var (tier, applied) = Router.applyRoute(route.tier, asked.offer, advice, decide.minConfidence)
        var chosen = route
        if (tier != route.tier) {
            live.dial { routed = tier }
            when (val advised = live.route(confirmThink = true)) {
                is Routed.To -> {
                    chosen = advised.route
                }

                // A tier that cannot route is no reason to fail a turn the static pick can run.
                is Routed.Refused -> {
                    live.dial { routed = null }
                    applied = false
                }
            }
        }
        live.emit(Event.Advised(DecidePoint.Route, asked.plugin, advice, applied))
        return chosen
    }

    // Prices from the catalog the ledger uses; an unpriced model shows no saving, so `cheap` is not offered.
    private fun cheapPays(
        code: Route,
        overrides: Overrides,
        prefix: Long,
    ): Boolean {
        val prices = PriceTable.builtin
        val cheap = Router.pick(setup.config, Job.Main, Tier.CHEAP, overrides, confirmThink = true)
        val cheapPrice = (cheap as? Routed.To)?.route?.model?.let(prices::priceFor)
        val codePrice = prices.priceFor(code.model)
        return cheapPrice != null && codePrice != null &&
            Router.cheapPays(cheapPrice, codePrice, prefix, decide.routeMargin)
    }

    private class Asked(
        val plugin: String,
        val advisor: Advisor,
        val question: Question,
        val offer: List<Tier>,
    )

    private fun wire(tier: Tier): JsonPrimitive = JsonPrimitive(tier.name.lowercase())

    private companion object {
        // How much of the prompt a `route` question carries: about 2k tokens.
        const val PROMPT_CHARS = 8_000
    }
}
