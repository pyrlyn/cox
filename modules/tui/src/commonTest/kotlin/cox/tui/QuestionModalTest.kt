package cox.tui

import cox.protocol.CallId
import cox.protocol.Submission
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun answer(
    call: CallId,
    text: String?,
): List<Cmd> = listOf(Cmd.Submit(Submission.Answer(call, text)))

/** The question modal's keys and the `Submission.Answer` each sends (archive tests/it/question.rs). */
class QuestionModalTest {
    @Test
    fun aDigitPicksTheOptionAndSendsTheAnswer() {
        val state = fresh()
        val call = state.askQuestion()
        assertEquals(answer(call, "production"), press(state, Key.char("2")))
        assertNull(state.modal)
    }

    @Test
    fun enterSendsTheTypedFreeText() {
        val state = fresh()
        val call = state.askQuestion()
        type(state, "canary")
        assertEquals(answer(call, "canary"), press(state, KeyCode.Named.Enter))
        assertNull(state.modal)
    }

    @Test
    fun escDismissesWithNoAnswer() {
        val state = fresh()
        val call = state.askQuestion()
        assertEquals(answer(call, null), press(state, KeyCode.Named.Esc))
        assertNull(state.modal)
    }

    /** A digit picks only as the first key; after text it is text, and a digit with no option behind it is too. */
    @Test
    fun aDigitAfterTextIsText() {
        val state = fresh()
        val call = state.askQuestion()
        type(state, "v2")
        assertTrue(press(state, Key.char("9")).isEmpty())
        press(state, KeyCode.Named.Backspace)
        assertEquals(answer(call, "v2"), press(state, KeyCode.Named.Enter))
        val other = fresh()
        val id = other.askQuestion()
        assertTrue(press(other, Key.char("3")).isEmpty())
        assertEquals(answer(id, "3"), press(other, KeyCode.Named.Enter))
    }

    /** An MCP server's elicitation reads `mcp` and names the server; the model's own question reads `ask_user`. */
    @Test
    fun anElicitationNamesItsServer() {
        val state = fresh()
        state.askQuestion(agent = "mcp:github")
        val header = modalLines(state).first()
        assertEquals(" mcp:github asks: mcp which environment?", header.text)
        assertEquals(
            state.theme.agent,
            header.spans
                .first()
                .style.fg,
        )
        val own = fresh().also { it.askQuestion() }
        assertEquals(" ask_user which environment?", modalLines(own).first().text)
        val open = fresh().also { it.askQuestion(emptyList()) }
        assertEquals(" type an answer", modalLines(open)[1].text)
    }
}
