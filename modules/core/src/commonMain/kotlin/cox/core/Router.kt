package cox.core

import cox.models.Price
import cox.pluginapi.Advice
import cox.pluginapi.Answer
import cox.protocol.Config
import cox.protocol.Content
import cox.protocol.Effort
import cox.protocol.Job
import cox.protocol.Message
import cox.protocol.ModelId
import cox.protocol.ProviderId
import cox.protocol.Providers
import cox.protocol.Thinking
import cox.protocol.Tier

/** Where one provider call goes. */
public data class Route(
    /** The tier the job resolved to. */
    public val tier: Tier,
    /** The backend the tier names. */
    public val provider: ProviderId,
    /** The model sent on the wire. */
    public val model: ModelId,
    /** The effort, clamped to what the model supports. */
    public val effort: Effort,
    /** The thinking mode of the tier. */
    public val thinking: Thinking,
    /** The max output tokens of the tier. */
    public val maxTokens: Int,
)

/** Routing choices a session makes at run time (`/model`, `/effort`, `--tier`). */
public data class Overrides(
    /** A model per tier that replaces the configured one. */
    public val models: Map<Tier, ModelId> = emptyMap(),
    /** The tier main turns run on, instead of the session's. */
    public val mainTier: Tier? = null,
    /** The effort main turns ask for, instead of the tier's; still clamped per model. */
    public val effort: Effort? = null,
)

/** Why a job could not be routed. */
public sealed interface RouteError {
    /** What the user and the model are told. */
    public fun notice(): String

    /** The think tier runs only for a turn that confirms it. */
    public data class NeedsConfirm(
        public val tier: Tier,
        public val model: ModelId,
    ) : RouteError {
        override fun notice(): String =
            "think tier ($model) requires confirmation: resubmit with confirm_think (${Router.THINK_PRICE})"
    }

    /** A tier names a provider section that does not exist. */
    public data class UnknownProvider(
        public val tier: Tier,
        public val name: String,
    ) : RouteError {
        override fun notice(): String = "tier ${tier.titleName()} names unknown provider `$name`"
    }
}

/** A route, or the reason there is none. */
public sealed interface Routed {
    public data class To(
        public val route: Route,
    ) : Routed

    public data class Refused(
        public val error: RouteError,
    ) : Routed
}

/**
 * Job to tier to model. One pure function owns every routing choice, so the loop never picks a model itself and
 * a retry never moves to another tier on its own.
 */
public object Router {
    /** The list price the think gate shows. */
    public const val THINK_PRICE: String = "\$10/\$50 per MTok"

    /**
     * Resolves [job]. A main turn runs on [sessionTier], or on [Overrides.mainTier]; a plugin's call runs on the
     * tier its grant resolved to, passed as [sessionTier]; every other job follows the jobs table.
     */
    public fun pick(
        config: Config,
        job: Job,
        sessionTier: Tier,
        overrides: Overrides,
        confirmThink: Boolean,
    ): Routed {
        val tier =
            when (job) {
                Job.Main -> overrides.mainTier ?: sessionTier
                is Job.Plugin -> sessionTier
                else -> config.jobs.tierFor(job)
            }
        val block = config.tiers[tier]
        val provider = providerOf(config.providers, block.provider)
        return when {
            tier == Tier.THINK && block.confirm && !confirmThink -> {
                Routed.Refused(RouteError.NeedsConfirm(tier, ModelId(block.model)))
            }

            provider == null -> {
                Routed.Refused(RouteError.UnknownProvider(tier, block.provider))
            }

            else -> {
                val model =
                    overrides.models[tier]
                        ?: pinnedModel(config.providers, block.provider)?.let(::ModelId)
                        ?: ModelId(block.model)
                val wanted = if (job == Job.Main) overrides.effort ?: block.effort else block.effort
                val effort = clampEffort(config, block.provider, model, wanted)
                Routed.To(Route(tier, provider, model, effort, block.thinking, block.maxTokens))
            }
        }
    }

    // A section a plugin serves wins over a built-in one of the same name. A section the user added is an
    // OpenAI-compatible one by construction, so it shares the id of the local family; the model tells rows apart.
    private fun providerOf(
        providers: Providers,
        name: String,
    ): ProviderId? =
        when {
            name in providers.abi -> ProviderId.Plugin(name)

            name == Providers.ANTHROPIC -> ProviderId.Anthropic

            name == Providers.OPENAI -> ProviderId.OpenAi

            name == Providers.LOCAL -> ProviderId.Local

            // LM Studio is served through the Anthropic wire, whose provider reports that id to the ledger.
            name == Providers.LMSTUDIO -> ProviderId.Anthropic

            name == Providers.TYPESAFE -> ProviderId.Jev

            name in providers.sections -> ProviderId.Local

            else -> null
        }

    // A local or compatible section pins its own model: a tier's default model does not exist on that server,
    // and pointing a tier at the section must work without editing every tier. An empty pin falls back to the
    // tier's model. A plugin's section has no pin: the plugin is asked for the tier's model.
    private fun pinnedModel(
        providers: Providers,
        name: String,
    ): String? =
        when (name) {
            in providers.abi, Providers.ANTHROPIC, Providers.OPENAI -> null
            else -> providers.section(name)?.model?.takeIf { it.isNotEmpty() }
        }

    // The greatest supported level at or below the request, else the lowest supported one. A model the section
    // does not list, or one with no levels listed, passes through, so a gateway can serve models cox never saw.
    private fun clampEffort(
        config: Config,
        provider: String,
        model: ModelId,
        wanted: Effort,
    ): Effort {
        val supported =
            config.providers
                .modelsFor(provider)
                .firstOrNull { it.id == model.value }
                ?.efforts
                .orEmpty()
        if (supported.isEmpty() || wanted in supported) return wanted
        return supported.filter { it <= wanted }.maxOrNull() ?: supported.min()
    }

    /**
     * The tiers the `route` point may offer for a main turn: at or below the static pick, never `think`, cheapest
     * first. When every one is the static pick there is nothing to choose and the point is not asked.
     */
    public fun routeOffer(staticTier: Tier): List<Tier> = listOf(Tier.CHEAP, Tier.CODE).filter { it <= staticTier }

    /**
     * `route` [advice] applied to [staticTier]: its first choice, when that is one of [offer] and its confidence
     * reaches [minConfidence]; anything else keeps the static pick. "Never up" is checked again here, so no caller's
     * offer can widen it. Answers the tier and whether the advice was followed.
     */
    public fun applyRoute(
        staticTier: Tier,
        offer: List<Tier>,
        advice: Advice,
        minConfidence: Double,
    ): Pair<Tier, Boolean> {
        val confident = advice.confidence?.let { it >= minConfidence } == true
        val choice =
            (advice.answer as? Answer.Choice)
                ?.order
                ?.firstOrNull()
                ?.let { offer.getOrNull(it.toInt()) }
                ?.takeIf { it <= staticTier && it != Tier.THINK }
        return if (choice != null && confident) {
            choice to true
        } else {
            staticTier to false
        }
    }

    /**
     * Whether a user turn on [cheap] is predicted to cost at most `1 - margin` of the same turn on [code]. The code
     * turn reads its warm [prefix] on every call; the switch writes it into the cheap tier's cache once, then reads
     * it. A large prefix therefore makes a downgrade lose money even at half the list price, and the first turn, with
     * no prefix yet, always passes.
     */
    public fun cheapPays(
        cheap: Price,
        code: Price,
        prefix: Long,
        margin: Double,
    ): Boolean {
        val p = prefix.toDouble()
        val codeCost = code.cacheRead * p * TURN_CALLS + code.output * TURN_OUTPUT
        val cheapCost = cheap.cacheWrite * p + cheap.cacheRead * p * (TURN_CALLS - 1) + cheap.output * TURN_OUTPUT
        // A NaN margin compares false, so a broken one never offers.
        return cheapCost <= (1 - margin.coerceIn(0.0, 1.0)) * codeCost
    }

    // Provider calls one user turn is predicted to make, and the output tokens, thinking included, it writes.
    private const val TURN_CALLS = 5.0
    private const val TURN_OUTPUT = 3_000.0

    /**
     * [messages] without thinking blocks. A signature binds its block to the model that wrote it, so replaying
     * it to another model is an error. A message left empty is dropped; everything else is unchanged.
     */
    public fun stripThinking(messages: List<Message>): List<Message> =
        messages.mapNotNull { message ->
            val kept = message.content.filterNot { it is Content.Thinking }
            if (kept.isEmpty()) null else message.copy(content = kept)
        }
}
