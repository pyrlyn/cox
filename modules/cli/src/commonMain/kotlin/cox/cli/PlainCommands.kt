package cox.cli

import cox.protocol.Submission
import cox.protocol.Tier
import cox.protocol.formatDecimal
import cox.tui.CommandAction
import cox.tui.CommandText
import cox.tui.Keymap
import cox.tui.SlashCommands
import cox.tui.State

private const val USD_DIGITS = 4

/** A sum in dollars as the plain surface prints it, to the hundredth of a cent. */
internal fun plainUsd(amount: Double): String = formatDecimal(amount, USD_DIGITS)

/** What a line typed at the plain surface's prompt asks for; [status] holds the session's cost for `/cost`. */
internal class PlainCommands(
    private val screen: PlainScreen,
    private val status: State,
) {
    /** A prompt, or a slash command as typed text, since this surface has no pickers. */
    fun input(line: String): Next {
        val text = line.trim()
        val action = if (text.isEmpty()) null else SlashCommands.parse(text, Tier.CODE)
        return when {
            text.isEmpty() -> Next.Prompt
            action == null -> Next.Turn(Submission.UserTurn(text, emptyList(), false))
            else -> command(text, action)
        }
    }

    private fun command(
        text: String,
        action: CommandAction,
    ): Next =
        when (action) {
            is CommandAction.Submit -> {
                Next.Turn(action.submission)
            }

            is CommandAction.Mode -> {
                Next.Turn(Submission.SetPermissionMode(action.mode))
            }

            CommandAction.Screen.Quit -> {
                Next.Quit
            }

            else -> {
                val (label, said) = said(text, action)
                screen.line(label, said)
                Next.Prompt
            }
        }

    private fun said(
        text: String,
        action: CommandAction,
    ): Pair<String, String> =
        when (action) {
            // Whole lines are read here, so no key binding applies; the default keys still say what the TUI would do.
            CommandAction.Screen.Help -> "help" to CommandText.help(Keymap.default())

            CommandAction.Screen.Cost -> "cost" to "\$${plainUsd(status.status.costUsd)} this session"

            is CommandAction.Notice -> "notice" to action.text

            else -> "notice" to "${text.split(Regex("\\s+")).first()} needs the full TUI"
        }
}
