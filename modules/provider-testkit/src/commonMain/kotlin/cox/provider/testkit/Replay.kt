package cox.provider.testkit

import cox.protocol.Caps
import cox.protocol.Provider
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.ProviderId
import cox.protocol.Request
import cox.provider.StreamMachine
import cox.provider.replay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A provider that answers from recorded SSE bodies, one per call, through the wire's own [StreamMachine]: the
 * events are the ones the live wire would send for the same bytes, with no network and no key.
 *
 * The archive looked a cassette up by a hash of the request, in a directory. That needs files and SHA-256, which
 * arrive with the store and `cox record`; until then a test hands the bodies over in the order it expects them.
 */
public class Replay(
    bodies: List<String>,
    private val machine: () -> StreamMachine,
) : Provider {
    private val lock = Mutex()
    private val left = bodies.toMutableList()

    // A replay bills nothing; this id is never matched to a price table.
    override val id: ProviderId = ProviderId.Local

    override val capabilities: Caps =
        Caps(cache = false, thinking = true, serverTools = false, countTokens = false, maxContext = Int.MAX_VALUE)

    override fun stream(request: Request): Flow<ProviderEvent> =
        flow {
            val body = lock.withLock { left.removeFirstOrNull() } ?: throw ProviderException(MISS)
            machine().replay(body).forEach { emit(it) }
        }

    override suspend fun countTokens(request: Request): Int = throw ProviderException(NO_COUNT)

    private companion object {
        val MISS = ProviderError.Unsupported("cassette miss: no recorded answer is left")
        val NO_COUNT = ProviderError.Unsupported("replay count_tokens")
    }
}
