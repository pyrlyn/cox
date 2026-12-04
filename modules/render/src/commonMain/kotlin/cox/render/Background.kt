package cox.render

// `tui.theme = "auto"` asks the terminal for its background colour over OSC 11 once, before raw mode. Writing the
// query and waiting for the reply is the terminal layer's; what to ask, whether to ask and what the reply means are
// decided here.

/** The OSC 11 query for the background colour. */
public const val OSC11_QUERY: String = "\u001b]11;?\u001b\\"

/** How long to wait for the reply: short enough that a terminal that never answers never delays the start. */
public const val OSC11_TIMEOUT_MS: Long = 100

private const val DARK_LUMA = 0.5
private const val LUMA_RED = 0.299
private const val LUMA_GREEN = 0.587
private const val LUMA_BLUE = 0.114
private const val HEX_RADIX = 16
private const val BITS_PER_HEX_DIGIT = 4

private val REPLY = Regex("\u001b]11;rgba?:([0-9a-fA-F]{1,4})/([0-9a-fA-F]{1,4})/([0-9a-fA-F]{1,4})")

/** Whether to send the query at all: tmux does not forward OSC 11 reliably to the outer terminal. */
public fun shouldQueryBackground(env: (String) -> String?): Boolean = env("TMUX") == null

/** The colour an OSC 11 [reply] reports (`ESC ] 11 ; rgb:RRRR/GGGG/BBBB`, BEL or ST), or null when it is none. */
public fun parseBackgroundReply(reply: String): Color.Rgb? {
    val match = REPLY.find(reply) ?: return null
    val (r, g, b) = match.destructured.toList().map(::scale)
    return Color.Rgb(r, g, b)
}

/** Whether [background] reads as dark: its ITU-R BT.601 luma at or below the midpoint. */
public fun isDark(background: Color.Rgb): Boolean =
    (LUMA_RED * background.r + LUMA_GREEN * background.g + LUMA_BLUE * background.b) / MAX_CHANNEL <= DARK_LUMA

// A channel of 1 to 4 hex digits is a fraction of its own maximum (`f` and `ffff` are both full).
private fun scale(hex: String): Int {
    val max = (1 shl (BITS_PER_HEX_DIGIT * hex.length)) - 1
    return (hex.toInt(HEX_RADIX) * MAX_CHANNEL + max.shr(1)) / max
}
