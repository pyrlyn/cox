package cox.provider.testkit

import cox.protocol.Concurrency
import cox.protocol.Content
import cox.protocol.Effort
import cox.protocol.Job
import cox.protocol.Message
import cox.protocol.ModelId
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.Request
import cox.protocol.Risk
import cox.protocol.Role
import cox.protocol.StopReason
import cox.protocol.SystemBlock
import cox.protocol.Thinking
import cox.protocol.Tier
import cox.protocol.ToolSpec
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ScriptedTest {
    private fun request(
        job: Job = Job.Main,
        said: String? = null,
        system: String? = null,
        tools: List<String> = emptyList(),
    ): Request =
        Request(
            tier = Tier.CODE,
            job = job,
            model = ModelId("req-model"),
            system = listOfNotNull(system?.let { SystemBlock(it, cache = false) }),
            tools =
                tools.map {
                    ToolSpec(it, "", JsonObject(emptyMap()), deferred = false, Risk.READ_ONLY, Concurrency.PARALLEL)
                },
            messages = listOfNotNull(said?.let { Message(Role.USER, listOf(Content.Text(it))) }),
            effort = Effort.HIGH,
            maxTokens = 1024,
            thinking = Thinking.OFF,
            cacheBreakpoints = emptyList(),
            stopSequences = emptyList(),
        )

    private fun scripted(
        json: String,
        model: String = "",
    ): Scripted = Scripted(Scenario.parse(json), model)

    private suspend fun Scripted.text(request: Request): String =
        stream(request)
            .toList()
            .filterIsInstance<ProviderEvent.TextDelta>()
            .single()
            .text

    @Test
    fun aTextTurnStreamsItsEventsInOrder() =
        runTest {
            val events = scripted("""{"turn": [{"text": "hi there"}]}""").stream(request()).toList()

            assertEquals(
                listOf(
                    ProviderEvent.MessageStart(ModelId("req-model")),
                    ProviderEvent.TextDelta("hi there"),
                    ProviderEvent.Stop(StopReason.EndTurn),
                ),
                events.dropLast(1),
            )
            val usage = assertIs<ProviderEvent.Usage>(events.last()).usage
            assertTrue(usage.estimated)
            assertEquals(2, usage.outputTokens)
            assertEquals(0.0, usage.costUsd)
        }

    @Test
    fun aToolTurnEmitsStartInputAndEndAndStillEndsTheTurn() =
        runTest {
            val json = """{"turn": [{"tool_calls": [{"name": "read", "input": {"path": "a.rs"}}]}]}"""

            val events = scripted(json).stream(request()).toList()

            assertEquals("read", events.filterIsInstance<ProviderEvent.ToolUseStart>().single().name)
            assertEquals(
                """{"path":"a.rs"}""",
                events.filterIsInstance<ProviderEvent.ToolUseInputDelta>().single().text,
            )
            assertTrue(ProviderEvent.ToolUseEnd in events)
            assertTrue(ProviderEvent.Stop(StopReason.EndTurn) in events)
        }

    @Test
    fun theProvidersOwnModelWinsOverTheRequests() =
        runTest {
            val events = scripted("""{"turn": [{"text": "x"}]}""", model = "script-model").stream(request()).toList()

            assertEquals(ProviderEvent.MessageStart(ModelId("script-model")), events.first())
        }

    @Test
    fun turnsGoOutInOrderAndThenTheScenarioHasRunOut() =
        runTest {
            val provider = scripted("""{"turn": [{"text": "one"}, {"text": "two"}]}""")

            assertEquals(2, provider.remaining())
            assertEquals("one", provider.text(request()))
            assertEquals("two", provider.text(request()))
            assertEquals(0, provider.remaining())
            val failure = assertFailsWith<ProviderException> { provider.stream(request()).toList() }
            assertEquals(ProviderError.Unsupported("scripted scenario ran out"), failure.error)
        }

    @Test
    fun anErrorTurnEndsOnTheErrorWithNoStopAndNoUsage() =
        runTest {
            val events = scripted("""{"turn": [{"text": "partial", "error": "boom"}]}""").stream(request()).toList()

            assertEquals(ProviderEvent.Error(ProviderError.BadRequest("boom")), events.last())
            assertTrue(events.none { it is ProviderEvent.Stop || it is ProviderEvent.Usage })
        }

    @Test
    fun aMarkedTurnWaitsForTheRequestThatSaysItsMarker() =
        runTest {
            val provider =
                scripted("""{"turn": [{"text": "for bob", "when_contains": "BOB"}, {"text": "plain"}]}""")

            assertEquals("plain", provider.text(request(said = "hello")))
            assertEquals("for bob", provider.text(request(said = "I am BOB")))
        }

    @Test
    fun aMarkerInsideAToolCallOrResultDoesNotClaimATurn() =
        runTest {
            val provider = scripted("""{"turn": [{"text": "for bob", "when_contains": "BOB"}]}""")
            val echoed =
                request().copy(
                    messages =
                        listOf(
                            Message(
                                Role.USER,
                                listOf(Content.ToolResult(cox.protocol.CallId.new(), "task BOB started", false)),
                            ),
                        ),
                )

            assertFailsWith<ProviderException> { provider.stream(echoed).toList() }
            assertEquals(1, provider.remaining())
        }

    @Test
    fun aSystemMarkerIsMatchedInTheSystemBlocksAndBothMarkersMustHold() =
        runTest {
            val json =
                """
                {"turn": [
                  {"text": "ruled", "when_system_contains": "RULE"},
                  {"text": "both", "when_system_contains": "RULE", "when_contains": "BOB"},
                  {"text": "plain"}
                ]}
                """.trimIndent()
            val provider = scripted(json)

            assertEquals("plain", provider.text(request(said = "BOB")))
            assertEquals("ruled", provider.text(request(said = "BOB", system = "a RULE")))
            assertEquals("both", provider.text(request(said = "BOB", system = "a RULE")))
        }

    @Test
    fun aTitleRequestIsAnsweredOnlyByATurnReservedForIt() =
        runTest {
            val provider = scripted("""{"turn": [{"text": "talk"}, {"text": "A title", "job": "title"}]}""")

            assertEquals("A title", provider.text(request(job = Job.Title)))
            assertFailsWith<ProviderException> { provider.stream(request(job = Job.Title)).toList() }
            assertEquals("talk", provider.text(request()))
        }

    @Test
    fun echoToolsAnswersWithTheSortedToolNames() =
        runTest {
            val provider = scripted("""{"turn": [{"echo_tools": true, "text": "ignored"}]}""")

            assertEquals("bash\nedit\nread", provider.text(request(tools = listOf("read", "bash", "edit"))))
        }

    @Test
    fun countingTokensIsTheEstimate() =
        runTest {
            val provider = scripted("""{"turn": []}""")

            assertEquals(5, provider.countTokens(request(said = "ten bytes!!")))
        }
}

class ScenarioTest {
    @Test
    fun everyScenarioOfTheRepositoryParses() {
        val scenarios = ScenarioFixtures.files.filterKeys { it.endsWith(".json") }

        assertTrue(scenarios.size >= 10, "expected the imported scenarios, got ${scenarios.keys}")
        for ((name, json) in scenarios) {
            assertTrue(Scenario.parse(json).turn.isNotEmpty(), name)
        }
    }

    @Test
    fun toolCallsKeepTheirInput() {
        val turns = Scenario.parse(ScenarioFixtures.files.getValue("three_parallel.json")).turn

        assertEquals(listOf("echo", "echo", "echo"), turns.first().toolCalls.map { it.name })
        assertEquals(
            "a",
            turns
                .first()
                .toolCalls
                .first()
                .input.jsonObject
                .getValue("text")
                .jsonPrimitive.content,
        )
    }

    @Test
    fun aScenarioThatIsNotJsonIsABadRequest() {
        val failure = assertFailsWith<ProviderException> { Scenario.parse("[[turn][") }

        assertIs<ProviderError.BadRequest>(failure.error)
    }

    @Test
    fun aToolCallAlwaysReportsANormalEnd() {
        val turn = TurnSpec(toolCalls = listOf(ToolCallSpec("read")))
        val usage = cox.protocol.Usage(1, 1, 0, 0, estimated = true, costUsd = 0.0, latencyMs = 0)

        assertTrue(ProviderEvent.Stop(StopReason.EndTurn) in eventsFor(turn, ModelId("m"), usage))
    }
}
