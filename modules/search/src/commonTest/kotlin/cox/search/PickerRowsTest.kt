package cox.search

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** What the terminal UI's pickers take from the search: the `@` candidates and the archive picker's rank. */
class PickerRowsTest {
    @Test
    fun workspaceFilesAreRelativeSortedAndWhatTheIgnoreRulesAllow() =
        runTest {
            val files =
                MemoryFiles()
                    .file("/r/.gitignore", "target/\n")
                    .file("/r/src/main.rs", "")
                    .file("/r/a/b.rs", "")
                    .file("/r/a.txt", "")
                    .file("/r/target/debug.log", "")
                    .file("/r/.git/config", "")
            assertEquals(
                listOf(".gitignore", "a.txt", "a/b.rs", "src/main.rs"),
                workspaceFiles(files, files.root("/r")),
            )
        }

    @Test
    fun rankRowsPutsTheBestFirstAndBreaksTiesInUtf8Order() {
        val rows = listOf("README.md", "tests/loop.rs", "src/loop.rs", "src/context.rs")
        assertEquals(listOf("src/loop.rs", "tests/loop.rs"), rankRows(rows, "loop"))
        val commands = listOf("model", "think", "mode", "compact", "repomap", "permissions")
        assertEquals(listOf("mode", "model", "permissions"), rankRows(commands, "mo"))
    }

    @Test
    fun rankRowsWithoutAnAtomKeepsEveryRowInUtf8Order() {
        assertEquals(listOf("a", "b"), rankRows(listOf("b", "a"), " "))
    }
}
