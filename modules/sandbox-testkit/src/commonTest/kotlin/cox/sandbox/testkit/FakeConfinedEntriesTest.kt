package cox.sandbox.testkit

import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.sandbox.DirEntry
import cox.sandbox.EntryKind
import cox.sandbox.FileInfo
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

// remove, list and info on the fake: the refusals the platform code makes, so tools tested on the fake mean it.
class FakeConfinedEntriesTest {
    private val root = "/base/root"
    private val outside = "/base/outside"
    private val roots = listOf(root)
    private val tree = FakeTree().dir(root).file("$outside/secret.txt", "secret")
    private val files = FakeConfinedFiles(tree)

    private suspend fun error(block: suspend () -> Unit): ToolError = assertFailsWith<ToolException> { block() }.error

    @Test
    fun removeDeletesAFile() =
        runTest {
            tree.file("$root/a.txt", "x").file("$root/b.txt", "y")

            files.remove(roots, "$root/a.txt")

            assertEquals(listOf("b.txt"), tree.list(root))
        }

    @Test
    fun removeDeletesASymlinkLeafAndLeavesItsTarget() =
        runTest {
            tree.link("$root/link", "$outside/secret.txt")

            files.remove(roots, "$root/link")

            assertEquals(emptyList(), tree.list(root))
            assertEquals(listOf("secret.txt"), tree.list(outside))
        }

    @Test
    fun removeThroughASwappedParentIsRefusedAndRemovesNothing() =
        runTest {
            tree.file("$root/sub/secret.txt", "mine")
            val path = files.confine(roots, root, "sub/secret.txt")
            tree.rename("$root/sub", "$root/moved")
            tree.link("$root/sub", outside)

            assertIs<ToolError.Confined>(error { files.remove(roots, path) })
            assertEquals(listOf("secret.txt"), tree.list(outside))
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
            tree.dir("$root/sub")

            assertEquals(ToolError.Io, error { files.remove(roots, "$root/sub") })
            assertEquals(listOf("sub"), tree.list(root))
        }

    @Test
    fun listGivesSortedNamesAndKindsWithoutFollowingLinks() =
        runTest {
            tree
                .file("$root/b.txt", "x")
                .dir("$root/a")
                .link("$root/c-file", "$root/b.txt")
                .link("$root/c-dir", "$root/a")
                .file("$root/Z.txt", "x")

            assertEquals(
                listOf(
                    DirEntry("Z.txt", EntryKind.FILE),
                    DirEntry("a", EntryKind.DIRECTORY),
                    DirEntry("b.txt", EntryKind.FILE),
                    DirEntry("c-dir", EntryKind.SYMLINK),
                    DirEntry("c-file", EntryKind.SYMLINK),
                ),
                files.list(roots, root),
            )
        }

    @Test
    fun listOfASymlinkedOrSwappedDirectoryIsRefused() =
        runTest {
            tree.link("$root/out", outside)
            tree.dir("$root/sub/d").dir("$outside/d")
            val swapped = files.confine(roots, root, "sub/d")
            tree.rename("$root/sub", "$root/moved")
            tree.link("$root/sub", outside)

            assertIs<ToolError.Confined>(error { files.list(roots, "$root/out") })
            assertIs<ToolError.Confined>(error { files.list(roots, swapped) })
        }

    @Test
    fun listOfAMissingDirectoryIsNotFoundAndOfAFileIo() =
        runTest {
            tree.file("$root/a.txt", "x")

            assertEquals(ToolError.NotFound, error { files.list(roots, "$root/absent") })
            assertEquals(ToolError.Io, error { files.list(roots, "$root/a.txt") })
        }

    @Test
    fun infoReportsKindSizeAndTime() =
        runTest {
            tree.file("$root/a.txt", "hello").touch("$root/a.txt", 1_700_000_000_123_456_789).dir("$root/sub")

            assertEquals(FileInfo(EntryKind.FILE, 5, 1_700_000_000_123_456_789), files.info(roots, "$root/a.txt"))
            assertEquals(EntryKind.DIRECTORY, files.info(roots, "$root/sub").kind)
        }

    @Test
    fun infoOfASymlinkLeafReportsTheLinkItself() =
        runTest {
            tree.link("$root/link", "$outside/secret.txt")

            val info = files.info(roots, "$root/link")

            assertEquals(EntryKind.SYMLINK, info.kind)
            assertEquals("$outside/secret.txt".length.toLong(), info.size)
        }

    @Test
    fun infoThroughASwappedParentIsRefusedAndAMissingEntryIsNotFound() =
        runTest {
            tree.dir("$root/sub")
            tree.remove("$root/sub")
            tree.link("$root/sub", outside)

            assertIs<ToolError.Confined>(error { files.info(roots, "$root/sub/secret.txt") })
            assertEquals(ToolError.NotFound, error { files.info(roots, "$root/absent.txt") })
        }

    @Test
    fun filesWithoutATimeAreModifiedInCreationOrder() =
        runTest {
            tree.file("$root/first.txt", "x").file("$root/second.txt", "x")

            val first = files.info(roots, "$root/first.txt").modifiedNanos
            val second = files.info(roots, "$root/second.txt").modifiedNanos
            assertTrue(first < second, "$first < $second")
        }
}
