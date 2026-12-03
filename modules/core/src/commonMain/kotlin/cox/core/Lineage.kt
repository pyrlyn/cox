package cox.core

import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Job
import cox.protocol.SessionId

/**
 * The events a child session starts from. A child's rollout opens with them, after its own `SessionStarted`, so
 * resuming the child rebuilds the same history from its own file and the parent's rollout is only ever read.
 */
public object Lineage {
    private const val NO_SUMMARY = "(no summary: the summariser returned nothing)"

    /**
     * A fork: the parent's events up to the end of main turn [turn], or all of them. The parent's
     * `SessionStarted` is left out, because it names the parent.
     */
    public fun fork(
        parent: List<Event>,
        turn: Int? = null,
    ): List<Event> =
        parent
            .takeWhile { event ->
                turn == null || event !is Event.TurnStarted || event.job != Job.Main || event.seq <= turn
            }.filterNot { it is Event.SessionStarted }

    /**
     * A hand-off: one summary item that carries the parent's [summary] and the [objective]. A summariser that
     * returned nothing still hands the objective over, and the item says so.
     */
    public fun handoff(
        parent: SessionId,
        objective: String,
        summary: String? = null,
    ): List<Event> {
        val item = ItemId.new()
        val text = "[Handoff from session $parent]\n\n${summary ?: NO_SUMMARY}\n\nObjective: $objective"
        return listOf(Event.ItemStarted(item, ItemKind.Summary(text)), Event.ItemDone(item))
    }
}
