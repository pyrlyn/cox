package cox.sandbox

import cox.sandbox.testkit.FakeTree
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// The Windows comparison path, against a fake that looks names up with ASCII case folding. A junction and an 8.3
// short name are both modelled as links the fake's canonicalisation resolves, which is all `confine` relies on.
class WindowsConfineTest {
    @Test
    fun confineIsCaseInsensitiveOnWindows() {
        val tree = FakeTree(PathStyle.WINDOWS).file("D:/t/MiXeD/file.txt", "hi")
        val root = "D:/t/MiXeD"

        assertEquals("D:/t/MiXeD/file.txt", confine(tree, listOf(root), "d:/t/mIxEd", "FILE.TXT"))
        assertEquals(tree.canonicalize("D:/t/MiXeD/file.txt"), confine(tree, listOf(root), "D:/t/mIxEd", "FILE.TXT"))
        assertFalse(PathStyle.WINDOWS.startsWith("D:/t/mixed2", root))
        assertTrue(PathStyle.WINDOWS.startsWith("d:\\T\\mixed\\x", root))
        assertFalse(PathStyle.POSIX.startsWith("/t/mixed/x", "/t/MiXeD"))
    }

    @Test
    fun aJunctionOutOfTheRootIsConfined() {
        val tree =
            FakeTree(
                PathStyle.WINDOWS,
            ).dir("D:/t/root").dir("D:/t/outside").link("D:/t/root/link", "D:/t/outside")

        assertConfined { confine(tree, listOf("D:/t/root"), "D:/t/root", "link/secret.txt") }
    }

    @Test
    fun aShortNameAliasOutOfTheRootIsConfined() {
        val tree =
            FakeTree(PathStyle.WINDOWS)
                .dir("D:/t/outside")
                .link("D:/t/root/JunctionWithLongName", "D:/t/outside")
                .link("D:/t/root/JUNCTI~1", "D:/t/root/JunctionWithLongName")

        assertConfined { confine(tree, listOf("D:/t/root"), "D:/t/root", "JUNCTI~1\\secret.txt") }
    }

    @Test
    fun anAlternateDataStreamIsConfined() {
        val tree = FakeTree(PathStyle.WINDOWS).file("D:/t/root/file.txt", "hi")

        assertConfined { confine(tree, listOf("D:/t/root"), "D:/t/root", "file.txt:stream") }
        assertEquals("D:/t/root/sub/file.txt", confine(tree, listOf("D:/t/root"), "D:/t/root", "sub\\file.txt"))
    }

    @Test
    fun aRootedInputKeepsTheDriveOfTheCwd() {
        val tree = FakeTree(PathStyle.WINDOWS).dir("D:/t/root")

        assertEquals("D:/t/root/x", confine(tree, listOf("D:/t/root"), "D:/elsewhere", "\\t\\root\\x"))
        assertConfined { confine(tree, listOf("D:/t/root"), "D:/t/root", "/t/other") }
    }
}
