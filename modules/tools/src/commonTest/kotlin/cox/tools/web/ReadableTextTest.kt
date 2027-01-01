package cox.tools.web

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class ReadableTextTest {
    @Test
    fun headingsParagraphsListsAndCodeStay() {
        val html =
            """
            <html><head><title>Docs &amp; More</title><style>p{}</style></head>
            <body><nav><a href="/">Home</a></nav><script>var x = 1;</script>
            <article><h1>Guide</h1><p>First <b>bold</b> paragraph.</p>
            <ul><li>one</li><li>two</li></ul>
            <pre><code>let x = 1 &lt; 2;
            </code></pre><p>Inline <code>call()</code> here.</p></article>
            <footer>2026</footer></body></html>
            """.trimIndent()
        val text = readableText(html)
        assertEquals(
            "# Docs & More\n\n# Guide\n\nFirst bold paragraph.\n\n- one\n- two\n\n```\nlet x = 1 < 2;\n```\n\n" +
                "Inline `call()` here.",
            text,
        )
        assertFalse("Home" in text || "var x" in text || "2026" in text)
    }

    @Test
    fun knownAndNumericEntitiesAreRead() {
        assertEquals("a AB \uD83D\uDE00 &unknown; &", readableText("a &#65;&#x42; &#x1F600; &unknown; &"))
        assertEquals("&#xD800; &#x110000; &#-5;", readableText("&#xD800; &#x110000; &#-5;"))
    }

    @Test
    fun brokenMarkupCostsStructureOnly() {
        assertEquals("before", readableText("before<script>never closed"))
        assertEquals("before", readableText("before<!-- never closed"))
        assertEquals("a b", readableText("a <b>b"))
        assertEquals("a", readableText("a <b"))
        assertEquals("", readableText(""))
    }
}
