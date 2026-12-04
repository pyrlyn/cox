package cox.provider.sidecar

import cox.protocol.Caps
import cox.protocol.ModelId
import cox.protocol.Provider
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.ProviderId
import cox.protocol.ProviderSection
import cox.protocol.Request
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private const val COUNTED = 7

// The native wire a sidecar provider stands in front of; its calls must never be made.
private class Native : Provider {
    override val id: ProviderId = ProviderId.Anthropic
    override val capabilities: Caps =
        Caps(cache = true, thinking = true, serverTools = false, countTokens = true, maxContext = 1)

    override fun acceptsImages(model: ModelId): Boolean = model.value == "sees"

    override fun stream(request: Request): Flow<ProviderEvent> = flow { error("the native wire was called") }

    override suspend fun countTokens(request: Request): Int = COUNTED
}

class SidecarHostTest {
    @Test
    fun everythingButTheCallStaysTheNativeProviders() =
        runTest {
            val host = SidecarHost(ScriptedSidecar(backgroundScope) { StreamResult() }, backgroundScope)
            val native = Native()
            val provider = host.over(native, SidecarWire.ANTHROPIC, ProviderSection(model = "m"), apiKey = null)
            assertEquals(native.id, provider.id)
            assertEquals(native.capabilities, provider.capabilities)
            assertTrue(provider.acceptsImages(ModelId("sees")))
            assertEquals(COUNTED, provider.countTokens(sampleRequest()))
            assertEquals(emptyList(), provider.stream(sampleRequest()).toList())
        }

    @Test
    fun aSidecarThatDiedBeforeAnyEventIsRetriedOnANewOne() =
        runTest {
            val sidecar =
                ScriptedSidecar(backgroundScope) {
                    if (launch == 1) crash()
                    send(ProviderEvent.TextDelta("a"))
                    StreamResult()
                }
            val provider =
                SidecarHost(sidecar, backgroundScope)
                    .over(Native(), SidecarWire.CHAT, ProviderSection(model = "m", maxRetries = 1), apiKey = null)
            val events = provider.stream(sampleRequest()).toList()
            assertTrue(events.first() is ProviderEvent.Retrying)
            assertEquals(ProviderEvent.TextDelta("a"), events.last())
            assertEquals(2, sidecar.launches)
        }

    @Test
    fun aFailureForGoodIsNotRetried() =
        runTest {
            val sidecar = ScriptedSidecar(backgroundScope) { StreamResult(ProviderError.Auth) }
            val provider =
                SidecarHost(sidecar, backgroundScope)
                    .over(Native(), SidecarWire.RESPONSES, ProviderSection(model = "m", maxRetries = 3), apiKey = "k")
            val failure = assertFailsWith<ProviderException> { provider.stream(sampleRequest()).toList() }
            assertEquals(ProviderError.Auth, failure.error)
            assertEquals(1, sidecar.streamed.size)
        }

    @Test
    fun closingTheHostEndsTheSidecarAndTheNextCallStartsAnother() =
        runTest {
            val sidecar = ScriptedSidecar(backgroundScope) { StreamResult() }
            val host = SidecarHost(sidecar, backgroundScope)
            val provider = host.over(Native(), SidecarWire.CHAT, ProviderSection(model = "m"), apiKey = null)
            provider.stream(sampleRequest()).toList()
            host.close()
            provider.stream(sampleRequest()).toList()
            assertEquals(2, sidecar.launches)
        }
}
