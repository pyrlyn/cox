package cox.ext

import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class InstructionsTest {
    // Four files: the root `AGENTS.md`, the root `CLAUDE.md` with an `@docs/style.md` include, `.claude/CLAUDE.md`
    // and `sub/AGENTS.md`; the working directory is `sub`.
    private fun fixture(root: Path): InstructionRoots {
        write(Path(root, "AGENTS.md"), "# Root agents\nUse cargo.\n")
        write(Path(root, "CLAUDE.md"), "Style: see @docs/style.md and mail ops@example.com.\n")
        write(Path(root, "docs", "style.md"), "Two spaces.\n")
        write(Path(root, ".claude", "CLAUDE.md"), "Project claude file.\n")
        write(Path(root, "sub", "AGENTS.md"), "Sub agents.\n")
        return InstructionRoots(coxHome = null, claudeHome = null, gitRoot = root, cwd = Path(root, "sub"))
    }

    // The archive's insta snapshot, without its header.
    private val snapshot: String =
        ExtSnapshots.files
            .getValue("it__instructions__instructions_fixture_tree_renders_in_documented_order.snap")
            .split("---\n", limit = 3)[2]
            .removeSuffix("\n")

    @Test
    fun theFixtureTreeRendersInTheDocumentedOrder() =
        scratch { root ->
            val loaded = Instructions.load(fixture(root), BUDGET)
            assertEquals(emptyList(), loaded.notices)
            assertEquals(listOf("AGENTS.md", "CLAUDE.md", ".claude/CLAUDE.md", "sub/AGENTS.md"), loaded.files)
            // insta trims the trailing newline of the value it stores.
            assertEquals(snapshot, loaded.block.trimEnd('\n'))
        }

    @Test
    fun theOrderIsStableAcrossRuns() =
        scratch { root ->
            val roots = fixture(root)
            assertEquals(Instructions.load(roots, BUDGET), Instructions.load(roots, BUDGET))
        }

    @Test
    fun anIncludeCycleIsReported() =
        scratch { root ->
            write(Path(root, "AGENTS.md"), "A then @b.md\n")
            write(Path(root, "b.md"), "B then @AGENTS.md\n")
            val loaded = Instructions.load(InstructionRoots(null, null, root, root), BUDGET)
            assertEquals(listOf("instruction include cycle: AGENTS.md → b.md → AGENTS.md"), loaded.notices)
            assertTrue("A then B then @AGENTS.md" in loaded.block, loaded.block)
        }

    @Test
    fun theBudgetDropsLaterFilesWithANotice() =
        scratch { root ->
            // Room for the first two sections only.
            val loaded = Instructions.load(fixture(root), 30)
            assertEquals(listOf("AGENTS.md", "CLAUDE.md"), loaded.files)
            assertEquals(2, loaded.notices.size, "${loaded.notices}")
            assertTrue(loaded.notices[0].startsWith("instruction file .claude/CLAUDE.md dropped"))
        }

    @Test
    fun includesNestAtMostThreeDeep() =
        scratch { root ->
            write(Path(root, "AGENTS.md"), "0 @1.md\n")
            (1..4).forEach { write(Path(root, "$it.md"), "$it @${it + 1}.md\n") }
            write(Path(root, "5.md"), "5\n")
            val loaded = Instructions.load(InstructionRoots(null, null, root, root), BUDGET)
            assertEquals(listOf("instruction include @4.md skipped: deeper than 3 levels"), loaded.notices)
            assertTrue("0 1 2 3 @4.md" in loaded.block, loaded.block)
        }

    @Test
    fun theHomesComeFirstAndAMissingTreeIsEmpty() =
        scratch { scratch ->
            val home = Path(scratch, "home")
            val work = Path(scratch, "work")
            write(Path(home, "AGENTS.md"), "Global.\n")
            write(Path(work, "README.md"), "not an instruction file\n")
            val roots = InstructionRoots(coxHome = home, claudeHome = null, gitRoot = null, cwd = work)
            val loaded = Instructions.load(roots, BUDGET)
            assertEquals(1, loaded.files.size)
            assertTrue(loaded.block.startsWith("# Instructions\n## "), loaded.block)
            assertEquals(LoadedInstructions(), Instructions.load(roots.copy(coxHome = null), BUDGET))
        }

    @Test
    fun theChainRunsFromTheGitRootDownToTheWorkingDirectory() {
        val roots = InstructionRoots(null, null, gitRoot = Path("/r"), cwd = Path("/r/a/b"))
        assertEquals(listOf(Path("/r"), Path("/r/a"), Path("/r/a/b")), Instructions.directoryChain(roots))
        assertEquals(listOf(Path("/r")), Instructions.directoryChain(roots.copy(cwd = Path("/r"))))
    }

    @Test
    fun aWorkingDirectoryOutsideTheRepositorySearchesOnlyItself() {
        val roots = InstructionRoots(null, null, gitRoot = Path("/r"), cwd = Path("/elsewhere"))
        assertEquals(listOf(Path("/elsewhere")), Instructions.directoryChain(roots))
        assertEquals(listOf(Path("/rx")), Instructions.directoryChain(roots.copy(cwd = Path("/rx"))))
    }

    private companion object {
        const val BUDGET = 8000
    }
}
