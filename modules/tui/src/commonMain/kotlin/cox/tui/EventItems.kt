package cox.tui

import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind

/** Items: what the user sent, replies and thoughts as they stream, summaries and notices. */
internal fun onItem(
    state: State,
    event: Event,
): List<Cmd>? {
    when (event) {
        is Event.ItemStarted -> {
            started(state, event.item, event.kind)
        }

        is Event.TextDelta -> {
            appendTo(state, event.item, event.text)
        }

        is Event.ThinkingDelta -> {
            appendTo(state, event.item, event.text)
        }

        is Event.ItemDone -> {
            finish(state, event.item)
        }

        // The desktop's fold header shows how long a thought took; the cell has no header to put it in.
        is Event.ThinkingDone -> {}

        else -> {
            return null
        }
    }
    return emptyList()
}

private fun started(
    state: State,
    item: ItemId,
    kind: ItemKind,
) {
    val cell =
        when (kind) {
            is ItemKind.UserMessage -> {
                state.turns += TurnRow(state.currentSeq, kind.text, 0, state.transcript.size)
                Cell.User(kind.text, kind.attachments.map { it.name })
            }

            is ItemKind.AssistantMessage -> {
                Cell.Assistant(item, kind.text)
            }

            // A tool call's signature is kept as an empty signed item for the provider's history: a replay token,
            // not something the model said. A streamed thought also starts empty, but unsigned.
            is ItemKind.Thinking -> {
                if (kind.signature != null &&
                    kind.text.isEmpty()
                ) {
                    null
                } else {
                    Cell.Thinking(item, kind.text)
                }
            }

            is ItemKind.Summary -> {
                Cell.Summary(kind.text)
            }

            is ItemKind.Notice -> {
                Cell.Notice(kind.level, kind.text)
            }

            // Tool items also arrive as `ToolCallRequested` and `ToolCallDone`, which carry the output: those own
            // the card.
            is ItemKind.ToolCall, is ItemKind.ToolResult -> {
                null
            }
        }
    cell?.let { state.transcript += it }
}

private fun appendTo(
    state: State,
    item: ItemId,
    text: String,
) {
    changeItem(state, item) { cell ->
        when (cell) {
            is Cell.Assistant -> cell.copy(text = cell.text + text)
            is Cell.Thinking -> cell.copy(text = cell.text + text)
            else -> cell
        }
    }
}

private fun finish(
    state: State,
    item: ItemId,
) {
    changeItem(state, item) { cell ->
        when (cell) {
            is Cell.Assistant -> cell.copy(finished = true)
            is Cell.Thinking -> cell.copy(finished = true)
            else -> cell
        }
    }
}

/** The newest cell of [item], replaced by what [change] makes of it. */
private fun changeItem(
    state: State,
    item: ItemId,
    change: (Cell) -> Cell,
) {
    val at =
        state.transcript.indexOfLast {
            (it as? Cell.Assistant)?.item == item ||
                (it as? Cell.Thinking)?.item == item
        }
    if (at >= 0) state.transcript[at] = change(state.transcript[at])
}
