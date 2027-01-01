package cox.tools.web

import cox.protocol.ToolException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebUrlTest {
    private fun text(url: String): String = WebUrl.parse(url).text

    @Test
    fun oneHostHasOneSpelling() {
        assertEquals("https://example.com/A?b=C", text("HTTPS://Example.COM.:443/A?b=C#part"))
        assertEquals("http://example.com", text("http://example.com:80"))
        assertEquals("http://example.com:8080/", text("http://example.com:8080/"))
        assertEquals("example.com", WebUrl.parse("https://example.com?next=https://other.test/").host)
    }

    @Test
    fun aUrlThatProgramsReadDifferentlyIsRefused() {
        val refused =
            listOf(
                "file:///etc/passwd",
                "ftp://example.com/",
                "javascript:alert(1)",
                "example.com",
                "https:example.com",
                "https:///path",
                "https://user:secret@example.com/",
                "https://example.com@other.test/",
                "https://other.test\\@example.com/",
                "https://example.com/a b",
                "https://example.com/\n",
                "https://exämple.com/",
                "https://ex%61mple.com/",
                "https://example..com/",
                "https://-example.com/",
                "https://example.com:0/",
                "https://example.com:99999/",
                "https://example.com:80:80/",
                "https://2130706433/",
                "https://0x7f000001/",
                "https://127.1/",
                "https://0177.0.0.1/",
                "https://example.0x1/",
                "https://[::1/",
                "https://[::1%25eth0]/",
                "https://[1:2]/",
                "https://example.com/${"a".repeat(5_000)}",
            )
        for (url in refused) assertFailsWith<ToolException>(url) { WebUrl.parse(url) }
    }

    @Test
    fun aRedirectIsReadAgainstThePageItCameFrom() {
        val from = WebUrl.parse("https://h.test/a/b?q=1")
        val targets =
            mapOf(
                "/c" to "https://h.test/c",
                "c?r=2" to "https://h.test/a/c?r=2",
                "../c#part" to "https://h.test/c",
                "../../../c/./d/.." to "https://h.test/c/",
                "?r=2" to "https://h.test/a/b?r=2",
                "//other.test/d" to "https://other.test/d",
                "http://other.test/x" to "http://other.test/x",
            )
        for ((location, target) in targets) assertEquals(target, from.resolve(location).text, location)
        assertEquals("https://h.test/c", WebUrl.parse("https://h.test").resolve("c").text)
        assertFailsWith<ToolException> { from.resolve("file:///etc/passwd") }
    }

    @Test
    fun anApprovalCoversItsOwnSiteAndTheStepToHttps() {
        fun covers(
            from: String,
            to: String,
        ) = WebUrl.parse(from).covers(WebUrl.parse(to))
        assertTrue(covers("https://h.test/a", "https://h.test/b"))
        assertTrue(covers("http://h.test/a", "https://h.test/a"))
        assertFalse(covers("https://h.test/a", "http://h.test/a"))
        assertFalse(covers("https://h.test/a", "https://h.test:8443/a"))
        assertFalse(covers("http://h.test:8080/a", "https://h.test/a"))
        assertFalse(covers("https://h.test/a", "https://www.h.test/a"))
    }
}
