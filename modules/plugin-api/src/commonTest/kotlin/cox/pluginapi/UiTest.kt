package cox.pluginapi

import kotlinx.serialization.SerializationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun widget(text: String): Widget = AbiJson.decodeFromString(Widget.serializer(), text)

private fun wire(widget: Widget): String = AbiJson.encodeToString(Widget.serializer(), widget)

class UiTest {
    /** The JSON a guest in any language writes: externally tagged, snake_case, and a span needs only its text. */
    @Test
    fun widgetJsonUsesSnakeCaseTagsAndSpanDefaults() {
        val w = widget("""{"block":{"child":{"text":[[{"text":"hi"}]]}}}""")
        assertEquals(Widget.Block(null, Widget.Text(listOf(listOf(Span("hi"))))), w)
    }

    @Test
    fun linkIsAnHttpsUrlOrARelativePath() {
        for (ok in listOf(
            "https://example.com/a?b=c",
            "src/a.rs",
            "src/a.rs:12",
            "../up.rs",
        )) {
            assertTrue(isLink(ok), ok)
        }
        val long = "https://" + "a".repeat(MAX_LINK_BYTES)
        val bad =
            listOf(
                "",
                "https://",
                "http://example.com",
                "file:///etc/passwd",
                "javascript:alert(1)",
                "/etc/passwd",
                "C:\\x",
                "a b",
                "a\nb",
                "a\u0007b",
                ":3",
                long,
            )
        for (link in bad) assertTrue(!isLink(link), link)
        assertTrue(!isLink("src/a.rs:-1"))
        assertTrue(!isLink("a\u00a0b"))
    }

    @Test
    fun aSpanLinkAndAnImageRoundTripAndDefaultToAbsent() {
        val w =
            widget(
                """{"stack":{"vertical":true,"children":[
                {"text":[[{"text":"docs","link":"https://example.com"},{"text":"plain"}]]},
                {"image":{"path":"img/logo.png","alt":"logo"}}]}}""",
            )
        assertIs<Widget.Stack>(w)
        val text = assertIs<Widget.Text>(w.children[0])
        assertEquals("https://example.com", text.lines[0][0].link)
        assertNull(text.lines[0][1].link)
        assertEquals(Widget.Image("img/logo.png", "logo"), w.children[1])
        assertEquals(w, widget(wire(w)))
    }

    @Test
    fun everyVariantRoundTripsInTheArchivesShape() {
        val span = Span("k", StyleToken.DiffAdd, bold = true, italic = true, link = "src/a.rs:1")
        val all =
            listOf(
                Widget.Text(listOf(listOf(span), emptyList())),
                Widget.SelectList(listOf(listOf(span)), selected = 3u),
                Widget.Table(listOf(span), listOf(listOf(span, span)), widths = listOf(4u, 8u)),
                Widget.KeyValue(listOf(KeyValueRow(span, listOf(span, Span("v"))))),
                Widget.Gauge(0.5, Span("done")),
                Widget.Stack(false, listOf(Widget.Image("a.png", "a")), sizes = listOf(3u)),
                Widget.Image("a.png", "a"),
                Widget.Block(span, Widget.Text(emptyList())),
            )
        for (w in all) assertEquals(w, widget(wire(w)), wire(w))
        assertEquals(
            """{"text":[[{"text":"hi","style":"text","bold":false,"italic":false,"link":null}]]}""",
            wire(Widget.Text(listOf(listOf(Span("hi"))))),
        )
        assertEquals("""{"list":{"items":[],"selected":null}}""", wire(Widget.SelectList(emptyList())))
        assertEquals(
            """{"key_value":[[{"text":"k","style":"text","bold":false,"italic":false,"link":null},[]]]}""",
            wire(Widget.KeyValue(listOf(KeyValueRow(Span("k"), emptyList())))),
        )
        assertEquals(
            """{"gauge":{"ratio":0.25,"label":{"text":"","style":"text","bold":false,"italic":false,"link":null}}}""",
            wire(Widget.Gauge(0.25)),
        )
    }

    @Test
    fun aWidgetWithNoTagOrTwoOrAnUnknownOneIsRefused() {
        for (text in listOf(
            "{}",
            """{"image":{"path":"a","alt":"b"},"text":[]}""",
            """{"sparkline":[]}""",
            "[]",
            """{"key_value":[[{"text":"k"}]]}""",
        )) {
            assertFailsWith<SerializationException>(text) { widget(text) }
        }
    }

    @Test
    fun anImageCountsTowardTheNodeAndTextCaps() {
        fun stack(n: Int) = Widget.Stack(true, (0 until n).map { Widget.Image("a.png", "a") })
        assertTrue(stack(MAX_NODES - 1).withinLimits())
        assertTrue(!stack(MAX_NODES).withinLimits())
        assertTrue(!Widget.Image("a.png", "x".repeat(MAX_TEXT_BYTES)).withinLimits())
    }

    @Test
    fun theDepthAndTextCapsCountBytes() {
        fun nested(depth: Int): Widget =
            (1 until depth).fold<Int, Widget>(Widget.Text(emptyList())) { child, _ -> Widget.Block(null, child) }
        assertTrue(nested(MAX_DEPTH).withinLimits())
        assertTrue(!nested(MAX_DEPTH + 1).withinLimits())
        val bytes = Widget.Text(listOf(listOf(Span("é".repeat(MAX_TEXT_BYTES / 2)))))
        assertTrue(bytes.withinLimits())
        assertTrue(!Widget.Text(listOf(listOf(Span("é".repeat(MAX_TEXT_BYTES / 2 + 1))))).withinLimits())
        // The spans of a table, a key/value row, a gauge and a block title all count.
        val half = Span("x".repeat(MAX_TEXT_BYTES / 2 + 1))
        assertTrue(!Widget.Table(listOf(half), listOf(listOf(half))).withinLimits())
        assertTrue(!Widget.KeyValue(listOf(KeyValueRow(half, listOf(half)))).withinLimits())
        assertTrue(!Widget.Block(half, Widget.Gauge(0.0, half)).withinLimits())
    }
}
