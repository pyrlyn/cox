package cox.tui

import cox.protocol.CallId
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.PermissionMode
import cox.protocol.Risk
import cox.protocol.SandboxMode
import cox.protocol.ToolCall
import cox.protocol.ToolResult
import cox.render.Line
import cox.render.Span
import cox.render.linkedTo
import cox.render.marked
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import tessera.core.Buffer
import tessera.core.Rect
import tessera.terminal.Hyperlinks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val ESC = "\u001b"
private const val WIDTH = 60
private const val HEIGHT = 12
private const val ROW_WIDTH = 40

// Any number of SGR sequences: tessera resets the style where the next cell's differs, before it closes the link.
private const val SGR = "(\u001b\\[[0-9;]*m)*"

/** OSC 8 around marked runs: the archive's `osc8_links_tool_paths_but_never_model_text` and `link.rs` tests. */
class LinksTest {
    /** The run [text] inside one OSC 8 link to [target]; the style may be reset before the link is closed. */
    private fun osc8(
        target: String,
        text: String,
    ) = Regex(Regex.escape("$ESC]8;;$target$ESC\\$text") + SGR + Regex.escape("$ESC]8;;$ESC\\"))

    /** Every linked run of [buffer] as `(text, target)`, left to right, top to bottom. */
    private fun runs(
        buffer: Buffer,
        links: Hyperlinks?,
    ): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        for (y in 0 until buffer.height) {
            var x = 0
            while (x < buffer.width) {
                val target = links?.at(x, y)
                if (target == null) {
                    x++
                    continue
                }
                val text = StringBuilder()
                while (x < buffer.width && links.at(x, y) == target) text.append(buffer.symbol(x++, y))
                out += text.toString() to target
            }
        }
        return out
    }

    private fun scene(osc8: Boolean): State {
        val state = State(PermissionMode.DEFAULT, SandboxMode.READ_ONLY, TERMINAL_COLUMNS)
        state.caps = Caps(osc8 = osc8)
        state.cwd = "/work"
        val reply = ItemId.new()
        val said = "see src/lib.rs and $ESC]8;;https://evil.test$ESC\\here$ESC]8;;$ESC\\\n"
        val read = buildJsonObject { put("path", JsonPrimitive("src/main.rs")) }
        listOf(
            Event.ItemStarted(reply, ItemKind.AssistantMessage("")),
            Event.TextDelta(reply, said),
            Event.ToolCallRequested(ToolCall(CallId.new(), "read", read, Risk.READ_ONLY, "src/main.rs")),
        ).forEach { update(state, Msg.Session(it)) }
        return state
    }

    /** A running `read` card links its path; the model's own text, a path and a raw OSC 8 of its own, links nothing. */
    @Test
    fun osc8LinksToolPathsButNeverModelText() {
        val app = CoxApp(scene(osc8 = true)) {}
        val frame = Buffer(WIDTH, HEIGHT)
        app.view(frame)
        assertEquals(listOf("src/main.rs" to "file:///work/src/main.rs"), runs(frame, app.links()), frame.toString())
        assertFalse(frame.toString().contains(ESC), "the model's escape is not drawn")

        val plain = CoxApp(scene(osc8 = false)) {}
        plain.view(Buffer(WIDTH, HEIGHT))
        assertNull(plain.links())
    }

    @Test
    fun theLoopWritesTheLinkAroundTheRunOnlyWhereTheTerminalLinks() {
        val linked = runLoop(LoopSettings(Caps(osc8 = true), mouse = false), CoxApp(scene(osc8 = true)) {}, emptyList())
        assertTrue(osc8("file:///work/src/main.rs", "src/main.rs").containsMatchIn(linked.output), linked.output)
        val plain = runLoop(LoopSettings(Caps(), mouse = false), CoxApp(scene(osc8 = true)) {}, emptyList())
        assertFalse("$ESC]8;;file" in plain.output, "a terminal without OSC 8 never gets one")
    }

    @Test
    fun aFinishedCardLinksItsPathInTheScrollbackToo() {
        val state = State(PermissionMode.DEFAULT, SandboxMode.READ_ONLY, TERMINAL_COLUMNS)
        state.caps = Caps(osc8 = true)
        state.cwd = "/work"
        val read = ToolCall(CallId.new(), "edit", buildJsonObject {}, Risk.WRITE, "src/a.rs")
        state.transcript += Cell.Tool(read, result = ToolResult(true, "", null, 0, 1, null))
        val printed = CoxApp(state) {}.takeFinished(WIDTH).single()
        assertEquals(listOf("src/a.rs" to "file:///work/src/a.rs"), runs(printed.rows, printed.links))
    }

    private fun drawn(
        line: Line,
        emit: Boolean,
    ): Pair<Buffer, Hyperlinks?> {
        val paint = Paint(cox.render.Depth.TRUE)
        val buffer = Buffer(ROW_WIDTH, 1)
        paint.draw(buffer, Rect(0, 0, ROW_WIDTH, 1), listOf(line))
        return buffer to paint.links.resolve(buffer, "/work", emit)
    }

    @Test
    fun aMarkedPathLinksUnderTheWorkspaceWithItsLineAndNothingWithoutOsc8() {
        val line = Line(listOf(Span("read "), Span("src/a.rs:12").marked(), Span(" ok")))
        val (buffer, links) = drawn(line, emit = true)
        assertEquals(listOf("src/a.rs:12" to "file:///work/src/a.rs#L12"), runs(buffer, links))
        val (plain, none) = drawn(line, emit = false)
        assertNull(none)
        assertFalse(plain.style(ROW_START, 0).isUnderline, "a run the text names makes no promise without OSC 8")
    }

    @Test
    fun aPathOutsideTheWorkspaceAndARunAtTheRightEdgeStayPlain() {
        val outside = Line(listOf(Span("../etc/passwd").marked()))
        assertNull(drawn(outside, emit = true).second)
        val edge = Line(listOf(Span(" ".repeat(ROW_WIDTH - EDGE_TEXT.length)), Span(EDGE_TEXT).marked()))
        assertNull(drawn(edge, emit = true).second, "the first half of a wrapped URL is not a link")
    }

    @Test
    fun aDeclaredTargetLinksWithOsc8AndIsUnderlinedWithout() {
        val line =
            Line(listOf(Span("docs").linkedTo("https://x.dev/a"), Span(" "), Span("two").linkedTo("https://b.dev")))
        val (buffer, links) = drawn(line, emit = true)
        assertEquals(listOf("docs" to "https://x.dev/a", "two" to "https://b.dev"), runs(buffer, links))
        val (plain, none) = drawn(line, emit = false)
        assertNull(none)
        assertTrue((0 until DOCS).all { plain.style(it, 0).isUnderline }, "the underline is the only hint")
        assertFalse(plain.style(DOCS, 0).isUnderline)
    }

    private companion object {
        const val ROW_START = 5
        const val DOCS = 4
        const val EDGE_TEXT = "https://x.dev/long"
    }
}
