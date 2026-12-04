package cox.search

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private suspend fun MemoryFiles.grep(
    pattern: String,
    glob: String? = null,
    context: Int? = null,
): List<String> =
    Grep(this).search(root("/r"), GrepQuery.compile(pattern, glob, context)).map { it.text.replace("/r/", "") }

class GrepTest {
    @Test
    fun searchDoesNotMatchInsideTheGitDirectory() =
        runTest {
            val files = MemoryFiles().file("/r/.git/config", "needle").file("/r/real.txt", "needle")
            val lines = Grep(files).search(files.root("/r"), GrepQuery.compile("needle", null, null))
            assertEquals(1, lines.size, "$lines")
            assertTrue("real.txt" in lines[0].text, lines[0].text)
        }

    @Test
    fun aMatchIsPathLineNumberAndTextWithTheLineEndingRemoved() =
        runTest {
            val files = MemoryFiles().file("/r/a.txt", "one\r\ntwo\r\nthree")
            val lines = Grep(files).search(files.root("/r"), GrepQuery.compile("t", null, null))
            assertEquals(
                listOf(GrepLine("/r/a.txt:2:two", isMatch = true), GrepLine("/r/a.txt:3:three", isMatch = true)),
                lines,
            )
        }

    @Test
    fun caretAndDollarAnchorAtEveryLine() =
        runTest {
            val files = MemoryFiles().file("/r/a.txt", "x end\nend x\nend\r\n")
            assertEquals(listOf("a.txt:2:end x", "a.txt:3:end"), files.grep("^end"))
            assertEquals(listOf("a.txt:1:x end", "a.txt:3:end"), files.grep("end$"))
        }

    @Test
    fun contextLinesAreShownOnceAndBreaksSeparateGroupsWithinAFile() =
        runTest {
            val files =
                MemoryFiles()
                    .file("/r/a.txt", "1\nhit\n3\n4\n5\nhit\nhit\n8\n9\n10\nhit")
                    .file("/r/b.txt", "hit\n2")
            assertEquals(
                listOf(
                    "a.txt-1-1",
                    "a.txt:2:hit",
                    "a.txt-3-3",
                    "--",
                    "a.txt-5-5",
                    "a.txt:6:hit",
                    "a.txt:7:hit",
                    "a.txt-8-8",
                    "--",
                    "a.txt-10-10",
                    "a.txt:11:hit",
                    "b.txt:1:hit",
                    "b.txt-2-2",
                ),
                files.grep("hit", context = 1),
            )
        }

    @Test
    fun contextLinesDoNotCountAsMatches() =
        runTest {
            val files = MemoryFiles().file("/r/a.txt", "a\nhit\nb")
            val lines = Grep(files).search(files.root("/r"), GrepQuery.compile("hit", null, 1))
            assertEquals(listOf(false, true, false), lines.map { it.isMatch })
        }

    @Test
    fun withoutContextNonAdjacentMatchesHaveNoBreak() =
        runTest {
            val files = MemoryFiles().file("/r/a.txt", "hit\nx\nhit")
            assertEquals(listOf("a.txt:1:hit", "a.txt:3:hit"), files.grep("hit", context = 0))
        }

    @Test
    fun aFileWithANulByteIsBinaryAndSkipped() =
        runTest {
            val files =
                MemoryFiles()
                    .bytes("/r/bin.dat", byteArrayOf('h'.code.toByte(), 'i'.code.toByte(), 0, 'h'.code.toByte()))
                    .file("/r/text.txt", "hi")
            assertEquals(listOf("text.txt:1:hi"), files.grep("hi"))
        }

    @Test
    fun invalidUtf8IsReadLossily() =
        runTest {
            val files =
                MemoryFiles().bytes(
                    "/r/a.txt",
                    byteArrayOf('a'.code.toByte(), 0xFF.toByte(), 'b'.code.toByte()),
                )
            assertEquals(listOf("a.txt:1:a�b"), files.grep("a.b"))
        }

    @Test
    fun anUnreadableFileIsSkippedNotFatal() =
        runTest {
            val files = MemoryFiles().file("/r/a.txt", "hit").file("/r/b.txt", "hit")
            files.unreadable += "/r/a.txt"
            assertEquals(listOf("b.txt:1:hit"), files.grep("hit"))
        }

    @Test
    fun theGlobFilterMatchesTheBasenameOrTheWholePath() =
        runTest {
            val files =
                MemoryFiles()
                    .file("/r/src/main.rs", "fn")
                    .file("/r/readme.md", "fn")
                    .file("/r/docs/guide.md", "fn")
            assertEquals(listOf("src/main.rs:1:fn"), files.grep("fn", glob = "*.rs"))
            assertEquals(listOf("docs/guide.md:1:fn"), files.grep("fn", glob = "/r/docs/*"))
        }

    @Test
    fun aFilteredOutFileIsNeverRead() =
        runTest {
            val files = MemoryFiles().file("/r/a.rs", "x").file("/r/b.md", "x")
            files.grep("x", glob = "*.rs")
            assertEquals(listOf("/r/a.rs"), files.reads)
        }

    @Test
    fun anInvalidRegexIsAnInvalidPatternError() {
        val failure = assertFailsWith<SearchPatternException> { GrepQuery.compile("(unclosed", null, null) }
        assertTrue(failure.message.orEmpty().startsWith("invalid pattern: "), failure.message)
    }

    @Test
    fun anInvalidGlobIsAnInvalidGlobError() {
        val failure = assertFailsWith<SearchPatternException> { GrepQuery.compile("x", "[unclosed", null) }
        assertTrue(
            failure.message.orEmpty().startsWith("invalid glob: error parsing glob '[unclosed'"),
            failure.message,
        )
    }

    @Test
    fun aFileRootIsSearchedAlone() =
        runTest {
            val files = MemoryFiles().file("/r/a.txt", "hit").file("/r/b.txt", "hit")
            val lines = Grep(files).search(files.root("/r/b.txt"), GrepQuery.compile("hit", null, null))
            assertEquals(listOf("/r/b.txt:1:hit"), lines.map { it.text })
        }
}
