package cox.ext

import kotlinx.coroutines.test.runTest
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CommandsTest {
    /** Records what an expansion asked for; `git` answers, every other command and file fails. */
    private class Stub : Includes {
        val shells = mutableListOf<String>()
        val files = mutableListOf<String>()

        override suspend fun shell(command: String): String {
            shells += command
            return if (command.startsWith("git ")) "main\n" else throw ExtException("denied")
        }

        override suspend fun file(path: String): String {
            files += path
            return if (path == "STYLE.md") "Two spaces.\n" else throw ExtException("not found")
        }
    }

    // The archive's `review.md` fixture, its body as the file has it.
    private val review: FileCommand =
        FileCommand(
            name = "review",
            path = "review.md",
            body = FrontMatter.split(ExtFixtures.files.getValue("commands/review.md")).second.trim(),
        )

    @Test
    fun argumentsShellAndFileInclusionsExpand() =
        runTest {
            val stub = Stub()
            val expanded = Commands.expand(review, "src/lib.rs naming", stub)
            assertEquals(emptyList(), expanded.notices)
            assertEquals(
                "Review src/lib.rs focusing on naming. Full args: src/lib.rs naming.\n\nBranch: main\nGuide:\n" +
                    "Two spaces.\nContact me@example.com, not \$HOME.",
                expanded.text,
            )
            assertEquals(listOf("git branch --show-current"), stub.shells)
            assertEquals(listOf("STYLE.md"), stub.files)
        }

    @Test
    fun failedInclusionsStayVerbatimWithANotice() =
        scratch { root ->
            write(Path(root, "danger.md"), "Run !`rm -rf /` then read @missing.md and \$3.\n")
            write(Path(root, "broken.md"), "---\n{\"description\": [\n---\nx\n")
            val found = Commands.discover(listOf(root), JsonHeaders)
            assertEquals(1, found.items.size)
            assertEquals(1, found.notices.size)
            assertTrue("broken.md skipped" in found.notices[0], found.notices[0])
            val expanded = Commands.expand(found.items[0], "a b", Stub())
            assertEquals("Run !`rm -rf /` then read @missing.md and .", expanded.text)
            assertEquals(listOf("command `danger`: !`rm -rf /`: denied"), expanded.notices)
        }

    @Test
    fun aNameWithASpaceIsSkippedBecauseNoLineCouldCallIt() =
        scratch { root ->
            write(Path(root, "two words.md"), "body\n")
            write(Path(root, "one.md"), "body\n")
            val found = Commands.discover(listOf(root), JsonHeaders)
            assertEquals(listOf("one"), found.items.map { it.name })
            assertTrue("two words" in found.notices.single(), "${found.notices}")
        }

    @Test
    fun projectDirectoriesOverrideTheHome() =
        scratch { root ->
            val home = Path(root, "home")
            val project = Path(root, "project")
            for ((base, body) in listOf(home to "home", project to "project")) {
                write(Path(base, ".claude", "commands", "dup.md"), body)
            }
            val found = Commands.discover(Commands.dirs(null, Path(home, ".claude"), project), JsonHeaders)
            assertEquals(listOf("project"), found.items.map { it.body })
        }

    @Test
    fun aHeaderGivesTheUsageItsHint() =
        scratch { root ->
            write(
                Path(root, "review.md"),
                "---\n{\"description\": \"Review\", \"argument-hint\": \"<path>\", " +
                    "\"allowed-tools\": \"read grep\"}\n" +
                    "---\nbody\n",
            )
            write(Path(root, "plain.md"), "Just say hi to \$ARGUMENTS.\n")
            val found = Commands.discover(listOf(root), JsonHeaders)
            assertEquals(listOf("plain", "review"), found.items.map { it.name })
            assertEquals(listOf("/plain", "/review <<path>>"), found.items.map { it.usage })
            assertEquals(listOf("read", "grep"), found.items[1].allowedTools)
            assertEquals("Just say hi to \$ARGUMENTS.", found.items[0].body)
        }
}
