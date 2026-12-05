package cox.pluginapi

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlinx.serialization.json.JsonElement

/** A decision point. */
@Serializable
public enum class DecidePoint {
    /** Tier for a user turn; only down. */
    @SerialName("route")
    Route,

    /** Severity of a tool call; only up. */
    @SerialName("risk")
    Risk,

    /** A caution note on the approval modal; never "looks safe". */
    @SerialName("approve_hint")
    ApproveHint,

    /** Compact now; only earlier. */
    @SerialName("compact")
    Compact,

    /** Reorder or filter candidates; never add. */
    @SerialName("rank")
    Rank,

    /** Salience of a memory item. */
    @SerialName("salience")
    Salience,
}

/** `cox_decide` input: the core offers the options and keeps the decision. */
@Serializable
public data class Question(
    /** Which point asks. */
    val point: DecidePoint,
    /** What the answer is about, redacted. */
    val state: JsonElement,
    /** The choices the core offers (tiers for `route`, candidates for `rank`); empty for a score or yes/no point. */
    val options: List<String> = emptyList(),
    /**
     * A batched question: one request covers every item a point needs, such as each call of one tool batch, instead
     * of one request per item. Empty for a single question; otherwise `state` holds what the items share and the
     * answer is [Answer.Items].
     */
    val items: List<QuestionItem> = emptyList(),
) {
    /**
     * Whether [answer] has the shape this question asks for: exactly one flat answer per item for a batched
     * question, and no [Answer.Items] for a single one. Checked by the host, so the core never has to guess which
     * item a short or nested answer meant.
     */
    public fun fits(answer: Answer): Boolean =
        if (answer is Answer.Items) {
            items.isNotEmpty() && answer.answers.size == items.size && answer.answers.none { it is Answer.Items }
        } else {
            items.isEmpty()
        }
}

/** One item of a batched [Question]. */
@Serializable
public data class QuestionItem(
    /** What this item is about, redacted. */
    val state: JsonElement,
    /** This item's choices; empty for a score or yes/no point. */
    val options: List<String> = emptyList(),
)

/**
 * `cox_decide` output. Untagged so a guest written before the call-out existed, which returns a bare optional
 * [Advice], still parses.
 */
@Serializable(with = DecideOutSerializer::class)
public sealed interface DecideOut {
    /**
     * Run this call on the plugin's own provider, then ask `cox_decide_resume` with its events. The target must be
     * [CallTarget.Own].
     */
    @Serializable
    public data class Call(
        /** The call to run. */
        val call: ModelCall,
    ) : DecideOut

    /** The answer, or silence (`null`). */
    public data class Reply(
        val advice: Advice?,
    ) : DecideOut
}

internal object DecideOutSerializer : KSerializer<DecideOut> {
    private val reply = Advice.serializer().nullable

    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("cox.pluginapi.DecideOut")

    override fun serialize(
        encoder: Encoder,
        value: DecideOut,
    ) {
        val json = encoder.asJson().json
        encoder.asJson().encodeJsonElement(
            when (value) {
                is DecideOut.Call -> json.encodeToJsonElement(DecideOut.Call.serializer(), value)
                is DecideOut.Reply -> json.encodeToJsonElement(reply, value.advice)
            },
        )
    }

    override fun deserialize(decoder: Decoder): DecideOut {
        val json = decoder.asJson().json
        val element = decoder.asJson().decodeJsonElement()
        // Serde tries the call-out first; a bare advice, or null, is what an older guest returns.
        return attempt { json.decodeFromJsonElement(DecideOut.Call.serializer(), element) }
            ?: attempt { DecideOut.Reply(json.decodeFromJsonElement(reply, element)) }
            ?: throw SerializationException("data did not match any variant of DecideOut")
    }
}

/**
 * `cox_decide_resume` input (optional export): the question again, with the events the host's run of [DecideOut.Call]
 * produced.
 */
@Serializable
public data class DecideResume(
    /** The question `cox_decide` was asked. */
    val question: Question,
    /** The provider's events, usage included. */
    val events: List<JsonElement>,
)

/**
 * `cox_decide`'s answer. The core applies the point's monotone rule and uses its local default when confidence is
 * below `min_confidence`.
 */
@Serializable
public data class Advice(
    /** The answer. */
    val answer: Answer,
    /** In `[0, 1]`; absent when the model gives none (a yes/no). */
    val confidence: Double? = null,
    /**
     * A caution note for `approve_hint`, or for `risk` the reasons behind a raise. The core keeps it, cleaned and
     * clipped, only when it applies the advice of one of those points.
     */
    val note: String? = null,
)

/**
 * The question kinds a decision model answers. Tagged `kind` by the type itself, not by the [AbiJson] that carries it
 * to a guest: an answer also rides in the rollout's `advised` event, whose own `Json` tags with `type`.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator("kind")
public sealed interface Answer {
    /** Indices into `Question.options`, best first. */
    @Serializable
    @SerialName("choice")
    public data class Choice(
        /** The ranking. */
        val order: List<UInt>,
    ) : Answer

    /** A score on the point's scale. */
    @Serializable
    @SerialName("score")
    public data class Score(
        /** The score. */
        val value: Double,
    ) : Answer

    /** A yes/no probability. The wire tag is `noul`, as the archive spelt it. */
    @Serializable
    @SerialName("noul")
    public data class Noul(
        /** P(yes) in `[0, 1]`. */
        @SerialName("p_yes") val pYes: Double,
    ) : Answer

    /**
     * One score per memory item for `salience`, which predates `Question.items`: its items travel in
     * `Question.state["items"]` and the answer carries one value per item, aligned by index.
     */
    @Serializable
    @SerialName("scores")
    public data class Scores(
        /** One score per item, same length and order as the items sent. */
        val values: List<Double>,
    ) : Answer

    /** One answer per item of a batched question, same length and order; none of them is itself [Items]. */
    @Serializable
    @SerialName("items")
    public data class Items(
        /** The answers. */
        val answers: List<Answer>,
    ) : Answer
}
