package cox.sandbox

import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.sandbox.testkit.FakeTree
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConfineTest {
    @Test
    fun aPlainRelativePathStaysInTheRoot() {
        val tree = FakeTree().file("/base/a.txt", "hi")

        assertEquals("/base/a.txt", confine(tree, listOf("/base"), "/base", "a.txt"))
    }

    @Test
    fun aDotDotEscapeAboveTheRootIsConfined() {
        val tree = FakeTree().dir("/base/root")

        val error = assertConfined { confine(tree, listOf("/base/root"), "/base/root", "../outside.txt") }
        assertEquals(ToolError.Confined("/base/outside.txt", "/base/root"), error)
    }

    // A rewind restores the canonical paths its checkpoint rows hold, while the root is the cwd as the session opened.
    @Test
    fun aCanonicalPathUnderASymlinkedRootIsConfined() {
        val tree = FakeTree().file("/base/real/a.txt", "hi").link("/base/link", "/base/real")
        val roots = listOf("/base/link")

        assertEquals("/base/real/a.txt", confine(tree, roots, "/base/link", "/base/real/a.txt"))
        assertConfined { confine(tree, roots, "/base/link", "/base/b.txt") }
    }

    @Test
    fun aColonInsideAUnixNameIsConfinedToTheRoot() {
        val tree = FakeTree().file("/base/a:b.txt", "hi")
        val roots = listOf("/base")

        assertEquals("/base/a:b.txt", confine(tree, roots, "/base", "a:b.txt"))
        assertEquals("/base/sub:new/x:y.txt", confine(tree, roots, "/base", "sub:new/x:y.txt"))
    }

    @Test
    fun colonNamesDoNotOpenAnEscape() {
        val tree =
            FakeTree()
                .dir("/base/root")
                .file("/base/outside/secret.txt", "nope")
                .link("/base/root/ln:out", "/base/outside")

        for (input in listOf("ln:out/secret.txt", "a:/../../outside/secret.txt", "ln:out/../../outside/secret.txt")) {
            assertConfined(input) { confine(tree, listOf("/base/root"), "/base/root", input) }
        }
    }

    // A Windows-shaped path must not be accepted on Unix and replayed later onto a Windows checkout.
    @Test
    fun driveAndUncPrefixesAreConfinedOnEveryPlatform() {
        val posix = FakeTree().dir("/base")
        val windows = FakeTree(PathStyle.WINDOWS).dir("D:/base")

        for (input in listOf("C:\\x", "C:/x", "C:", "\\\\server\\share", "\\\\?\\C:\\x")) {
            assertConfined(input) { confine(posix, listOf("/base"), "/base", input) }
            assertConfined(input) { confine(windows, listOf("D:/base"), "D:/base", input) }
        }
    }

    @Test
    fun aVerbatimPrefixIsConfined() {
        val posix = FakeTree().dir("/base")
        val windows = FakeTree(PathStyle.WINDOWS).dir("D:/base")

        for (input in listOf("\\\\?\\C:\\outside", "\\\\.\\NUL", "\\\\server\\share")) {
            assertTrue(hasWindowsNamespacePrefix(input), input)
            assertConfined(input) { confine(posix, listOf("/base"), "/base", input) }
        }
        for (input in listOf("//?/C:/outside", "//./NUL", "/\\server/share")) {
            assertTrue(hasWindowsNamespacePrefix(input), input)
            assertConfined(input) { confine(windows, listOf("D:/base"), "D:/base", input) }
        }
    }

    @Test
    fun reservedDeviceNamesAreConfinedOnWindowsOnly() {
        val reserved =
            listOf(
                "CON",
                "con.txt",
                "sub/NUL.log",
                "sub\\PrN",
                "AUX ",
                "COM1.txt",
                "com9",
                "COM¹.txt",
                "LPT1",
                "lpt9.log",
                "CONIN$",
                "CONOUT$.txt",
            )
        reserved.forEach { assertTrue(hasWindowsReservedName(it), it) }
        listOf("console", "com0", "com10", "lpt0", "normal.txt").forEach { assertFalse(hasWindowsReservedName(it), it) }
        for (input in listOf("CON", "con.txt", "sub/NUL.log", "COM1.txt", "lpt9.log")) {
            assertConfined(input) { rejectUnsafeSyntax(PathStyle.WINDOWS, input, emptyList()) }
            rejectUnsafeSyntax(PathStyle.POSIX, input, emptyList())
        }
    }

    @Test
    fun alternateDataStreamsAreConfinedOnWindowsOnly() {
        for (input in listOf("file:stream", "sub/file:stream", "file::\$DATA")) {
            assertTrue(hasWindowsAds(input), input)
            val error = assertConfined(input) { rejectUnsafeSyntax(PathStyle.WINDOWS, input, emptyList()) }
            assertEquals(ToolError.Confined(input, "/"), error)
            rejectUnsafeSyntax(PathStyle.POSIX, input, emptyList())
        }
        assertFalse(hasWindowsAds("plain/file.txt"))
    }

    @Test
    fun theReportedRootSharesTheLongestPrefixAndTheLastOneWinsATie() {
        val roots = listOf("/a/x", "/b/y", "/c/z")

        assertEquals(ToolError.Confined("/b/y/../q", "/b/y"), confined(PathStyle.POSIX, "/b/y/../q", roots))
        assertEquals(ToolError.Confined("/d", "/c/z"), confined(PathStyle.POSIX, "/d", roots))
        assertEquals(ToolError.Confined("/d", "/"), confined(PathStyle.POSIX, "/d", emptyList()))
    }

    @Test
    fun aTildeWithoutAHomeIsAnIoError() {
        val tree = FakeTree().dir("/base")

        assertEquals(ToolError.Io, assertFailsWith<ToolException> { confine(tree, listOf("/"), "/base", "~/x") }.error)
    }
}
