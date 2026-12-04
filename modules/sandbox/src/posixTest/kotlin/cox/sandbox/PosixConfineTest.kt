package cox.sandbox

import cox.protocol.ToolError
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

// confine against the real filesystem: the cases whose meaning depends on how the kernel resolves symlinks.
class PosixConfineTest {
    private val scratch = ScratchDir()
    private val base = scratch.base

    @AfterTest
    fun removeScratch() {
        scratch.close()
    }

    private fun confine(
        roots: List<String>,
        cwd: String,
        input: String,
    ): String = confine(PosixPathProbe, roots, cwd, input)

    @Test
    fun aPlainRelativePathStaysInTheRoot() {
        writeText("$base/a.txt", "hi")

        assertEquals("$base/a.txt", confine(listOf(base), base, "a.txt"))
    }

    @Test
    fun aDotDotEscapeAboveASymlinkSpelledRootIsConfined() {
        val root = "${scratch.spelled}/root"
        makeDir(root)

        assertConfined { confine(listOf(root), root, "../outside.txt") }
    }

    // A rewind restores the canonical paths its checkpoint rows hold, while the root is the cwd as the session opened.
    @Test
    fun aCanonicalPathUnderASymlinkedRootIsConfined() {
        makeDir("$base/real")
        makeLink("$base/real", "$base/link")
        writeText("$base/real/a.txt", "hi")
        val roots = listOf("$base/link")

        assertEquals("$base/real/a.txt", confine(roots, "$base/link", "$base/real/a.txt"))
        assertConfined { confine(roots, "$base/link", "$base/b.txt") }
    }

    @Test
    fun aColonInsideAUnixNameIsConfinedToTheRoot() {
        writeText("$base/a:b.txt", "hi")
        val roots = listOf(base)

        assertEquals("$base/a:b.txt", confine(roots, base, "a:b.txt"))
        assertEquals("$base/sub:new/x:y.txt", confine(roots, base, "sub:new/x:y.txt"))
    }

    @Test
    fun colonNamesDoNotOpenAnEscape() {
        val root = "$base/root"
        makeDir(root)
        makeDir("$base/outside")
        writeText("$base/outside/secret.txt", "nope")
        makeLink("$base/outside", "$root/ln:out")

        for (input in listOf("ln:out/secret.txt", "a:/../../outside/secret.txt", "ln:out/../../outside/secret.txt")) {
            assertConfined(input) { confine(listOf(root), root, input) }
        }
    }

    // A Windows-shaped path must not be accepted on Unix and replayed later onto a Windows checkout.
    @Test
    fun driveUncAndVerbatimPrefixesAreConfined() {
        val inputs =
            listOf("C:\\x", "C:/x", "C:", "\\\\server\\share", "\\\\?\\C:\\x", "\\\\?\\C:\\outside", "\\\\.\\NUL")
        for (input in inputs) {
            assertConfined(input) { confine(listOf(base), base, input) }
        }
    }

    @Test
    fun aSymlinkToOutsideIsConfined() {
        val workspace = Workspace(base)

        val error = assertConfined { confine(listOf(workspace.root), workspace.root, "link_out") }
        assertEquals(ToolError.Confined("${workspace.outside}/target", workspace.root), error)
    }

    // `linkdir/..` cancels to nothing lexically; only resolving the symlink first shows it lands outside.
    @Test
    fun aDotDotThroughASymlinkIsConfined() {
        val workspace = Workspace(base)

        val error = assertConfined { confine(listOf(workspace.root), workspace.root, "linkdir/../secret.txt") }
        assertEquals(ToolError.Confined("${workspace.outside}/secret.txt", workspace.root), error)
    }

    /** The escape table's tree: a root with links out of it to directories beside it. */
    private class Workspace(
        base: String,
    ) {
        val root = "$base/root"
        val outside = "$base/outside"

        init {
            makeDir(root)
            makeDir("$root/sub")
            writeText("$root/sub/file.txt", "hi")
            makeDir(outside)
            makeDir("$outside/target")
            makeDir("$outside/target2")
            writeText("$outside/secret.txt", "nope")
            makeLink("$outside/target", "$root/link_out")
            makeLink("$outside/target2", "$root/linkdir")
        }
    }
}
