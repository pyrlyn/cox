package cox.tui

import cox.protocol.CallId
import cox.protocol.Diff
import cox.protocol.Event
import cox.protocol.Risk
import cox.protocol.ToolCall
import cox.protocol.ToolResult
import cox.protocol.Why
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertTrue

/** The archive's modal frames: 60 columns, the band above the composer and the status line. */
private const val WIDTH = 60
private const val SHORT = 7
private const val TALL = 14

/** The width the archive's modal unit tests drew at. */
private const val UNIT_WIDTH = 72

/** The archive's `git push --force` with `--force` erased: eight backspaces. */
private const val FORCE = 8

private fun frame(
    state: State,
    h: Int,
) = BufferSnapshots.plain(View.render(state, WIDTH, h))

/** An `edit` call finished with [unified] as its diff. */
private fun State.editDone(
    path: String,
    unified: String,
) {
    val id = CallId.new()
    ev(Event.ToolCallRequested(ToolCall(id, "edit", buildJsonObject { put("path", path) }, Risk.WRITE, path)))
    ev(Event.ToolCallDone(id, ToolResult(true, "", null, 0, 1, Diff(path, unified), null)))
}

/** The approval and question modals, drawn from the archive's scenes (tests/it/approval.rs, question.rs). */
class ModalScreensTest {
    @Test
    fun modalBashApproval() {
        val state = scene()
        state.askApproval()
        val asked = frame(state, SHORT)
        press(state, Key.char("e"))
        repeat(FORCE) { press(state, KeyCode.Named.Backspace) }
        type(state, " -n")
        val editing = frame(state, SHORT)
        assertFixtureCorrected("it/it__approval__modal_bash_approval.snap", "$asked\n---\n$editing")
    }

    /** An `edit` waiting for approval shows its `old` to `new` through the edit card's diff lines, above the keys. */
    @Test
    fun modalEditApprovalShowsTheProposedDiff() {
        val state = scene()
        state.askApproval(editApproval(), Why.Risk(Risk.WRITE))
        val shown = frame(state, TALL)
        assertTrue("[y]es  [s]ession  [n]o" in shown, shown)
        assertFixtureCorrected("it/it__approval__modal_edit_approval_shows_the_proposed_diff.snap", shown)
    }

    @Test
    fun modalQuestionWithOptions() {
        val state = scene()
        state.askQuestion()
        assertFixtureCorrected("it/it__question__modal_question_with_options.snap", frame(state, SHORT))
    }

    /** An MCP elicitation names the server that asks and reads `mcp`, not the model's `ask_user`. */
    @Test
    fun questionModalLabelsMcpServer() {
        val state = scene()
        update(
            state,
            Msg.Session(
                Event.QuestionAsked(
                    CallId.new(),
                    "Sign up — Name",
                    listOf("send", "edit", "decline"),
                    cox.protocol.Source(cox.protocol.SessionId.new(), "mcp:github"),
                ),
            ),
        )
        val lines = modalLines(state, UNIT_WIDTH)
        val text = BufferSnapshots.plain(Paint(state.depth).rows(lines, UNIT_WIDTH))
        assertTrue("mcp:github asks: mcp Sign up" in text && "ask_user" !in text, text)
        assertFixture("unit/cox_tui__modal__tests__question_modal_labels_mcp_server.snap", text)
    }

    /** Two edits' diffs in full, then folded to their headers by `Ctrl+O`. */
    @Test
    fun diffTwoFiles() {
        val state = scene()
        state.editDone(
            "src/lib.rs",
            "--- a/src/lib.rs\n+++ b/src/lib.rs\n@@ -1,2 +1,2 @@\n-fn old() {}\n+fn new() {}\n fn keep() {}\n",
        )
        state.editDone("README.md", "--- a/README.md\n+++ b/README.md\n@@ -1 +1,3 @@\n # cox\n+\n+A coxswain.\n")
        val transcript = { state.transcript.joinToString("\n") { state.text(it) } }
        val expanded = transcript()
        press(state, Key.char("o", Modifier.Ctrl))
        assertFixture("it/it__approval__diff_two_files.snap", "$expanded\n---\n${transcript()}")
    }
}

/** The archive's whole-screen modal snapshots, over a running turn. */
class ModalShotsTest {
    private fun fixture(name: String) = "screens/screenshots__screen_$name.snap"

    @Test
    fun bashApprovalModal() {
        val state = screenshotScene()
        state.user("run the tests")
        state.startTurn()
        state.askApproval(bashApproval("cargo test --workspace"), Why.Risk(Risk.EXEC))
        assertFixtureCorrected(fixture("bash_approval_modal"), shot(state))
    }

    @Test
    fun questionModal() {
        val state = screenshotScene()
        state.user("deploy it")
        state.startTurn()
        state.askQuestion()
        assertFixtureCorrected(fixture("question_modal"), shot(state))
    }
}
