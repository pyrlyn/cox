package cox.tui

import cox.protocol.Decision
import cox.protocol.Risk
import cox.protocol.Submission
import cox.protocol.Why
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The archive's `git push --force` with `--force` erased: eight backspaces. */
private const val FORCE = 8

/** Long enough that the proposed diff runs past one window of [DIFF_ROWS] rows. */
private const val LONG_EDIT = 30

/** The approval modal's keys and the `Submission` each sends (archive tests/it/approval.rs). */
class ApprovalModalTest {
    @Test
    fun eachKeySendsItsDecisionAndClosesTheModal() {
        val keys =
            listOf(
                Key.char("y") to Decision.Allow,
                Key.of(KeyCode.Named.Enter) to Decision.Allow,
                Key.char("s") to Decision.AllowForSession,
                Key.char("n") to Decision.Deny("denied by user"),
                Key.of(KeyCode.Named.Esc) to Decision.Deny("denied by user"),
            )
        for ((key, decision) in keys) {
            val state = fresh()
            val call = state.askApproval()
            assertEquals(listOf<Cmd>(Cmd.Submit(Submission.Approve(call, decision))), press(state, key))
            assertNull(state.modal)
        }
    }

    @Test
    fun editResubmitsTheCommandAsDecisionEdit() {
        val state = fresh()
        val call = state.askApproval()
        press(state, Key.char("e"))
        repeat(FORCE) { press(state, KeyCode.Named.Backspace) }
        type(state, " -n")
        assertEquals("git push -n", (state.modal as Modal.Approval).editing)
        val edited = Decision.Edit(buildJsonObject { put("command", "git push -n") })
        assertEquals(listOf<Cmd>(Cmd.Submit(Submission.Approve(call, edited))), press(state, KeyCode.Named.Enter))
    }

    /** `Esc` while editing only leaves the editor; the call is still pending, and `y` typed there is text. */
    @Test
    fun escWhileEditingLeavesTheEditorOnly() {
        val state = fresh()
        state.askApproval()
        press(state, Key.char("e"))
        assertTrue(press(state, Key.char("y")).isEmpty())
        assertEquals("git push --forcey", (state.modal as Modal.Approval).editing)
        assertTrue(press(state, KeyCode.Named.Esc).isEmpty())
        assertNull((state.modal as Modal.Approval).editing)
    }

    @Test
    fun anUnchangedCommandIsAPlainAllow() {
        val state = fresh()
        val call = state.askApproval()
        press(state, Key.char("e"))
        assertEquals(
            listOf<Cmd>(Cmd.Submit(Submission.Approve(call, Decision.Allow))),
            press(state, KeyCode.Named.Enter),
        )
    }

    /** Only a bash command can be rewritten; `e` on an edit does nothing and its keys do not offer it. */
    @Test
    fun onlyBashOffersEdit() {
        val state = fresh()
        state.askApproval(editApproval(), Why.Risk(Risk.WRITE))
        assertTrue(press(state, Key.char("e")).isEmpty())
        val open = assertIs<Modal.Approval>(state.modal)
        assertNull(open.editing)
        assertEquals(" [y]es  [s]ession  [n]o", modalLines(state).last().text)
    }

    /** An edit's proposed diff is cut at [DIFF_ROWS]; `PageDown` and `PageUp` move the window and stop at its ends. */
    @Test
    fun pageKeysScrollALongProposedDiff() {
        val state = fresh()
        val old = (1..LONG_EDIT).joinToString("\n") { "old $it" }
        val new = (1..LONG_EDIT).joinToString("\n") { "new $it" }
        state.askApproval(editApproval(old, new), Why.Risk(Risk.WRITE))
        val first = modalLines(state).map { it.text }
        assertTrue(first.any { it.endsWith("more lines") }, first.joinToString("\n"))
        assertTrue(first.none { it.endsWith("lines above") })
        repeat(LONG_EDIT) { press(state, KeyCode.Named.PageDown) }
        val last = modalLines(state).map { it.text }
        assertTrue(last.any { it.endsWith("lines above") }, last.joinToString("\n"))
        assertTrue(last.none { it.endsWith("more lines") }, last.joinToString("\n"))
        assertTrue("  +new $LONG_EDIT" in last, last.joinToString("\n"))
        repeat(LONG_EDIT) { press(state, KeyCode.Named.PageUp) }
        assertEquals(first, modalLines(state).map { it.text })
    }
}
