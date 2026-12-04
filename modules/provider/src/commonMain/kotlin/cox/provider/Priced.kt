package cox.provider

import cox.models.PriceTable
import cox.protocol.Provider
import cox.protocol.ProviderEvent
import cox.protocol.Request
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * A provider that costs every call it makes. A backend reports tokens only; this prices the usage of each call by
 * the model of its request, so every caller (turns, compaction, memory, subagents) folds a costed usage into the
 * ledger without looking a price up itself. A model the table does not know costs nothing and is marked estimated.
 */
public class Priced(
    private val inner: Provider,
    private val prices: PriceTable,
) : Provider by inner {
    override fun stream(request: Request): Flow<ProviderEvent> =
        inner.stream(request).map { event ->
            if (event is ProviderEvent.Usage) event.copy(usage = prices.apply(request.model, event.usage)) else event
        }
}
