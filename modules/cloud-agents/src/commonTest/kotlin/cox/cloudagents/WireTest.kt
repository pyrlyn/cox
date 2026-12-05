package cox.cloudagents

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WireTest {
    private fun fixture(name: String): String = CloudFixtures.files.getValue(name)

    // The recorded frames as (event name, data as the wire sends it).
    private fun frames(): List<Pair<String, String>> =
        Json.parseToJsonElement(fixture("stream_events.json")).let { it as JsonArray }.map { frame ->
            val fields = frame as JsonObject
            fields.getValue("event").jsonPrimitive.content to fields.getValue("data").toString()
        }

    @Test
    fun aCreateRequestCarriesNoIdentityFields() {
        val repo = Repo("https://github.com/pyrlyn/cox", startingRef = "main")
        val request = CreateAgentRequest.of("fix the flaky test", repo, model = "composer-2")

        assertEquals(
            """{"prompt":{"text":"fix the flaky test"},"model":{"id":"composer-2"},""" +
                """"repos":[{"url":"https://github.com/pyrlyn/cox","startingRef":"main"}],"autoCreatePR":false}""",
            WireJson.encodeToString(request),
        )
    }

    @Test
    fun aFollowUpRunCarriesOnlyThePrompt() {
        assertEquals(
            """{"prompt":{"text":"now add a test"}}""",
            WireJson.encodeToString(CreateRunRequest(Prompt("now add a test"))),
        )
    }

    @Test
    fun autoCreatePrIsSentAndOffAndAnAbsentRefIsNotSent() {
        val json = WireJson.encodeToString(CreateAgentRequest.of("x", Repo("https://github.com/a/b")))

        val expected = """{"prompt":{"text":"x"},"repos":[{"url":"https://github.com/a/b"}],"autoCreatePR":false}"""
        assertEquals(expected, json)
    }

    @Test
    fun aCreateAnswerHasTheAgentAndItsRun() {
        val created = WireJson.decodeFromString<CreateAgentResponse>(fixture("create_agent_response.json"))

        assertEquals("bc-1", created.agent.id)
        assertEquals("run-1", created.agent.latestRunId)
        assertEquals(RunStatus.CREATING, created.run.status)
        assertFalse(created.run.status.isTerminal)
    }

    @Test
    fun anEndedRunHasItsResultAndGit() {
        val run = WireJson.decodeFromString<Run>(fixture("get_run_finished.json"))

        assertEquals(RunStatus.FINISHED, run.status)
        assertTrue(run.status.isTerminal)
        assertEquals(41_000L, run.durationMs)
        assertEquals("Fixed the flaky test.", run.result)
        val branch = run.git?.branches?.first()
        assertEquals("cursor/fix-flaky", branch?.branch)
        assertNull(branch?.prUrl)
    }

    @Test
    fun anUnknownStatusIsKeptAndIsNotTerminal() {
        val status = WireJson.decodeFromString<RunStatus>("\"PAUSED\"")

        assertEquals(RunStatus("PAUSED"), status)
        assertFalse(status.isTerminal)
        assertEquals("\"PAUSED\"", WireJson.encodeToString(status))
    }

    @Test
    fun usageHasTheTokenCounts() {
        val usage = WireJson.decodeFromString<UsageResponse>(fixture("usage.json"))

        val total = RunUsage(1200, 340, cacheWriteTokens = 50, cacheReadTokens = 800, totalTokens = 2390)
        assertEquals(total, usage.totalUsage)
        val run = usage.runs.single()
        assertEquals("run-1", run.id)
        assertEquals("u-1", run.usageUuid)
        assertEquals(usage.totalUsage, run.usage)
    }

    @Test
    fun aCancelAnswerHasTheId() {
        assertEquals("run-1", WireJson.decodeFromString<CancelResponse>("""{"id":"run-1"}""").id)
    }

    @Test
    fun everyDocumentedStreamEventParses() {
        val events =
            frames().filter { it.first != "future_event" }.map { (name, data) -> StreamEvent.parse(name, data) }

        assertEquals(9, events.size)
        assertEquals(StreamEvent.Status(RunStatus.RUNNING), events[0])
        assertEquals(StreamEvent.Assistant("Looking at the test."), events[1])
        assertEquals(StreamEvent.Thinking("It races."), events[2])
        val call = assertIs<StreamEvent.Tool>(events[3]).call
        assertEquals("c1", call.callId)
        assertEquals(ToolCallStatus.COMPLETED, call.status)
        assertEquals(Truncated(args = false, result = true), call.truncated)
        assertIs<StreamEvent.InteractionUpdate>(events[4])
        assertEquals(StreamEvent.Heartbeat, events[5])
        val result = assertIs<StreamEvent.Result>(events[6]).result
        assertEquals(RunStatus.FINISHED, result.status)
        assertEquals("Fixed it.", result.text)
        assertEquals(StreamEvent.Failure("rate_limited", "slow down"), events[7])
        assertEquals(StreamEvent.Done, events[8])
    }

    @Test
    fun anUndocumentedStreamEventIsKeptAsUnknown() {
        val (name, data) = frames().single { it.first == "future_event" }

        assertEquals(StreamEvent.Unknown(name, data), StreamEvent.parse(name, data))
    }

    @Test
    fun aDocumentedEventThatDoesNotFitIsAnError() {
        assertFailsWith<SerializationException> { StreamEvent.parse("status", """{"status":7}""") }
        assertFailsWith<SerializationException> { StreamEvent.parse("result", "{}") }
    }

    @Test
    fun anErrorCodeThatIsNotAStringIsKeptAsItsJson() {
        assertEquals(StreamEvent.Failure("429", "x"), StreamEvent.parse("error", """{"code":429,"message":"x"}"""))
        assertEquals(StreamEvent.Failure("", ""), StreamEvent.parse("error", """{"code":null}"""))
        val update = StreamEvent.parse("interaction_update", "1") as StreamEvent.InteractionUpdate
        assertEquals(JsonPrimitive(1), update.value)
    }
}
