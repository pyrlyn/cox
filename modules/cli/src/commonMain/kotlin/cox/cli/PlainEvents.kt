package cox.cli

import cox.protocol.Event
import cox.protocol.ItemId
import cox.sanitize.sanitize
import cox.tui.State
import cox.tui.StatusLine

/**
 * The session's events as the plain surface prints them: text whole when its item is done, a tool call and its result,
 * the core's notices, and at a turn's end its cost and the status row, which [status] follows.
 */
internal class PlainEvents(
    private val screen: PlainScreen,
    private val asks: PlainAsks,
    private val status: State,
    private val fullThinking: Boolean,
) {
    private val texts = mutableMapOf<ItemId, Pair<String, StringBuilder>>()
    private val turn = TurnCost()

    fun on(event: Event) {
        StatusLine.follow(status, event)
        when (event) {
            is Event.ItemStarted -> {
                PlainText.buffered(event.kind, fullThinking)?.let { (label, text) ->
                    texts[event.item] = label to StringBuilder(text)
                }
            }

            is Event.TextDelta -> {
                texts[event.item]?.second?.append(event.text)
            }

            is Event.ThinkingDelta -> {
                texts[event.item]?.second?.append(event.text)
            }

            is Event.ItemDone -> {
                texts.remove(event.item)?.let { (label, text) -> said(label, text.toString()) }
            }

            else -> {
                if (!tools(event)) turns(event)
            }
        }
    }

    private fun said(
        label: String,
        text: String,
    ) {
        val flat = PlainText.flattenTables(sanitize(text)).trim()
        if (flat.isNotEmpty()) screen.line(label, flat)
    }

    /** A tool call and what it asks of the user; `false` for any other event. */
    private fun tools(event: Event): Boolean {
        when (event) {
            is Event.ToolCallRequested -> {
                screen.line("tool", sanitize("${event.call.name} ${event.call.subject}").trim())
            }

            is Event.ToolCallDone -> {
                val (label, rest) = PlainText.resultLines(event.result)
                screen.line("result", label)
                rest.forEach(screen::raw)
            }

            is Event.ApprovalRequired -> {
                asks.approval(event.call.id)
            }

            is Event.QuestionAsked -> {
                asks.question(event)
            }

            else -> {
                return false
            }
        }
        return true
    }

    /** The turn's cost and the core's notices; the turn's end prints its cost and the status row. */
    private fun turns(event: Event) {
        when (event) {
            is Event.Usage -> {
                turn.add(event.usage)
            }

            is Event.Compacted -> {
                screen.line("notice", "context compacted: ${event.beforeTokens} to ${event.afterTokens} tokens")
            }

            is Event.ModelSwitched -> {
                screen.line("notice", sanitize("model ${event.from.value} to ${event.to.value}"))
            }

            is Event.Notice -> {
                screen.line(PlainText.levelLabel(event.level), sanitize(event.text))
            }

            is Event.Error -> {
                screen.line("error", sanitize(event.error.describe()))
            }

            is Event.TurnDone -> {
                turnDone(event)
            }

            else -> {}
        }
    }

    private fun turnDone(event: Event.TurnDone) {
        PlainText.stopText(event.stop)?.let { screen.line("notice", sanitize("stopped: $it")) }
        val session = plainUsd(status.status.costUsd)
        screen.line("cost", "\$${plainUsd(turn.usd)} this turn, \$$session session, ${turn.tokens()}")
        turn.reset()
        screen.line("status", StatusLine.text(status))
    }
}

/** One turn's cost and tokens: the context it read (input and cache) and the output it wrote. */
private class TurnCost {
    var usd = 0.0
        private set
    private var context = 0
    private var output = 0

    fun add(usage: cox.protocol.Usage) {
        usd += usage.costUsd
        context += usage.contextTokens()
        output += usage.outputTokens
    }

    fun tokens(): String = "$context in / $output out tokens"

    fun reset() {
        usd = 0.0
        context = 0
        output = 0
    }
}
