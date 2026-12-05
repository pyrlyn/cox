package cox.core

import cox.models.PriceTable
import cox.pluginapi.Advice
import cox.pluginapi.Answer
import cox.pluginapi.DecidePoint
import cox.pluginapi.Question
import cox.pluginapi.QuestionItem
import cox.protocol.Advisor
import cox.protocol.Content
import cox.protocol.CoxJson
import cox.protocol.Event
import cox.protocol.Job
import cox.protocol.Level
import cox.protocol.Message
import cox.protocol.Risk
import cox.protocol.Role
import cox.protocol.SandboxMode
import cox.protocol.Tier
import cox.protocol.ToolCall
import cox.sanitize.sanitize
import cox.sanitize.scrub
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Duration.Companion.milliseconds

/**
 * The session's side of the decision points (the archive's `advise.rs` and the `risk` part of `monotone.rs`): asks
 * the advisor `[plugins.decide]` names, applies the point's one-way rule (`route` only down, `risk` only up) and
 * records every answer as [Event.Advised]. The one place a turn waits on a plugin's answer, and apart from [Router]
 * because routing stays pure.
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

    /**
     * [calls] (one tool batch, after `PreToolUse`) with `risk` advice applied, before the engine judges them: one
     * question for the batch. A call is an item only when raising it to destructive would turn the engine's allow into
     * an ask or a denial, so a read-only call, a call already asked, or `bypass` never waits on a plugin.
     */
    suspend fun risk(calls: List<ToolCall>): List<ToolCall> {
        val advisor = decide.risk?.let { setup.advisors[it] } ?: return calls
        val asked = calls.indices.filter { changes(calls[it]) }
        val question = if (asked.isEmpty()) null else riskQuestion(calls, asked)
        val given = question?.let { askRisk(advisor, it) }
        return if (question == null || given == null) calls else raised(calls, asked, question, advisor.id, given)
    }

    // The advice for [question] within `risk_ms`, or `null`; a late answer leaves a notice.
    private suspend fun askRisk(
        advisor: Advisor,
        question: Question,
    ): Advice? {
        val budget = decide.riskMs.milliseconds
        val started = setup.timeSource.markNow()
        // The core holds the budget itself, as for `route`.
        val answered = withTimeoutOrNull(budget) { listOf(advisor.advise(question, budget)) }
        val given = answered?.single()
        // A plugin advisor gives up on the same budget and answers silence, so silence at the deadline is late too.
        if (given == null && (answered == null || started.elapsedNow() >= budget)) {
            val late = "plugin ${advisor.id} gave no risk advice within ${decide.riskMs} ms"
            live.emit(Event.Notice(Level.INFO, "$late; the classifier's risk stands"))
        }
        return given
    }

    // [calls] with [given] applied to the [asked] ones, only up, and the answer recorded.
    private suspend fun raised(
        calls: List<ToolCall>,
        asked: List<Int>,
        question: Question,
        plugin: String,
        given: Advice,
    ): List<ToolCall> {
        val out = calls.toMutableList()
        var applied = false
        val answers = (given.answer as? Answer.Items)?.answers
        // The host checks the shape too; checked again so an advisor that is not a plugin cannot pin one call's answer
        // on another.
        if (answers != null && question.fits(given.answer)) {
            for ((i, answer) in asked.zip(answers)) {
                val (risk, raised) = raiseRisk(out[i].risk, given.copy(answer = answer), decide.minConfidence)
                out[i] = out[i].copy(risk = risk)
                applied = applied || raised
            }
        }
        // Only an applied note is kept: it carries the probabilities behind the raise.
        val note = given.note?.takeIf { applied }?.let(::cleanNote)
        live.emit(Event.Advised(DecidePoint.Risk, plugin, given.copy(note = note), applied))
        return out
    }

    // Whether raising [call] to destructive would change the engine's allow.
    private suspend fun changes(call: ToolCall): Boolean =
        call.risk != Risk.READ_ONLY &&
            call.risk != Risk.DESTRUCTIVE &&
            live.verdict(call) is Outcome.Allow &&
            live.verdict(call.copy(risk = Risk.DESTRUCTIVE)) !is Outcome.Allow

    // What the batch shares, then what each asked call is; never a tool's output.
    private suspend fun riskQuestion(
        calls: List<ToolCall>,
        asked: List<Int>,
    ): Question {
        val task = live.read { messages }.lastRequest().orEmpty()
        val config = setup.config
        return Question(
            point = DecidePoint.Risk,
            state =
                buildJsonObject {
                    put("task", clip(task))
                    put("cwd", setup.cwd)
                    put("workspace_roots", JsonArray(config.core.workspaceRoots.map(::JsonPrimitive)))
                    put("sandbox", CoxJson.encodeToJsonElement(SandboxMode.serializer(), config.sandbox.mode))
                },
            items =
                asked.map { i ->
                    val call = calls[i]
                    QuestionItem(
                        buildJsonObject {
                            put("tool", call.name)
                            put("subject", clip(call.subject))
                            put("input", clip(call.input.toString()))
                            put("classifier_risk", CoxJson.encodeToJsonElement(Risk.serializer(), call.risk))
                        },
                    )
                },
        )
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

    internal companion object {
        // How much of the prompt a `route` question carries: about 2k tokens.
        const val PROMPT_CHARS = 8_000

        // How much of a call's input, subject or the task a `risk` question carries.
        const val INPUT_CHARS = 2_000

        // How much of a plugin's note reaches the rollout.
        const val NOTE_CHARS = 200

        // How much of the last request a question takes, before the redaction clips it again.
        const val REQUEST_CHARS = 500

        private val SCALE = listOf(Risk.READ_ONLY, Risk.WRITE, Risk.EXEC, Risk.DESTRUCTIVE)

        // Half a level: a score rounds to the nearest level of the scale.
        private const val HALF = 0.5

        /**
         * `max(builtin, advised)`: a confident severity score rounded onto the scale from read-only (0) to destructive
         * (3); anything else keeps [builtin]. The risk, and whether the advice raised it.
         */
        fun raiseRisk(
            builtin: Risk,
            advice: Advice,
            minConfidence: Double,
        ): Pair<Risk, Boolean> {
            val score = (advice.answer as? Answer.Score)?.value
            val confident = (advice.confidence ?: return builtin to false) >= minConfidence
            val advised =
                score?.takeIf { confident && it.isFinite() }?.let { value ->
                    SCALE.lastOrNull { SCALE.indexOf(it) - HALF <= value }
                }
            return if (advised != null && SCALE.indexOf(advised) > SCALE.indexOf(builtin)) {
                advised to true
            } else {
                builtin to false
            }
        }

        // The same redaction the rollout gets, clipped to a question's size.
        private fun clip(text: String): String = scrub(text).take(INPUT_CHARS)

        // No escapes, at most [NOTE_CHARS], and none when only blanks are left.
        private fun cleanNote(note: String): String? = sanitize(note).take(NOTE_CHARS).takeIf { it.isNotBlank() }

        // What the user last typed: the first text of the last user message, on one line.
        private fun List<Message>.lastRequest(): String? =
            lastOrNull { message -> message.role == Role.USER && message.content.any { it is Content.Text } }
                ?.content
                ?.firstNotNullOfOrNull { it as? Content.Text }
                ?.text
                ?.split(WHITESPACE)
                ?.filter { it.isNotEmpty() }
                ?.joinToString(" ")
                ?.take(REQUEST_CHARS)

        private val WHITESPACE = Regex("\\s+")
    }
}
