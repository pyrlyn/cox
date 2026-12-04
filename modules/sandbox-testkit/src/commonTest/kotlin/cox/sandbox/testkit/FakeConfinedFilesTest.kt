package cox.sandbox.testkit

import cox.protocol.ToolError
import cox.protocol.ToolException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

// The contract the platform's descriptor-based reads and writes keep, held by the fake other modules test against.
class FakeConfinedFilesTest {
    private val root = "/base/root"
    private val outside = "/base/outside"
    private val roots = listOf(root)
    private val tree = FakeTree().dir(root).file("$outside/secret.txt", "secret")
    private val files = FakeConfinedFiles(tree)

    private suspend fun assertRefused(block: suspend () -> Unit) {
        val error = assertFailsWith<ToolException> { block() }.error
        assertTrue(error is ToolError.Confined, "$error")
    }

    @Test
    fun aLeafSwappedForASymlinkIsRefused() =
        runTest {
            tree.file("$root/a.txt", "mine")
            val path = files.confine(roots, root, "a.txt")
            tree.remove(path)
            tree.link(path, "$outside/secret.txt")

            assertRefused { files.read(roots, path) }
        }

    @Test
    fun aParentSwappedForASymlinkIsRefused() =
        runTest {
            tree.file("$root/sub/secret.txt", "mine")
            val path = files.confine(roots, root, "sub/secret.txt")
            tree.rename("$root/sub", "$root/moved")
            tree.link("$root/sub", outside)

            assertRefused { files.read(roots, path) }
        }

    @Test
    fun aPlainFileInsideTheRootIsRead() =
        runTest {
            tree.file("$root/a.txt", "mine")

            assertEquals("mine", files.read(roots, files.confine(roots, root, "a.txt")).decodeToString())
        }

    @Test
    fun anInRootPathResolvedThroughASymlinkIsRead() =
        runTest {
            val tree = FakeTree().file("/r/real/f.txt", "mine").link("/r/alias", "/r/real").link("/link", "/r")
            val files = FakeConfinedFiles(tree)
            val path = files.confine(listOf("/link"), "/link", "alias/f.txt")

            assertEquals("mine", files.read(listOf("/link"), path).decodeToString())
        }

    @Test
    fun aMissingFileIsNotFound() =
        runTest {
            val path = files.confine(roots, root, "absent.txt")

            assertEquals(ToolError.NotFound, assertFailsWith<ToolException> { files.read(roots, path) }.error)
        }

    @Test
    fun aWriteCreatesMissingParentsAndReplacesAnExistingFile() =
        runTest {
            val nested = files.confine(roots, root, "a/b/c.txt")
            files.write(roots, nested, "one".encodeToByteArray())
            files.write(roots, nested, "two".encodeToByteArray())

            assertEquals("two", files.read(roots, nested).decodeToString())
            assertEquals(listOf("c.txt"), tree.list("$root/a/b"))
        }

    @Test
    fun aWriteThroughASwappedParentIsRefusedAndWritesNothing() =
        runTest {
            tree.dir("$root/sub")
            val existing = files.confine(roots, root, "sub/new.txt")
            val missing = files.confine(roots, root, "deep/x/new.txt")
            tree.remove("$root/sub")
            tree.link("$root/sub", outside)
            tree.link("$root/deep", outside)

            for (path in listOf(existing, missing)) assertRefused { files.write(roots, path, "x".encodeToByteArray()) }
            assertEquals(listOf("secret.txt"), tree.list(outside))
        }

    @Test
    fun aWriteReplacesASymlinkLeafInsteadOfFollowingIt() =
        runTest {
            val path = files.confine(roots, root, "a.txt")
            tree.link(path, "$outside/secret.txt")

            files.write(roots, path, "mine".encodeToByteArray())

            assertEquals("mine", files.read(roots, path).decodeToString())
            assertEquals("secret", files.read(listOf(outside), "$outside/secret.txt").decodeToString())
        }

    @Test
    fun aStagedWriteClosedWithoutCommitLeavesNoTempFile() =
        runTest {
            val path = files.confine(roots, root, "a.txt")

            val staged = files.stage(roots, path, "x".encodeToByteArray())
            assertEquals(listOf(".a.txt.cox-tmp-4242-0"), tree.list(root))
            staged.close()

            assertEquals(emptyList<String>(), tree.list(root))
        }
}
