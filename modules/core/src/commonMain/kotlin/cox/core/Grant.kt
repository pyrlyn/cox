package cox.core

import cox.protocol.ToolCall

/** A session-wide grant: later calls of [tool] whose subject starts with [subject] run without asking. */
public data class Grant(
    public val tool: String,
    public val subject: String,
)

/**
 * Whether allow-side matchers cover [call]. A call without segments is one unit, judged by [each]. A split command
 * line is covered by [line] on its whole text, or by [each] on every one of its commands, but never command by
 * command when the split cannot vouch for the line.
 */
internal fun covered(
    call: ToolCall,
    line: (String) -> Boolean,
    each: (String) -> Boolean,
): Boolean {
    val segments = call.segments ?: return each(call.subject)
    return line(call.subject) || (!segments.opaque && segments.commands.isNotEmpty() && segments.commands.all(each))
}

/** The text of the first rule that matches the whole line of [call] or any one of its commands: one hit is enough. */
internal fun List<Rule>.firstHit(call: ToolCall): String? =
    firstOrNull { rule ->
        rule.matches(call.name, call.subject) ||
            call.segments
                ?.commands
                .orEmpty()
                .any { rule.matches(call.name, it) }
    }?.raw
