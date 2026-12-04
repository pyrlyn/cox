package cox.provider

import cox.protocol.Provider
import cox.protocol.ProviderEvent
import cox.protocol.Request
import kotlinx.coroutines.flow.Flow
import kotlin.random.Random

/**
 * The host's backoff around a provider that has none of its own. A wire client retries inside its `stream`; a
 * plugin's provider cannot, so the session wraps it here with the same [retrying] and its section's retry count.
 */
public class Retried(
    private val inner: Provider,
    private val policy: RetryPolicy,
    private val noise: () -> Double = Random::nextDouble,
) : Provider by inner {
    override fun stream(request: Request): Flow<ProviderEvent> = retrying(policy, noise) { inner.stream(request) }
}
