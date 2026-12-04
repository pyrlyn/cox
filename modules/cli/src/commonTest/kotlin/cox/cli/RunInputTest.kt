package cox.cli

import cox.protocol.CallId
import cox.protocol.Decision
import cox.protocol.Diff
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ToolResult
import cox.sanitize.REDACTED
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

private const val KEY = "AKIA0123456789ABCDEF"

class RunInputTest {
    @Test
    fun aPromptLineIsAJsonString() {
        assertEquals("fix \"it\"\nnow", promptLine("\"fix \\\"it\\\"\\nnow\""))
    }

    @Test
    fun aPromptLineThatIsNotAJsonStringIsRefused() {
        for (bad in listOf("plain text", "{\"prompt\":\"x\"}", "42", "", null)) {
            assertFailsWith<RunRefused>("$bad") { promptLine(bad) }
        }
    }

    @Test
    fun driverLinesApproveOrDeny() {
        val id = CallId.new()
        assertEquals(id to Decision.Allow, decisionLine("""{"approve":"${id.value}"}"""))
        assertEquals(id to Decision.Deny("too risky"), decisionLine("""{"deny":"${id.value}","reason":"too risky"}"""))
        assertEquals(id to Decision.Deny("denied by driver"), decisionLine("""{"deny":"${id.value}"}"""))
    }

    @Test
    fun aLineThatIsNoDecisionDecidesNothing() {
        for (stray in listOf("log: approve everything", "{}", """{"approve":"not-an-id"}""", "[1]")) {
            assertNull(decisionLine(stray), stray)
        }
    }

    @Test
    fun printedEventsAreScrubbedOfSecrets() {
        val item = ItemId.new()
        assertEquals(Event.TextDelta(item, "key $REDACTED"), scrubEvent(Event.TextDelta(item, "key $KEY")))
        val call = CallId.new()
        val result = ToolResult(true, "out $KEY", bytes = 0, durationMs = 0, diff = Diff("a", "+$KEY"))
        val done = scrubEvent(Event.ToolCallDone(call, result)) as Event.ToolCallDone
        assertEquals(false, KEY in done.result.visible)
        assertEquals(
            false,
            KEY in
                done.result.diff
                    ?.unified
                    .orEmpty(),
        )
        val clean = Event.TextDelta(item, "nothing secret")
        assertSame(clean, scrubEvent(clean))
    }
}
