package cox.render

// How a theme file writes a colour: `#rrggbb`, a bare palette index, or one of the sixteen names. A theme like the
// `system` built-in names the terminal's own palette slots, so its colours follow whatever the user configured.

private const val HEX_DIGITS = 6
private const val HEX_RADIX = 16
private const val CHANNEL_DIGITS = 2

private val NAMES: Map<String, Color> =
    mapOf(
        "reset" to Color.Reset,
        "black" to AnsiColor.BLACK,
        "red" to AnsiColor.RED,
        "green" to AnsiColor.GREEN,
        "yellow" to AnsiColor.YELLOW,
        "blue" to AnsiColor.BLUE,
        "magenta" to AnsiColor.MAGENTA,
        "cyan" to AnsiColor.CYAN,
        "white" to AnsiColor.WHITE,
        "gray" to AnsiColor.GRAY,
        "darkgray" to AnsiColor.DARK_GRAY,
        "lightred" to AnsiColor.LIGHT_RED,
        "lightgreen" to AnsiColor.LIGHT_GREEN,
        "lightyellow" to AnsiColor.LIGHT_YELLOW,
        "lightblue" to AnsiColor.LIGHT_BLUE,
        "lightmagenta" to AnsiColor.LIGHT_MAGENTA,
        "lightcyan" to AnsiColor.LIGHT_CYAN,
    )

// British spellings read too; [formatColor] writes the first spelling above.
private val ALIASES: Map<String, Color> = mapOf("grey" to AnsiColor.GRAY, "darkgrey" to AnsiColor.DARK_GRAY)

private val SPELLING: Map<Color, String> = NAMES.entries.associate { (name, color) -> color to name }

/** A theme colour: `#rrggbb`, a bare `0`-`255` palette index, or one of the sixteen names or `reset`; else null. */
public fun parseColor(text: String): Color? {
    val s = text.trim()
    return when {
        s.startsWith('#') -> hex(s.substring(1))
        s.isNotEmpty() && s.all(Char::isDigit) -> s.toIntOrNull()?.takeIf { it <= MAX_CHANNEL }?.let(Color::Indexed)
        else -> s.lowercase().let { NAMES[it] ?: ALIASES[it] }
    }
}

/** A fixed `#rrggbb` colour written in the source, so a palette reads as the hex its designers publish. */
internal fun rgb(text: String): Color.Rgb = requireNotNull(hex(text.removePrefix("#"))) { "not #rrggbb: $text" }

/** [parseColor]'s inverse: `#rrggbb`, a bare index, or the name in the spelling [parseColor] reads. */
public fun formatColor(color: Color): String =
    when (color) {
        is Color.Rgb -> "#" + listOf(color.r, color.g, color.b).joinToString("") { channel(it) }
        is Color.Indexed -> color.index.toString()
        else -> SPELLING.getValue(color)
    }

private fun channel(value: Int): String = value.toString(HEX_RADIX).padStart(CHANNEL_DIGITS, '0')

private fun hex(digits: String): Color.Rgb? {
    if (digits.length != HEX_DIGITS || !digits.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
    val (r, g, b) = digits.chunked(CHANNEL_DIGITS).map { it.toInt(HEX_RADIX) }
    return Color.Rgb(r, g, b)
}
