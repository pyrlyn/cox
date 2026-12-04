package cox.cli

/** The bell a prompt starts with: a screen reader announces it, and so does a terminal left in the background. */
private const val BEL = "\u0007"

/**
 * The plain surface's output: whole lines appended to the console and a prompt after them, never a cursor movement,
 * so the scrollback is the transcript and a screen reader reads each line once.
 */
internal class PlainScreen(
    private val console: Console,
) {
    /** The prompt on screen, which every line printed under it brings back. */
    var prompt: String? = null
        private set

    /** The bell, then [text]; nothing follows it on its line until the user answers. */
    fun prompt(text: String) {
        console.write(BEL + text)
        prompt = text
    }

    /**
     * The user answered with [line], which is theirs on the prompt's line: a terminal showed it as it was typed, a pipe
     * did not, so [echo] prints it.
     */
    fun answered(
        line: String,
        echo: Boolean,
    ) {
        if (echo && prompt != null) console.write(line + "\n")
        prompt = null
    }

    fun line(
        label: String,
        text: String,
    ) = raw("$label: $text")

    /** [text] as a whole line; a prompt already on screen ends its line first and is printed again below it. */
    fun raw(text: String) {
        val shown = prompt
        if (shown != null) console.write("\n")
        console.write(text + "\n")
        if (shown != null) console.write(shown)
    }

    /** Ends the prompt's line, so the shell starts on a fresh one. */
    fun close() {
        if (prompt != null) console.write("\n")
        prompt = null
    }
}
