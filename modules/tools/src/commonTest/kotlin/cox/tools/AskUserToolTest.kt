package cox.tools

import cox.protocol.CallId
import cox.protocol.Concurrency
import cox.protocol.Relay
import cox.protocol.Risk
import cox.protocol.ToolError
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

private fun ask(
    question: String,
    vararg options: String,
): JsonElement =
    buildJsonObject {
        put("question", question)
        if (options.isNotEmpty()) putJsonArray("options") { options.forEach { add(it) } }
    }

private class Asked(
    val call: CallId,
    val question: String,
    val options: List<String>,
)

/** Answers every question with what [reply] returns and keeps what it was asked. */
private class FakeRelay(
    private val reply: suspend () -> String?,
) : Relay {
    val asked = ArrayList<Asked>()

    override suspend fun ask(
        call: CallId,
        question: String,
        options: List<String>,
    ): String? {
        asked += Asked(call, question, options)
        return reply()
    }
}

class AskUserToolTest {
    private val surface = AskUserTool(Answers.Surface)

    @Test
    fun askUserHeadlessReturnsTheFixedAnswerOrAnError() =
        runTest {
            val question = ask("which?", "a", "b")

            val out = AskUserTool(Answers.Fixed("a")).output(question)
            val error = AskUserTool(Answers.Fixed(null)).failure(question)

            assertEquals("a", out.text)
            assertFalse(out.isError)
            assertEquals(
                ToolError.Denied("no one can answer: this run is headless; pass --answer or run interactively"),
                error,
            )
        }

    @Test
    fun askUserSurfaceAnswerIsTheResult() =
        runTest {
            val relay = FakeRelay { "cox" }
            val cx = testCx(relay = relay)

            val out = surface.output(ask("name?", "cox", "other"), cx)

            assertEquals("cox", out.text)
            assertEquals(cx.call, relay.asked.single().call)
            assertEquals("name?", relay.asked.single().question)
            assertEquals(listOf("cox", "other"), relay.asked.single().options)
            assertEquals(
                buildJsonObject {
                    put("question", "name?")
                    putJsonArray("options") {
                        add("cox")
                        add("other")
                    }
                    put("answer", "cox")
                },
                out.structured,
            )
        }

    @Test
    fun askUserFailsWhenTheQuestionIsDismissed() =
        runTest {
            val error = surface.failure(ask("skip?"), testCx(relay = FakeRelay { null }))

            assertEquals(ToolError.Denied("the question was dismissed without an answer"), error)
        }

    @Test
    fun askUserFailsWhenNoSurfaceListens() =
        runTest {
            assertEquals(ToolError.Denied("no surface is listening for questions"), surface.failure(ask("anyone?")))
        }

    @Test
    fun cancellingTheCallUnblocksAQuestionNobodyAnswers() =
        runTest {
            val relay = FakeRelay { awaitCancellation() }
            val waiting = launch { surface.output(ask("wait?"), testCx(relay = relay)) }
            yield()

            assertTrue(waiting.isActive, "the call waits for the answer")
            waiting.cancelAndJoin()

            assertTrue(waiting.isCancelled)
            assertEquals("wait?", relay.asked.single().question)
        }

    @Test
    fun askUserNeedsAQuestionAndIgnoresOptionsThatAreNotText() =
        runTest {
            val relay = FakeRelay { "ok" }
            val mixed =
                buildJsonObject {
                    put("question", "which?")
                    putJsonArray("options") {
                        add("a")
                        add(1)
                    }
                }

            surface.output(mixed, testCx(relay = relay))

            assertEquals(listOf("a"), relay.asked.single().options)
            assertIs<ToolError.Denied>(surface.failure(buildJsonObject { put("options", "x") }))
        }

    @Test
    fun askUserIsDeferredReadOnlyAndRunsAlone() {
        assertTrue(surface.spec.deferred)
        assertEquals(Risk.READ_ONLY, surface.spec.risk)
        assertEquals(Concurrency.EXCLUSIVE, surface.spec.concurrency)
        assertEquals("which env?", surface.subject(ask("which env?")))
    }
}
