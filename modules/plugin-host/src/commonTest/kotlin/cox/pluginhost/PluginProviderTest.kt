package cox.pluginhost

import cox.pluginapi.AbiJson
import cox.pluginapi.ProviderCall
import cox.protocol.CoxJson
import cox.protocol.Effort
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.ProviderId
import cox.protocol.Request
import cox.protocol.StopReason
import cox.protocol.Thinking
import cox.protocol.Tier
import cox.protocol.Usage
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** A provider section a plugin serves (the archive's `PluginProvider` tests). */
class PluginProviderTest {
    @Test
    fun theGuestsEventsComeThroughWithTheSectionsModelAndHost() =
        runBlocking<Unit> {
            var asked: ProviderCall? = null
            val provider =
                provider(table = SectionTable(model = "jev-latest")) { input ->
                    asked = AbiJson.decodeFromString(ProviderCall.serializer(), input.decodeToString())
                    events(ProviderEvent.TextDelta("hi"), ProviderEvent.Stop(StopReason.EndTurn), usage(ESTIMATE))
                }

            val events = provider.stream(request()).toList()

            assertEquals(ProviderId.Plugin("typesafe"), provider.id)
            assertEquals("jev-latest", asked?.model)
            assertEquals(BASE, asked?.baseUrl)
            assertEquals(listOf("hi"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
            assertEquals(
                false,
                events
                    .filterIsInstance<ProviderEvent.Usage>()
                    .single()
                    .usage.estimated,
            )
        }

    @Test
    fun missingOrUnderReportedUsageIsFlooredToCoxsEstimate() =
        runBlocking<Unit> {
            val silent = provider { events(ProviderEvent.TextDelta("hi")) }
            val low = provider { events(usage(1)) }

            val none =
                silent
                    .stream(request())
                    .toList()
                    .filterIsInstance<ProviderEvent.Usage>()
                    .single()
                    .usage
            val floored =
                low
                    .stream(request())
                    .toList()
                    .filterIsInstance<ProviderEvent.Usage>()
                    .single()
                    .usage

            assertEquals(ESTIMATE to true, none.inputTokens to none.estimated)
            assertEquals(ESTIMATE to true, floored.inputTokens to floored.estimated)
        }

    @Test
    fun aTransientTrapIsOverloaded() =
        runBlocking<Unit> {
            val provider =
                provider { throw PluginError.Trap(PluginProvider.EXPORT, """{"kind":"transient","message":"x"}""") }

            val failure = assertFailsWith<ProviderException> { provider.stream(request()).toList() }

            assertEquals(ProviderError.Overloaded, failure.error)
        }

    @Test
    fun outputThatIsNoEventsIsABadRequest() =
        runBlocking<Unit> {
            val provider = provider { "not json".encodeToByteArray() }

            val failure = assertFailsWith<ProviderException> { provider.stream(request()).toList() }

            assertTrue(failure.error is ProviderError.BadRequest)
        }

    private fun provider(
        table: SectionTable? = null,
        answer: (ByteArray) -> ByteArray,
    ): PluginProvider {
        val exports = setOf(PluginHost.INIT_EXPORT, PluginProvider.EXPORT)
        val host = PluginHost("jev", FakeInstance(exports) { _, input, _ -> answer(input) }, 1.seconds)
        val env = HostEnv("jev")
        env.bindProvider("typesafe", BASE, null, null)
        return PluginProvider("typesafe", BASE, host, env, { ESTIMATE }, table)
    }

    private fun events(vararg events: ProviderEvent): ByteArray =
        CoxJson.encodeToString(ListSerializer(ProviderEvent.serializer()), events.toList()).encodeToByteArray()

    private fun usage(input: Int): ProviderEvent = ProviderEvent.Usage(Usage(input, 1, 0, 0, false, 0.0, 0))

    private fun request(): Request =
        Request(
            tier = Tier.CODE,
            job = Job.Main,
            model = ModelId(""),
            system = emptyList(),
            tools = emptyList(),
            messages = emptyList(),
            effort = Effort.LOW,
            maxTokens = MAX_TOKENS,
            thinking = Thinking.OFF,
            cacheBreakpoints = emptyList(),
            stopSequences = emptyList(),
        )

    private companion object {
        const val BASE = "https://api.typesafe.ai"
        const val ESTIMATE = 100
        const val MAX_TOKENS = 64
    }
}
