package cox.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * One row of the price table: the four rates a call is billed at, in USD per million tokens, and where they were
 * read, so a stale row can be told apart from a checked one.
 */
@Serializable
public data class Price(
    /** The model id this row prices, exactly as sent on the wire. */
    public val id: String,
    /** Input tokens billed at the full rate. */
    public val input: Double,
    /** Output tokens. */
    public val output: Double,
    /** Tokens written to the prompt cache: an absolute rate, not a multiple of [input]. */
    @SerialName("cache_write") public val cacheWrite: Double,
    /** Tokens read from the prompt cache: an absolute rate, not a multiple of [input]. */
    @SerialName("cache_read") public val cacheRead: Double,
    /** The ISO date the rates were last checked against [sourceUrl]; empty for a row a plugin declared. */
    @SerialName("verified_on") public val verifiedOn: String,
    /** The pricing page the rates were read from, or who supplied them. */
    @SerialName("source_url") public val sourceUrl: String,
) {
    /** Whether [other] bills the same four rates, whatever its provenance says. */
    internal fun sameRates(other: Price): Boolean =
        input == other.input &&
            output == other.output &&
            cacheWrite == other.cacheWrite &&
            cacheRead == other.cacheRead
}
