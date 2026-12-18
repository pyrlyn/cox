package cox.core

import cox.protocol.BudgetConfig
import cox.protocol.Config
import cox.protocol.Content
import cox.protocol.CoreError
import cox.protocol.Effort
import cox.protocol.Event
import cox.protocol.Job
import cox.protocol.Level
import cox.protocol.Message
import cox.protocol.ModelId
import cox.protocol.PermissionMode
import cox.protocol.ProviderId
import cox.protocol.ProviderModel
import cox.protocol.ProviderSection
import cox.protocol.Providers
import cox.protocol.Role
import cox.protocol.StopReason
import cox.protocol.Submission
import cox.protocol.Tier
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Job to tier to model, as a function and as the session applies it; and the budget that stops a turn. */
class RouterTest {
    private val table =
        listOf(
            Job.Main to Tier.CODE,
            Job.Plan to Tier.THINK,
            Job.Compact to Tier.CHEAP,
            Job.Title to Tier.CHEAP,
            Job.Summarize to Tier.CHEAP,
            Job.Commit to Tier.CHEAP,
            Job.Memory to Tier.CHEAP,
            Job.Explore to Tier.CHEAP,
            Job.Shell to Tier.CHEAP,
            Job.Agent to Tier.CHEAP,
            Job.Hook to Tier.CHEAP,
        )

    private fun pick(
        config: Config = Config(),
        job: Job = Job.Main,
        overrides: Overrides = Overrides(),
        confirmThink: Boolean = true,
    ): Routed = Router.pick(config, job, Tier.CODE, overrides, confirmThink)

    private fun route(routed: Routed): Route = assertIs<Routed.To>(routed).route

    private fun everyTierOn(provider: String): Config {
        val tiers = Config().tiers
        return Config(
            tiers =
                tiers.copy(
                    cheap = tiers.cheap.copy(provider = provider),
                    code = tiers.code.copy(provider = provider),
                    think = tiers.think.copy(provider = provider),
                ),
        )
    }

    @Test
    fun theJobTablePinsEveryJob() {
        for ((job, tier) in table) assertEquals(tier, route(pick(job = job)).tier, "$job")

        assertEquals("claude-sonnet-5", route(pick()).model.value)
        val compact = route(pick(job = Job.Compact))
        assertEquals("claude-haiku-4-5" to ProviderId.Anthropic, compact.model.value to compact.provider)
        // A plugin's call runs on the tier it was granted, which the caller passes as the session's.
        assertEquals(Tier.CODE, route(pick(job = Job.Plugin("p"))).tier)
    }

    @Test
    fun theThinkTierNeedsAConfirmation() {
        val refused = assertIs<Routed.Refused>(pick(job = Job.Plan, confirmThink = false)).error

        assertIs<RouteError.NeedsConfirm>(refused)
        assertTrue("\$10/\$50" in refused.notice(), refused.notice())
        route(pick(job = Job.Plan, confirmThink = true))
        val open = Config().let { it.copy(tiers = it.tiers.copy(think = it.tiers.think.copy(confirm = false))) }
        route(pick(open, job = Job.Plan, confirmThink = false))
    }

    @Test
    fun aRetryNeverMovesToAnotherTier() {
        val first = route(pick(job = Job.Explore))

        assertEquals(first, route(pick(job = Job.Explore)))
        assertEquals(Tier.CHEAP, first.tier)
    }

    @Test
    fun aModelOverrideHoldsForItsOwnTierOnly() {
        val overrides = Overrides(models = mapOf(Tier.CODE to ModelId("claude-opus-5")), mainTier = Tier.THINK)

        val moved = route(pick(overrides = overrides))

        assertEquals(Tier.THINK to "claude-fable-5-1", moved.tier to moved.model.value)
        assertEquals("claude-opus-5", route(pick(overrides = overrides.copy(mainTier = null))).model.value)
    }

    @Test
    fun aLocalSectionPinsItsOwnModelForEveryJob() {
        val local =
            everyTierOn(Providers.LOCAL).copy(
                providers = Providers(sections = mapOf(Providers.LOCAL to ProviderSection(model = "qwen3-coder"))),
            )

        for ((job, _) in table) {
            val picked = route(pick(local, job = job))
            assertEquals(ProviderId.Local to "qwen3-coder", picked.provider to picked.model.value, "$job")
        }
    }

    // Pointing a tier at a built-in section must work with no `[providers.*]` table written at all.
    @Test
    fun aBuiltinSectionNobodyConfiguredStillPinsItsDefaultModel() {
        val local = route(pick(everyTierOn(Providers.LOCAL)))
        val typesafe = route(pick(everyTierOn(Providers.TYPESAFE)))

        assertEquals(ProviderId.Local to "qwen3-coder", local.provider to local.model.value)
        assertEquals(ProviderId.Jev to "jev-latest", typesafe.provider to typesafe.model.value)
    }

    @Test
    fun aSectionAPluginServesWinsAndAnUnknownOneIsRefused() {
        val served = everyTierOn("gateway").copy(providers = Providers(abi = setOf("gateway")))
        assertEquals(ProviderId.Plugin("gateway"), route(pick(served)).provider)

        val added = everyTierOn("mine").copy(providers = Providers(sections = mapOf("mine" to ProviderSection())))
        assertEquals(ProviderId.Local, route(pick(added)).provider)

        val refused = assertIs<Routed.Refused>(pick(everyTierOn("weird"))).error
        assertEquals(RouteError.UnknownProvider(Tier.CODE, "weird"), refused)
        assertEquals("tier Code names unknown provider `weird`", refused.notice())
    }

    @Test
    fun effortIsClampedToWhatTheModelSupports() {
        fun with(vararg efforts: Effort): Config =
            Config(
                providers =
                    Providers(
                        sections =
                            mapOf(
                                Providers.ANTHROPIC to
                                    ProviderSection(
                                        models = listOf(ProviderModel(CODE_MODEL, efforts = efforts.toList())),
                                    ),
                            ),
                    ),
            )

        fun effort(
            config: Config,
            wanted: Effort,
        ): Effort = route(pick(config, overrides = Overrides(effort = wanted))).effort

        // The greatest supported level at or below the request, else the lowest one there is.
        assertEquals(Effort.MEDIUM, effort(with(Effort.LOW, Effort.MEDIUM), Effort.XHIGH))
        assertEquals(Effort.HIGH, effort(with(Effort.HIGH, Effort.XHIGH), Effort.LOW))
        assertEquals(Effort.LOW, effort(with(Effort.LOW, Effort.HIGH), Effort.MEDIUM))
        // A model with no levels listed passes the request through, and so does a job that is not the main one.
        assertEquals(Effort.XHIGH, effort(Config(), Effort.XHIGH))
        assertEquals(Effort.LOW, route(pick(job = Job.Compact, overrides = Overrides(effort = Effort.XHIGH))).effort)
    }

    @Test
    fun strippingThinkingDropsTheBlocksAndTheMessagesLeftEmpty() {
        val messages =
            listOf(
                Message(Role.USER, listOf(Content.Text("q"))),
                Message(Role.ASSISTANT, listOf(Content.Thinking("t", "sig"))),
                Message(Role.ASSISTANT, listOf(Content.Thinking("t", "sig"), Content.Text("a"))),
            )

        val stripped = Router.stripThinking(messages)

        assertEquals(listOf(messages[0], Message(Role.ASSISTANT, listOf(Content.Text("a")))), stripped)
    }

    @Test
    fun switchingToThinkIsGatedPerTurn() =
        runTest {
            val opened = open(scripted("""{"turn": [{"text": "deep thought"}]}"""))
            opened.session.submit(Submission.SwitchModel(tier = Tier.THINK, model = null))

            // Unconfirmed, the turn is refused before any provider call, and the price is shown.
            val refused = runTurn(opened, "plan it")
            val switched = refused.filterIsInstance<Event.ModelSwitched>().single()
            assertEquals(Event.ModelSwitched(Tier.THINK, ModelId(CODE_MODEL), ModelId("claude-fable-5-1")), switched)
            assertIs<StopReason.Refusal>(stopOf(refused))
            assertTrue(refused.any { it is Event.Notice && "\$10/\$50" in it.text })
            assertTrue(
                opened.store
                    .recorded()
                    .usage
                    .isEmpty(),
                "no provider call",
            )

            val confirmed = runTurn(opened, "plan it", confirmThink = true)
            assertEquals(StopReason.EndTurn, stopOf(confirmed))
            val row =
                opened.store
                    .recorded()
                    .usage
                    .single()
            assertEquals(Tier.THINK to "claude-fable-5-1", row.tier to row.model.value)
        }

    @Test
    fun aConfirmedTurnRunsOnThinkAndTheNextOneOnTheSessionTierAgain() =
        runTest {
            val json =
                """{"turn": [{"text": "look", "tool_calls": [{"name": "echo", "input": {"text": "x"}}]},""" +
                    """{"text": "planned"}, {"text": "coded"}]}"""
            val opened = open(scripted(json))

            val events = runTurn(opened, "plan it", confirmThink = true)
            runTurn(opened, "now code it")

            assertEquals(Tier.THINK, events.filterIsInstance<Event.TurnStarted>().single().tier)
            assertEquals(0, events.count<Event.ModelSwitched>())
            assertEquals(
                listOf(Tier.THINK to "claude-fable-5-1", Tier.THINK to "claude-fable-5-1", Tier.CODE to CODE_MODEL),
                opened.store
                    .recorded()
                    .usage
                    .map { it.tier to it.model.value },
            )
        }

    @Test
    fun aSwitchThatCannotBeRoutedLeavesTheSessionWhereItWas() =
        runTest {
            val config =
                testConfig().let {
                    it.copy(
                        tiers = it.tiers.copy(cheap = it.tiers.cheap.copy(provider = "weird")),
                    )
                }
            val opened = open(scripted("""{"turn": [{"text": "a"}]}"""), config)
            opened.session.events.receive()

            opened.session.submit(Submission.SwitchModel(tier = Tier.CHEAP, model = null))

            val error = CoreError.Config("tiers", "tier Cheap names unknown provider `weird`")
            assertEquals(Event.Error(error, fatal = false), opened.session.events.receive())
            assertEquals(Tier.CODE, runTurn(opened, "go").filterIsInstance<Event.TurnStarted>().single().tier)
        }

    @Test
    fun aTierOnAnUnknownProviderEndsTheTurnWithAConfigError() =
        runTest {
            val opened = open(scripted("""{"turn": [{"text": "a"}]}"""), everyTierOn("weird"))

            val events = runTurn(opened, "go")

            assertTrue(
                Event.Error(CoreError.Config("tiers", "tier Code names unknown provider `weird`"), false) in events,
            )
            assertEquals(StopReason.Error, stopOf(events))
            assertEquals(0, events.count<Event.ItemStarted>())
        }

    @Test
    fun anEffortOverrideChangesTheNextRequest() =
        runTest {
            val provider = Staged({ say("a") }, { say("b") }, { say("c") })
            val opened = open(provider)

            for ((set, want) in listOf(Effort.LOW to Effort.LOW, Effort.XHIGH to Effort.XHIGH, null to Effort.HIGH)) {
                opened.session.submit(Submission.SetEffort(set))
                val events = runTurn(opened, "go")

                assertTrue(events.any { it is Event.StateChanged && it.effort == set })
                assertEquals(
                    want,
                    opened.store
                        .recorded()
                        .usage
                        .last()
                        .effort,
                )
                assertEquals(want, provider.requests.last().effort)
            }
        }

    @Test
    fun aModeOrEffortChangeTellsBothAsTheyNowStand() =
        runTest {
            val opened = open(scripted("""{"turn": [{"text": "a"}]}"""))
            opened.session.submit(Submission.SetPermissionMode(PermissionMode.PLAN))
            opened.session.submit(Submission.SetEffort(Effort.LOW))

            val events = runTurn(opened, "go")

            assertEquals(
                listOf(
                    Event.StateChanged(PermissionMode.PLAN, null),
                    Event.StateChanged(PermissionMode.PLAN, Effort.LOW),
                ),
                events.filterIsInstance<Event.StateChanged>(),
            )
            assertEquals(0, events.count<Event.Notice>())
        }

    @Test
    fun theBudgetDecision() {
        assertEquals(Budget.Decision.STOP, Budget.decide(spent = 5.0, cap = 5.0, warnAt = 0.8, alreadyWarned = true))
        assertEquals(Budget.Decision.STOP, Budget.decide(spent = 0.0, cap = 0.0, warnAt = 0.8, alreadyWarned = false))
        assertEquals(Budget.Decision.WARN, Budget.decide(spent = 4.0, cap = 5.0, warnAt = 0.8, alreadyWarned = false))
        assertEquals(Budget.Decision.PROCEED, Budget.decide(spent = 4.0, cap = 5.0, warnAt = 0.8, alreadyWarned = true))
        assertEquals(
            Budget.Decision.PROCEED,
            Budget.decide(spent = 3.9, cap = 5.0, warnAt = 0.8, alreadyWarned = false),
        )
        assertTrue(Budget.counts(Tier.CHEAP, cheapCounts = true))
        assertFalse(Budget.counts(Tier.CHEAP, cheapCounts = false))
        assertTrue(Budget.counts(Tier.CODE, cheapCounts = false))
    }

    @Test
    fun theSessionWarnsOnceThenStopsBeforeTheCallThatWouldGoOver() =
        runTest {
            val provider = Staged({ say("a", costUsd = 0.85) }, { say("b", costUsd = 0.2) }, { say("never") })
            val opened = open(provider, testConfig().copy(budget = BudgetConfig(sessionUsd = 1.0)))

            val first = runTurn(opened, "one")
            val second = runTurn(opened, "two")
            val third = runTurn(opened, "three")

            assertEquals(0, first.count<Event.Notice>())
            assertEquals(
                listOf(Event.Notice(Level.BUDGET, "budget \$0.85 of \$1.00")),
                second.filterIsInstance<Event.Notice>(),
            )
            assertEquals(StopReason.EndTurn, stopOf(second))
            assertEquals(StopReason.Budget, stopOf(third))
            assertEquals(0, third.count<Event.ContextBreakdown>())
            assertEquals(2, provider.requests.size)
        }

    @Test
    fun budgetDecideStopsOnNanCapOrSpend() {
        assertEquals(
            Budget.Decision.STOP,
            Budget.decide(spent = 1.0, cap = Double.NaN, warnAt = 0.8, alreadyWarned = false),
        )
        assertEquals(
            Budget.Decision.STOP,
            Budget.decide(spent = Double.NaN, cap = 5.0, warnAt = 0.8, alreadyWarned = false),
        )
    }
}
