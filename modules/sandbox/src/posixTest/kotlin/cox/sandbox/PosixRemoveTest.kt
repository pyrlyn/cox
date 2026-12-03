package cox.sandbox

import cox.protocol.ToolError
import cox.protocol.ToolException
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class PosixRemoveTest {
    private val scratch = ScratchDir()
    private val root = "${scratch.base}/root"
    private val outside = "${scratch.base}/outside"
    private val roots = listOf(root)
    private val files = PosixConfinedFiles

    init {
        makeDir(root)
        makeDir(outside)
        writeText("$outside/secret.txt", "secret")
    }

    @AfterTest
    fun removeScratch() {
        scratch.close()
    }

    private suspend fun error(block: suspend () -> Unit): ToolError = assertFailsWith<ToolException> { block() }.error

    @Test
    fun removeDeletesAFile() =
        runTest {
            writeText("$root/a.txt", "x")
            writeText("$root/b.txt", "y")

            files.remove(roots, "$root/a.txt")

            assertEquals(listOf("b.txt"), names(root))
        }

    @Test
    fun removeDeletesASymlinkLeafAndLeavesItsTarget() =
        runTest {
            makeLink("$outside/secret.txt", "$root/link")

            files.remove(roots, "$root/link")

            assertEquals(emptyList(), names(root))
            assertEquals("secret", plainRead("$outside/secret.txt"))
        }

    @Test
    fun removeThroughAParentSwappedForASymlinkLeavesTheOutsideFile() =
        runTest {
            makeDir("$root/sub")
            writeText("$root/sub/secret.txt", "mine")
            val path = files.confine(roots, root, "sub/secret.txt")
            move("$root/sub", "$root/moved")
            makeLink(outside, "$root/sub")

            assertIs<ToolError.Confined>(error { files.remove(roots, path) })
            assertEquals("secret", plainRead("$outside/secret.txt"))
        }

    @Test
    fun removeOfAMissingFileOrParentIsNotFound() =
        runTest {
            assertEquals(ToolError.NotFound, error { files.remove(roots, "$root/absent.txt") })
            assertEquals(ToolError.NotFound, error { files.remove(roots, "$root/no/absent.txt") })
        }

    @Test
    fun removeOfADirectoryIsAnIoError() =
        runTest {
            makeDir("$root/sub")

            assertEquals(ToolError.Io, error { files.remove(roots, "$root/sub") })
            assertEquals(listOf("sub"), names(root))
        }
}
