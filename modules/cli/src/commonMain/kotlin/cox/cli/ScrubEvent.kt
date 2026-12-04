package cox.cli

import cox.protocol.Event
import cox.sanitize.scrub

/**
 * The copy of [event] a surface prints: the model's streamed text and every tool's output scrubbed of secrets. What
 * the model needs (the user's text, a call's input, thinking) is left as it is, and an event with nothing to scrub
 * is returned as it came.
 */
internal fun scrubEvent(event: Event): Event =
    when (event) {
        is Event.TextDelta -> {
            changed(event.text)?.let { event.copy(text = it) } ?: event
        }

        is Event.ToolCallOutput -> {
            changed(event.delta)?.let { event.copy(delta = it) } ?: event
        }

        is Event.ToolCallDone -> {
            scrubbedDone(event)
        }

        else -> {
            event
        }
    }

private fun scrubbedDone(event: Event.ToolCallDone): Event {
    val result = event.result
    val visible = changed(result.visible)
    val diff = result.diff?.let { d -> changed(d.unified)?.let { d.copy(unified = it) } }
    return if (visible == null && diff == null) {
        event
    } else {
        event.copy(result = result.copy(visible = visible ?: result.visible, diff = diff ?: result.diff))
    }
}

private fun changed(text: String): String? = scrub(text).takeIf { it != text }
