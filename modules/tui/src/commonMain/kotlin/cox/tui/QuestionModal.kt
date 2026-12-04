package cox.tui

import cox.protocol.CallId
import cox.protocol.SlashCommand
import cox.protocol.Submission
import cox.render.Line
import cox.render.Style
import cox.sanitize.sanitize

/** Options shown and picked by a digit, `1` to `9`. */
private const val DIGIT_OPTIONS = 9

/** The source an MCP server's elicitation carries: `mcp:<server>`. */
private const val MCP_SOURCE = "mcp:"

/**
 * A key for the open question. A digit as the first key picks that option; any other character types the free-text
 * answer, which `Enter` sends. `Esc` dismisses, so the call fails instead of succeeding with empty text. The
 * think-price question's answer stays in the UI. An answer opens the next waiting prompt.
 */
internal fun questionKey(
    state: State,
    question: Modal.Question,
    key: Key,
): List<Cmd> {
    val typed = key.char?.takeIf { !key.ctrl }
    val picked =
        typed
            ?.takeIf { question.input.isEmpty() }
            ?.toIntOrNull()
            ?.takeIf { it in 1..DIGIT_OPTIONS }
            ?.let { question.options.getOrNull(it - 1) }
    val answer =
        when {
            key.code == KeyCode.Named.Esc -> Answer(null)
            key.code == KeyCode.Named.Enter -> Answer(question.input)
            picked != null -> Answer(picked)
            else -> null
        }
    if (answer != null) return answered(state, question.call, answer.text)
    state.modal =
        when {
            key.code == KeyCode.Named.Backspace -> question.copy(input = question.input.dropLastCodePoint())
            else -> question.copy(input = question.input + typed.orEmpty())
        }
    return emptyList()
}

/** What a key decided: the answer's text, or `null` text for a dismissal. */
private class Answer(
    val text: String?,
)

private fun answered(
    state: State,
    call: CallId,
    text: String?,
): List<Cmd> {
    askNext(state)
    if (call != state.thinkConsent) return listOf(Cmd.Submit(Submission.Answer(call, text)))
    return thinkConsentAnswered(state, text)
}

/** Backspace on a one-line answer: a whole code point, never half a surrogate pair. */
internal fun String.dropLastCodePoint(): String = TextLines.codePoints(this).dropLast(1).joinToString("")

/** Yes confirms think for the rest of this architect stretch; anything else leaves architect. */
private fun thinkConsentAnswered(
    state: State,
    answer: String?,
): List<Cmd> {
    state.thinkConsent = null
    val yes = answer?.trim()?.lowercase() in setOf("y", "yes")
    if (yes) state.thinkConfirmed = true
    return if (yes) emptyList() else listOf(Cmd.Submit(Submission.Command(SlashCommand("mode", listOf("editor")))))
}

/**
 * The question, its options to pick by digit and the free-text row. An MCP server's elicitation reads `mcp` and names
 * the server before it, since it is not the model asking.
 */
internal fun questionLines(
    state: State,
    open: Modal.Question,
): List<Line> {
    val g = state.glyphs
    val options =
        if (open.options.isEmpty()) {
            " type an answer"
        } else {
            open.options
                .take(DIGIT_OPTIONS)
                .mapIndexed { i, o -> " ${i + 1}) ${sanitize(o)}" }
                .joinToString(" ")
        }
    val tool = if (open.agent?.startsWith(MCP_SOURCE) == true) "mcp" else "ask_user"
    return listOf(
        askedBy(state, open.agent, " $tool ${sanitize(open.question)}"),
        Line.styled(options, Style.DIM),
        Line.raw(" > ${sanitize(open.input)}${g.caret}   Enter sends ${g.sep} Esc dismisses"),
    )
}
