package cox.models

import cox.protocol.ModelId
import cox.protocol.Usage
import cox.protocol.UsageRow

/**
 * The rates calls are billed at, by model id. Immutable, so one table is shared by every call of every session.
 *
 * A model the table does not price is not an error: its call costs 0 and is flagged estimated, so it can never drop
 * out of the ledger.
 */
public class PriceTable(
    rows: List<Price>,
) {
    /** Every row, in the order given, for staleness checks and diagnostics. */
    public val prices: List<Price> = rows.toList()

    // The first row of an id wins, as a linear search over the rows would answer.
    private val byId: Map<String, Price> = prices.distinctBy { it.id }.associateBy { it.id }

    /** The row that prices [model], or `null` when none does. */
    public fun priceFor(model: ModelId): Price? = byId[model.value]

    /** What [usage] costs at [price], in USD. */
    public fun cost(
        usage: Usage,
        price: Price,
    ): Double =
        (
            usage.inputTokens * price.input +
                usage.outputTokens * price.output +
                usage.cacheWriteTokens * price.cacheWrite +
                usage.cacheReadTokens * price.cacheRead
        ) / TOKENS_PER_RATE

    /** [usage] with its cost at [model]'s price; for an unpriced model, a cost of 0 flagged estimated. */
    public fun apply(
        model: ModelId,
        usage: Usage,
    ): Usage =
        when (val price = priceFor(model)) {
            null -> usage.copy(costUsd = 0.0, estimated = true)
            else -> usage.copy(costUsd = cost(usage, price))
        }

    /**
     * Whether [model] is unpriced and has not been warned about yet in [warned], recording it there; `true` once per
     * model, so the caller emits one warning notice per session for it.
     *
     * The set is the caller's, not the table's: the table is shared by every session and must stay immutable, while
     * "already warned" is one session's state. A session folds its usage on one coroutine at a time, so the set it
     * owns needs no lock; a caller that shares one set across threads must confine it itself.
     */
    public fun needsWarning(
        model: ModelId,
        warned: MutableSet<ModelId>,
    ): Boolean = priceFor(model) == null && warned.add(model)

    public companion object {
        private const val TOKENS_PER_RATE = 1_000_000.0

        /** The table cox ships, from the embedded price rows. */
        public val builtin: PriceTable by lazy { PriceTable(BuiltinData.prices) }
    }
}

/** This ledger row with its usage costed at [prices]: what the usage store takes. */
public fun UsageRow.priced(prices: PriceTable): UsageRow = copy(usage = prices.apply(model, usage))
