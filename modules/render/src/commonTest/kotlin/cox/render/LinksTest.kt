package cox.render

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LinksTest {
    @Test
    fun aMarkedRunLinksWhatItShows() {
        val span = Span("src/a.rs:12 ").marked()
        assertEquals("file:///work/src/a.rs#L12", resolveLink(assertIs(span.link), span.text, "/work"))
        assertFalse(Link.Shown.hidesTarget)
    }

    @Test
    fun linksOnlyWhatStaysInsideTheWorkspaceOrIsHttp() {
        assertNull(linkTarget("../etc/passwd", "/work"))
        assertNull(linkTarget("/etc/passwd", "/work"))
        assertNull(linkTarget("/workshop/a", "/work"))
        assertEquals("https://x.dev/a", linkTarget("https://x.dev/a", "/work"))
        assertEquals("file:///work/b.rs", linkTarget("/work/b.rs", "/work"))
        assertEquals("file:///work/b.rs", linkTarget("src/../b.rs", "/work"))
    }

    @Test
    fun aPluginTargetNeedNotBeTheDrawnText() {
        val span = Span("docs").linkedTo("https://x.dev/a")
        val link = assertIs(span.link)
        assertEquals("https://x.dev/a", resolveLink(link, span.text, "/work"))
        assertTrue(link.hidesTarget)
    }

    @Test
    fun pluginFormsOutsideTheContractStayPlain() {
        val bad =
            listOf(
                "http://x.dev",
                "javascript:alert(1)",
                "file:///etc/passwd",
                "/etc/passwd",
                "https://x.dev/\u001b]8;;",
                "https://",
                "a b",
                "",
                "https://x.dev/" + "a".repeat(2048),
            )
        for (target in bad) assertEquals(Span("t"), Span("t").linkedTo(target), target)
        // A form that passes but leaves the workspace links nowhere.
        val up = Span("up").linkedTo("../etc/passwd")
        assertNull(resolveLink(assertIs(up.link), up.text, "/work"))
    }

    @Test
    fun aPluginRelativePathLinksUnderTheWorkspaceWithALineAnchor() {
        val span = Span("a.rs").linkedTo("src/a.rs:3")
        assertEquals("file:///work/src/a.rs#L3", resolveLink(assertIs(span.link), span.text, "/work"))
    }

    private fun assertIs(link: Link?): Link = kotlin.test.assertNotNull(link)
}
