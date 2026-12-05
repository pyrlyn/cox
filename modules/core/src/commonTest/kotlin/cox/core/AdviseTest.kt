package cox.core

import cox.pluginapi.Advice
import cox.pluginapi.Answer
import cox.pluginapi.DecidePoint
import cox.pluginapi.Question
import cox.protocol.Advisor
import cox.protocol.CoxJson
import cox.protocol.Event
import cox.protocol.Submission
import cox.protocol.Tier
import cox.protocol.Usage
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** The `route` decision point (the archive's `advise.rs` tests): advice may move a user turn down, never up. */
class AdviseTest {
    @Test
    fun lateAdviceFallsBackToTheStaticPick() =
        runTest {
            val fake = Fake(LATE, cheap(SURE))
            val (events, tiers) = oneTurn(fake)

            assertEquals(1, fake.asked.size, "the point was asked")
            assertEquals(Tier.CODE, startedTier(events))
            assertEquals(listOf(Tier.CODE), tiers)
            assertTrue(events.none { it is Event.Advised }, "a late answer is no answer")
        }

    @Test
    fun lowConfidenceAdviceIsRecordedButNotApplied() =
        runTest {
            val (events, tiers) = oneTurn(Fake(Duration.ZERO, cheap(UNSURE)))

            assertEquals(Tier.CODE, startedTier(events))
            assertEquals(listOf(Tier.CODE), tiers)
            assertEquals(listOf(false), events.filterIsInstance<Event.Advised>().map { it.applied })
        }

    @Test
    fun followedAdviceRunsTheWholeTurnAndReplaysAsIfItWereNotThere() =
        runTest {
            val fake = Fake(Duration.ZERO, cheap(CONFIDENT))
            val (events, tiers) = oneTurn(fake)

            val question = fake.asked.single()
            assertEquals(listOf("cheap", "code"), question.options)
            assertEquals(
                "code",
                question.state.jsonObject
                    .getValue("static")
                    .jsonPrimitive.content,
            )
            assertEquals(
                "rename foo to bar",
                question.state.jsonObject
                    .getValue("prompt")
                    .jsonPrimitive.content,
            )
            assertEquals(Tier.CHEAP, startedTier(events))
            assertEquals(listOf(Tier.CHEAP), tiers)
            val advised = events.filterIsInstance<Event.Advised>().single()
            assertEquals(DecidePoint.Route, advised.point)
            assertEquals("fake", advised.plugin)
            assertTrue(advised.applied)
            assertNull(advised.advice.note, "a note has no use at this point and stays out of the rollout")
            assertTrue(events.none { it is Event.ModelSwitched })
            for (event in events) {
                val line = CoxJson.encodeToString(Event.serializer(), event)
                assertEquals(
                    line,
                    CoxJson.encodeToString(Event.serializer(), CoxJson.decodeFromString(Event.serializer(), line)),
                )
            }
            assertEquals(History.of(events.filterNot { it is Event.Advised }).messages, History.of(events).messages)
        }

    @Test
    fun theFollowedTierDoesNotOutliveItsTurn() =
        runTest {
            val opened = session(Fake(Duration.ZERO, cheap(CONFIDENT)))
            runTurn(opened, PROMPT)

            assertNull(opened.session.live.dial { routed })
        }

    @Test
    fun aDowngradeIsNotOfferedWhenTheLostCacheCostsMoreThanItSaves() =
        runTest {
            val fake = Fake(Duration.ZERO, cheap(SURE))
            val opened = session(fake)
            // The archive's example: a 30k warm prefix makes the cheap tier cost more than the code tier.
            opened.session.live.dial { lastUsage = Usage(WARM_PREFIX, 0, 0, 0, false, 0.0, 0) }
            runTurn(opened, PROMPT)

            assertTrue(fake.asked.isEmpty(), "code alone is no choice")
            assertEquals(
                listOf(Tier.CODE),
                opened.store
                    .recorded()
                    .usage
                    .map { it.tier },
            )
        }

    @Test
    fun aTurnThatConfirmsThinkIsNeverAsked() =
        runTest {
            val fake = Fake(Duration.ZERO, cheap(SURE))
            val opened = session(fake)
            runTurn(opened, PROMPT, confirmThink = true)

            assertTrue(fake.asked.isEmpty(), "`/think` and `--deep` ask for depth")
        }

    @Test
    fun aPinnedModelTurnsThePointOff() =
        runTest {
            val fake = Fake(Duration.ZERO, cheap(SURE))
            val opened = session(fake)
            opened.session.submit(Submission.SwitchModel(Tier.CODE))
            runTurn(opened, PROMPT)

            assertTrue(fake.asked.isEmpty())
            assertEquals(
                listOf(Tier.CODE),
                opened.store
                    .recorded()
                    .usage
                    .map { it.tier },
            )
        }

    @Test
    fun noAdvisorNamedLeavesTheTurnAlone() =
        runTest {
            val fake = Fake(Duration.ZERO, cheap(SURE))
            val opened = open(Staged({ say("done") }), tweak = { copy(advisors = mapOf("fake" to fake)) })
            runTurn(opened, PROMPT)

            assertTrue(fake.asked.isEmpty())
        }

    private suspend fun oneTurn(fake: Fake): Pair<List<Event>, List<Tier>> {
        val opened = session(fake)
        coroutineScope { runTurn(opened, PROMPT) }
        val events = opened.store.rolloutRead(opened.session.id).events
        return events to
            opened.store
                .recorded()
                .usage
                .map { it.tier }
    }

    private suspend fun session(fake: Fake): Opened {
        val config = testConfig()
        val routed =
            config.copy(
                plugins = config.plugins.copy(decide = config.plugins.decide.copy(route = "fake", routeMs = ROUTE_MS)),
            )
        return open(Staged({ say("done") }, { say("done") }), routed) { copy(advisors = mapOf("fake" to fake)) }
    }

    private fun startedTier(events: List<Event>): Tier? =
        events.filterIsInstance<Event.TurnStarted>().firstOrNull()?.tier

    private fun cheap(confidence: Double): Advice =
        Advice(Answer.Choice(listOf(0u)), confidence, note = "\u001b[31mignored")

    private class Fake(
        private val wait: Duration,
        private val advice: Advice,
    ) : Advisor {
        override val id: String = "fake"
        val asked = ArrayList<Question>()

        override suspend fun advise(
            question: Question,
            budget: Duration,
        ): Advice {
            asked += question
            delay(wait)
            return advice
        }
    }

    private companion object {
        const val PROMPT = "rename foo to bar"
        const val ROUTE_MS = 50L
        val LATE = 500.milliseconds
        const val SURE = 0.99
        const val CONFIDENT = 0.9
        const val UNSURE = 0.3
        const val WARM_PREFIX = 30_000
    }
}
