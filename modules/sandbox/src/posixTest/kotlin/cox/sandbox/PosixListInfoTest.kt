package cox.sandbox

import cox.protocol.ToolError
import cox.protocol.ToolException
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class PosixListInfoTest {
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
    fun listGivesSortedNamesAndKindsWithoutFollowingLinks() =
        runTest {
            writeText("$root/b.txt", "x")
            makeDir("$root/a")
            makeLink("$root/b.txt", "$root/c-file")
            makeLink("$root/a", "$root/c-dir")
            makeFifo("$root/d-fifo")
            writeText("$root/Z.txt", "x")

            assertEquals(
                listOf(
                    DirEntry("Z.txt", EntryKind.FILE),
                    DirEntry("a", EntryKind.DIRECTORY),
                    DirEntry("b.txt", EntryKind.FILE),
                    DirEntry("c-dir", EntryKind.SYMLINK),
                    DirEntry("c-file", EntryKind.SYMLINK),
                    DirEntry("d-fifo", EntryKind.OTHER),
                ),
                files.list(roots, root),
            )
        }

    @Test
    fun listOfASymlinkedOrSwappedDirectoryIsRefused() =
        runTest {
            makeLink(outside, "$root/out")
            makeDir("$root/sub")
            makeDir("$root/sub/d")
            makeDir("$outside/d")
            val swapped = files.confine(roots, root, "sub/d")
            move("$root/sub", "$root/moved")
            makeLink(outside, "$root/sub")

            assertIs<ToolError.Confined>(error { files.list(roots, "$root/out") })
            assertIs<ToolError.Confined>(error { files.list(roots, swapped) })
        }

    @Test
    fun listOfAMissingDirectoryIsNotFoundAndOfAFileIo() =
        runTest {
            writeText("$root/a.txt", "x")

            assertEquals(ToolError.NotFound, error { files.list(roots, "$root/absent") })
            assertEquals(ToolError.Io, error { files.list(roots, "$root/a.txt") })
        }

    @Test
    fun infoReportsKindSizeAndTheTimeSetOnTheFile() =
        runTest {
            writeText("$root/a.txt", "hello")
            makeDir("$root/sub")
            setModified("$root/a.txt", seconds = 1_700_000_000, micros = 123_456)

            assertEquals(FileInfo(EntryKind.FILE, 5, 1_700_000_000_123_456_000), files.info(roots, "$root/a.txt"))
            assertEquals(EntryKind.DIRECTORY, files.info(roots, "$root/sub").kind)
        }

    // A FIFO opened for reading blocks until a writer comes; info must answer without opening it.
    @Test
    fun infoOfASymlinkLeafOrAFifoReportsTheEntryItself() =
        runTest {
            makeLink("$outside/secret.txt", "$root/link")
            makeFifo("$root/fifo")

            val link = files.info(roots, "$root/link")
            assertEquals(EntryKind.SYMLINK, link.kind)
            assertEquals("$outside/secret.txt".length.toLong(), link.size)
            assertEquals(EntryKind.OTHER, files.info(roots, "$root/fifo").kind)
        }

    @Test
    fun infoThroughASwappedParentIsRefusedAndAMissingEntryIsNotFound() =
        runTest {
            makeDir("$root/sub")
            writeText("$root/sub/secret.txt", "mine")
            val path = files.confine(roots, root, "sub/secret.txt")
            move("$root/sub", "$root/moved")
            makeLink(outside, "$root/sub")

            assertIs<ToolError.Confined>(error { files.info(roots, path) })
            assertEquals(ToolError.NotFound, error { files.info(roots, "$root/absent.txt") })
        }
}
