package cox.core

import cox.protocol.CoreError
import cox.protocol.CoreException
import cox.protocol.Effort
import cox.protocol.Event
import cox.protocol.Job
import cox.protocol.Level
import cox.protocol.ModelId
import cox.protocol.ProviderEvent
import cox.protocol.ProviderId
import cox.protocol.Request
import cox.protocol.SystemBlock
import cox.protocol.Thinking
import cox.protocol.Tier
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A plugin's way back into its session (the archive's `plugin_model.rs`): the session's own paths, attributed. */
class PluginCallsTest {
    @Test
    fun aModelCallIsRoutedLedgeredAndAttributedToThePlugin() =
        runTest {
            val provider = Staged({ say("ok", costUsd = COST) })
            val opened = open(provider)

            val events = opened.session.plugins.modelCall("lint", Tier.CHEAP, request())

            assertEquals("ok", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
            val sent = provider.requests.single()
            assertEquals(Job.Plugin("lint"), sent.job)
            assertEquals(Tier.CHEAP, sent.tier)
            assertEquals(ModelId("claude-haiku-4-5"), sent.model, "the host picks the model, never the plugin")
            val row =
                opened.store
                    .recorded()
                    .usage
                    .single()
            assertEquals(Job.Plugin("lint"), row.job)
            assertEquals(0, row.turn, "a plugin call belongs to no turn")
            assertEquals(COST, opened.session.live.dial { spentUsd })
        }

    @Test
    fun theThinkTierIsRefusedAtTheSeam() =
        runTest {
            val opened = open(Staged())

            val refused =
                assertFailsWith<CoreException> { opened.session.plugins.modelCall("lint", Tier.THINK, request()) }

            assertIs<CoreError.Denied>(refused.error)
            assertTrue(
                opened.store
                    .recorded()
                    .usage
                    .isEmpty(),
            )
        }

    @Test
    fun aSpentBudgetRefusesTheCall() =
        runTest {
            val opened = open(Staged())
            val cap = opened.setup.config.budget.sessionUsd
            opened.session.live.dial { spentUsd = cap }

            val refused =
                assertFailsWith<CoreException> { opened.session.plugins.modelCall("lint", Tier.CHEAP, request()) }

            assertIs<CoreError.Budget>(refused.error)
        }

    @Test
    fun aCallOutReachesOnlyASectionAPluginServes() =
        runTest {
            val main = Staged()
            val own = Staged({ say("{}") })
            val opened = open(main, tweak = { copy(pluginProviders = mapOf("typesafe" to own)) })

            val denied =
                assertFailsWith<CoreException> { opened.session.plugins.callOwn("jev", "anthropic", "m", request()) }
            val events = opened.session.plugins.callOwn("jev", "typesafe", "jev-latest", request())

            assertIs<CoreError.Denied>(denied.error)
            assertTrue(main.requests.isEmpty(), "a name nobody serves never reaches the main provider")
            assertEquals(ModelId("jev-latest"), own.requests.single().model)
            assertTrue(events.any { it is ProviderEvent.TextDelta })
            val row =
                opened.store
                    .recorded()
                    .usage
                    .single()
            assertEquals(Job.Plugin("jev") to Tier.CHEAP, row.job to row.tier)
            assertEquals(ProviderId.Local, row.provider)
        }

    @Test
    fun aToolCallTakesTheModelsPathAndSaysWhoseItIs() =
        runTest {
            val opened = open(Staged())

            val result = opened.session.plugins.invokeTool("lint", "echo", buildJsonObject { put("text", "hi") })

            assertTrue(result.ok)
            assertEquals("hi", result.visible)
            val events = opened.store.rolloutRead(opened.session.id).events
            assertTrue(Event.Notice(Level.INFO, "plugin lint runs echo") in events)
            assertTrue(events.any { it is Event.ToolCallDone })
        }

    private fun request(): Request =
        Request(
            tier = Tier.CODE,
            job = Job.Main,
            model = ModelId("the plugin's pick"),
            system = listOf(SystemBlock("a plugin's own prompt", cache = false)),
            tools = emptyList(),
            messages = emptyList(),
            effort = Effort.LOW,
            maxTokens = MAX_TOKENS,
            thinking = Thinking.OFF,
            cacheBreakpoints = emptyList(),
            stopSequences = emptyList(),
        )

    private companion object {
        const val COST = 0.25
        const val MAX_TOKENS = 64
    }
}
