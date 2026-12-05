package cox.tui

import cox.pluginapi.Slot
import cox.pluginapi.StyleToken
import cox.pluginapi.Widget
import cox.protocol.GrantScope
import cox.render.Glyphs
import cox.render.Theme
import tessera.widgets.StatusSegment
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import cox.pluginapi.Span as PluginSpan

private fun unit(name: String) = "unit/cox_tui__$name.snap"

/** The width the archive's modal unit tests drew at. */
private const val MODAL_WIDTH = 72

/** The archive's item render, picker and view tests drew 40 columns wide; the view tests 10 rows tall. */
private const val NARROW = 40
private const val VIEW_ROWS = 10

/** The archive's plugin UI snapshots (status, view, item_render, modal and picker tests). */
class PluginScreensTest {
    /** The row fitted to [width], as the archive's `line_at` printed it. */
    private fun lineAt(
        state: State,
        width: Int,
    ): String {
        val sep = StatusLine.separator(state)
        val fitted = StatusSegment.fit(statusSegments(state, Paint(state.depth)), width, TERMINAL_COLUMNS.of(sep))
        return fitted.joinToString(sep) { it.content.plainText }
    }

    private fun view(state: State) = BufferSnapshots.plain(View.render(state, NARROW, VIEW_ROWS))

    /** Every cell at 40 columns, one after the other, as the archive's `screen` joined their lines. */
    private fun cells(state: State): String {
        val paint = Paint(state.depth)
        return state.transcript.joinToString("\n") { BufferSnapshots.plain(View.cell(it, state.look(NARROW), paint)) }
    }

    private fun lines(lines: List<cox.render.Line>) =
        BufferSnapshots.plain(Paint(scene().depth).rows(lines, MODAL_WIDTH))

    @Test
    fun pluginSegmentsWide() {
        assertFixture(unit("status__tests__plugin_segments_wide"), lineAt(twoPlugins(), WIDE))
    }

    /** Both plugin segments go before the droppable built-ins; counting cells, `cache` still fits. */
    @Test
    fun pluginSegmentsDropFirstWhenNarrow() {
        val narrow = lineAt(twoPlugins(), STATUS_NARROW)
        assertTrue("left #" !in narrow && "right #" !in narrow && "tasks" in narrow, narrow)
        assertFixtureCorrected(unit("status__tests__plugin_segments_drop_first_when_narrow"), narrow)
    }

    /** A segment is drawn through the widget renderer: sanitized, and never wider than its 24 columns. */
    @Test
    fun aPluginSegmentIsSanitizedAndCapped() {
        val state = scene()
        plugin(state, PluginMsg.Declare("acme", listOf(Slot.StatusLeft)))
        plugin(state, PluginMsg.Rendered("acme", Slot.StatusLeft, text("\u001b[31mred‮ ${"x".repeat(40)}")))
        val segment = statusSegments(state, Paint(state.depth)).first().content.plainText
        assertTrue(segment.startsWith("red x"), segment)
        assertTrue(TERMINAL_COLUMNS.of(segment) == SEGMENT_COLS, segment)
    }

    /** Three misses stop the slot for the session, and the row says so. */
    @Test
    fun aStoppedSegmentSaysItIsSlow() {
        val state = scene()
        plugin(state, PluginMsg.Declare("acme", listOf(Slot.StatusRight)))
        plugin(state, PluginMsg.Rendered("acme", Slot.StatusRight, text("12 turns")))
        repeat(MAX_MISSES) { plugin(state, PluginMsg.Missed("acme", Slot.StatusRight)) }
        val row = lineAt(state, WIDE)
        assertTrue("⚠ acme slow" in row && "12 turns" !in row, row)
    }

    @Test
    fun pluginPanelOpenAndClosed() {
        val state = scene()
        state.pluginSlots += PluginSlot("acme", Slot.Panel, text("panel text"))
        val closed = view(state)
        assertFalse("panel text" in closed, closed)
        state.pluginPanel = "acme"
        val open = view(state)
        assertTrue("panel text" in open, open)
        assertFixture(unit("view__tests__plugin_panel_open_and_closed"), "$closed\n---\n$open")
    }

    @Test
    fun pluginOverlaySnapshot() {
        val state = scene()
        state.modal = Modal.Plugin("acme")
        val waiting = view(state)
        state.pluginSlots += PluginSlot("acme", Slot.Overlay, text("overlay text"))
        val rendered = view(state)
        assertFixture(unit("view__tests__plugin_overlay_snapshot"), "$waiting\n---\n$rendered")
    }

    /** A plugin replaces the reply and the card's output; an escape in its text is stripped at the widget boundary. */
    @Test
    fun pluginRendered() {
        val state = withRenderers("tool:read", ItemRenders.ASSISTANT)
        for (asked in itemRequests(finishBoth(state))) {
            val widget = Widget.Text(listOf(listOf(PluginSpan("\u001b[2J${asked.target} by plugin", StyleToken.Accent))))
            plugin(state, PluginMsg.ItemRendered(asked.cell, widget))
        }
        assertFixture(unit("item_render__tests__plugin_rendered"), cells(state))
    }

    /** A `null` answer, and no answer at all, both give the cells their own look. */
    @Test
    fun fallbackAfterTimeout() {
        val builtin = withRenderers().also { finishBoth(it) }
        val missed = withRenderers("tool:read", ItemRenders.ASSISTANT)
        itemRequests(finishBoth(missed)).forEach { plugin(missed, PluginMsg.ItemRendered(it.cell, null)) }
        val silent = withRenderers("tool:read", ItemRenders.ASSISTANT)
        finishBoth(silent)
        repeat(ItemRenders.WAIT_TICKS.toInt()) { update(silent, Msg.Tick) }
        assertFixture(unit("item_render__tests__fallback_after_timeout"), cells(missed))
        assertTrue(cells(missed) == cells(builtin) && cells(silent) == cells(builtin))
    }

    @Test
    fun newPluginGrantSnapshot() {
        val text = lines(grantLines(grant(listOf("kv", "net:api.github.com"), emptyList()), Glyphs.UNICODE, Theme.dark()))
        assertFixture(unit("modal__tests__new_plugin_grant_snapshot"), text)
    }

    @Test
    fun widenedPluginGrantShowsTheDiff() {
        val text = lines(grantLines(grant(listOf("model:code"), listOf("model:cheap")), Glyphs.UNICODE, Theme.dark()))
        assertFixture(unit("modal__tests__widened_plugin_grant_shows_the_diff"), text)
    }

    @Test
    fun projectPluginGrantShowsItsRepository() {
        val dialog = grant(listOf("fs.write:\$WORKSPACE"), emptyList(), "/home/user/repo")
        assertFixture(
            unit("modal__tests__project_plugin_grant_shows_its_repository"),
            lines(grantLines(dialog, Glyphs.UNICODE, Theme.dark())),
        )
    }

    /** A `plugin.toml` is untrusted: its description never carries an escape or a bidi override to the terminal. */
    @Test
    fun theGrantDialogSanitizesTheDescriptionAndMarksALinkedPlugin() {
        val dialog =
            grant(listOf("kv"), emptyList()).copy(description = "\u001b[31mred\u001b[0m ‮evil‬", dev = true)
        val text = lines(grantLines(dialog, Glyphs.UNICODE, Theme.dark()))
        assertTrue('\u001b' !in text && '‮' !in text && "red evil" in text, text)
        assertTrue("(dev)" in text && "linked plugin" in text, text)
    }

    @Test
    fun pluginRemoveConfirmSnapshot() {
        val text = lines(removeLines(Modal.PluginRemove("git-glance", false), Theme.dark()))
        assertFixture(unit("modal__tests__plugin_remove_confirm_snapshot"), text)
        val kept = lines(removeLines(Modal.PluginRemove("git-glance", true), Theme.dark()))
        assertTrue("--keep-data" in kept, kept)
    }

    @Test
    fun pickerPluginLangSnapshot() {
        val picker = Picker(PickerKind.PluginLang, PLUGIN_LANGS)
        val text = BufferSnapshots.plain(Paint(scene().depth).rows(picker.lines(Glyphs.UNICODE, Theme.dark()), NARROW))
        assertFixture(unit("picker__tests__picker_plugin_lang_snapshot"), text)
    }

    private fun grant(
        added: List<String>,
        removed: List<String>,
        repo: String? = null,
    ) = PluginGrantDialog(
        pluginId = "git-glance",
        digest = "a".repeat(DIGEST_LENGTH),
        scope = repo?.let(GrantScope::Project) ?: GrantScope.User,
        capabilities = added,
        name = "Git Glance",
        description = "Shows a one-line git summary in the status bar",
        added = added,
        removed = removed,
        repo = repo,
    )

    private companion object {
        const val WIDE = 200
        const val STATUS_NARROW = 90
        const val DIGEST_LENGTH = 64
    }
}
