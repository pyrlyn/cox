package cox.tui

import cox.pluginapi.KeyValueRow
import cox.pluginapi.MAX_DEPTH
import cox.pluginapi.MAX_NODES
import cox.pluginapi.MAX_TEXT_BYTES
import cox.pluginapi.Span
import cox.pluginapi.StyleToken
import cox.pluginapi.Widget
import cox.render.Depth
import cox.render.Theme
import tessera.core.Buffer
import tessera.core.Rect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// The archive's `every_kind`: the table's first column, the left half of the last row and the gauge's fill.
private const val TABLE_FIRST = 10
private const val LEFT_WIDTH = 6
private const val GAUGE_RATIO = 0.4

/** A plugin's widget tree in the terminal: the archive's `plugin_ui.rs` tests and their snapshots. */
class PluginWidgetsTest {
    @Test
    fun everyWidgetKindUnderEachTheme() {
        for ((name, theme) in listOf("dark" to Theme.dark(), "light" to Theme.light(), "no_color" to Theme.mono())) {
            val buffer = drawn(everyKind(), theme, KIND_WIDTH, KIND_HEIGHT).first
            assertFixture(
                "unit/cox_tui__plugin_ui__tests__every_widget_kind_$name.snap",
                BufferSnapshots.debug(buffer),
            )
        }
    }

    @Test
    fun widgetTextIsSanitized() {
        val buffer = drawn(text("\u001b[31mred\u001b[0m ‮evil‬"), Theme.dark(), SANITIZED_WIDTH, 1).first

        assertEquals("red evil", BufferSnapshots.plain(buffer))
    }

    @Test
    fun anOversizeTreeDrawsThePlaceholder() {
        val deep = (0 until MAX_DEPTH).fold(text("x")) { w, _ -> Widget.Block(null, w) }
        val wide = Widget.Stack(vertical = true, children = List(MAX_NODES) { text("x") })
        val long = text("x".repeat(MAX_TEXT_BYTES + 1))

        for (tree in listOf(deep, wide, long)) {
            val buffer = drawn(tree, Theme.dark(), KIND_WIDTH, OVERSIZE_HEIGHT).first
            assertEquals("${PluginWidgets.TOO_LARGE}\n\n", BufferSnapshots.plain(buffer))
        }
    }

    @Test
    fun aLinkedSpanIsUnderlinedTextWithoutOsc8() {
        val (buffer, paint) = drawn(linked("https://x.dev/a"), Theme.dark(), LINK_WIDTH, 1)

        assertNull(paint.links.resolve(buffer, WORKSPACE, emit = false))

        assertEquals("see docs now", BufferSnapshots.plain(buffer))
        assertFixture("unit/cox_tui__plugin_ui__tests__linked_span_without_osc8.snap", BufferSnapshots.debug(buffer))
    }

    @Test
    fun aLinkedSpanLinksItsCellsWithOsc8() {
        val (buffer, paint) = drawn(linked("https://x.dev/a"), Theme.dark(), LINK_WIDTH, 1)

        val links = paint.links.resolve(buffer, WORKSPACE, emit = true)

        val targets = (0 until LINK_WIDTH).map { links?.at(it, 0) }
        assertEquals(
            List(DOCS_AT) {
                null
            } + List(DOCS) { "https://x.dev/a" } + List(LINK_WIDTH - DOCS_AT - DOCS) { null },
            targets,
        )
        assertFalse((0 until LINK_WIDTH).any { buffer.style(it, 0).isUnderline }, "OSC 8 needs no underline hint")
    }

    @Test
    fun aLinkOutsideTheContractDrawsAsPlainText() {
        for (bad in listOf("javascript:alert(1)", "file:///etc/passwd", "../../etc/passwd")) {
            for (emit in listOf(true, false)) {
                val (buffer, paint) = drawn(linked(bad), Theme.dark(), LINK_WIDTH, 1)

                assertNull(paint.links.resolve(buffer, WORKSPACE, emit), bad)
                assertEquals("see docs now", BufferSnapshots.plain(buffer), bad)
                assertTrue((0 until LINK_WIDTH).none { buffer.style(it, 0).isUnderline }, bad)
            }
        }
    }

    @Test
    fun anImageDrawsItsSanitizedAltAsOneDimLine() {
        val image =
            Widget.Stack(
                vertical = true,
                children = listOf(Widget.Image("img/logo.png", "cox logo \u001b[31mred\u001b[0m"), text("after")),
                sizes = listOf(1u, 1u),
            )

        val buffer = drawn(image, Theme.dark(), IMAGE_WIDTH, 2).first

        assertEquals("cox logo red\nafter", BufferSnapshots.plain(buffer))
        assertFixture("unit/cox_tui__plugin_ui__tests__image_alt.snap", BufferSnapshots.debug(buffer))
    }

    @Test
    fun fixedSizesComeFirstAndTheRestIsSharedEarliestFirst() {
        assertEquals(listOf(SPLIT_FIXED, 4, 3), PluginWidgets.split(SPLIT_TOTAL, listOf(SPLIT_FIXED, null, null)))
        assertEquals(listOf(SPLIT_TOTAL, 0), PluginWidgets.split(SPLIT_TOTAL, listOf(SPLIT_TOTAL + 1, null)))
    }

    private companion object {
        const val WORKSPACE = "/work"
        const val KIND_WIDTH = 30
        const val KIND_HEIGHT = 13
        const val OVERSIZE_HEIGHT = 3
        const val SANITIZED_WIDTH = 20
        const val LINK_WIDTH = 24
        const val IMAGE_WIDTH = 24
        const val DOCS_AT = 4
        const val DOCS = 4
        const val SPLIT_TOTAL = 10
        const val SPLIT_FIXED = 3
    }
}

private fun drawn(
    widget: Widget,
    theme: Theme,
    width: Int,
    height: Int,
): Pair<Buffer, Paint> {
    val paint = Paint(Depth.TRUE)
    val buffer = Buffer(width, height)
    PluginWidgets(theme, paint, marks = false).render(widget, buffer, Rect(0, 0, width, height))
    return buffer to paint
}

private fun s(
    text: String,
    style: StyleToken,
) = Span(text, style)

private fun text(t: String): Widget = Widget.Text(listOf(listOf(s(t, StyleToken.Text))))

private fun linked(target: String): Widget =
    Widget.Text(
        listOf(
            listOf(
                s("see ", StyleToken.Text),
                Span("docs", StyleToken.Accent, link = target),
                s(" now", StyleToken.Text),
            ),
        ),
    )

// The archive's `every_kind`: one of each widget, stacked in the rows the snapshot shows.
private fun everyKind(): Widget =
    Widget.Stack(
        vertical = true,
        sizes = listOf(3u, 3u, 3u, 2u, 1u, 1u),
        children =
            listOf(
                Widget.Block(
                    s("block", StyleToken.Accent),
                    Widget.Text(
                        listOf(
                            listOf(
                                Span("bold", StyleToken.Accent, bold = true),
                                Span(" italic", StyleToken.Warn, italic = true),
                            ),
                        ),
                    ),
                ),
                Widget.SelectList(
                    listOf(
                        listOf(s("one", StyleToken.Text)),
                        listOf(s("two", StyleToken.Ok)),
                        listOf(s("three", StyleToken.Error)),
                    ),
                    selected = 1uL,
                ),
                Widget.Table(
                    header = listOf(s("name", StyleToken.Text), s("size", StyleToken.Text)),
                    rows =
                        listOf(
                            listOf(s("a.rs", StyleToken.DiffAdd), s("12", StyleToken.Dim)),
                            listOf(s("b.rs", StyleToken.DiffDel), s("7", StyleToken.Dim)),
                        ),
                    widths = listOf(TABLE_FIRST.toUShort()),
                ),
                Widget.KeyValue(
                    listOf(
                        KeyValueRow(s("model", StyleToken.Dim), listOf(s("cheap", StyleToken.Tool))),
                        KeyValueRow(s("cost", StyleToken.Dim), listOf(s("$0.01", StyleToken.Warn))),
                    ),
                ),
                Widget.Gauge(GAUGE_RATIO, s("ctx", StyleToken.Text)),
                Widget.Stack(
                    vertical = false,
                    children = listOf(text("left"), text("right")),
                    sizes = listOf(LEFT_WIDTH.toUShort()),
                ),
            ),
    )
