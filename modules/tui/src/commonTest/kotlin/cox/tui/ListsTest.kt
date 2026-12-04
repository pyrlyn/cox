package cox.tui

import cox.protocol.Event
import cox.protocol.TaskId
import cox.protocol.Tier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun lastNotice(state: State): String = (state.transcript.last() as Cell.Notice).text

private fun body(path: String) = InstaSnapshot.fixture(path).body

/** The archive's list snapshots that are text, not a frame: `/tasks`, `/sessions` and the `Ctrl+R` rows. */
class ListsTest {
    private fun preloaded(): State =
        fresh().apply {
            sessions =
                listOf(
                    "01BX5ZZKBKACTAV9WEVGEMMVRZ" to "fix the flaky test · /w · 2h ago · $0.31",
                    "01ARZ3NDEKTSV4RRFFQ69G5FAV" to "untitled · /w · 3d ago · $0.00",
                )
        }

    @Test
    fun tasksListShowsTwoRunningTasks() {
        val state = fresh()
        for (label in listOf("explore: find x", "shell: cargo test")) {
            update(state, Msg.Session(Event.TaskCreated(TaskId.new(), label, Tier.CHEAP)))
        }
        assertTrue("2 tasks" in StatusLine.line(state).text, "status count")
        typeLine(state, "/tasks")
        // Task ids are ULIDs: redacted, as the archive's snapshot has them.
        val redacted =
            lastNotice(state).lines().joinToString("\n") { l ->
                if (l.startsWith("- ") && ": " in l) "- <task>: ${l.substringAfter(": ")}" else l
            }
        assertEquals(body("it/it__tasks__tasks_list_shows_two_running_tasks.snap"), redacted)
    }

    @Test
    fun sessionsCommandListsThePreloadedRows() {
        val state = preloaded()
        typeLine(state, "/sessions")
        assertEquals(
            body("it/it__sessions__sessions_command_lists_the_preloaded_rows_snapshot.snap"),
            lastNotice(state),
        )
    }

    @Test
    fun sessionsCommandSaysSoWhenThereAreNone() {
        val state = fresh()
        typeLine(state, "/sessions")
        assertEquals("no sessions for this project yet", lastNotice(state))
    }

    @Test
    fun resumeOpensThePickerNewestFirstAndAChoiceNamesTheCommand() {
        val state = preloaded()
        typeLine(state, "/resume")
        val picker = (state.modal as Modal.Choose).picker
        assertEquals(PickerKind.Sessions, picker.kind)
        assertEquals(state.sessions[0].second, picker.matches[0])
        press(state, KeyCode.Named.Enter)
        assertNull(state.modal)
        assertEquals("to resume: cox --resume 01BX5ZZKBKACTAV9WEVGEMMVRZ", lastNotice(state))
    }

    /** `Ctrl+R` lists this session's lines first, then other sessions' prompts with their age. */
    @Test
    fun historyPickerListsOtherSessionsAfterCurrent() {
        val state = fresh()
        typeLine(state, "first")
        typeLine(state, "second")
        state.pastPrompts =
            listOf("2d" to "fix the login bug\nand add a test", "now" to "add a cache column").map { (age, text) ->
                promptEntry(age, text, TEST_COLUMNS) to text
            }
        assertTrue(press(state, Key.char("r", Modifier.Ctrl)).isEmpty())
        val picker = (state.modal as Modal.Choose).picker
        assertEquals(
            body("it/it__keys__history_picker_lists_other_sessions_after_current.snap"),
            picker.matches.joinToString("\n"),
        )
        repeat(2) { press(state, KeyCode.Named.Down) }
        press(state, KeyCode.Named.Enter)
        assertEquals("fix the login bug\nand add a test", state.composer.text)
    }
}
