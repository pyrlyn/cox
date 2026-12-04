package cox.tui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val NINE = 9
private const val EIGHT_SHOWN = 8

/** The archive's `picker.rs` tests and the list's own keys. */
class PickerTest {
    @Test
    fun shellCandidatesFollowTheWordBeforeTheCursor() {
        val state = fresh()
        state.files = listOf("src/lib.rs")
        state.gitBranches = listOf("main")
        assertTrue(shellCandidates("ls ", state).isEmpty())
        assertTrue("checkout" in shellCandidates("git ch", state))
        assertEquals(GIT_COMMANDS.size, shellCandidates("git ", state).size)
        assertEquals(listOf("main"), shellCandidates("git checkout ma", state))
        assertEquals(listOf("main"), shellCandidates("git switch ", state))
        assertEquals(listOf("src/lib.rs"), shellCandidates("git add sr", state))
        assertEquals("sr", lastWord("git add sr"))
        assertEquals("", lastWord("git add "))
    }

    @Test
    fun sessionEntryListsTitleCwdAgeCost() {
        assertEquals("auth work · /tmp/work · 3h · \$0.83", sessionEntry(0, "auth work", "/tmp/work", "3h", 0.83))
        assertEquals("untitled · /tmp/work · now · \$0.00", sessionEntry(0, null, "/tmp/work", "now", 0.0))
        assertEquals("resume: ", PickerKind.Sessions.prefix)
        // The entry shape ranks under a fuzzy query like any other row.
        val picker =
            Picker(
                PickerKind.Sessions,
                listOf(
                    sessionEntry(0, "auth work", "/tmp/work", "3h", 0.83),
                    sessionEntry(0, "docs", "/tmp/other", "9d", 0.01),
                ),
            )
        assertEquals(2, picker.matches.size)
    }

    /** The `/sessions` header names the project's totals, so the list shows its own cost. */
    @Test
    fun projectHeaderNamesSessionsAndCost() {
        assertEquals("this project cox · 14 sessions · \$12.40", projectHeader("cox", 14, 12.40))
        assertEquals("this project cox · 0 sessions · \$0.00", projectHeader("cox", 0, 0.0))
    }

    @Test
    fun treePrefixIndentsTwoSpacesPerLevelBelowTheFirst() {
        assertEquals(listOf("", "└ ", "  └ ", "    └ "), (0..3).map(::treePrefix))
    }

    @Test
    fun aQueryRanksTheRowsAndAtMostEightShow() {
        val rows = (1..NINE).map { "file$it.rs" } + "README.md"
        val picker = Picker(PickerKind.Files, rows)
        assertEquals(rows.take(EIGHT_SHOWN), picker.matches)
        type(picker, "rdme")
        assertEquals(listOf("README.md"), picker.matches)
        assertEquals("rdme", picker.query)
    }

    @Test
    fun downStopsAtTheLastMatchAndTypingSelectsTheBestAgain() {
        val picker = Picker(PickerKind.Commands, listOf("mode", "model"))
        repeat(2) { picker.key(Key.of(KeyCode.Named.Down)) }
        assertEquals(1, picker.selected)
        assertEquals(Pick.Chosen("model"), picker.key(Key.of(KeyCode.Named.Tab)))
        type(picker, "m")
        assertEquals(0, picker.selected)
        picker.key(Key.of(KeyCode.Named.Up))
        assertEquals(0, picker.selected)
    }

    @Test
    fun backspacePastTheQueryClosesAndEnterOnNothingCloses() {
        val picker = Picker(PickerKind.Files, listOf("src/main.rs"))
        type(picker, "zz")
        assertEquals(emptyList(), picker.matches)
        assertEquals(Pick.Closed, picker.key(Key.of(KeyCode.Named.Enter)))
        repeat(2) { assertEquals(Pick.Open, picker.key(Key.of(KeyCode.Named.Backspace))) }
        assertEquals(Pick.Closed, picker.key(Key.of(KeyCode.Named.Backspace)))
    }

    @Test
    fun aControlChordTypesNothing() {
        val picker = Picker(PickerKind.Files, listOf("src/main.rs"))
        assertEquals(Pick.Open, picker.key(Key.char("a", Modifier.Ctrl)))
        assertEquals("", picker.query)
        assertEquals(Pick.Closed, picker.key(Key.of(KeyCode.Named.Esc)))
    }

    private fun type(
        picker: Picker,
        text: String,
    ) = text.forEach { picker.key(Key.char(it.toString())) }
}
