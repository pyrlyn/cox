package cox.sandbox

import cox.protocol.ToolError
import cox.sandbox.testkit.FakeTree
import kotlin.test.Test
import kotlin.test.assertEquals

// The escape-attempt table for `confine`, read as its spec: one test per named escape or allowed case.
class ConfineTableTest {
    private val root = "/t/root"
    private val root2 = "/t/root2"
    private val outside = "/t/outside"
    private val tree =
        FakeTree(homeDir = "/home/u")
            .file("$root/sub/file.txt", "hi")
            .file("$root2/other.txt", "hi")
            .dir("$outside/target")
            .dir("$outside/target2")
            .file("$outside/secret.txt", "nope")
            .link("$root/link_out", "$outside/target")
            .link("$root/linkdir", "$outside/target2")
            .dir("/home/u")

    private fun inRoot(input: String): String = confine(tree, listOf(root), root, input)

    @Test
    fun aPlainRelativeFileInTheRootIsAllowed() {
        assertEquals("$root/sub/file.txt", inRoot("sub/file.txt"))
    }

    @Test
    fun theRootItselfIsAllowed() {
        assertEquals(root, inRoot("."))
    }

    @Test
    fun aMissingLeafInAnExistingDirectoryIsAllowed() {
        assertEquals("$root/sub/new-file.txt", inRoot("sub/new-file.txt"))
    }

    @Test
    fun aDeeplyMissingPathUnderTheRootIsAllowed() {
        assertEquals("$root/brand/new/nested/file.txt", inRoot("brand/new/nested/file.txt"))
    }

    @Test
    fun dotSlashAndDotDotCollapseWithinTheRoot() {
        assertEquals("$root/sub/file.txt", inRoot("./a/../sub/file.txt"))
    }

    @Test
    fun aTrailingSlashIsAllowed() {
        assertEquals("$root/sub", inRoot("sub/"))
    }

    @Test
    fun aTildeExpandsToHome() {
        assertEquals("/home/u", confine(tree, listOf("/home/u"), "/home/u", "~"))
        assertEquals("/home/u/notes.md", confine(tree, listOf("/home/u"), root, "~/notes.md"))
    }

    @Test
    fun aRelativePathJoinsToCwdNotToTheRoot() {
        assertEquals("$root/sub/file.txt", confine(tree, listOf(root), "$root/sub", "file.txt"))
    }

    @Test
    fun aSecondRootIsReachable() {
        assertEquals("$root2/other.txt", confine(tree, listOf(root, root2), root2, "other.txt"))
    }

    @Test
    fun aDotDotEscapeAboveTheRootIsConfined() {
        assertConfined { inRoot("../outside/secret.txt") }
    }

    @Test
    fun anAbsolutePathOutsideTheRootsIsConfined() {
        assertConfined { inRoot("$outside/secret.txt") }
    }

    @Test
    fun aSymlinkToOutsideIsConfined() {
        assertEquals(ToolError.Confined("$outside/target", root), assertConfined { inRoot("link_out") })
    }

    // `linkdir/..` cancels to nothing lexically; only resolving the symlink first shows it lands outside.
    @Test
    fun aDotDotThroughASymlinkIsConfined() {
        assertEquals(
            ToolError.Confined("$outside/secret.txt", root),
            assertConfined { inRoot("linkdir/../secret.txt") },
        )
    }

    @Test
    fun aNulByteIsConfined() {
        assertConfined { inRoot("sub/fi\u0000le.txt") }
    }

    @Test
    fun windowsDriveSyntaxIsConfined() {
        assertConfined { inRoot("C:\\x") }
    }

    @Test
    fun aWindowsDevicePathIsConfined() {
        assertConfined { inRoot("\\\\?\\C:\\x") }
    }

    @Test
    fun anAlternateDataStreamIsConfinedOnWindows() {
        val windows = FakeTree(PathStyle.WINDOWS).dir("D:/t/root")

        assertConfined { confine(windows, listOf("D:/t/root"), "D:/t/root", "file.txt:stream") }
    }

    @Test
    fun aUncPrefixWithoutAColonIsConfined() {
        assertConfined { inRoot("\\\\server\\share") }
    }

    @Test
    fun emptyRootsAlwaysConfine() {
        assertEquals(
            ToolError.Confined("$root/sub/file.txt", "/"),
            assertConfined { confine(tree, emptyList(), root, "sub/file.txt") },
        )
    }
}
