package cox.pluginhost

import cox.pluginapi.AbiJson
import cox.pluginapi.Advice
import cox.pluginapi.Answer
import cox.pluginapi.CallTarget
import cox.pluginapi.DecideOut
import cox.pluginapi.DecidePoint
import cox.pluginapi.DecideResume
import cox.pluginapi.ModelCall
import cox.pluginapi.OwnProvider
import cox.pluginapi.Question
import cox.protocol.CoreError
import cox.protocol.CoxJson
import cox.protocol.Effort
import cox.protocol.Job
import cox.protocol.Level
import cox.protocol.ModelId
import cox.protocol.ProviderEvent
import cox.protocol.Request
import cox.protocol.Thinking
import cox.protocol.Tier
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** A plugin as a decision-point source (the archive's `advisor.rs` tests). */
class PluginAdvisorTest {
    private val question = Question(DecidePoint.Route, JsonObject(emptyMap()), listOf("cheap", "code"))
    private val advice = Advice(Answer.Choice(listOf(0u)), confidence = 0.9)

    @Test
    fun aPointNotGrantedNeverReachesTheGuest() =
        runBlocking<Unit> {
            var calls = 0
            val advisor =
                advisor(setOf("decide:risk")) { _, _ ->
                    calls++
                    reply(advice)
                }

            assertNull(advisor.advise(question, BUDGET))
            assertEquals(0, calls)
        }

    @Test
    fun aGrantedPointGetsTheGuestsAdvice() =
        runBlocking<Unit> {
            var asked: Question? = null
            val advisor =
                advisor { _, input ->
                    asked = AbiJson.decodeFromString(Question.serializer(), input.decodeToString())
                    reply(advice)
                }

            assertEquals(advice, advisor.advise(question, BUDGET))
            assertEquals(question, asked)
        }

    @Test
    fun threeFailuresInARowTurnTheExportOffWithTwoNotices() =
        runBlocking<Unit> {
            var calls = 0
            val env = HostEnv("jev")
            val advisor =
                advisor(env = env) { export, _ ->
                    calls++
                    throw PluginError.Trap(export, "unreachable")
                }

            repeat(STRIKES_AND_ONE) { assertNull(advisor.advise(question, BUDGET)) }

            assertEquals(PluginAdvisor.STRIKES, calls, "the export is not called once it is off")
            val notices = env.takeNotices()
            assertEquals(2, notices.size, "the first failure and the one that turns it off")
            assertTrue(notices.all { it.first == Level.WARN })
            assertTrue(notices.last().second.contains("disabled"))
        }

    @Test
    fun anAnswerThatDoesNotFitTheQuestionIsSilence() =
        runBlocking<Unit> {
            // A batch of answers to a question that asked one thing.
            val batched = Answer.Items(listOf(Answer.Choice(listOf(0u))))
            val advisor = advisor { _, _ -> reply(Advice(batched, confidence = 1.0)) }

            assertNull(advisor.advise(question, BUDGET))
        }

    @Test
    fun aCallOutRunsOnThePluginsOwnSectionThenResumes() =
        runBlocking<Unit> {
            val env = HostEnv("jev")
            env.bindProvider("typesafe", "https://api.typesafe.ai", null, null)
            val caller = Caller(listOf(ProviderEvent.TextDelta("cheap")))
            var resumed: DecideResume? = null
            val advisor =
                advisor(env = env, caller = caller) { export, input ->
                    when (export) {
                        PluginAdvisor.EXPORT_DECIDE -> {
                            call("typesafe")
                        }

                        else -> {
                            resumed = AbiJson.decodeFromString(DecideResume.serializer(), input.decodeToString())
                            AbiJson.encodeToString(Advice.serializer(), advice).encodeToByteArray()
                        }
                    }
                }

            assertEquals(advice, advisor.advise(question, BUDGET))
            assertEquals(listOf("jev" to "typesafe"), caller.asked)
            assertEquals(question, resumed?.question)
            assertEquals(1, resumed?.events?.size)
        }

    @Test
    fun aCallOutToASectionThePluginDoesNotOwnIsSilence() =
        runBlocking<Unit> {
            val caller = Caller(emptyList())
            val advisor = advisor(env = HostEnv("jev"), caller = caller) { _, _ -> call("anthropic") }

            assertNull(advisor.advise(question, BUDGET))
            assertTrue(caller.asked.isEmpty())
        }

    private fun advisor(
        granted: Set<String> = setOf("decide:route"),
        env: HostEnv? = null,
        caller: ModelCaller? = null,
        answer: (String, ByteArray) -> ByteArray,
    ): PluginAdvisor {
        val exports = setOf(PluginHost.INIT_EXPORT, PluginAdvisor.EXPORT_DECIDE, PluginAdvisor.EXPORT_RESUME)
        val host = PluginHost("jev", FakeInstance(exports) { export, input, _ -> answer(export, input) }, BUDGET)
        return PluginAdvisor("jev", host, granted, env, caller)
    }

    private fun reply(advice: Advice): ByteArray =
        AbiJson.encodeToString(DecideOut.serializer(), DecideOut.Reply(advice)).encodeToByteArray()

    private fun call(section: String): ByteArray {
        val request =
            Request(
                tier = Tier.CHEAP,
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
        val call =
            ModelCall(
                CallTarget.Own(OwnProvider(section, "jev-latest")),
                CoxJson.encodeToJsonElement(Request.serializer(), request),
            )
        return AbiJson.encodeToString(DecideOut.serializer(), DecideOut.Call(call)).encodeToByteArray()
    }

    private class Caller(
        private val events: List<ProviderEvent>,
    ) : ModelCaller {
        val asked = ArrayList<Pair<String, String>>()

        override suspend fun call(
            pluginId: String,
            tier: Tier,
            request: Request,
        ): List<ProviderEvent> = throw CoreFailure(CoreError.Denied("not here"))

        override suspend fun callOwn(
            pluginId: String,
            section: String,
            model: String,
            request: Request,
        ): List<ProviderEvent> {
            asked += pluginId to section
            return events
        }
    }

    private companion object {
        val BUDGET = 1.seconds
        const val STRIKES_AND_ONE = PluginAdvisor.STRIKES + 1
        const val MAX_TOKENS = 64
    }
}
