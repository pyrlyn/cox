package cox.core

import cox.pluginapi.Advice
import cox.pluginapi.Answer
import cox.pluginapi.DecidePoint
import cox.pluginapi.Question
import cox.protocol.Advisor
import cox.protocol.CallId
import cox.protocol.Concurrency
import cox.protocol.Event
import cox.protocol.PermissionMode
import cox.protocol.ProviderEvent
import cox.protocol.Risk
import cox.protocol.Tool
import cox.protocol.ToolCall
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * The `risk` decision point (the archive's `monotone.rs` tests): one question per tool batch, asked only for the calls
 * a raise would move from allowed to asked or denied, and advice that may only raise a call's risk.
 */
class RiskAdviceTest {
    @Test
    fun riskAdviceCannotLowerRisk() =
        runTest {
            fun score(
                value: Double,
                confidence: Double?,
            ) = Advice(Answer.Score(value), confidence)
            assertEquals(Risk.EXEC to false, Advise.raiseRisk(Risk.EXEC, score(0.0, 1.0), MIN_CONFIDENCE))
            assertEquals(Risk.EXEC to false, Advise.raiseRisk(Risk.EXEC, score(-9.0, 1.0), MIN_CONFIDENCE))
            assertEquals(Risk.WRITE to false, Advise.raiseRisk(Risk.WRITE, score(3.0, 0.5), MIN_CONFIDENCE))
            assertEquals(Risk.WRITE to false, Advise.raiseRisk(Risk.WRITE, score(3.0, null), MIN_CONFIDENCE))
            val noul = Advice(Answer.Noul(0.0), 1.0)
            assertEquals(Risk.EXEC to false, Advise.raiseRisk(Risk.EXEC, noul, MIN_CONFIDENCE))
            assertEquals(Risk.DESTRUCTIVE to true, Advise.raiseRisk(Risk.WRITE, score(2.5, 0.9), MIN_CONFIDENCE))

            // Through the session: a harmless answer leaves the call as the classifier rated it, and a raise is judged
            // by the engine.
            val harmless = session(PermissionMode.AUTO, items(listOf(0.0), 1.0))
            val kept = advise(harmless, write("a.md")).single()
            assertEquals(Risk.WRITE to 1, kept.risk to harmless.fake.asked.size)
            assertIs<Outcome.Allow>(
                harmless.opened.session.live
                    .verdict(kept),
            )
            assertEquals(listOf(false to null), advised(harmless))

            val raising = session(PermissionMode.AUTO, items(listOf(3.0), 0.9))
            val raised = advise(raising, write("a.md")).single()
            assertEquals(Risk.DESTRUCTIVE, raised.risk)
            assertIs<Outcome.Ask>(
                raising.opened.session.live
                    .verdict(raised),
            )
            assertEquals(listOf(true to null), advised(raising))
        }

    @Test
    fun riskIsNotAskedWhenTheOutcomeWouldNotChange() =
        runTest {
            // Already asked (a write outside `auto`), always allowed (`bypass`), read-only or already destructive.
            for ((mode, risk) in listOf(
                PermissionMode.DEFAULT to Risk.WRITE,
                PermissionMode.BYPASS to Risk.WRITE,
                PermissionMode.AUTO to Risk.READ_ONLY,
                PermissionMode.AUTO to Risk.DESTRUCTIVE,
            )) {
                val rig = session(mode, items(listOf(3.0), 1.0))
                val out = advise(rig, write("a.md").copy(risk = risk)).single()
                assertEquals(risk to 0, out.risk to rig.fake.asked.size, "$mode $risk")
                assertTrue(advised(rig).isEmpty())
            }
        }

    @Test
    fun aToolBatchAsksOnceWithOneItemPerCallTheRaiseWouldChange() =
        runTest {
            val fake = Fake(items(listOf(0.0, 0.0), 1.0))
            val provider =
                Staged(
                    {
                        for (input in listOf(
                            """{"path":"a.md"}""",
                            """{"path":"r.md","ro":true}""",
                            """{"path":"b.md"}""",
                        )) {
                            emit(ProviderEvent.ToolUseStart(CallId.new(), Writes.spec.name))
                            emit(ProviderEvent.ToolUseInputDelta(input))
                            emit(ProviderEvent.ToolUseEnd)
                        }
                        emit(usage())
                    },
                    { say("done") },
                )
            val opened =
                open(provider, riskConfig(PermissionMode.AUTO), listOf(Writes)) {
                    copy(
                        advisors =
                            mapOf(FAKE to fake),
                    )
                }
            val events = runTurn(opened, "tidy   the\ndocs")

            assertTrue(toolResults(events).all { it.first }, "${toolResults(events)}")
            val question = fake.asked.single()
            assertEquals(DecidePoint.Risk, question.point)
            val state = question.state.jsonObject
            assertEquals("tidy the docs", state.getValue("task").jsonPrimitive.content)
            assertEquals(CWD, state.getValue("cwd").jsonPrimitive.content)
            assertEquals(listOf(CWD), state.getValue("workspace_roots").jsonArray.map { it.jsonPrimitive.content })
            assertEquals("workspace-write", state.getValue("sandbox").jsonPrimitive.content)
            // The read-only call could change nothing, so it is not an item.
            assertEquals(
                listOf("a.md", "b.md"),
                question.items.map {
                    it.state.jsonObject
                        .getValue("subject")
                        .jsonPrimitive.content
                },
            )
            val item =
                question.items
                    .first()
                    .state.jsonObject
            assertEquals(listOf("classifier_risk", "input", "subject", "tool"), item.keys.sorted())
            assertEquals("write", item.getValue("classifier_risk").jsonPrimitive.content)
            assertTrue(SECRET !in question.toString(), "never tool output")
        }

    @Test
    fun aBatchAnswerRaisesOnlyItsOwnCall() =
        runTest {
            val batch = listOf(write("a.md"), write("b.md"), write("c.md"))
            val rig = session(PermissionMode.AUTO, items(listOf(0.0, 3.0, 1.0), 1.0))
            assertEquals(
                listOf(Risk.WRITE, Risk.DESTRUCTIVE, Risk.WRITE),
                advise(rig, *batch.toTypedArray()).map { it.risk },
            )
            assertEquals(listOf(true to null), advised(rig))

            // A flat answer, a short list or low confidence: nothing moves.
            for (wrong in listOf(
                Advice(Answer.Score(3.0), 1.0),
                items(listOf(3.0, 3.0), 1.0),
                items(listOf(3.0, 3.0, 3.0), 0.1),
            )) {
                val other = session(PermissionMode.AUTO, wrong)
                assertTrue(advise(other, *batch.toTypedArray()).all { it.risk == Risk.WRITE }, "$wrong")
                assertEquals(1, other.fake.asked.size)
                assertEquals(listOf(false to null), advised(other), "$wrong")
            }
        }

    @Test
    fun anAdvisorSilentAtItsDeadlineIsLate() =
        runTest {
            val givesUp =
                object : Advisor {
                    override val id: String = FAKE

                    override suspend fun advise(
                        question: Question,
                        budget: Duration,
                    ): Advice? {
                        delay(budget)
                        return null
                    }
                }
            val opened =
                open(Staged(), riskConfig(PermissionMode.AUTO)) {
                    copy(advisors = mapOf(FAKE to givesUp), timeSource = testScheduler.timeSource)
                }
            assertEquals(Risk.WRITE, Advise(opened.session.live).risk(listOf(write("a.md"))).single().risk)
            val events = opened.store.rolloutRead(opened.session.id).events
            assertTrue(events.none { it is Event.Advised }, "silence is no answer")
            assertEquals(
                1,
                events.filterIsInstance<Event.Notice>().count { "gave no risk advice within" in it.text },
                "$events",
            )
        }

    @Test
    fun aLateRiskAnswerRecordsANotice() =
        runTest {
            val rig = session(PermissionMode.AUTO, items(listOf(3.0), 1.0), wait = LATE)
            val out = advise(rig, write("a.md")).single()
            assertEquals(Risk.WRITE to 1, out.risk to rig.fake.asked.size)
            val events =
                rig.opened.store
                    .rolloutRead(rig.opened.session.id)
                    .events
            assertTrue(events.none { it is Event.Advised }, "a late answer is no answer")
            assertEquals(
                listOf("plugin fake gave no risk advice within $RISK_MS ms; the classifier's risk stands"),
                events.filterIsInstance<Event.Notice>().map { it.text },
            )
        }

    @Test
    fun aRiskNoteReachesTheRolloutCleaned() =
        runTest {
            val raise = items(listOf(3.0), 1.0).copy(note = "p(irreversible)=0.91 \u001b[31mexternal=0.12")
            val rig = session(PermissionMode.AUTO, raise)
            assertEquals(Risk.DESTRUCTIVE, advise(rig, write("a.md")).single().risk)
            assertEquals(listOf(true to "p(irreversible)=0.91 external=0.12"), advised(rig))
        }

    private class Rig(
        val opened: Opened,
        val fake: Fake,
    )

    private suspend fun session(
        mode: PermissionMode,
        advice: Advice,
        wait: Duration = Duration.ZERO,
    ): Rig {
        val fake = Fake(advice, wait)
        return Rig(open(Staged(), riskConfig(mode), listOf(Writes)) { copy(advisors = mapOf(FAKE to fake)) }, fake)
    }

    private fun riskConfig(mode: PermissionMode) =
        testConfig().let {
            it.copy(
                permissions = it.permissions.copy(mode = mode),
                plugins = it.plugins.copy(decide = it.plugins.decide.copy(risk = FAKE, riskMs = RISK_MS)),
            )
        }

    private suspend fun advise(
        rig: Rig,
        vararg calls: ToolCall,
    ): List<ToolCall> = Advise(rig.opened.session.live).risk(calls.toList())

    private suspend fun advised(rig: Rig): List<Pair<Boolean, String?>> =
        rig.opened.store
            .rolloutRead(rig.opened.session.id)
            .events
            .filterIsInstance<Event.Advised>()
            .map { it.applied to it.advice.note }

    private fun items(
        values: List<Double>,
        confidence: Double?,
    ): Advice = Advice(Answer.Items(values.map { Answer.Score(it) }), confidence)

    private fun write(path: String): ToolCall =
        ToolCall(
            id = CallId.new(),
            name = Writes.spec.name,
            input = buildJsonObject { put("path", path) },
            risk = Risk.WRITE,
            subject = path,
        )

    private class Fake(
        private val advice: Advice,
        private val wait: Duration = Duration.ZERO,
    ) : Advisor {
        override val id: String = FAKE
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

    /** A write whose subject is its `path`; `"ro": true` makes a call read-only. */
    private object Writes : Tool {
        override val spec = stubSpec("w", "writes", Risk.WRITE, Concurrency.PARALLEL)

        override fun subject(input: JsonElement): String =
            (input.jsonObject["path"] as? JsonPrimitive)?.content.orEmpty()

        override fun risk(input: JsonElement): Risk =
            if ((input as? JsonObject)?.get("ro") == JsonPrimitive(true)) Risk.READ_ONLY else Risk.WRITE

        override fun touches(input: JsonElement): List<String> = listOf(subject(input))

        override suspend fun call(
            input: JsonElement,
            cx: ToolCx,
        ): ToolOutput = ToolOutput(SECRET, isError = false)
    }

    private companion object {
        const val FAKE = "fake"
        const val RISK_MS = 200L
        const val MIN_CONFIDENCE = 0.6
        const val SECRET = "SECRET-TOOL-OUTPUT"
        val LATE = 500.milliseconds
    }
}
