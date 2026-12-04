package cox.tui

/** The fields a terminal decided by answering [CapsQuery.PROBE]; `null` leaves the guess of [Caps.detect]. */
public data class Queried(
    val kittyKeyboard: Boolean? = null,
    val osc22: Boolean? = null,
) {
    /** [caps] with the fields the terminal decided. */
    public fun applyTo(caps: Caps): Caps =
        caps.copy(kittyKeyboard = kittyKeyboard ?: caps.kittyKeyboard, osc22 = osc22 ?: caps.osc22)
}

/**
 * Asks the terminal what [Caps.detect] can only guess: the kitty keyboard flags (`CSI ? u`) and OSC 22 pointer
 * shapes (`OSC 22 ; ? pointer`), then the primary device attributes (`CSI c`), which every terminal answers. Replies
 * come back in order, so a question still unanswered when the attributes arrive is a no. A terminal that answers
 * nothing within the caller's budget keeps the guess, so it never delays startup.
 */
public object CapsQuery {
    public const val PROBE: String = "\u001b]22;?pointer\u001b\\\u001b[?u\u001b[c"

    private val kittyReply = Regex("^\u001b\\[\\?\\d*u$")
    private val attributesReply = Regex("^\u001b\\[\\?[\\d;]*c$")
    private const val OSC22_HEAD = "\u001b]22;"

    /**
     * Folds the terminal's replies, each a whole sequence as received, into what they decided; [Queried.osc22] and
     * [Queried.kittyKeyboard] are `false` for a question the device attributes overtook. The second value is whether
     * the attributes arrived, so the caller stops reading.
     */
    public fun read(replies: List<String>): Pair<Queried, Boolean> {
        val osc22 = replies.firstOrNull { it.startsWith(OSC22_HEAD) }?.let { osc22Supported(it) }
        val kitty = replies.any { kittyReply.matches(it) }.takeIf { it }
        val done = replies.any { attributesReply.matches(it) }
        val queried =
            if (done) Queried(kitty ?: false, osc22 ?: false) else Queried(kitty, osc22)
        return queried to done
    }

    /** An OSC 22 answer supports the shape when its value holds a `1`; `0` (or nothing) is a no. */
    private fun osc22Supported(reply: String): Boolean =
        reply
            .removePrefix(OSC22_HEAD)
            .removeSuffix("\u001b\\")
            .removeSuffix("\u0007")
            .contains('1')
}
