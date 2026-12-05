package cox.tui

import cox.pluginapi.Widget
import cox.protocol.Event

/**
 * Plugin renderers for finished cells (the archive's `item_render.rs`, PL§8): a `tool:<name>` or
 * `item:assistant_message` target is asked once, when its cell completes, and the answer is kept in the cell. The
 * widget lives only in the UI, so it never reaches the rollout or the next request.
 */
internal object ItemRenders {
    /** The one target that is not a tool. */
    const val ASSISTANT: String = "item:assistant_message"

    /**
     * Ticks a finished cell waits for its render before its own look takes over. The host already turns its 20 ms
     * deadline into a `null` answer; this covers a request that never answers at all, so a cell never holds the
     * scrollback for long.
     */
    const val WAIT_TICKS: Long = 5

    private const val TOOL = "tool:"

    /** [plugin]'s granted targets: the current, full set. */
    fun declare(
        state: State,
        plugin: String,
        targets: List<String>,
    ) {
        state.pluginRenderers.removeAll { it.first == plugin }
        state.pluginRenderers += targets.map { plugin to it }
    }

    /** The cell [event] just finished, asked of its renderer if one is declared. */
    fun afterEvent(
        state: State,
        event: Event,
    ): List<Cmd> =
        when (event) {
            is Event.ToolCallDone -> ask(state, CellRef.Call(event.callId))
            is Event.ItemDone -> ask(state, CellRef.Item(event.item))
            else -> emptyList()
        }

    /** Asks [cell]'s renderer, if one is declared, and holds the cell until the answer or [WAIT_TICKS]. */
    fun ask(
        state: State,
        cell: CellRef,
    ): List<Cmd> {
        val at = find(state, cell)
        val request =
            sourceOf(state.transcript.getOrNull(at))?.let { (target, source) ->
                val plugin = state.pluginRenderers.firstOrNull { it.second == target }?.first
                plugin?.let { PluginRequest.RenderItem(it, cell, target, source, state.term.first) }
            } ?: return emptyList()
        set(state, at, ItemRender.Pending(state.tick))
        return listOf(Cmd.Plugin(request))
    }

    /** A finished cell's render target and what its renderer is given; `null` for anything else. */
    private fun sourceOf(cell: Cell?): Pair<String, RenderSource>? =
        when {
            cell is Cell.Tool && cell.result != null -> {
                "$TOOL${cell.call.name}" to RenderSource.Tool(cell.call, cell.result)
            }

            cell is Cell.Assistant && cell.finished -> {
                ASSISTANT to RenderSource.Assistant(cell.text)
            }

            else -> {
                null
            }
        }

    /** An answer; `null` keeps the built-in look. A late one is ignored, so a cell in the scrollback never changes. */
    fun rendered(
        state: State,
        cell: CellRef,
        widget: Widget?,
    ) {
        val at = find(state, cell)
        if (renderOf(state.transcript.getOrNull(at)) is ItemRender.Pending) {
            set(state, at, widget?.let(ItemRender::Plugin) ?: ItemRender.Builtin)
        }
    }

    /** Gives back every cell still waiting after [WAIT_TICKS]. */
    fun expire(state: State) {
        for (i in state.transcript.indices) {
            val pending = renderOf(state.transcript[i]) as? ItemRender.Pending ?: continue
            if (state.tick - pending.since >= WAIT_TICKS) set(state, i, ItemRender.Builtin)
        }
    }

    private fun find(
        state: State,
        cell: CellRef,
    ): Int =
        state.transcript.indexOfLast {
            when (cell) {
                is CellRef.Call -> it is Cell.Tool && it.call.id == cell.id
                is CellRef.Item -> it is Cell.Assistant && it.item == cell.id
            }
        }

    private fun renderOf(cell: Cell?): ItemRender? =
        when (cell) {
            is Cell.Tool -> cell.render
            is Cell.Assistant -> cell.render
            else -> null
        }

    private fun set(
        state: State,
        at: Int,
        render: ItemRender,
    ) {
        state.transcript[at] =
            when (val cell = state.transcript[at]) {
                is Cell.Tool -> cell.copy(render = render)
                is Cell.Assistant -> cell.copy(render = render)
                else -> cell
            }
    }
}
