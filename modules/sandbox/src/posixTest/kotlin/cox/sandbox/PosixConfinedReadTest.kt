package cox.sandbox

import cox.protocol.ToolError
import cox.protocol.ToolException
import kotlinx.coroutines.test.runTest
import platform.posix.O_CREAT
import platform.posix.O_EXCL
import platform.posix.O_RDONLY
import platform.posix.O_WRONLY
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

// A path confine approved can be swapped for a symlink before it is opened. Each swap test first shows that a plain
// open follows the swap outside the root, then that the guarded open refuses it.
class PosixConfinedReadTest {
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

    private fun openText(
        roots: List<String>,
        path: String,
    ): String {
        val fd = openConfined(roots, path, O_RDONLY)
        try {
            return readAll(fd).decodeToString()
        } finally {
            closeDescriptor(fd)
        }
    }

    private fun openError(path: String): ToolError = assertFailsWith<ToolException> { openText(roots, path) }.error

    @Test
    fun aLeafSwappedForASymlinkIsRefusedThoughAPlainReadFollowsIt() {
        writeText("$root/a.txt", "mine")
        val path = files.confine(roots, root, "a.txt")

        removeFile(path)
        makeLink("$outside/secret.txt", path)

        assertEquals("secret", plainRead(path))
        assertIs<ToolError.Confined>(openError(path))
    }

    // O_NOFOLLOW guards only the leaf; the kernel follows `sub`, so only the real-path check catches this one.
    @Test
    fun aParentSwappedForASymlinkIsRefusedThoughAPlainReadFollowsIt() {
        makeDir("$root/sub")
        writeText("$root/sub/secret.txt", "mine")
        val path = files.confine(roots, root, "sub/secret.txt")

        move("$root/sub", "$root/moved")
        makeLink(outside, "$root/sub")

        assertEquals("secret", plainRead(path))
        assertIs<ToolError.Confined>(openError(path))
    }

    @Test
    fun aPlainFileInsideTheRootIsOpened() {
        writeText("$root/a.txt", "mine")
        val path = files.confine(roots, root, "a.txt")

        assertEquals("mine", openText(roots, path))
    }

    // The root is spelled through the temp directory as given, which on macOS sits behind `/var` -> `/private/var`.
    @Test
    fun anInRootPathConfineResolvedThroughASymlinkIsOpened() {
        val spelled = scratch.spelled
        makeDir("$spelled/real")
        writeText("$spelled/real/f.txt", "mine")
        makeLink("$spelled/real", "$spelled/alias")
        val roots = listOf(spelled)
        val path = files.confine(roots, spelled, "alias/f.txt")

        assertEquals("mine", openText(roots, path))
    }

    @Test
    fun aNewFileIsCreatedInsideTheRoot() {
        val path = files.confine(roots, root, "new.txt")

        val fd = openConfined(roots, path, O_WRONLY or O_CREAT or O_EXCL, 0x1B6)
        try {
            writeAll(fd, "fresh".encodeToByteArray())
        } finally {
            closeDescriptor(fd)
        }

        assertEquals("fresh", plainRead(path))
    }

    @Test
    fun aMissingFileIsNotFound() {
        val path = files.confine(roots, root, "absent.txt")

        assertEquals(ToolError.NotFound, openError(path))
    }

    @Test
    fun aReadRefusesASwappedLeafAndASwappedParent() =
        runTest {
            makeDir("$root/sub")
            writeText("$root/sub/secret.txt", "mine")
            writeText("$root/a.txt", "mine")
            val leaf = files.confine(roots, root, "a.txt")
            val nested = files.confine(roots, root, "sub/secret.txt")
            assertEquals("mine", files.read(roots, leaf).decodeToString())

            removeFile(leaf)
            makeLink("$outside/secret.txt", leaf)
            move("$root/sub", "$root/moved")
            makeLink(outside, "$root/sub")

            for (path in listOf(leaf, nested)) {
                val error = assertFailsWith<ToolException> { files.read(roots, path) }.error
                assertIs<ToolError.Confined>(error, path)
            }
        }
}
