package cox.tui

import cox.pluginapi.CommandDecl
import cox.pluginapi.CommandOut
import cox.pluginapi.KeyDecl
import cox.pluginapi.NoticeLevel
import cox.pluginapi.RenderIn
import cox.pluginapi.Slot
import cox.pluginapi.Span
import cox.pluginapi.Widget
import cox.protocol.CallId
import cox.protocol.Event
import cox.protocol.GrantScope
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Level
import cox.protocol.Risk
import cox.protocol.Submission
import cox.protocol.ToolCall
import cox.protocol.ToolResult
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal fun text(t: String): Widget = Widget.Text(listOf(listOf(Span(t))))

internal fun plugin(
    state: State,
    msg: PluginMsg,
): List<Cmd> = update(state, Msg.Plugin(msg))

/**
 * Stands in for the runtime: answers every render request with `<plugin> #<n>`, counting the calls a real plugin
 * would have taken (the archive's `CountingBus`).
 */
internal class CountingBus {
    var calls: Int = 0
        private set

    fun serve(
        state: State,
        cmds: List<Cmd>,
    ) {
        for (cmd in cmds) {
            val render = (cmd as? Cmd.Plugin)?.request as? PluginRequest.Render ?: continue
            calls++
            val answer = PluginMsg.Rendered(render.plugin, render.input.slot, text("${render.plugin} #$calls"))
            serve(state, plugin(state, answer))
        }
    }
}

/** The archive's `left` and `right` plugins: a status segment on either side, and the left one's panel. */
internal fun twoPlugins(): State {
    val state = fresh()
    state.status.model = "sonnet-5"
    val bus = CountingBus()
    bus.serve(state, plugin(state, PluginMsg.Declare("left", listOf(Slot.StatusLeft, Slot.Panel))))
    bus.serve(state, plugin(state, PluginMsg.Declare("right", listOf(Slot.StatusRight))))
    return state
}

/** A `read` that finished and a reply that finished, as events; their render requests. */
internal fun finishBoth(state: State): List<Cmd> {
    val id = CallId.new()
    val call = ToolCall(id, "read", buildJsonObject { put("path", "src/lib.rs") }, Risk.READ_ONLY, "src/lib.rs")
    val item = ItemId.new()
    val events =
        listOf(
            Event.ToolCallRequested(call),
            Event.ToolCallOutput(id, "fn main() {}"),
            Event.ToolCallDone(id, ToolResult(true, "fn main() {}", null, 12, 7, null, null)),
            Event.ItemStarted(item, ItemKind.AssistantMessage("Plain **markdown** reply.")),
            Event.ItemDone(item),
        )
    return events.flatMap { session(state, it) }
}

internal fun itemRequests(cmds: List<Cmd>): List<PluginRequest.RenderItem> =
    cmds.mapNotNull { (it as? Cmd.Plugin)?.request as? PluginRequest.RenderItem }

/** A state with `look`'s renderers declared for [targets]. */
internal fun withRenderers(vararg targets: String): State =
    fresh().also {
        it.still = true
        plugin(it, PluginMsg.Declare("look", emptyList(), renderers = targets.toList()))
    }

/** The archive's plugin UI tests over the state alone: what is asked of a plugin, and when. */
class PluginUiTest {
    private fun requests(cmds: List<Cmd>): List<PluginRequest> = cmds.mapNotNull { (it as? Cmd.Plugin)?.request }

    @Test
    fun drawingAndTickingAskNothingOnlyARedrawAndAResizeDo() {
        val state = fresh()
        val bus = CountingBus()
        bus.serve(state, plugin(state, PluginMsg.Declare("acme", listOf(Slot.StatusLeft))))
        assertEquals(1, bus.calls)
        repeat(TICKS) { bus.serve(state, update(state, Msg.Tick)) }
        assertEquals(1, bus.calls, "ticking asked for no render")
        bus.serve(state, plugin(state, PluginMsg.Redraw("acme")))
        bus.serve(state, update(state, Msg.Resize(WIDE, TALL)))
        assertEquals(3, bus.calls, "one render per redraw and per resize")
        assertEquals("acme #3", (pluginWidget(state, "acme", Slot.StatusLeft) as Widget.Text).lines[0][0].text)
    }

    @Test
    fun aSlowRenderKeepsTheLastGoodSegmentUntilTheSlotStops() {
        val state = fresh()
        plugin(state, PluginMsg.Declare("acme", listOf(Slot.StatusRight)))
        plugin(state, PluginMsg.Rendered("acme", Slot.StatusRight, text("12 turns")))
        repeat(MAX_MISSES - 1) {
            plugin(state, PluginMsg.Missed("acme", Slot.StatusRight))
            assertEquals(text("12 turns"), pluginWidget(state, "acme", Slot.StatusRight))
        }
        plugin(state, PluginMsg.Missed("acme", Slot.StatusRight))
        assertTrue(state.pluginSlots.single().stopped)
        // Stopped for the session: no more renders, and a late answer is ignored.
        assertEquals(emptyList(), plugin(state, PluginMsg.Redraw("acme")))
        assertEquals(emptyList(), update(state, Msg.Resize(WIDE, TALL)))
        plugin(state, PluginMsg.Rendered("acme", Slot.StatusRight, text("late")))
        assertTrue(state.pluginSlots.single().stopped)
        assertNull(pluginWidget(state, "acme", Slot.StatusRight))
    }

    @Test
    fun thePanelAndTheOverlayRenderOnlyOnceShownAndOfferTheirArea() {
        val state = fresh()
        update(state, Msg.Resize(WIDE, TALL))
        val declared = plugin(state, PluginMsg.Declare("acme", listOf(Slot.Panel, Slot.Overlay)))
        assertEquals(emptyList(), declared, "neither is on screen yet")

        val panel = plugin(state, PluginMsg.Command("acme", CommandOut.TogglePanel))
        assertEquals("acme", state.pluginPanel)
        val rows = RenderIn(Slot.Panel, WIDE.toUShort(), PANEL_ROWS.toUShort())
        assertEquals(listOf(PluginRequest.Render("acme", rows)), requests(panel))

        val overlay = plugin(state, PluginMsg.Command("acme", CommandOut.OpenOverlay))
        assertEquals(Modal.Plugin("acme"), state.modal)
        val area = RenderIn(Slot.Overlay, WIDE.toUShort(), TALL.toUShort())
        assertTrue(PluginRequest.Render("acme", area) in requests(overlay), "${requests(overlay)}")

        // Only `Esc` closes the overlay; the panel toggles off again.
        press(state, Key.char("q"))
        assertEquals(Modal.Plugin("acme"), state.modal)
        press(state, KeyCode.Named.Esc)
        assertNull(state.modal)
        plugin(state, PluginMsg.Command("acme", CommandOut.TogglePanel))
        assertNull(state.pluginPanel)
    }

    @Test
    fun aCommandAnswerDoesOnlyWhatTheClosedSetAllows() {
        val state = fresh()
        plugin(state, PluginMsg.Command("acme", CommandOut.Notice(NoticeLevel.Warn, "\u001b[31mred\u001b[0m")))
        assertEquals(Cell.Notice(Level.WARN, "red"), state.transcript.last())
        plugin(state, PluginMsg.Command("acme", CommandOut.OpenInspector))
        assertEquals("plugin acme: the inspector is desktop-only", state.transcript.last().text)
        val prompt = plugin(state, PluginMsg.Command("acme", CommandOut.Prompt("summarize")))
        val turn = (prompt.single() as Cmd.Submit).submission as Submission.UserTurn
        assertEquals("summarize", turn.text)
        val compact = plugin(state, PluginMsg.Command("acme", CommandOut.Compact("the plan")))
        assertEquals(listOf(Cmd.Submit(Submission.Compact("the plan"))), compact)
        val before = state.transcript.size
        assertEquals(emptyList(), plugin(state, PluginMsg.Command("acme", null)))
        assertEquals(emptyList(), plugin(state, PluginMsg.Command("acme", CommandOut.Nothing)))
        assertEquals(before, state.transcript.size)
    }

    @Test
    fun aPluginCommandJoinsThePaletteOnceAndCallsThePlugin() {
        val state = fresh()
        val decl = PluginMsg.Declare("acme", emptyList(), commands = listOf(CommandDecl("glance", "Count")))
        plugin(state, decl)
        plugin(state, decl)
        assertEquals(1, state.commands.count { it == "acme:glance" })
        val cmds = typeLine(state, "/acme:glance  now please")
        assertEquals(listOf(Cmd.Plugin(PluginRequest.Command("acme", "glance", "now please"))), cmds)
        // A name nobody declared is an unknown command, not a plugin call.
        assertEquals(emptyList(), typeLine(state, "/acme:other"))
        assertTrue("unknown command /acme:other" in state.transcript.last().text)
    }

    @Test
    fun theKeyAfterTheLeaderGoesToThePluginsAndNowhereElse() {
        val state = fresh()
        plugin(state, PluginMsg.Declare("acme", emptyList(), keys = listOf(KeyDecl("g", "glance"))))
        press(state, Key.char("k", Modifier.Ctrl))
        assertEquals(listOf(Cmd.Plugin(PluginRequest.Key("acme", "glance"))), press(state, Key.char("g")))
        // Unmatched, the key is swallowed rather than typed.
        press(state, Key.char("k", Modifier.Ctrl))
        assertEquals(emptyList(), press(state, Key.char("x")))
        assertEquals("", state.composer.text)
        // Without the leader the same key is only a character.
        assertEquals(emptyList(), press(state, Key.char("g")))
        assertEquals("g", state.composer.text)
    }

    @Test
    fun twoPluginsOnOneKeyAreAConflictAndTheLowerIdWins() {
        val keymap = Keymap.default()
        keymap.declarePluginKeys("beta", listOf(KeyDecl("r", "run")))
        keymap.declarePluginKeys("acme", listOf(KeyDecl("r", "reset")))
        assertEquals("acme" to "reset", keymap.resolvePluginKey(Key.char("r")))
        assertEquals(listOf("<leader> r: plugin acme and plugin beta"), keymap.conflicts())
        // Declaring again replaces a plugin's keys.
        keymap.declarePluginKeys("acme", emptyList())
        assertEquals("beta" to "run", keymap.resolvePluginKey(Key.char("r")))
    }

    @Test
    fun grantsAreAskedOneAtATimeAndOnlyAYesIsStored() {
        val state = fresh()
        val first = grant("git-glance")
        update(state, Msg.PluginGrants(listOf(first, grant("other"))))
        assertEquals(Modal.PluginGrant(first), state.modal)
        assertEquals(emptyList(), press(state, Key.char("x")))
        assertEquals(Modal.PluginGrant(first), state.modal)

        val yes = press(state, Key.char("y"))
        assertEquals(listOf(Cmd.PluginGrant(GrantDecision("git-glance", DIGEST, GrantScope.User, listOf("kv")))), yes)
        assertEquals("granted git-glance; it will load next session", state.transcript.last().text)
        assertEquals("other", (state.modal as Modal.PluginGrant).dialog.pluginId)

        assertEquals(emptyList(), press(state, KeyCode.Named.Esc))
        assertEquals("skipped other for this session", state.transcript.last().text)
        assertNull(state.modal)
    }

    @Test
    fun removeAsksFirstAndOnlyAYesRemoves() {
        val state = fresh()
        assertEquals(emptyList(), typeLine(state, "/plugin remove git-glance --keep-data"))
        assertEquals(Modal.PluginRemove("git-glance", true), state.modal)
        assertEquals(emptyList(), press(state, Key.char("n")))
        assertEquals("cancelled removing git-glance", state.transcript.last().text)

        typeLine(state, "/plugin remove git-glance")
        val removed = press(state, Key.char("y"))
        assertEquals(listOf(Cmd.PluginMgmt(PluginMgmtRequest.Remove("git-glance", false))), removed)
    }

    @Test
    fun pluginNewAsksForTheLanguageWhenNoneWasGiven() {
        val state = fresh()
        val direct = typeLine(state, "/plugin new demo --lang go --with kv,ui")
        assertEquals(listOf(Cmd.PluginMgmt(PluginMgmtRequest.New("demo", "go", listOf("kv", "ui")))), direct)

        assertEquals(emptyList(), typeLine(state, "/plugin new demo --with kv"))
        val picker = (state.modal as Modal.Choose).picker
        assertEquals(PickerKind.PluginLang, picker.kind)
        press(state, KeyCode.Named.Down)
        val chosen = press(state, KeyCode.Named.Enter)
        assertEquals(listOf(Cmd.PluginMgmt(PluginMgmtRequest.New("demo", "go", listOf("kv")))), chosen)
    }

    @Test
    fun theManagementAnswerIsANotice() {
        val state = fresh()
        update(state, Msg.PluginMgmt("plugin demo created"))
        update(state, Msg.PluginMgmt("no such plugin", failed = true))
        assertEquals(
            listOf(Cell.Notice(Level.INFO, "plugin demo created"), Cell.Notice(Level.WARN, "no such plugin")),
            state.transcript.takeLast(2),
        )
    }

    @Test
    fun aRenderedCellWaitsForItsAnswerAndALateOneNeverRepaints() {
        val state = withRenderers("tool:read", ItemRenders.ASSISTANT)
        val asked = itemRequests(finishBoth(state))
        assertEquals(listOf("tool:read", ItemRenders.ASSISTANT), asked.map { it.target })
        assertIs<RenderSource.Tool>(asked[0].source)
        assertEquals(RenderSource.Assistant("Plain **markdown** reply."), asked[1].source)
        // Both cells wait in view for their answer.
        assertEquals(emptyList(), state.takeFinished())
        asked.forEach { plugin(state, PluginMsg.ItemRendered(it.cell, text("${it.target} by plugin"))) }
        assertTrue(state.transcript.all { (it as? Cell.Tool)?.render is ItemRender.Plugin || it !is Cell.Tool })
        assertEquals(2, state.takeFinished().size)
    }

    @Test
    fun aCellNobodyAnswersFallsBackAfterTheWait() {
        val state = withRenderers("tool:read", ItemRenders.ASSISTANT)
        val asked = itemRequests(finishBoth(state))
        repeat(ItemRenders.WAIT_TICKS.toInt()) {
            assertTrue(state.transcript.any { !it.done })
            update(state, Msg.Tick)
        }
        assertTrue(state.transcript.all { it.done })
        asked.forEach { plugin(state, PluginMsg.ItemRendered(it.cell, text("late"))) }
        val renders = state.transcript.map { (it as? Cell.Tool)?.render ?: (it as? Cell.Assistant)?.render }
        assertEquals(listOf(ItemRender.Builtin, ItemRender.Builtin), renders.filterNotNull())
        // Without a renderer nothing is asked at all.
        assertEquals(emptyList(), itemRequests(finishBoth(fresh())))
    }

    private fun grant(id: String) =
        PluginGrantDialog(id, DIGEST, GrantScope.User, listOf("kv"), "Git Glance", "", listOf("kv"), emptyList())

    private companion object {
        const val TICKS = 10
        const val WIDE = 100
        const val TALL = 30
        const val DIGEST = "abc"
    }
}
