package cox.session

import cox.protocol.Config
import cox.protocol.Effort
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.ProviderError
import cox.protocol.ProviderException
import cox.protocol.ProviderId
import cox.protocol.ProviderSection
import cox.protocol.Providers
import cox.protocol.Request
import cox.protocol.Thinking
import cox.protocol.Tier
import cox.provider.Credentials
import cox.provider.sidecar.SidecarHost
import cox.provider.sidecar.SidecarLauncher
import cox.provider.testkit.FakeTransport
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private val KEYED = Credentials({ "sk-test" }, { null })
private const val MAX_TOKENS = 1024

private fun request(): Request =
    Request(
        tier = Tier.CODE,
        job = Job.Main,
        model = ModelId("m"),
        system = emptyList(),
        tools = emptyList(),
        messages = emptyList(),
        effort = Effort.HIGH,
        maxTokens = MAX_TOKENS,
        thinking = Thinking.OFF,
        cacheBreakpoints = emptyList(),
        stopSequences = emptyList(),
    )

// A sidecar that cannot start, and counts the tries: a call that reached it fails as unsupported, for good.
private class Unstartable : SidecarLauncher {
    var launches = 0

    override suspend fun launch(): Nothing {
        launches += 1
        throw ProviderException(ProviderError.Unsupported("sidecar"))
    }
}

class ProviderForSidecarTest {
    private fun Config.onCode(provider: String): Config =
        copy(tiers = tiers.copy(code = tiers.code.copy(provider = provider)))

    @Test
    fun withASidecarTheCallGoesThereAndTheSectionStaysTheNativeOne() =
        runTest {
            val launcher = Unstartable()
            val provider = providerFor(Config(), FakeTransport(), KEYED, SidecarHost(launcher, backgroundScope))
            assertEquals(ProviderId.Anthropic, provider.id)
            val failure = assertFailsWith<ProviderException> { provider.stream(request()).toList() }
            assertEquals(ProviderError.Unsupported("sidecar"), failure.error)
            assertEquals(1, launcher.launches)
        }

    @Test
    fun everyWireTheSidecarSpeaksGoesThere() =
        runTest {
            val launcher = Unstartable()
            val sidecar = SidecarHost(launcher, backgroundScope)
            listOf(Providers.OPENAI, Providers.LOCAL, Providers.LMSTUDIO).forEach { name ->
                val provider = providerFor(Config().onCode(name), FakeTransport(), KEYED, sidecar)
                assertFailsWith<ProviderException> { provider.stream(request()).toList() }
            }
            assertEquals(3, launcher.launches)
        }

    @Test
    fun aGeminiSectionKeepsItsNativeWire() =
        runTest {
            val launcher = Unstartable()
            val gemini =
                ProviderSection(baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai", api = "chat")
            val config =
                Config()
                    .copy(providers = Config().providers.let { it.copy(sections = it.sections + ("gemini" to gemini)) })
                    .onCode("gemini")
            val provider = providerFor(config, FakeTransport(), KEYED, SidecarHost(launcher, backgroundScope))
            // The fake answers nothing; what matters is that the sidecar was never asked.
            val answered = runCatching { provider.stream(request()).toList() }
            assertTrue(answered.isFailure)
            assertEquals(0, launcher.launches)
        }

    @Test
    fun withoutASidecarNothingChanges() =
        runTest {
            val provider = providerFor(Config(), FakeTransport(), KEYED)
            assertTrue(provider.capabilities.maxContext > 0)
            assertEquals(ProviderId.Anthropic, provider.id)
        }
}
