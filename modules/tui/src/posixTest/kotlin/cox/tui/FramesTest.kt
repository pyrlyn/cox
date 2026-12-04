package cox.tui

import cox.protocol.CallId
import cox.protocol.Diff
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Job
import cox.protocol.Level
import cox.protocol.ModelId
import cox.protocol.PermissionMode
import cox.protocol.Risk
import cox.protocol.SandboxMode
import cox.protocol.StopReason
import cox.protocol.Tier
import cox.protocol.ToolCall
import cox.protocol.ToolResult
import cox.protocol.TurnId
import cox.render.BuiltInThemes
import cox.render.Depth
import cox.render.HighlightRun
import cox.render.Highlighter
import cox.render.Theme
import cox.render.resolveTheme
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import tessera.core.Buffer
import tessera.core.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import cox.render.Color as CoxColor

private fun frameFixture(name: String) = "it/it__frames__$name.snap"

private fun plainFrame(
    state: State,
    w: Int,
    h: Int,
) = BufferSnapshots.plain(View.render(state, w, h))

/** Every foreground and background colour in [buffer]. */
private fun colours(buffer: Buffer): List<Color?> =
    (0 until buffer.height).flatMap { y ->
        (0 until buffer.width).flatMap { x -> buffer.style(x, y).let { listOf(it.fg, it.bg) } }
    }

private fun card(
    name: String,
    subject: String,
    ok: Boolean,
    diff: String?,
) = Cell.Tool(
    ToolCall(CallId.new(), name, JsonObject(emptyMap()), Risk.WRITE, subject),
    result = ToolResult(ok, "", null, 0, 4, diff?.let { Diff(subject, it) }),
)

/** The archive's frame snapshots: the screen `view` draws for a given state. */
class FramesTest {
    /** A 24-bit colour reaches the screen only where the terminal can show it; `NO_COLOR` leaves none at all. */
    @Test
    fun colourDepthMapsEveryColourInTheFrame() {
        val state = scene()
        // The archive's syntect painted the fenced block in 24-bit; any capture gets a 24-bit colour here.
        state.highlighter = Highlighter { _, rows -> rows.map { listOf(HighlightRun(it, "keyword")) } }
        state.transcript += Cell.Assistant(ItemId.new(), "```rust\nfn main() {}\n```", true)
        state.transcript += Cell.Notice(Level.WARN, "careful")
        assertTrue(colours(View.render(state, 40, 8)).any { it is Color.Rgb }, "24-bit to begin with")
        state.depth = Depth.ANSI256
        val cube = colours(View.render(state, 40, 8))
        assertTrue(cube.none { it is Color.Rgb }, "a 256-colour terminal never sees an Rgb colour")
        assertTrue(cube.any { it is Color.Indexed }, "the 24-bit colours landed in the cube")
        state.depth = Depth.NONE
        val none = colours(View.render(state, 40, 8)).filterNot { it == null || it == Color.Default }
        assertTrue(none.isEmpty(), "NO_COLOR leaves the terminal's own colours: ${none.distinct()}")
    }

    /** The mono theme still draws a security notice and a tool card: colour is gone, the text is the same. */
    @Test
    fun monoThemeRendersNoticesAndAToolCard() {
        val state = scene()
        state.theme = Theme.mono()
        state.transcript += Cell.Notice(Level.SECURITY, "danger-full-access is on")
        val input = buildJsonObject { put("command", "ls") }
        state.transcript += Cell.Tool(ToolCall(CallId.new(), "bash", input, Risk.EXEC, "ls"), "README.md\n")
        assertFixtureCorrected(
            frameFixture("frame_mono_theme_renders_notices_and_a_tool_card"),
            plainFrame(state, 60, 8),
        )
    }

    @Test
    fun emptySession() {
        assertFixtureCorrected(frameFixture("frame_empty_session"), plainFrame(scene(), 80, 6))
    }

    /** Finished cells leave for scrollback in order; the still-streaming reply stays in the viewport. */
    @Test
    fun afterOneTurnReplaysEvents() {
        val state = scene(sandbox = SandboxMode.READ_ONLY)
        val (turn, reply, id) = Triple(TurnId.new(), ItemId.new(), CallId.new())
        val call = ToolCall(id, "read", buildJsonObject { put("path", "src/main.rs") }, Risk.READ_ONLY, "src/main.rs")
        listOf(
            Event.TurnStarted(turn, 1, Job.Main, Tier.CODE, ModelId("claude-sonnet-5")),
            Event.ItemStarted(ItemId.new(), ItemKind.UserMessage("read main", emptyList())),
            Event.ToolCallRequested(call),
            Event.ToolCallOutput(id, "fn main() {}\n"),
            Event.ToolCallDone(id, ToolResult(true, "fn main() {}", null, 12, 3, null)),
            Event.ItemStarted(reply, ItemKind.AssistantMessage("")),
            Event.TextDelta(reply, "It prints "),
            Event.TextDelta(reply, "nothing."),
        ).forEach { assertTrue(update(state, Msg.Session(it)).isEmpty()) }
        assertTrue(state.status.busy)
        val finished = state.takeFinished()
        assertEquals(2, finished.size, "$finished")
        assertEquals(1, state.transcript.size, "the streaming reply stays")
        update(state, Msg.Session(Event.TurnDone(turn, StopReason.EndTurn)))
        assertTrue(!state.status.busy)
        val paint = Paint(state.depth)
        val scrollback = finished.joinToString("\n") { BufferSnapshots.plain(View.cell(it, state.look(60), paint)) }
        assertFixtureCorrected(
            frameFixture("frame_after_one_turn_replays_events"),
            "$scrollback\n----\n${plainFrame(state, 60, 5)}",
        )
    }

    @Test
    fun composerMultiline() {
        val state = scene()
        type(state, "first line")
        press(state, Key.of(KeyCode.Named.Enter, Modifier.Alt))
        type(state, "second")
        assertEquals("first line\nsecond", state.composer.text)
        assertFixture(frameFixture("composer_multiline"), plainFrame(state, 40, 6))
    }

    @Test
    fun daltonizedDark() {
        assertFixtureCorrected(frameFixture("daltonized_dark"), daltonized("cox-dark-daltonized"))
    }

    @Test
    fun daltonizedLight() {
        assertFixtureCorrected(frameFixture("daltonized_light"), daltonized("cox-light-daltonized"))
    }

    /**
     * The built-in daltonized theme [name] on an edit card with a diff and a failed call: the frame, then each row's
     * distinct 24-bit foregrounds. Added lines and success read blue, removed lines and failure orange.
     */
    private fun daltonized(name: String): String {
        val resolved = resolveTheme(name, null, BuiltInThemes.all())
        assertEquals(null, resolved.warning, "$name is built in")
        val t = resolved.theme
        val blue = { c: CoxColor -> c is CoxColor.Rgb && c.b > c.r }
        val orange = { c: CoxColor -> c is CoxColor.Rgb && c.r > c.g && c.g > c.b }
        assertTrue(blue(t.ok) && blue(t.diffAdd), "$name: $t")
        assertTrue(orange(t.error) && orange(t.diffDel), "$name: $t")
        val state = scene()
        state.theme = t
        state.showDiffs = true
        state.transcript +=
            card("edit", "src/a.rs", true, "--- a/src/a.rs\n+++ b/src/a.rs\n@@ -1 +1 @@\n-let x = 1;\n+let x = 2;\n")
        state.transcript += card("bash", "false", false, null)
        val buffer = View.render(state, 60, 12)
        val rows =
            (0 until buffer.height).joinToString("\n") { y ->
                (0 until buffer.width)
                    .mapNotNull { x -> (buffer.style(x, y).fg as? Color.Rgb)?.let { hex(it) } }
                    .distinct()
                    .joinToString(" ")
            }
        return "${BufferSnapshots.plain(buffer)}\n----\n${rows.trimEnd()}"
    }

    private fun hex(c: Color.Rgb) = "#" + listOf(c.r, c.g, c.b).joinToString("") { it.toString(16).padStart(2, '0') }
}
