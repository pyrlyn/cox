package cox.sandbox

import cox.protocol.ToolError
import cox.protocol.ToolException
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class PosixConfinedWriteTest {
    private val scratch = ScratchDir()
    private val root = "${scratch.base}/root"
    private val outside = "${scratch.base}/outside"
    private val roots = listOf(root)
    private val files = PosixConfinedFiles

    init {
        makeDir(root)
        makeDir(outside)
    }

    @AfterTest
    fun removeScratch() {
        scratch.close()
    }

    @Test
    fun aWriteCreatesMissingParentsAndReplacesAnExistingFile() =
        runTest {
            val nested = files.confine(roots, root, "a/b/c.txt")
            files.write(roots, nested, "one".encodeToByteArray())
            files.write(roots, nested, "two".encodeToByteArray())

            assertEquals("two", plainRead(nested))
            assertEquals(listOf("c.txt"), names("$root/a/b"))
        }

    @Test
    fun aWriteThroughAParentSwappedForASymlinkIsRefusedAndWritesNothing() =
        runTest {
            makeDir("$root/sub")
            val existing = files.confine(roots, root, "sub/new.txt")
            val missing = files.confine(roots, root, "deep/x/new.txt")
            removeDir("$root/sub")
            makeLink(outside, "$root/sub")
            makeLink(outside, "$root/deep")

            for (path in listOf(existing, missing)) {
                val error = assertFailsWith<ToolException> { files.write(roots, path, "x".encodeToByteArray()) }.error
                assertIs<ToolError.Confined>(error, path)
            }
            assertEquals(emptyList(), names(outside))
        }

    @Test
    fun aWriteReplacesASymlinkLeafInsteadOfFollowingIt() =
        runTest {
            writeText("$outside/secret.txt", "secret")
            val path = files.confine(roots, root, "a.txt")
            makeLink("$outside/secret.txt", path)

            files.write(roots, path, "mine".encodeToByteArray())

            assertEquals(false, isSymlink(path))
            assertEquals("mine", plainRead(path))
            assertEquals("secret", plainRead("$outside/secret.txt"))
        }

    @Test
    fun aStagedWriteClosedWithoutCommitLeavesNoTempFile() =
        runTest {
            val path = files.confine(roots, root, "a.txt")

            val staged = files.stage(roots, path, "x".encodeToByteArray())
            val temp = names(root).single()
            assertEquals(true, temp.startsWith(".a.txt.cox-tmp-"), temp)
            staged.close()

            assertEquals(emptyList(), names(root))
        }
}
