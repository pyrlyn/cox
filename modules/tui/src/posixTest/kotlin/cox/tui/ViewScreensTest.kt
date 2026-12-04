package cox.tui

import cox.protocol.ContextBreakdown
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Level
import cox.protocol.PermissionMode
import cox.protocol.SandboxMode
import cox.protocol.Submission
import cox.protocol.TurnId
import cox.render.Theme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun unitFixture(name: String) = "unit/cox_tui__$name.snap"

private fun frame(
    state: State,
    w: Int,
    h: Int,
) = BufferSnapshots.plain(View.render(state, w, h))

private const val ESC = "\u001b"

/** The archive's view, banner and status unit snapshots, and the key and sanitize frames. */
class ViewScreensTest {
    @Test
    fun helpOverlay() {
        val state = scene()
        press(state, Key.char("?"))
        assertEquals(Modal.Help, state.modal)
        assertFixtureCorrected(unitFixture("view__tests__help_overlay_snapshot"), frame(state, 80, 15))
        press(state, KeyCode.Named.Esc)
        assertNull(state.modal)
    }

    @Test
    fun placeholderHintsFollowContext() {
        val state = scene()
        val idle = frame(state, 90, 4)
        state.status.busy = true
        val running = frame(state, 90, 4)
        assertTrue("Enter send · Shift+Tab mode cycle · @ file · / command · ? help" in idle, idle)
        assertTrue("Esc interrupt · Ctrl+B background · Ctrl+O transcript" in running, running)
        assertFixtureCorrected(unitFixture("view__tests__placeholder_hints_follow_context"), "$idle\n---\n$running")
    }

    @Test
    fun queueRendersAboveComposer() {
        val state = scene()
        state.status.busy = true
        state.queue += listOf("first message", "second message")
        assertFixture(unitFixture("view__tests__queue_renders_above_composer"), frame(state, 40, 8))
    }

    @Test
    fun bannerDangerFullAccess() {
        val text = "sandbox off (danger-full-access): shell commands run unconfined with your full access"
        val banner = Banner.of(Event.Notice(Level.SECURITY, text))!!
        val state = scene()
        val row = BufferSnapshots.plain(bannerRow(state, banner, 100, Paint(state.depth)))
        assertFixture(unitFixture("banner__tests__banner_danger_full_access"), row)
        assertNull(Banner.of(Event.Notice(Level.WARN, "hook skipped")))
    }

    /** The status command's line is its own row, directly above the built-in status line. */
    @Test
    fun statusScriptRowIsDrawnAboveTheStatusLine() {
        val state = scene()
        state.status.model = "claude-sonnet-5"
        state.statusScript = StatusScript(true, line = "main · 3 files · hello from the script")
        val screen = frame(state, 60, 6)
        val rows = screen.lines()
        assertEquals("main · 3 files · hello from the script", rows[4], screen)
        assertTrue(rows[5].startsWith("sonnet-5"), screen)
        assertFixture(unitFixture("status__tests__status_script_row_is_drawn_above_the_status_line"), screen)
    }

    /** `ctx` is a share of the window the breakdown event named, in each theme's colours. */
    @Test
    fun ctxShareUsesTheEventWindow() {
        val state = scene()
        state.status.model = "sonnet-5"
        state.status.cacheRatio = 0.6
        state.status.contextTokens = 76_400
        val breakdown = ContextBreakdown(1_000_000, 70_000, 0, 0, 0, 0, 0)
        update(state, Msg.Session(Event.ContextBreakdown(TurnId.new(), breakdown)))
        for ((name, theme) in listOf("dark" to Theme.dark(), "light" to Theme.light(), "no_color" to Theme.mono())) {
            state.theme = theme
            val row = statusRow(state, 60, Paint(state.depth))
            assertTrue("ctx ▰▰▰▱▱ 7%" in BufferSnapshots.plain(row))
            assertFixture(unitFixture("status__tests__ctx_share_$name"), BufferSnapshots.debug(row))
        }
    }

    /** `Shift+Tab` cycles default, plan, auto and back; the composer's prompt follows the mode. */
    @Test
    fun backtabCyclesModes() {
        val state = scene()
        val prompts = mutableListOf<String>()
        for (want in listOf(PermissionMode.PLAN, PermissionMode.AUTO, PermissionMode.DEFAULT)) {
            prompts += frame(state, 40, 3)
            val cmds = press(state, Key.of(KeyCode.Named.Tab, Modifier.Shift))
            assertEquals(listOf<Cmd>(Cmd.Submit(Submission.SetPermissionMode(want))), cmds)
            assertEquals(want, state.mode)
        }
        assertFixture("it/it__keys__backtab_cycles_modes.snap", prompts.joinToString("\n---\n"))
        assertTrue(press(state, KeyCode.Named.Tab).isEmpty())
    }

    /** With marks on, every escape, bell, bidi override and zero-width run shows as a visible marker. */
    @Test
    fun sanitizeFrameShowsMarkersWhenVerbose() {
        val state = scene(sandbox = SandboxMode.READ_ONLY)
        state.marks = true
        val text =
            "title $ESC]0;x\u0007 clip $ESC]52;c;AAAA\u0007 up $ESC[5A bell \u0007 rtl ‮exe zw a​​b"
        update(state, Msg.Session(Event.ItemStarted(ItemId.new(), ItemKind.AssistantMessage(text))))
        assertFixtureCorrected("it/it__sanitize__sanitize_frame_shows_markers_when_verbose.snap", frame(state, 60, 5))
    }
}
