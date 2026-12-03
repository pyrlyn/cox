package cox.search

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class FindTest {
    private val files =
        MemoryFiles()
            .file("/r/.gitignore", "ignored.rs\n")
            .file("/r/src/old.rs", "", nanos = 10)
            .file("/r/src/auth/handler.rs", "", nanos = 20)
            .file("/r/src/new.rs", "", nanos = 30)
            .file("/r/src/ignored.rs", "", nanos = 40)
            .file("/r/src/notes.md", "", nanos = 50)

    @Test
    fun findKeepsTheMatchingFilesTheWalkAllowsWithTheirTimes() =
        runTest {
            assertEquals(
                listOf(
                    Candidate("/r/src/auth/handler.rs", 20),
                    Candidate("/r/src/new.rs", 30),
                    Candidate("/r/src/old.rs", 10),
                ),
                FileFinder(files).find(files.root("/r"), "*.rs"),
            )
        }

    @Test
    fun aPatternWithADirectoryMatchesTheWholePath() =
        runTest {
            assertEquals(
                listOf("/r/src/auth/handler.rs"),
                FileFinder(files).find(files.root("/r"), "**/auth/*.rs").map { it.display },
            )
        }

    @Test
    fun aMissingTimeSortsAsOldest() =
        runTest {
            val files = MemoryFiles().file("/r/a", "", nanos = null)
            assertEquals(listOf(Candidate("/r/a", 0)), FileFinder(files).find(files.root("/r"), "*"))
        }

    @Test
    fun anInvalidPatternIsAnInvalidGlobError() =
        runTest {
            val failure = assertFailsWith<SearchPatternException> { FileFinder(files).find(files.root("/r"), "{a") }
            assertTrue(failure.message.orEmpty().startsWith("invalid glob: "), failure.message)
        }

    @Test
    fun rankByQueryDropsWhatDoesNotMatchAndPutsTheBestFirst() {
        val found =
            listOf(
                Candidate("/r/src/old.rs", 0),
                Candidate("/r/src/auth/handler.rs", 0),
                Candidate("/r/src/auth_handler_old.rs", 0),
            )
        assertEquals(
            listOf("/r/src/auth/handler.rs", "/r/src/auth_handler_old.rs"),
            rankByQuery(found, "authhandler").map { it.display },
        )
    }

    @Test
    fun equalScoresPutTheShorterPathFirst() {
        val found = listOf(Candidate("/r/lib/main.rs.bak", 0), Candidate("/r/lib/main.rs", 0))
        assertEquals(listOf("/r/lib/main.rs", "/r/lib/main.rs.bak"), rankByQuery(found, "main").map { it.display })
    }
}
